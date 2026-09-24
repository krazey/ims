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

    /**
     * An outgoing call cancelled before its final answer may already run early-media
     * threads on its RTP socket; close it so the downlink receive thread exits,
     * unless another call slot still uses the same socket.
     */
    fun shouldCloseCancelledRtpSocket(
        cancelledSocket: java.net.DatagramSocket,
        heldSocket: java.net.DatagramSocket?,
        currentSocket: java.net.DatagramSocket?,
    ): Boolean = cancelledSocket !== heldSocket && cancelledSocket !== currentSocket
}
