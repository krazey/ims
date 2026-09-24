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
