// SPDX-License-Identifier: GPL-2.0
package me.phh.ims

import android.telephony.ServiceState
import android.telephony.TelephonyManager

/**
 * Decides whether the cellular side is usable for starting IMS.
 *
 * Carriers without a CS domain (for example LG U+ 45006) attach EPS-only, so the voice
 * registration stays OUT_OF_SERVICE while data is IN_SERVICE on LTE. IMS is the only voice
 * path there, so a PS registration on an IMS-capable RAT must count as ready.
 */
object ImsCellularReadinessPolicy {
    private val IMS_CAPABLE_PS_RATS = setOf(
        TelephonyManager.NETWORK_TYPE_LTE,
        TelephonyManager.NETWORK_TYPE_NR,
    )

    fun isReady(voiceState: Int, dataState: Int, registeredPlmn: String?, psWwanRat: Int): Boolean {
        if (registeredPlmn == null) return false
        if (voiceState == ServiceState.STATE_IN_SERVICE) return true
        return dataState == ServiceState.STATE_IN_SERVICE && psWwanRat in IMS_CAPABLE_PS_RATS
    }
}
