// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import java.net.DatagramSocket
import java.net.InetAddress
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SipCallWaitingHoldSdpTest {
    private val rtpSocket = DatagramSocket(0)
    private val localAddress = InetAddress.getByName("::1")

    @After
    fun closeSocket() = rtpSocket.close()

    private fun call(speechFmtp: String) = SipHandler.Call(
        outgoing = false,
        callHeaders = emptyMap(),
        sdp = listOf(
            "v=0",
            "m=audio 56550 RTP/AVP 100 101",
            "a=rtpmap:100 AMR-WB/16000",
            "a=fmtp:100 $speechFmtp",
            "a=rtpmap:101 telephone-event/16000",
            "a=fmtp:101 0-15",
        ).joinToString("\r\n").toByteArray(),
        audioCodec = SipAudioCodecs.AMR_WB,
        amrTrack = 100,
        amrTrackDesc = "rtpmap:100 AMR-WB/16000",
        dtmfTrack = 101,
        dtmfTrackDesc = "rtpmap:101 telephone-event/16000",
        rtpRemoteAddr = localAddress,
        rtpRemotePort = 56550,
        rtpSocket = rtpSocket,
        hasEarlyMedia = false,
        remoteContact = "sip:10.0.0.1:5060",
    )

    private fun speechFmtpLine(sdp: ByteArray): String =
        String(sdp, Charsets.US_ASCII).lines().first { it.startsWith("a=fmtp:100 ") }

    private fun build(call: SipHandler.Call, direction: String) = SipCallWaitingHoldSdp.build(
        call = call,
        localAddress = localAddress,
        mySip = "sip:user@example.org",
        myTel = "",
        holdDirection = direction,
    )

    @Test
    fun `resume offer keeps octet-aligned payload format negotiated for the call`() {
        val sdp = build(call("octet-align=1; mode-change-capability=2"), "sendrecv")

        assertTrue(speechFmtpLine(sdp).contains("octet-align=1"))
    }

    @Test
    fun `hold offer keeps octet-aligned payload format negotiated for the call`() {
        val sdp = build(call("octet-align=1; mode-change-capability=2"), "sendonly")

        assertTrue(speechFmtpLine(sdp).contains("octet-align=1"))
    }

    @Test
    fun `bandwidth-efficient call keeps bandwidth-efficient offer`() {
        val sdp = build(call("mode-change-capability=2"), "sendrecv")

        assertFalse(speechFmtpLine(sdp).contains("octet-align=1"))
    }
}
