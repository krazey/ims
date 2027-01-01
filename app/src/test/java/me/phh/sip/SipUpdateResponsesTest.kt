// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SipUpdateResponsesTest {
    private fun updateRequest(extraHeaders: String = ""): SipRequest = SipRequest(
        method = SipMethod.UPDATE,
        destination = "sip:user@[2001:db8::1]:5061;transport=tcp",
        headersParam = (
            """
            Via: SIP/2.0/TCP [2001:db8::2]:5060;branch=z9hG4bK-update-1
            From: <sip:+819012345678@ims.mnc010.mcc440.3gppnetwork.org>;tag=remote-tag
            To: <sip:+819087654321@ims.mnc010.mcc440.3gppnetwork.org>;tag=local-tag
            Call-ID: update-call-1
            CSeq: 2 UPDATE
            """ + extraHeaders
        ).trimIndent().toSipHeadersMap(),
    )

    @Test
    fun `dialogContact strips expires while preserving uri and dialog parameters`() {
        val raw =
            """<sip:user@[2001:db8::1]:5061;transport=tcp>;expires=7200;+sip.instance="<urn:gsma:imei:12345678-123456-0>";+g.3gpp.icsi-ref="urn%3Aurn-7%3A3gpp-service.ims.icsi.mmtel";+g.3gpp.smsip;audio"""
        val expected =
            """<sip:user@[2001:db8::1]:5061;transport=tcp>;+sip.instance="<urn:gsma:imei:12345678-123456-0>";+g.3gpp.icsi-ref="urn%3Aurn-7%3A3gpp-service.ims.icsi.mmtel";+g.3gpp.smsip;audio"""

        assertEquals(expected, SipContactHeaders.dialogContact(raw))
        assertEquals(
            "<sip:user@192.0.2.1:5060;transport=tcp>",
            SipContactHeaders.dialogContact("<sip:user@192.0.2.1:5060;transport=tcp>;expires=3600"),
        )
        assertEquals(
            "<sip:user@192.0.2.1:5060;transport=tcp>",
            SipContactHeaders.dialogContact("<sip:user@192.0.2.1:5060;transport=tcp>"),
        )
    }

    @Test
    fun `okWithoutSdp includes sanitized dialog Contact header`() {
        val rawContact =
            """<sip:user@[2001:db8::1]:5061;transport=tcp>;expires=7200;+sip.instance="<urn:gsma:imei:12345678-123456-0>";audio"""
        val response = SipUpdateResponseBuilder.okWithoutSdp(
            request = updateRequest(),
            requestCallId = "update-call-1",
            contact = rawContact,
        )

        assertEquals(
            listOf("""<sip:user@[2001:db8::1]:5061;transport=tcp>;+sip.instance="<urn:gsma:imei:12345678-123456-0>";audio"""),
            response.headers["contact"],
        )
    }

    @Test
    fun `okWithSdp includes sanitized dialog Contact header`() {
        val rawContact = "<sip:user@192.0.2.1:5060;transport=tcp>;expires=7200;audio"
        val response = SipUpdateResponseBuilder.okWithSdp(
            request = updateRequest(),
            callId = "update-call-1",
            contact = rawContact,
            answerSdp = "v=0\r\n".toByteArray(Charsets.US_ASCII),
        )

        assertEquals(
            listOf("<sip:user@192.0.2.1:5060;transport=tcp>;audio"),
            response.headers["contact"],
        )
    }

    @Test
    fun `okWithoutSdp omits Contact header when contact is blank`() {
        val response = SipUpdateResponseBuilder.okWithoutSdp(
            request = updateRequest(),
            requestCallId = "update-call-1",
            contact = "",
        )

        assertNull(response.headers["contact"])
    }
}
