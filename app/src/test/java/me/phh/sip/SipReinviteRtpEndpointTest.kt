// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SipReinviteRtpEndpointTest {
    @Test
    fun `endpoint is parsed from answer without touching the socket`() {
        val endpoint = SipOutgoingDialogSdp.rtpEndpointFromAnswer(
            listOf(
                "v=0",
                "c=IN IP6 2001:db8::7",
                "m=audio 56550 RTP/AVP 100 101",
            ),
        )

        assertEquals(InetAddress.getByName("2001:db8::7"), endpoint?.rtpRemoteAddr)
        assertEquals(56550, endpoint?.rtpRemotePortInt)
    }

    @Test
    fun `answer without media line yields no endpoint`() {
        assertNull(SipOutgoingDialogSdp.rtpEndpointFromAnswer(listOf("v=0", "c=IN IP6 2001:db8::7")))
    }
}
