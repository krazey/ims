// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import org.junit.Assert.assertEquals
import org.junit.Test

class SipOutgoingCallSlotPolicyTest {
    @Test
    fun `existing call is parked in held slot before a second outgoing call`() {
        assertEquals(
            SipOutgoingCallSlotPolicy.Action.PARK_CURRENT_AS_HELD,
            SipOutgoingCallSlotPolicy.beforeOutgoingCall(hasCurrentCall = true, hasHeldCall = false),
        )
    }

    @Test
    fun `no existing call needs no parking`() {
        assertEquals(
            SipOutgoingCallSlotPolicy.Action.NONE,
            SipOutgoingCallSlotPolicy.beforeOutgoingCall(hasCurrentCall = false, hasHeldCall = false),
        )
    }

    @Test
    fun `occupied held slot is never overwritten`() {
        assertEquals(
            SipOutgoingCallSlotPolicy.Action.KEEP_SLOTS,
            SipOutgoingCallSlotPolicy.beforeOutgoingCall(hasCurrentCall = true, hasHeldCall = true),
        )
    }
}

class SipCancelledOutgoingSocketPolicyTest {
    private val cancelled = java.net.DatagramSocket(0)
    private val other = java.net.DatagramSocket(0)

    @org.junit.After
    fun close() {
        cancelled.close()
        other.close()
    }

    @Test
    fun `cancelled call socket is closed when no other call uses it`() {
        org.junit.Assert.assertTrue(
            SipOutgoingCallSlotPolicy.shouldCloseCancelledRtpSocket(cancelled, heldSocket = other, currentSocket = null),
        )
    }

    @Test
    fun `socket shared with the held call is kept`() {
        org.junit.Assert.assertFalse(
            SipOutgoingCallSlotPolicy.shouldCloseCancelledRtpSocket(cancelled, heldSocket = cancelled, currentSocket = null),
        )
    }

    @Test
    fun `socket shared with the current call is kept`() {
        org.junit.Assert.assertFalse(
            SipOutgoingCallSlotPolicy.shouldCloseCancelledRtpSocket(cancelled, heldSocket = null, currentSocket = cancelled),
        )
    }
}
