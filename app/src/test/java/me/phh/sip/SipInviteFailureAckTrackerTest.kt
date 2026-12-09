// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SipInviteFailureAckTrackerTest {
    private fun inviteHeaders(callId: String, cseq: Int) = """
        Via: SIP/2.0/UDP [2001:db8::1]:5060;branch=z9hG4bK$callId$cseq
        From: <sip:alice@example.org>;tag=local
        To: <tel:114>
        Call-ID: $callId
        CSeq: $cseq INVITE
    """.trimIndent().toSipHeadersMap()

    private fun response(status: Int, callId: String, cseq: Int, method: String = "INVITE") = SipResponse(
        statusCode = status,
        statusString = "X",
        headersParam = """
            Via: SIP/2.0/UDP [2001:db8::1]:5060;branch=z9hG4bK$callId$cseq
            From: <sip:alice@example.org>;tag=local
            To: <tel:114>;tag=remote
            Call-ID: $callId
            CSeq: $cseq $method
        """.trimIndent().toSipHeadersMap(),
    )

    @Test
    fun `rejected remembered invite gets an ack to its request uri`() {
        val tracker = SipInviteFailureAckTracker()
        tracker.remember("tel:114", inviteHeaders("c1", 2))

        val ack = tracker.ackFor(response(400, "c1", 2))

        assertNotNull(ack)
        assertEquals("tel:114", ack!!.destination)
        assertEquals(listOf("2 ACK"), ack.headers["cseq"])
    }

    @Test
    fun `retransmitted rejection is acked again`() {
        val tracker = SipInviteFailureAckTracker()
        tracker.remember("tel:114", inviteHeaders("c1", 2))
        tracker.ackFor(response(487, "c1", 2))

        assertNotNull(tracker.ackFor(response(487, "c1", 2)))
    }

    @Test
    fun `provisional and success responses get no failure ack`() {
        val tracker = SipInviteFailureAckTracker()
        tracker.remember("tel:114", inviteHeaders("c1", 2))

        assertNull(tracker.ackFor(response(183, "c1", 2)))
        assertNull(tracker.ackFor(response(200, "c1", 2)))
    }

    @Test
    fun `unknown transaction or non-invite response gets no ack`() {
        val tracker = SipInviteFailureAckTracker()
        tracker.remember("tel:114", inviteHeaders("c1", 2))

        assertNull(tracker.ackFor(response(487, "c1", 3)))
        assertNull(tracker.ackFor(response(487, "other", 2)))
        assertNull(tracker.ackFor(response(481, "c1", 2, method = "BYE")))
    }

    @Test
    fun `oldest transactions are forgotten beyond capacity`() {
        val tracker = SipInviteFailureAckTracker(capacity = 2)
        tracker.remember("tel:1", inviteHeaders("c1", 2))
        tracker.remember("tel:2", inviteHeaders("c2", 2))
        tracker.remember("tel:3", inviteHeaders("c3", 2))

        assertNull(tracker.ackFor(response(487, "c1", 2)))
        assertNotNull(tracker.ackFor(response(487, "c3", 2)))
    }
}
