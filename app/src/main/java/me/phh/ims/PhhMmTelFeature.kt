//SPDX-License-Identifier: GPL-2.0
package me.phh.ims

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.telephony.Rlog
import android.telephony.ServiceState
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.telephony.ims.ImsCallProfile
import android.telephony.ims.ImsCallSessionListener
import android.telephony.ims.ImsReasonInfo
import android.telephony.ims.stub.ImsRegistrationImplBase.REGISTRATION_TECH_IWLAN
import android.telephony.ims.ImsStreamMediaProfile
import android.telephony.ims.feature.ImsFeature
import android.telephony.ims.stub.ImsCallSessionImplBase
import android.telephony.ims.stub.ImsMultiEndpointImplBase
import android.telephony.ims.stub.ImsRegistrationImplBase.REGISTRATION_TECH_LTE
import android.telephony.ims.stub.ImsSmsImplBase
import android.telephony.ims.stub.ImsUtImplBase
import java.util.concurrent.Executors
import java.lang.Object
import me.phh.sip.SipHandler
import me.phh.sip.randomBytes
import me.phh.sip.toHex
import android.telephony.AccessNetworkConstants
import android.telephony.NetworkRegistrationInfo

// frameworks/base/telephony/java/android/telephony/ims/feature/MmTelFeature.java
// We extend it through java once because kotlin cannot override
// changeEnabledCapabilities that has a protected (CapabilityCallbackProxy)
// argument. See this stackoverflow link for why we cannot do it directly:
// https://stackoverflow.com/questions/49284094/inheritance-from-java-class-with-a-public-method-accepting-a-protected-class-in/49287402#49287402
private fun ServiceState.phhRegisteredPlmnForIms(): String? {
    return networkRegistrationInfoList
        .firstOrNull { !it.registeredPlmn.isNullOrEmpty() }
        ?.registeredPlmn
}

private fun ServiceState.phhPsWwanRatForIms(): Int {
    return getNetworkRegistrationInfo(
        NetworkRegistrationInfo.DOMAIN_PS,
        AccessNetworkConstants.TRANSPORT_TYPE_WWAN,
    )?.accessNetworkTechnology ?: TelephonyManager.NETWORK_TYPE_UNKNOWN
}

private fun ServiceState.isCellularReadyForPhhIms(
    registeredPlmn: String? = phhRegisteredPlmnForIms(),
): Boolean {
    return ImsCellularReadinessPolicy.isReady(
        voiceState = state,
        dataState = dataRegistrationState,
        registeredPlmn = registeredPlmn,
        psWwanRat = phhPsWwanRatForIms(),
    )
}

private fun ServiceState.phhIwlanRegistrationForIms(): NetworkRegistrationInfo? {
    return getNetworkRegistrationInfo(
        NetworkRegistrationInfo.DOMAIN_PS,
        AccessNetworkConstants.TRANSPORT_TYPE_WLAN,
    )
}

private fun ServiceState.isIwlanReadyForPhhIms(): Boolean {
    val iwlanRegistration = phhIwlanRegistrationForIms() ?: return false

    val iwlanRegistered = iwlanRegistration.isNetworkRegistered

    val iwlanRat =
        iwlanRegistration.accessNetworkTechnology == TelephonyManager.NETWORK_TYPE_IWLAN

    return iwlanRegistered && iwlanRat
}

private fun ServiceState.isReadyForPhhIms(
    registeredPlmn: String? = phhRegisteredPlmnForIms(),
): Boolean {
    val cellularReady = isCellularReadyForPhhIms(registeredPlmn)

    // IWLAN can report registered before cellular service is usable during
    // normal boot with Wi-Fi Calling enabled / CELL_PREF. Do not expose MMTEL
    // READY from that transient IWLAN-only state, otherwise SipHandler setup can
    // complete without starting SIP REGISTER.
    //
    // Keep the airplane-mode VoWiFi boot path: in airplane mode ServiceState is
    // POWER_OFF, so IWLAN-only readiness is still allowed there.
    val iwlanOnlyReadyAllowed = state == ServiceState.STATE_POWER_OFF
    val iwlanOnlyReady = iwlanOnlyReadyAllowed && isIwlanReadyForPhhIms()

    return cellularReady || iwlanOnlyReady
}


private fun ServiceState.phhImsReadyDebug(
    registeredPlmn: String? = phhRegisteredPlmnForIms(),
): String {
    val iwlanRegistration = phhIwlanRegistrationForIms()

    return "state=$state dataState=$dataRegistrationState psWwanRat=${phhPsWwanRatForIms()} " +
        "registeredPlmn=$registeredPlmn " +
        "iwlanRegistered=${iwlanRegistration?.isNetworkRegistered} " +
        "iwlanRat=${iwlanRegistration?.accessNetworkTechnology}"
}

