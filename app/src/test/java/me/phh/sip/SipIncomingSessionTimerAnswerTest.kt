// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SipIncomingSessionTimerAnswerTest {
    // LG U+ MT INVITE (S7 LOS 23.2 capture, 2026-09-24): the call vanished at ~10 min
    // because the 200 OK never echoed this session timer.
    private val inviteHeaders = """
        Via: SIP/2.0/UDP [2001:db8::7]:5060;branch=z9hG4bKmt
        From: <tel:+100>;tag=remote
        To: <tel:+200>
        Call-ID: mt-1
        CSeq: 9203 INVITE
        Session-Expires: 600;refresher=uac
        Supported: path, replaces, timer
        Min-SE: 90
    """.trimIndent().toSipHeadersMap()

    private val dialogHeaders = inviteHeaders.filter { (k, _) ->
        k in listOf("cseq", "via", "from", "to", "call-id")
    } + "Contact: <sip:ue@[2001:db8::1]:5060>".toSipHeadersMap()

    @Test
    fun `session timer request headers keep only timer negotiation headers`() {
        val kept = SipSessionTimerNegotiation.sessionTimerRequestHeaders(inviteHeaders)

        assertEquals(listOf("600;refresher=uac"), kept["session-expires"])
        assertEquals(inviteHeaders["supported"], kept["supported"])
        assertEquals(listOf("90"), kept["min-se"])
        assertNull(kept["via"])
    }

    @Test
    fun `200 OK echoes the invite session timer`() {
        val ok = SipIncomingInviteFinalResponses.acceptedFinalResponse(
            callHeaders = dialogHeaders,
            contact = "<sip:ue@[2001:db8::1]:5060>",
            body = ByteArray(0),
            omitFinalSdp = true,
            sessionTimerRequestHeaders = SipSessionTimerNegotiation.sessionTimerRequestHeaders(inviteHeaders),
        )

        assertEquals(listOf("600;refresher=uac"), ok.headers["session-expires"])
        assertEquals(listOf("timer"), ok.headers["require"])
    }

    @Test
    fun `200 OK without invite session timer has none`() {
        val ok = SipIncomingInviteFinalResponses.acceptedFinalResponse(
            callHeaders = dialogHeaders,
            contact = "<sip:ue@[2001:db8::1]:5060>",
            body = ByteArray(0),
            omitFinalSdp = true,
        )

        assertNull(ok.headers["session-expires"])
    }
}
