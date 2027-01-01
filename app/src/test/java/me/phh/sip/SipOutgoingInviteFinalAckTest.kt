// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SipOutgoingInviteFinalAckTest {
    private fun finalOkResponse(): SipResponse = SipResponse(
        statusCode = 200,
        statusString = "OK",
        headersParam = """
            Via: SIP/2.0/TCP [2001:db8::1]:5060;branch=z9hG4bK-invite-1
            From: <sip:+819012345678@ims.mnc010.mcc440.3gppnetwork.org>;tag=local-tag
            To: <tel:+819087654321>;tag=remote-tag
            Call-ID: outgoing-call-1
            CSeq: 2 INVITE
            Contact: <sip:pcscf@2001:db8::2:5060;transport=tcp>
            Record-Route: <sip:scscf.example;lr>
            Content-Length: 180
        """.trimIndent().toSipHeadersMap(),
        autofill = false,
    )

    @Test
    fun `buildAckRequest resets Content-Length to 0 even when input headers carry non-zero Content-Length`() {
        val headersWithInviteContentLength = """
            Via: SIP/2.0/TCP [2001:db8::1]:5060
            Call-ID: outgoing-call-1
            Content-Type: application/sdp
            Content-Length: 256
        """.trimIndent().toSipHeadersMap() + mapOf("Content-Length" to listOf("128"))

        val ack = SipOutgoingInviteFinalAck.buildAckRequest(
            response = finalOkResponse(),
            myHeaders = headersWithInviteContentLength,
            fallbackTarget = "tel:+819087654321",
            extractDestinationFromContact = { contact ->
                contact.substringAfter("<").substringBefore(">")
            },
        )

        assertEquals(listOf("0"), ack.request.headers["content-length"])
        assertNull(ack.request.headers["Content-Length"])
        assertNull(ack.request.headers["content-type"])
        val wireText = ack.request.toByteArray().toString(Charsets.US_ASCII)
        assertTrue(wireText.contains("Content-Length: 0\r\n"))
        assertFalse(wireText.contains("256"))
        assertFalse(wireText.contains("128"))
    }

    @Test
    fun `buildAckRequest preserves overridden Contact without leaking INVITE Content-Length or Via branch`() {
        val baseHeaders = """
            Via: SIP/2.0/TCP [2001:db8::1]:5060
            From: <sip:+819012345678@ims.mnc010.mcc440.3gppnetwork.org>;tag=local-tag
            To: <tel:+819087654321>
            Contact: <sip:+819012345678@[2001:db8::1]:5061;transport=tcp>;expires=7200
            Call-ID: outgoing-call-1
            Content-Type: application/sdp
        """.trimIndent().toSipHeadersMap()

        val compactContact = "<sip:525010123456789@[2001:db8::1]:5061;transport=tcp>"
        val inviteRequest = SipRequest(
            method = SipMethod.INVITE,
            destination = "sip:+819087654321@ims.mnc010.mcc440.3gppnetwork.org",
            headersParam = baseHeaders + ("contact" to listOf(compactContact)),
            body = "v=0\r\no=- 1 1 IN IP6 ::1\r\n".toByteArray(Charsets.US_ASCII),
        )
        val requestContext = OutgoingInviteRequestContext(
            request = inviteRequest,
            baseHeaders = baseHeaders,
            targetUri = inviteRequest.destination,
            telUri = "tel:+819087654321",
            normalizedPhoneNumber = "+819087654321",
        )

        val callbackHeaders =
            requestContext.request.headers["contact"]?.let {
                requestContext.baseHeaders + ("contact" to it)
            } ?: requestContext.baseHeaders

        val ack = SipOutgoingInviteFinalAck.buildAckRequest(
            response = finalOkResponse(),
            myHeaders = callbackHeaders,
            fallbackTarget = requestContext.telUri,
            extractDestinationFromContact = { contact ->
                contact.substringAfter("<").substringBefore(">")
            },
        )

        assertEquals(listOf(compactContact), ack.request.headers["contact"])
        assertEquals(listOf("0"), ack.request.headers["content-length"])
        assertNotEquals(inviteRequest.headers["via"], ack.request.headers["via"])
        assertTrue(ack.request.headers["via"]!!.single().contains(";branch="))
    }
}
