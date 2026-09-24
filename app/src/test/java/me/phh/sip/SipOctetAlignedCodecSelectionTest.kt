// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import org.junit.Assert.assertEquals
import org.junit.Test

class SipOctetAlignedCodecSelectionTest {
    // LG U+ 200 OK answer to an outgoing INVITE (S7 LOS 23.2 capture, 2026-09-24).
    private val lguWbOnlyAnswer = listOf(
        "m=audio 59028 RTP/AVP 98 101",
        "a=rtpmap:98 AMR-WB/16000",
        "a=fmtp:98 octet-align=1; max-red=0; mode-change-capability=2",
        "a=rtpmap:101 telephone-event/16000",
        "a=fmtp:101 0-15",
    )

    @Test
    fun `octet aligned amr-wb answer selects amr-wb`() {
        val codec = SipAudioCodecNegotiator.selectOutgoingSpeechCodecFromAnswer(
            logTag = "test",
            sdp = lguWbOnlyAnswer,
            context = "test",
            amrWbMediaCodecAvailable = true,
        )

        assertEquals(SipAudioCodecs.AMR_WB, codec)
    }

    @Test
    fun `octet aligned amr-wb offer selects amr-wb`() {
        val codec = SipAudioCodecNegotiator.selectIncomingSpeechCodecFromOffer(
            logTag = "test",
            sdp = lguWbOnlyAnswer,
            context = "test",
            amrWbMediaCodecAvailable = true,
        )

        assertEquals(SipAudioCodecs.AMR_WB, codec)
    }

    @Test
    fun `amr-wb without media codec still falls back to amr-nb`() {
        val codec = SipAudioCodecNegotiator.selectOutgoingSpeechCodecFromAnswer(
            logTag = "test",
            sdp = lguWbOnlyAnswer,
            context = "test",
            amrWbMediaCodecAvailable = false,
        )

        assertEquals(SipAudioCodecs.AMR_NB, codec)
    }

    @Test
    fun `octet aligned amr-nb counts as implemented`() {
        val sdp = listOf(
            "m=audio 4000 RTP/AVP 96 101",
            "a=rtpmap:96 AMR/8000",
            "a=fmtp:96 octet-align=1; mode-change-capability=2",
        )

        assertEquals(96, SipAudioCodecSdpLogger.bestCurrentlyImplementedCandidate(sdp)?.payload)
    }
}
