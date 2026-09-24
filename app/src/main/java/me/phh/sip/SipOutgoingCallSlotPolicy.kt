// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

/**
 * Call slot handling when the user places an outgoing call while another call exists
 * ("add call"). Telecom holds the existing call first; without parking it in the
 * held slot, the new dialog overwrites currentCall and the held call can no longer
 * be resumed after the new call ends or is cancelled.
 */
internal object SipOutgoingCallSlotPolicy {
    enum class Action {
        NONE,
        PARK_CURRENT_AS_HELD,
        KEEP_SLOTS,
    }

    fun beforeOutgoingCall(hasCurrentCall: Boolean, hasHeldCall: Boolean): Action = when {
        !hasCurrentCall -> Action.NONE
        hasHeldCall -> Action.KEEP_SLOTS
        else -> Action.PARK_CURRENT_AS_HELD
    }
}
