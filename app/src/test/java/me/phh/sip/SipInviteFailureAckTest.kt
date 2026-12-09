// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SipInviteFailureAckTest {
    private val inviteHeaders = """
        Via: SIP/2.0/UDP [2001:db8::1]:5060;branch=z9hG4bKreinvite1
        Route: <sip:[2001:db8::2]:5060;lr>
        From: <sip:alice@example.org>;tag=local
        To: <sip:bob@example.org>;tag=remote
        Call-ID: call-1
        CSeq: 3 INVITE
        Contact: <sip:alice@[2001:db8::1]:5060>
        Content-Type: application/sdp
    """.trimIndent().toSipHeadersMap()

    private val rejection = SipResponse(
        statusCode = 488,
        statusString = "Not Acceptable Here",
        headersParam = """
            Via: SIP/2.0/UDP [2001:db8::1]:5060;branch=z9hG4bKreinvite1
            From: <sip:alice@example.org>;tag=local
            To: <sip:bob@example.org>;tag=remote
            Call-ID: call-1
            CSeq: 3 INVITE
        """.trimIndent().toSipHeadersMap(),
    )

    private val ack = SipInviteFailureAck.build(
        requestUri = "sip:10.0.0.1:5060",
        inviteHeaders = inviteHeaders,
        response = rejection,
    )

    @Test
    fun `ack goes to the request uri of the rejected invite`() {
        assertEquals(SipMethod.ACK, ack.method)
        assertEquals("sip:10.0.0.1:5060", ack.destination)
    }

    @Test
    fun `ack reuses the invite transaction branch`() {
        assertEquals(listOf("SIP/2.0/UDP [2001:db8::1]:5060;branch=z9hG4bKreinvite1"), ack.headers["via"])
    }

    @Test
    fun `ack carries invite cseq number with ack method`() {
        assertEquals(listOf("3 ACK"), ack.headers["cseq"])
    }

    @Test
    fun `ack keeps route and dialog identifiers`() {
        assertEquals(inviteHeaders["route"], ack.headers["route"])
        assertEquals(rejection.headers["to"], ack.headers["to"])
        assertEquals(inviteHeaders["call-id"], ack.headers["call-id"])
    }

    @Test
    fun `ack has no body headers`() {
        assertNull(ack.headers["content-type"])
        assertEquals(listOf("0"), ack.headers["content-length"])
    }
}