class PhhMmTelFeature(
    val slotId: Int,
    initialSubId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
) : PhhMmTelFeatureProtected(slotId) {

    // MMTEL capabilities are configured independently per registration technology.
    private val enabledMmTelCapabilitiesByRadioTech = mutableMapOf<Int, Int>()
    private val configuredMmTelRadioTechs = mutableSetOf<Int>()
    private var sipRegistrationReadyForCapabilities = false

    private fun recomputeEnabledMmTelCapabilitiesLocked(): Int {
        var result = 0
        for (caps in enabledMmTelCapabilitiesByRadioTech.values) {
            result = result or caps
        }
        return result
    }

    private fun setMmTelCapabilityForRadioTech(capability: Int, radioTech: Int, enabled: Boolean) {
        synchronized(enabledMmTelCapabilitiesByRadioTech) {
            configuredMmTelRadioTechs += radioTech
            val oldCaps = enabledMmTelCapabilitiesByRadioTech[radioTech] ?: 0
            val newCaps = if (enabled) {
                oldCaps or capability
            } else {
                oldCaps and capability.inv()
            }
            if (newCaps == 0) {
                enabledMmTelCapabilitiesByRadioTech.remove(radioTech)
            } else {
                enabledMmTelCapabilitiesByRadioTech[radioTech] = newCaps
            }
        }
    }

    private fun configuredCapabilitiesForRadioTech(radioTech: Int): Int? =
        synchronized(enabledMmTelCapabilitiesByRadioTech) {
            if (radioTech in configuredMmTelRadioTechs) {
                enabledMmTelCapabilitiesByRadioTech[radioTech] ?: 0
            } else {
                null
            }
        }

    private fun currentRegistrationTech(): Int? =
        if (this::sipHandler.isInitialized) sipHandler.getRegistrationTech() else null

    private fun notifyEnabledMmTelCapabilitiesChanged(reason: String) {
        val registrationTech = currentRegistrationTech()
        val configuredCapabilities = if (registrationTech != null) {
            configuredCapabilitiesForRadioTech(registrationTech)
                ?: MmTelCapabilities.CAPABILITY_TYPE_VOICE
        } else {
            synchronized(enabledMmTelCapabilitiesByRadioTech) {
                recomputeEnabledMmTelCapabilitiesLocked()
            }
        }
        val finalCapabilities = configuredCapabilities or
            if (sipRegistrationReadyForCapabilities) {
                MmTelCapabilities.CAPABILITY_TYPE_SMS
            } else {
                0
            }
        Rlog.i(
            TAG,
            "Final MMTEL capabilities=$finalCapabilities registrationTech=$registrationTech " +
                "reason=$reason perTech=$enabledMmTelCapabilitiesByRadioTech"
        )
        notifyCapabilitiesStatusChanged(
            android.telephony.ims.feature.MmTelFeature.MmTelCapabilities(finalCapabilities)
        )
    }

    private fun syncSipHandlerVoiceCapability(reason: String) {
        if (!this::sipHandler.isInitialized) return
        val registrationTech = sipHandler.getRegistrationTech()
        val enabled = configuredCapabilitiesForRadioTech(registrationTech)
            ?.let { it and MmTelCapabilities.CAPABILITY_TYPE_VOICE != 0 }
            ?: return
        sipHandler.setMmtelVoiceEnabled(enabled, reason)
    }

    protected override fun onChangeEnabledCapabilities(
        request: android.telephony.ims.feature.CapabilityChangeRequest,
        callback: PhhMmTelFeatureProtected.CapabilityChangeCallback
    ) {
        for (pair in request.capabilitiesToEnable) {
            Rlog.i(
                TAG,
                "Enabling MMTEL capability=${pair.capability} radioTech=${pair.radioTech}"
            )
            setMmTelCapabilityForRadioTech(pair.capability, pair.radioTech, true)
            callback.onChangeCapabilityConfigurationError(
                pair.capability,
                pair.radioTech,
                android.telephony.ims.feature.ImsFeature.CAPABILITY_SUCCESS
            )
        }
        for (pair in request.capabilitiesToDisable) {
            Rlog.i(
                TAG,
                "Disabling MMTEL capability=${pair.capability} radioTech=${pair.radioTech}"
            )
            setMmTelCapabilityForRadioTech(pair.capability, pair.radioTech, false)
            callback.onChangeCapabilityConfigurationError(
                pair.capability,
                pair.radioTech,
                android.telephony.ims.feature.ImsFeature.CAPABILITY_SUCCESS
            )
        }
        syncSipHandlerVoiceCapability("framework capability change")
        notifyEnabledMmTelCapabilitiesChanged("framework capability change")
    }

    override fun queryCapabilityConfiguration(capability: Int, radioTech: Int): Boolean {
        val enabled = synchronized(enabledMmTelCapabilitiesByRadioTech) {
            ((enabledMmTelCapabilitiesByRadioTech[radioTech] ?: 0) and capability) != 0
        }
        Rlog.d(
            TAG,
            "queryCapabilityConfiguration capability=$capability radioTech=$radioTech enabled=$enabled perTech=$enabledMmTelCapabilitiesByRadioTech"
        )
        return enabled
    }

    companion object {
        private const val TAG = "PHH MmTelFeature"
        private const val INVALID_SUBSCRIPTION_RETIRE_DELAY_MS = 5_000L
    }

    var telephonyManager: TelephonyManager? = null
    private val readyCheckHandler = Handler(Looper.getMainLooper())
    private var readyCheckExecutor = Executors.newSingleThreadExecutor()
    private var readyCheckCallback: TelephonyCallback? = null
    private var readyCheckAttempts = 0
    private var frameworkSubId = initialSubId
    private var invalidSubscriptionGraceGeneration = 0
    private var featureInitialized = false

    val imsSms = PhhImsSms(slotId)
    lateinit var sipHandler: SipHandler
    private var sipHandlerSubId = SubscriptionManager.INVALID_SUBSCRIPTION_ID
    private var outgoingCallListener: ImsCallSessionListener? = null
    private var outgoingCallActive = false
    private var outgoingCallSipCallId: String? = null
    private var outgoingCallProgressReported = false
    private var outgoingCallSessionStateReporter: ((Int) -> Unit)? = null
    private var outgoingCallAutoResumeReporter: ((Map<String, String>) -> Unit)? = null
    private var outgoingCallRemoteHoldReporter: ((Map<String, String>, Boolean) -> Unit)? = null
    private val incomingCallListenersLock = Object()
    private val incomingCallListenersByCallId = mutableMapOf<String, ImsCallSessionListener>()
    private val incomingCallProfilesByCallId = mutableMapOf<String, ImsCallProfile>()
    private val incomingCallConnectedReportersByCallId =
        mutableMapOf<String, (Map<String, String>) -> Unit>()
    private var lastIncomingCallListener: ImsCallSessionListener? = null

    fun getSipHandlerOrNull(): SipHandler? {
        return if (
            this::sipHandler.isInitialized &&
            SubscriptionManager.isValidSubscriptionId(sipHandlerSubId)
        ) {
            sipHandler
        } else {
            null
        }
    }

    private fun rememberIncomingCallListener(
        callId: String,
        listener: ImsCallSessionListener,
        callProfile: ImsCallProfile,
    ) {
        synchronized(incomingCallListenersLock) {
            incomingCallListenersByCallId[callId] = listener
            incomingCallProfilesByCallId[callId] = callProfile
            lastIncomingCallListener = listener
        }
    }

    private fun forgetIncomingCallListener(callId: String) {
        synchronized(incomingCallListenersLock) {
            val removed = incomingCallListenersByCallId.remove(callId)
            incomingCallProfilesByCallId.remove(callId)
            incomingCallConnectedReportersByCallId.remove(callId)
            if (removed != null && lastIncomingCallListener == removed) {
                lastIncomingCallListener = incomingCallListenersByCallId.values.lastOrNull()
            }
        }
    }

    private fun takeIncomingCallListener(callId: String?): ImsCallSessionListener? {
        synchronized(incomingCallListenersLock) {
            val normalizedCallId = callId?.takeIf { it.isNotBlank() }

            val listener = if (normalizedCallId != null) {
                // A non-empty Call-ID is authoritative. Do not fall back to
                // the last incoming listener on a miss, otherwise an outgoing
                // foreground termination can wrongly terminate a waiting call.
                incomingCallProfilesByCallId.remove(normalizedCallId)
                incomingCallConnectedReportersByCallId.remove(normalizedCallId)
                incomingCallListenersByCallId.remove(normalizedCallId)
            } else {
                val fallbackListener = lastIncomingCallListener
                val fallbackCallId = incomingCallListenersByCallId.entries
                    .firstOrNull { it.value == fallbackListener }
                    ?.key
                if (fallbackCallId != null) {
                    incomingCallProfilesByCallId.remove(fallbackCallId)
                    incomingCallConnectedReportersByCallId.remove(fallbackCallId)
                    incomingCallListenersByCallId.remove(fallbackCallId)
                }
                fallbackListener
            }

            if (listener != null && lastIncomingCallListener == listener) {
                lastIncomingCallListener = incomingCallListenersByCallId.values.lastOrNull()
            }
            return listener
        }
    }

    private fun rememberIncomingCallConnectedReporter(
        callId: String,
        reporter: (Map<String, String>) -> Unit,
    ) {
        synchronized(incomingCallListenersLock) {
            incomingCallConnectedReportersByCallId[callId] = reporter
        }
    }

    private fun reportIncomingCallConnected(callId: String, extras: Map<String, String>) {
        val reporter = synchronized(incomingCallListenersLock) {
            incomingCallConnectedReportersByCallId[callId]
        }
        if (reporter == null) {
            Rlog.w(TAG, "No IMS session waiting for incoming ACK: callId=$callId")
            return
        }
        reporter(extras)
    }

    private fun peekIncomingCallSession(
        callId: String,
    ): Pair<ImsCallSessionListener, ImsCallProfile>? {
        synchronized(incomingCallListenersLock) {
            val listener = incomingCallListenersByCallId[callId] ?: return null
            val profile = incomingCallProfilesByCallId[callId] ?: makeVoiceCallProfile()
            return listener to profile
        }
    }

    private fun refreshMmTelCapabilities(reason: String) {
        syncSipHandlerVoiceCapability(reason)
        notifyEnabledMmTelCapabilitiesChanged(reason)
    }

    private fun resolveSubIdForSlot(): Int {
        val subscriptionManager = mContext.getSystemService(SubscriptionManager::class.java)
        val activeSubscriptions = subscriptionManager.activeSubscriptionInfoList.orEmpty()

        if (SubscriptionManager.isValidSubscriptionId(frameworkSubId)) {
            val frameworkSlot = activeSubscriptions
                .firstOrNull { it.subscriptionId == frameworkSubId }
                ?.simSlotIndex

            if (frameworkSlot == slotId) {
                return frameworkSubId
            }

            if (frameworkSlot == null && activeSubscriptions.isEmpty()) {
                return frameworkSubId
            }

            Rlog.w(
                TAG,
                "$slotId ignoring frameworkSubId=$frameworkSubId because active slot is $frameworkSlot",
            )
        }

        val activeSubId = activeSubscriptions
            .firstOrNull { it.simSlotIndex == slotId }
            ?.subscriptionId

        if (activeSubId != null && SubscriptionManager.isValidSubscriptionId(activeSubId)) {
            return activeSubId
        }

        val frameworkSlotSubId = SubscriptionManager.getSubscriptionId(slotId)
        if (SubscriptionManager.isValidSubscriptionId(frameworkSlotSubId)) {
            return frameworkSlotSubId
        }

        return SubscriptionManager.INVALID_SUBSCRIPTION_ID
    }

    private fun markReadyFromServiceState(serviceState: ServiceState, reason: String): Boolean {
        val registeredPlmn = serviceState.phhRegisteredPlmnForIms()

        if (!serviceState.isReadyForPhhIms(registeredPlmn)) {
            Rlog.d(
                TAG,
                "$slotId not ready for IMS after $reason: " +
                    serviceState.phhImsReadyDebug(registeredPlmn)
            )
            return false
        }

        if (featureState != STATE_READY) {
            Rlog.d(
                TAG,
                "$slotId ready for IMS after $reason: " +
                    "subId=${resolveSubIdForSlot()} " + serviceState.phhImsReadyDebug(registeredPlmn)
            )
            featureState = STATE_READY
        }

        return true
    }

    private fun retireSipHandler(reason: String) {
        if (
            this::sipHandler.isInitialized &&
            SubscriptionManager.isValidSubscriptionId(sipHandlerSubId)
        ) {
            Rlog.w(
                TAG,
                "$slotId retiring SipHandler for subId=$sipHandlerSubId: $reason",
            )
            sipHandler.shutdown(reason, notifyFramework = false)
        }

        sipHandlerSubId = SubscriptionManager.INVALID_SUBSCRIPTION_ID
    }

    private fun unregisterReadyCheckCallback(reason: String) {
        readyCheckCallback?.let { oldCallback ->
            try {
                telephonyManager?.unregisterTelephonyCallback(oldCallback)
            } catch (t: Throwable) {
                Rlog.d(TAG, "$slotId unregister IMS ready callback failed after $reason: ${t.message}")
            }
            readyCheckCallback = null
        }
    }

    private fun bindReadyCheckTelephonyManager(reason: String) {
        if (readyCheckExecutor.isShutdown) {
            readyCheckExecutor = Executors.newSingleThreadExecutor()
        }
        val subId = resolveSubIdForSlot()
        if (!SubscriptionManager.isValidSubscriptionId(subId)) {
            if (readyCheckAttempts < 30) {
                readyCheckAttempts++
                Rlog.w(
                    TAG,
                    "$slotId no valid subId for IMS ready check after $reason; " +
                        "retry $readyCheckAttempts"
                )
                readyCheckHandler.postDelayed({
                    bindReadyCheckTelephonyManager("subId retry")
                }, 1000L)
            } else {
                Rlog.w(TAG, "$slotId giving up IMS ready check: no valid subId")
            }
            return
        }

        readyCheckAttempts = 0

        unregisterReadyCheckCallback("rebinding IMS ready check")

        val boundTelephonyManager = mContext
            .getSystemService(TelephonyManager::class.java)
            .createForSubscriptionId(subId)

        telephonyManager = boundTelephonyManager

        Rlog.d(TAG, "$slotId binding IMS ready check to subId=$subId after $reason")

        val callback = object : TelephonyCallback(), TelephonyCallback.ServiceStateListener {
            override fun onServiceStateChanged(serviceState: ServiceState) {
                if (markReadyFromServiceState(serviceState, "service state callback")) {
                    try {
                        boundTelephonyManager.unregisterTelephonyCallback(this)
                    } catch (t: Throwable) {
                        Rlog.d(TAG, "$slotId unregister IMS ready callback failed: ${t.message}")
                    }
                    if (readyCheckCallback === this) {
                        readyCheckCallback = null
                    }
                }
            }
        }

        readyCheckCallback = callback
        boundTelephonyManager.registerTelephonyCallback(readyCheckExecutor, callback)

        boundTelephonyManager.serviceState?.let { currentState ->
            if (markReadyFromServiceState(currentState, "current service state")) {
                try {
                    boundTelephonyManager.unregisterTelephonyCallback(callback)
                } catch (t: Throwable) {
                    Rlog.d(TAG, "$slotId unregister IMS ready callback failed: ${t.message}")
                }
                if (readyCheckCallback === callback) {
                    readyCheckCallback = null
                }
            }
        }
    }

    private fun scheduleInvalidSubscriptionRetireGrace(oldSubId: Int, reason: String) {
        val generation = ++invalidSubscriptionGraceGeneration
        Rlog.w(
            TAG,
            "$slotId delaying SipHandler retirement for transient invalid subscription: " +
                "oldSubId=$oldSubId reason=$reason delayMs=$INVALID_SUBSCRIPTION_RETIRE_DELAY_MS",
        )

        readyCheckHandler.postDelayed({
            if (generation != invalidSubscriptionGraceGeneration) {
                Rlog.d(TAG, "$slotId invalid subscription grace cancelled for oldSubId=$oldSubId")
                return@postDelayed
            }

            val recoveredSubId = resolveSubIdForSlot()
            if (SubscriptionManager.isValidSubscriptionId(recoveredSubId)) {
                Rlog.w(
                    TAG,
                    "$slotId subscription recovered during invalid-subId grace: " +
                        "oldSubId=$oldSubId recoveredSubId=$recoveredSubId",
                )
                frameworkSubId = recoveredSubId
                bindReadyCheckTelephonyManager("subscription recovered during invalid-subId grace")
                return@postDelayed
            }

            unregisterReadyCheckCallback("service subscription invalid after grace")
            retireSipHandler("subscription removed oldSubId=$oldSubId after invalid-subId grace")
            featureState = STATE_INITIALIZING
            bindReadyCheckTelephonyManager("service subscription invalid after grace")
        }, INVALID_SUBSCRIPTION_RETIRE_DELAY_MS)
    }

    fun onSubscriptionChangedFromService(subscriptionId: Int) {
        val oldFrameworkSubId = frameworkSubId
        frameworkSubId = subscriptionId

        Rlog.d(
            TAG,
            "$slotId service subscription update oldFrameworkSubId=$oldFrameworkSubId " +
                "newSubId=$subscriptionId handlerSubId=$sipHandlerSubId",
        )

        if (!featureInitialized) {
            Rlog.d(TAG, "$slotId deferring service subscription update until initialize")
            return
        }

        if (!SubscriptionManager.isValidSubscriptionId(subscriptionId)) {
            if (
                this::sipHandler.isInitialized &&
                SubscriptionManager.isValidSubscriptionId(sipHandlerSubId)
            ) {
                scheduleInvalidSubscriptionRetireGrace(
                    oldSubId = sipHandlerSubId,
                    reason = "service subscription invalid",
                )
                return
            }

            unregisterReadyCheckCallback("service subscription invalid")
            retireSipHandler("subscription removed oldSubId=$sipHandlerSubId")
            featureState = STATE_INITIALIZING
            return
        }

        // Cancel any pending invalid-subId retirement once telephony reports a
        // valid subscription again.
        invalidSubscriptionGraceGeneration++

        if (
            this::sipHandler.isInitialized &&
            SubscriptionManager.isValidSubscriptionId(sipHandlerSubId) &&
            sipHandlerSubId != subscriptionId
        ) {
            retireSipHandler(
                "service subscription changed oldSubId=$sipHandlerSubId newSubId=$subscriptionId"
            )
            featureState = STATE_INITIALIZING
        }

        if (featureState != STATE_READY) {
            bindReadyCheckTelephonyManager("service subscription update")
        }
    }

    override fun initialize(context: Context?, slotId: Int) {
        super.initialize(context, slotId)

        featureInitialized = true
        featureState = STATE_INITIALIZING
        bindReadyCheckTelephonyManager("initialize")
    }

    override fun createCallProfile(callSessionType: Int, callType: Int): ImsCallProfile {
        Rlog.d(TAG, "$slotId createCallProfile $callSessionType $callType")
        // check why not called
        // figure out RilHolder.INSTANCE.getRadios(mSlotId).setImsCfg ? Probably only required
        // if we leave ims to the radio...
        return ImsCallProfile(callSessionType, callType)
    }
    override fun createCallSession(profile: ImsCallProfile): ImsCallSessionImplBase {
        Rlog.d(TAG, "$slotId createCallSession")
        return object: ImsCallSessionImplBase() {
            private val mCallId = randomBytes(12).toHex()
            lateinit var mListener: ImsCallSessionListener
            var mState = State.INITIATED
            var currentCallProfile: ImsCallProfile = applyCallNetworkType(profile, "session initial profile")

            override fun getCallProfile(): ImsCallProfile {
                return currentCallProfile
            }

            override fun getLocalCallProfile(): ImsCallProfile {
                return currentCallProfile
            }

            override fun getRemoteCallProfile(): ImsCallProfile {
                return currentCallProfile
            }
            override fun getCallId(): String {
                return mCallId
            }

            override fun close() {
                Rlog.d(TAG, "Closing call")
            }

            override fun accept(callType: Int, profile: ImsStreamMediaProfile) {
                Rlog.d(TAG, "Accepting outgoing call session callType=$callType")
            }

            override fun isInCall(): Boolean {
                return mState != State.IDLE &&
                    mState != State.INVALID &&
                    mState != State.TERMINATED
            }

            override fun start(callee: String, profile: ImsCallProfile) {
            Rlog.d(TAG, "Starting outgoing IMS call")
            outgoingCallProgressReported = false

            if (!sipHandler.isReadyForOutgoingCall()) {
                Rlog.w(TAG, "Rejecting outgoing call while IMS is reconnecting/not ready")
                mState = State.TERMINATED

                if (this::mListener.isInitialized) {
                    mListener.callSessionInitiatingFailed(
                        ImsReasonInfo(
                            ImsReasonInfo.CODE_LOCAL_CALL_CS_RETRY_REQUIRED,
                            ImsReasonInfo.EXTRA_CODE_CALL_RETRY_SILENT_REDIAL,
                            "IMS reconnecting",
                        )
                    )
                } else {
                    Rlog.w(TAG, "No listener set while rejecting outgoing call during IMS reconnect")
                }

                return
            }

            outgoingCallActive = true
            outgoingCallSipCallId = null
            sipHandler.call(callee)
        }

            override fun getState(): Int {
                return mState
            }

            override fun setListener(listener: ImsCallSessionListener) {
                Rlog.d(TAG, "Setting CallListener to $listener")
                mListener = listener
                outgoingCallListener = listener
            }

            override fun reject(reason: Int) {
                Rlog.d(TAG, "Rejecting call with reason $reason")
            }

            override fun hold(profile: ImsStreamMediaProfile) {
                fun reportFrameworkHeld(reason: String) {
                    val heldProfile = currentCallProfile
                    heldProfile.mMediaProfile.mAudioDirection =
                        android.telephony.ims.ImsStreamMediaProfile.DIRECTION_INACTIVE
                    currentCallProfile = heldProfile
                    if (this::mListener.isInitialized) {
                        Rlog.w(TAG, "$reason; reporting callSessionHeld()")
                        mListener.callSessionHeld(heldProfile)
                    } else {
                        Rlog.w(TAG, "No outgoing call listener while reporting held state: $reason")
                    }
                }

                Rlog.w(
                    TAG,
                    "Requesting SIP hold for call-waiting foreground call: " +
                        "callId=$outgoingCallSipCallId profile=$profile",
                )
                sipHandler.holdForegroundCallForWaiting(
                    callId = outgoingCallSipCallId,
                    moveToPendingSwapSlot = true,
                ) { success ->
                    if (success) {
                        reportFrameworkHeld("SIP hold accepted for call waiting")
                    } else {
                        Rlog.w(TAG, "SIP hold failed for callId=$outgoingCallSipCallId")
                        if (this::mListener.isInitialized) {
                            mListener.callSessionHoldFailed(
                                ImsReasonInfo(
                                    ImsReasonInfo.CODE_NETWORK_REJECT,
                                    0,
                                    "SIP hold failed",
                                ),
                            )
                        }
                    }
                }
            }

            override fun resume(profile: ImsStreamMediaProfile) {
                Rlog.w(
                    TAG,
                    "Requesting SIP resume for held call-waiting foreground call: " +
                        "callId=$outgoingCallSipCallId profile=$profile",
                )
                sipHandler.resumeHeldForegroundCallForWaiting(outgoingCallSipCallId) { success ->
                    if (success) {
                        val resumedProfile = currentCallProfile
                        resumedProfile.mMediaProfile.mAudioDirection =
                            android.telephony.ims.ImsStreamMediaProfile.DIRECTION_SEND_RECEIVE
                        currentCallProfile = resumedProfile
                        if (this::mListener.isInitialized) {
                            Rlog.w(TAG, "SIP resume accepted for held call; reporting callSessionResumed()")
                            mListener.callSessionResumed(resumedProfile)
                        } else {
                            Rlog.w(TAG, "No outgoing call listener while reporting resumed state")
                        }
                    } else {
                        Rlog.w(TAG, "SIP resume failed for held callId=$outgoingCallSipCallId")
                        if (this::mListener.isInitialized) {
                            mListener.callSessionResumeFailed(
                                ImsReasonInfo(
                                    ImsReasonInfo.CODE_NETWORK_REJECT,
                                    0,
                                    "SIP resume failed",
                                ),
                            )
                        }
                    }
                }
            }

            override fun merge() {
                Rlog.w(
                    TAG,
                    "Outgoing call merge/conference requested, but SIP conferencing is not implemented; " +
                        "reporting merge failure to clear Telecom merge state: callId=$outgoingCallSipCallId",
                )
                if (this::mListener.isInitialized) {
                    mListener.callSessionMergeFailed(
                        ImsReasonInfo(
                            ImsReasonInfo.CODE_NETWORK_REJECT,
                            0,
                            "IMS conference merge not implemented",
                        ),
                    )
                } else {
                    Rlog.w(TAG, "No outgoing call listener while reporting merge failure")
                }
            }

            override fun sendDtmf(c: Char, result: Message?) {
                Rlog.d(TAG, "Sending outgoing DTMF $c")
                sipHandler.sendDtmf(c)
                result?.sendToTarget()
            }
            override fun startDtmf(c: Char) {
                Rlog.d(TAG, "Starting outgoing DTMF $c")
                sipHandler.sendDtmf(c)
            }
            override fun stopDtmf() {
                Rlog.d(TAG, "Stopping outgoing DTMF")
            }
            override fun terminate(reason: Int) {
                Rlog.d(TAG, "Terminating call with reason $reason")
                if (mState == State.TERMINATED) {
                    Rlog.d(TAG, "Ignoring terminate for an already terminated call")
                    return
                }
                mState = State.TERMINATING
                sipHandler.myHandler.post {
                    sipHandler.terminateCall(outgoingCallSipCallId)
                }
            }
        }.also { session ->
            outgoingCallSessionStateReporter = { state -> session.mState = state }
            sipHandler.onOutgoingCallConnected = { _: Object, extras: Map<String, String> ->
                Rlog.d(TAG, "Outgoing call connected")
                extras["call-id"]?.let { outgoingCallSipCallId = it }
                session.mState = ImsCallSessionImplBase.State.ESTABLISHED
                val callProfile = makeVoiceCallProfile(
                    audioQuality = audioQualityFromSipExtras(extras),
                )
                session.currentCallProfile = callProfile
                session.mListener.callSessionInitiated(callProfile)
                outgoingCallProgressReported = true
            }

            sipHandler.onOutgoingCallProgressing = { _: Object, extras: Map<String, String> ->
                Rlog.d(TAG, "Outgoing call progressing: $extras")
                extras["call-id"]?.let { outgoingCallSipCallId = it }
                session.mState = ImsCallSessionImplBase.State.ESTABLISHING
                val callProfile = makeVoiceCallProfile()
                callProfile.mMediaProfile.mAudioDirection =
                    android.telephony.ims.ImsStreamMediaProfile.DIRECTION_INACTIVE
                session.currentCallProfile = callProfile
                session.mListener.callSessionProgressing(callProfile.mMediaProfile)
                outgoingCallProgressReported = true
            }

            outgoingCallAutoResumeReporter = { extras ->
                val resumedProfile = makeVoiceCallProfile(
                    audioQuality = audioQualityFromSipExtras(extras),
                )
                resumedProfile.mMediaProfile.mAudioDirection =
                    android.telephony.ims.ImsStreamMediaProfile.DIRECTION_SEND_RECEIVE
                session.currentCallProfile = resumedProfile
                session.mState = ImsCallSessionImplBase.State.ESTABLISHED
                val listener = outgoingCallListener
                if (listener != null) {
                    Rlog.w(
                        TAG,
                        "Reporting outgoing call auto-resumed after waiting call ended: " +
                            "callId=${extras["call-id"]}",
                    )
                    listener.callSessionResumed(resumedProfile)
                } else {
                    Rlog.w(TAG, "No outgoing listener while reporting auto-resume: extras=$extras")
                }
            }

            outgoingCallRemoteHoldReporter = { extras, held ->
                val profile = makeVoiceCallProfile(
                    audioQuality = audioQualityFromSipExtras(extras),
                )
                profile.mMediaProfile.mAudioDirection =
                    if (held) {
                        android.telephony.ims.ImsStreamMediaProfile.DIRECTION_INACTIVE
                    } else {
                        android.telephony.ims.ImsStreamMediaProfile.DIRECTION_SEND_RECEIVE
                    }
                session.currentCallProfile = profile
                session.mState = ImsCallSessionImplBase.State.ESTABLISHED
                val listener = outgoingCallListener
                if (listener != null) {
                    if (held) {
                        Rlog.w(
                            TAG,
                            "Reporting outgoing remote hold received: " +
                                "callId=${extras["call-id"]}",
                        )
                        listener.callSessionHoldReceived(profile)
                    } else {
                        Rlog.w(
                            TAG,
                            "Reporting outgoing remote resume received: " +
                                "callId=${extras["call-id"]}",
                        )
                        listener.callSessionResumeReceived(profile)
                    }
                } else {
                    Rlog.w(TAG, "No outgoing listener while reporting remote hold state: extras=$extras held=$held")
                }
            }

        }
    }

    fun getInstance(slotId: Int): PhhMmTelFeature {
        Rlog.d(TAG, "$slotId getInstance")
        return PhhMmTelFeature(slotId)
    }

    override fun getMultiEndpoint(): ImsMultiEndpointImplBase {
        Rlog.d(TAG, "$slotId getMultiEndpoint")
        return ImsMultiEndpointImplBase()
    }

    override fun getSmsImplementation(): ImsSmsImplBase {
        Rlog.d(TAG, "$slotId getSmsImplementation")
        return imsSms
    }

    override fun getUt(): ImsUtImplBase {
        Rlog.d(TAG, "$slotId getUt")
        return ImsUtImplBase()
    }

    private fun makeVoiceCallProfile(
        callerNumber: String? = null,
        audioQuality: Int = ImsStreamMediaProfile.AUDIO_QUALITY_AMR,
        presentationRestricted: Boolean = false,
    ): ImsCallProfile {
        val callProfile = ImsCallProfile(
            ImsCallProfile.SERVICE_TYPE_NORMAL,
            ImsCallProfile.CALL_TYPE_VOICE,
            Bundle(),
            ImsStreamMediaProfile(
                audioQuality,
                ImsStreamMediaProfile.DIRECTION_SEND_RECEIVE,
                ImsStreamMediaProfile.VIDEO_QUALITY_NONE,
                ImsStreamMediaProfile.DIRECTION_INACTIVE,
                ImsStreamMediaProfile.RTT_MODE_DISABLED,
            ),
        )

        val normalizedCaller = callerNumber?.trim()?.takeIf { it.isNotEmpty() }
        if (presentationRestricted) {
            callProfile.setCallExtraInt(
                ImsCallProfile.EXTRA_OIR,
                ImsCallProfile.OIR_PRESENTATION_RESTRICTED,
            )
            callProfile.setCallExtraInt(
                ImsCallProfile.EXTRA_CNAP,
                ImsCallProfile.OIR_PRESENTATION_RESTRICTED,
            )
        } else if (normalizedCaller != null) {
            callProfile.setCallExtra(ImsCallProfile.EXTRA_OI, normalizedCaller)
            callProfile.setCallExtra(ImsCallProfile.EXTRA_CNA, normalizedCaller)
            callProfile.setCallExtra(ImsCallProfile.EXTRA_DISPLAY_TEXT, normalizedCaller)
            callProfile.setCallExtraInt(
                ImsCallProfile.EXTRA_OIR,
                ImsCallProfile.OIR_PRESENTATION_NOT_RESTRICTED,
            )
            callProfile.setCallExtraInt(
                ImsCallProfile.EXTRA_CNAP,
                ImsCallProfile.OIR_PRESENTATION_NOT_RESTRICTED,
            )
        }

        return applyCallNetworkType(callProfile, "voice profile")
    }

    private fun currentImsCallNetworkType(): Int {
        val registrationTech = getSipHandlerOrNull()?.getRegistrationTech()
        return when (registrationTech) {
            REGISTRATION_TECH_IWLAN -> TelephonyManager.NETWORK_TYPE_IWLAN
            REGISTRATION_TECH_LTE -> TelephonyManager.NETWORK_TYPE_LTE
            else -> TelephonyManager.NETWORK_TYPE_UNKNOWN
        }
    }

    private fun applyCallNetworkType(callProfile: ImsCallProfile, reason: String): ImsCallProfile {
        val registrationTech = getSipHandlerOrNull()?.getRegistrationTech()
        val networkType = currentImsCallNetworkType()
        callProfile.setCallExtraInt(ImsCallProfile.EXTRA_CALL_NETWORK_TYPE, networkType)
        Rlog.d(
            TAG,
            "Applying IMS call network type: reason=$reason " +
                "registrationTech=$registrationTech networkType=$networkType",
        )
        return callProfile
    }

    private fun audioQualityFromSipExtras(extras: Map<*, *>): Int {
        val codec = extras["audio-codec"] as? String
        val rate = (extras["audio-codec-rate"] as? String)?.toIntOrNull()
        val quality = when (codec) {
            "AMR-WB" -> ImsStreamMediaProfile.AUDIO_QUALITY_AMR_WB
            else -> ImsStreamMediaProfile.AUDIO_QUALITY_AMR
        }

        Rlog.d(
            TAG,
            "Mapping SIP codec to framework audio quality: " +
                "codec=$codec rate=$rate quality=$quality",
        )
        return quality
    }

    private fun cancelledReasonInfo(map: Map<*, *>): ImsReasonInfo {
        val statusCode = (map["statusCode"] as? String)?.toIntOrNull() ?: -1
        val statusMessage = (map["statusString"] as? String) ?: "Kikoo"
        val localReject = map["localReject"] == "true"
        val localHangup = map["localHangup"] == "true"
        val remoteNoMediaRelease = map["remoteNoMediaRelease"] == "true"
        val csRetry = map["csRetry"] == "true"
        val imsRetry = map["imsRetry"] == "true"

        return when {
            imsRetry -> ImsReasonInfo(
                ImsReasonInfo.CODE_LOCAL_CALL_VOLTE_RETRY_REQUIRED,
                0,
                statusMessage,
            )

            csRetry -> ImsReasonInfo(
                ImsReasonInfo.CODE_LOCAL_CALL_CS_RETRY_REQUIRED,
                ImsReasonInfo.EXTRA_CODE_CALL_RETRY_SILENT_REDIAL,
                statusMessage,
            )

            localReject -> ImsReasonInfo(ImsReasonInfo.CODE_USER_DECLINE, 0, statusMessage)

            localHangup -> ImsReasonInfo(ImsReasonInfo.CODE_USER_TERMINATED, 0, statusMessage)

            remoteNoMediaRelease -> {
                Rlog.w(TAG, "No-media outgoing release; reporting as remote termination for Dialer UX: $statusMessage")
                ImsReasonInfo(ImsReasonInfo.CODE_USER_TERMINATED_BY_REMOTE, 0, statusMessage)
            }

            statusCode >= 300 -> ImsReasonInfo(
                SipImsReasonCodeMapper.fromStatusCode(statusCode),
                0,
                statusMessage,
            )

            else -> ImsReasonInfo(ImsReasonInfo.CODE_USER_TERMINATED_BY_REMOTE, 0, "Kikoo")
        }
    }

    override fun onFeatureReady() {
        Rlog.d(TAG, "$slotId onFeatureReady")

        val subId = resolveSubIdForSlot()
        if (!SubscriptionManager.isValidSubscriptionId(subId)) {
            Rlog.w(TAG, "$slotId onFeatureReady without valid subId; retiring stale handler")
            unregisterReadyCheckCallback("onFeatureReady without valid subId")
            retireSipHandler("onFeatureReady without valid subId")
            featureState = STATE_INITIALIZING
            bindReadyCheckTelephonyManager("onFeatureReady without valid subId")
            return
        }

        if (
            this::sipHandler.isInitialized &&
            SubscriptionManager.isValidSubscriptionId(sipHandlerSubId)
        ) {
            if (sipHandlerSubId == subId && sipHandler.handlesSubscription(subId)) {
                return
            }

            Rlog.w(
                TAG,
                "$slotId subscription changed for existing SipHandler: " +
                    "oldSubId=$sipHandlerSubId newSubId=$subId; replacing"
            )
            retireSipHandler(
                "subscription changed oldSubId=$sipHandlerSubId newSubId=$subId"
            )
        }

        // call onRegistering first then
        // register SIP here and call onRegistered after .. register.
        val imsService = PhhImsService.Companion.instance!!
        sipHandlerSubId = subId
        sipHandler = SipHandler(imsService, slotId, subId)
sipHandler.imsFailureCallback = {
            sipRegistrationReadyForCapabilities = false
            imsService.getRegistrationForSubscription(slotId, subId).onDeregistered(null)
        }
        sipHandler.imsRegisteringCallback = { tech ->
            Rlog.d(TAG, "IMS SIP registering, reporting registration tech $tech")
            imsService.getRegistrationForSubscription(slotId, subId).onRegistering(tech)
        }
        sipHandler.imsReadyCallback = {
            val tech = sipHandler.getRegistrationTech()
            Rlog.d(TAG, "IMS SIP registered, reporting registration tech $tech")
            sipRegistrationReadyForCapabilities = true
            imsService.getRegistrationForSubscription(slotId, subId).onRegistered(tech)
            refreshMmTelCapabilities("SIP registered")
        }
        imsSms.sipHandler = sipHandler
        sipHandler.onSmsReceived = imsSms::onSmsReceived
        sipHandler.onSmsStatusReportReceived = imsSms::onSmsStatusReportReceived

        sipHandler.onIncomingCall = { handle: Object, from: String, extras: Map<String, String> -> 
            val callerNumber = from.trim()
            val callProfile = makeVoiceCallProfile(
                callerNumber = callerNumber,
                audioQuality = audioQualityFromSipExtras(extras),
                presentationRestricted = extras["presentation-restricted"] == "true",
            )
            val incomingCallId = extras["call-id"]!!
            val isCallWaitingSession = extras["call-waiting"] == "true"
            val incomingSession = object: ImsCallSessionImplBase() {
                var mState = State.IDLE
                private var sessionListener: ImsCallSessionListener? = null
                private var connectionReported = false
                private var terminalReported = false

                fun reportConnected(extras: Map<String, String>) {
                    if (connectionReported || terminalReported) return
                    connectionReported = true
                    mState = State.ESTABLISHED
                    Rlog.d(
                        TAG,
                        "Incoming call confirmed by ACK: callId=$incomingCallId extras=$extras",
                    )
                    sessionListener?.callSessionInitiated(callProfile)
                }

                fun reportAcceptFailure() {
                    if (connectionReported || terminalReported) return
                    terminalReported = true
                    mState = State.TERMINATED
                    forgetIncomingCallListener(incomingCallId)
                    sessionListener?.callSessionInitiatingFailed(
                        ImsReasonInfo(
                            ImsReasonInfo.CODE_NETWORK_REJECT,
                            0,
                            "Could not send SIP 200 response",
                        ),
                    )
                }

                override fun getCallProfile(): ImsCallProfile {
                    return callProfile
                }
                override fun setListener(listener: ImsCallSessionListener) {
                    Rlog.d(TAG, "Setting incoming CallListener for callId=$incomingCallId to $listener")
                    sessionListener = listener
                    rememberIncomingCallListener(incomingCallId, listener, callProfile)
                }

                override fun getCallId(): String {
                    return incomingCallId
                }

                override fun getLocalCallProfile(): ImsCallProfile {
                    return callProfile
                }
                override fun getRemoteCallProfile(): ImsCallProfile {
                    return callProfile
                }
                override fun getProperty(name: String): String {
                    Rlog.d(TAG, "ImsCallSession.getProperty " + name)
                    return ""
                }

                override fun getState(): Int {
                    return mState
                }

                override fun start(callee: String, profile: ImsCallProfile) {
                    Rlog.d(TAG, "Ignoring start() on an incoming IMS session")
                }

                override fun accept(callType: Int, profile: ImsStreamMediaProfile) {
                    if (isCallWaitingSession) {
                        Rlog.w(
                            TAG,
                            "Accepting call-waiting session: " +
                                "callId=$incomingCallId profile=$profile",
                        )
                    } else {
                        Rlog.d(TAG, "Accepting incoming call")
                    }
                    sipHandler.acceptCall(incomingCallId) { accepted ->
                        if (!accepted) {
                            readyCheckHandler.post { reportAcceptFailure() }
                        }
                    }
                }

                override fun deflect(deflectNumber: String?) {
                    Rlog.d(TAG, "Deflecting call to $deflectNumber")
                }

                override fun hold(profile: ImsStreamMediaProfile) {
                    Rlog.w(
                        TAG,
                        "Incoming call hold requested for call-waiting swap: " +
                            "callId=$incomingCallId profile=$profile",
                    )
                    sipHandler.holdForegroundCallForWaiting(
                        callId = incomingCallId,
                        moveToPendingSwapSlot = true,
                    ) { success ->
                        if (success) {
                            callProfile.mMediaProfile.mAudioDirection =
                                android.telephony.ims.ImsStreamMediaProfile.DIRECTION_INACTIVE
                            Rlog.w(TAG, "Incoming call SIP hold accepted; reporting callSessionHeld(): callId=$incomingCallId")
                            sessionListener?.callSessionHeld(callProfile)
                        } else {
                            Rlog.w(TAG, "Incoming call SIP hold failed: callId=$incomingCallId")
                            sessionListener?.callSessionHoldFailed(
                                ImsReasonInfo(
                                    ImsReasonInfo.CODE_NETWORK_REJECT,
                                    0,
                                    "SIP hold failed",
                                ),
                            )
                        }
                    }
                }

                override fun resume(profile: ImsStreamMediaProfile) {
                    Rlog.w(
                        TAG,
                        "Incoming call resume requested for call-waiting swap: " +
                            "callId=$incomingCallId profile=$profile",
                    )
                    sipHandler.resumeHeldForegroundCallForWaiting(incomingCallId) { success ->
                        if (success) {
                            callProfile.mMediaProfile.mAudioDirection =
                                android.telephony.ims.ImsStreamMediaProfile.DIRECTION_SEND_RECEIVE
                            Rlog.w(TAG, "Incoming call SIP resume accepted; reporting callSessionResumed(): callId=$incomingCallId")
                            sessionListener?.callSessionResumed(callProfile)
                        } else {
                            Rlog.w(TAG, "Incoming call SIP resume failed: callId=$incomingCallId")
                            sessionListener?.callSessionResumeFailed(
                                ImsReasonInfo(
                                    ImsReasonInfo.CODE_NETWORK_REJECT,
                                    0,
                                    "SIP resume failed",
                                ),
                            )
                        }
                    }
                }

                override fun merge() {
                    Rlog.w(
                        TAG,
                        "Incoming call merge/conference requested, but SIP conferencing is not implemented; " +
                            "reporting merge failure to clear Telecom merge state: callId=$incomingCallId",
                    )
                    sessionListener?.callSessionMergeFailed(
                        ImsReasonInfo(
                            ImsReasonInfo.CODE_NETWORK_REJECT,
                            0,
                            "IMS conference merge not implemented",
                        ),
                    )
                }


                override fun reject(reason: Int) {
                    // Keep the listener registered until the SIP final response path
                    // calls onCancelledCall() with this Call-ID. Removing it here can
                    // make the cancellation callback terminate the foreground outgoing
                    // call instead of the waiting call.
                    sipHandler.rejectCall(incomingCallId)
                    Rlog.d(TAG, "Rejecting call $reason")
                }

                override fun sendDtmf(c: Char, result: Message?) {
                    Rlog.d(TAG, "Sending incoming-call DTMF $c")
                    sipHandler.sendDtmf(c)
                    result?.sendToTarget()
                }

                override fun startDtmf(c: Char) {
                    Rlog.d(TAG, "Starting incoming-call DTMF $c")
                    sipHandler.sendDtmf(c)
                }

                override fun stopDtmf() {
                    Rlog.d(TAG, "Stopping incoming-call DTMF")
                }

                override fun terminate(reason: Int) {
                    Rlog.d(TAG, "Terminating call")
                    sipHandler.myHandler.post {
                        sipHandler.terminateCall(incomingCallId)
                        if (isCallWaitingSession) {
                            // Waiting calls are terminated through the Call-ID routed
                            // onCancelledCall() path, so the active foreground session
                            // stays untouched.
                            return@post
                        }
                        forgetIncomingCallListener(incomingCallId)
                        sessionListener?.callSessionTerminated(ImsReasonInfo(ImsReasonInfo.CODE_USER_TERMINATED, 0, "Kikoo"))
                    }
                }

            }
            rememberIncomingCallConnectedReporter(incomingCallId) { connectedExtras ->
                incomingSession.reportConnected(connectedExtras)
            }
            val frameworkCallListener = notifyIncomingCall(incomingSession, incomingSession.getCallId(), Bundle())
            if (frameworkCallListener != null) {
                incomingSession.setListener(frameworkCallListener)
            } else {
                Rlog.w(TAG, "Framework rejected incoming IMS call ${incomingSession.getCallId()}")
                forgetIncomingCallListener(incomingCallId)
            }
        }
        sipHandler.onIncomingCallConnected = { _: Object, extras: Map<String, String> ->
            val callId = extras["call-id"]?.takeIf { it.isNotBlank() }
            if (callId == null) {
                Rlog.w(TAG, "Incoming call connected without Call-ID: extras=$extras")
            } else {
                readyCheckHandler.post { reportIncomingCallConnected(callId, extras) }
            }
        }
        sipHandler.onHeldForegroundCallAutoResumed = autoResume@{ _: Object, extras: Map<String, String> ->
            val resumedCallId = extras["call-id"]?.takeIf { it.isNotBlank() }
            if (resumedCallId == null) {
                Rlog.w(TAG, "Auto-resumed held call without Call-ID: extras=$extras")
                return@autoResume
            }

            if (resumedCallId == outgoingCallSipCallId) {
                Rlog.w(TAG, "Routing held-call auto-resume to outgoing callId=$resumedCallId")
                outgoingCallAutoResumeReporter?.invoke(extras) ?: Rlog.w(
                    TAG,
                    "No outgoing auto-resume reporter for callId=$resumedCallId extras=$extras",
                )
                return@autoResume
            }

            val incoming = peekIncomingCallSession(resumedCallId)
            if (incoming != null) {
                val (listener, profile) = incoming
                profile.mMediaProfile.mAudioDirection =
                    android.telephony.ims.ImsStreamMediaProfile.DIRECTION_SEND_RECEIVE
                Rlog.w(TAG, "Routing held-call auto-resume to incoming callId=$resumedCallId")
                listener.callSessionResumed(profile)
            } else {
                Rlog.w(TAG, "No IMS listener for held-call auto-resume callId=$resumedCallId extras=$extras")
            }
        }

        sipHandler.onRemoteCallHoldStateChanged = remoteHoldState@{ _: Object, extras: Map<String, String>, held: Boolean ->
            val callId = extras["call-id"]?.takeIf { it.isNotBlank() }
            if (callId == null) {
                Rlog.w(TAG, "Remote hold state changed without Call-ID: extras=$extras held=$held")
                return@remoteHoldState
            }

            if (callId == outgoingCallSipCallId) {
                Rlog.w(
                    TAG,
                    "Routing remote hold state to outgoing callId=$callId held=$held",
                )
                outgoingCallRemoteHoldReporter?.invoke(extras, held) ?: Rlog.w(
                    TAG,
                    "No outgoing remote-hold reporter for callId=$callId extras=$extras held=$held",
                )
                return@remoteHoldState
            }

            val incoming = peekIncomingCallSession(callId)
            if (incoming != null) {
                val (listener, profile) = incoming
                profile.mMediaProfile.mAudioDirection =
                    if (held) {
                        android.telephony.ims.ImsStreamMediaProfile.DIRECTION_INACTIVE
                    } else {
                        android.telephony.ims.ImsStreamMediaProfile.DIRECTION_SEND_RECEIVE
                    }
                if (held) {
                    Rlog.w(TAG, "Routing remote hold received to incoming callId=$callId")
                    listener.callSessionHoldReceived(profile)
                } else {
                    Rlog.w(TAG, "Routing remote resume received to incoming callId=$callId")
                    listener.callSessionResumeReceived(profile)
                }
            } else {
                Rlog.w(TAG, "No IMS listener for remote hold state callId=$callId extras=$extras held=$held")
            }
        }

        sipHandler.onCancelledCall = { param: Object, reason: String, map: Map<String, String> ->
            Rlog.d(TAG, "Cancelling call")
            val reasonInfo = cancelledReasonInfo(map)
            val cancelledCallId = map["call-id"]?.takeIf { it.isNotBlank() }
            val callStartFailed = map["callStartFailed"] == "true"
            val outgoingCall = map["outgoingCall"] == "true"
            val matchesOutgoingCall =
                outgoingCallActive &&
                    (cancelledCallId == null ||
                        cancelledCallId == outgoingCallSipCallId ||
                        ((callStartFailed || outgoingCall) && outgoingCallSipCallId == null))

            if (matchesOutgoingCall) {
                val failureCallback = OutgoingCallFailureCallbackPolicy.select(
                    callStartFailed = callStartFailed,
                    progressReported = outgoingCallProgressReported,
                )
                Rlog.d(
                    TAG,
                    "Routing outgoing call cancellation to callId=$cancelledCallId " +
                        "callStartFailed=$callStartFailed " +
                        "progressReported=$outgoingCallProgressReported " +
                        "callback=$failureCallback outgoingCall=$outgoingCall",
                )
                outgoingCallSessionStateReporter?.invoke(
                    ImsCallSessionImplBase.State.TERMINATED,
                )
                when (failureCallback) {
                    OutgoingCallFailureCallback.INITIATING_FAILED ->
                        outgoingCallListener?.callSessionInitiatingFailed(reasonInfo)
                    OutgoingCallFailureCallback.TERMINATED ->
                        outgoingCallListener?.callSessionTerminated(reasonInfo)
                }
                outgoingCallActive = false
                outgoingCallSipCallId = null
                outgoingCallProgressReported = false
                outgoingCallListener = null
                outgoingCallSessionStateReporter = null
                outgoingCallAutoResumeReporter = null
                outgoingCallRemoteHoldReporter = null
            } else {
                val incomingListener = cancelledCallId?.let { takeIncomingCallListener(it) }
                if (incomingListener != null) {
                    Rlog.d(TAG, "Routing incoming call cancellation to callId=$cancelledCallId")
                    incomingListener.callSessionTerminated(reasonInfo)
                } else if (cancelledCallId != null) {
                    Rlog.w(
                        TAG,
                        "No IMS call listener for cancellation callId=$cancelledCallId; " +
                            "not falling back to another call. reason=$reason map=$map",
                    )
                } else {
                    val fallbackIncomingListener = takeIncomingCallListener(null)
                    if (fallbackIncomingListener != null) {
                        Rlog.w(
                            TAG,
                            "Routing incoming call cancellation without Call-ID to last " +
                                "incoming listener: reason=$reason map=$map",
                        )
                        fallbackIncomingListener.callSessionTerminated(reasonInfo)
                    } else {
                        Rlog.w(
                            TAG,
                            "No IMS call listener for cancellation callId=$cancelledCallId " +
                                "reason=$reason map=$map",
                        )
                    }
                }
            }
        }
        sipHandler.getVolteNetwork()
    }

    override fun onFeatureRemoved() {
        Rlog.d(TAG, "$slotId onFeatureRemoved")

        invalidSubscriptionGraceGeneration++
        readyCheckHandler.removeCallbacksAndMessages(null)
        unregisterReadyCheckCallback("feature removed")
        retireSipHandler("feature removed")
        readyCheckExecutor.shutdownNow()

        synchronized(incomingCallListenersLock) {
            incomingCallListenersByCallId.clear()
            incomingCallProfilesByCallId.clear()
            incomingCallConnectedReportersByCallId.clear()
            lastIncomingCallListener = null
        }
        outgoingCallSessionStateReporter?.invoke(
            ImsCallSessionImplBase.State.TERMINATED,
        )
        outgoingCallListener = null
        outgoingCallSessionStateReporter = null
        outgoingCallAutoResumeReporter = null
        outgoingCallRemoteHoldReporter = null
        outgoingCallActive = false
        outgoingCallSipCallId = null
        outgoingCallProgressReported = false
        sipRegistrationReadyForCapabilities = false
        telephonyManager = null

        frameworkSubId = SubscriptionManager.INVALID_SUBSCRIPTION_ID
        featureInitialized = false
        featureState = STATE_INITIALIZING
    }

    // ints are @MmTelCapabilities.MmTelCapability and @ImsRegistrationImplBase.ImsRegistrationTech

    override fun setUiTtyMode(mode: Int, onCompleteMessage: Message?) {
        Rlog.d(TAG, "$slotId setUiTtyMode $onCompleteMessage")
    }

    override fun shouldProcessCall(numbers: Array<out String>): Int {
        Rlog.d(TAG, "Should process call count=${numbers.size}")

        val csfbNumber = numbers.firstOrNull { number ->
            this::sipHandler.isInitialized &&
                sipHandler.shouldForceCsfbForOutgoingDialString(number)
        }
        if (csfbNumber != null) {
            Rlog.w(
                TAG,
                "Forcing CSFB for outgoing MMI/service-code-like dial target: $csfbNumber",
            )
            return 1 /* PROCESS_CALL_CSFB */
        }
        return 0 /* PROCESS_CALL_IMS */
    }
}
