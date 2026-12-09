// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import java.net.DatagramSocket
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SipAmrOctetAlignedPayloadTest {
    private val amrNb = SipAudioCodecs.AMR_NB
    private val rtpHeaderBytes = 12

    // AMR-NB 12.2 kbit/s storage frame: header [0][FT=7][Q=1][00] = 0x3C, then 31 speech bytes.
    private val speech122 = ByteArray(31) { (it * 7 + 1).toByte() }
    private val storage122 = byteArrayOf(0x3C) + speech122

    private fun rtpPacket(payload: ByteArray): ByteArray =
        byteArrayOf(0x80.toByte(), 96, 0, 1, 0, 0, 0, 0, 1, 2, 3, 4) + payload

    @Test
    fun `answer sdp with octet-align=1 on the speech track is octet aligned`() {
        val sdp = "m=audio 4000 RTP/AVP 96 101\r\na=rtpmap:96 AMR/8000\r\n" +
            "a=fmtp:96 octet-align=1; mode-change-capability=2\r\na=fmtp:101 0-15\r\n"

        assertTrue(SipAmrPayloadFormat.isOctetAligned(sdp.toByteArray(), track = 96))
    }

    @Test
    fun `octet-align=0 or missing fmtp is bandwidth efficient`() {
        val explicitZero = "a=fmtp:96 mode-change-capability=2;octet-align=0\r\n"
        val noFmtp = "a=rtpmap:96 AMR/8000\r\n"

        assertFalse(SipAmrPayloadFormat.isOctetAligned(explicitZero.toByteArray(), track = 96))
        assertFalse(SipAmrPayloadFormat.isOctetAligned(noFmtp.toByteArray(), track = 96))
    }

    @Test
    fun `octet-align on another track does not apply`() {
        val sdp = "a=fmtp:100 octet-align=1\r\na=fmtp:96 octet-align=0\r\n"

        assertFalse(SipAmrPayloadFormat.isOctetAligned(sdp.toByteArray(), track = 96))
    }

    @Test
    fun `octet aligned packet is CMR byte then storage frame`() {
        val packet = SipAmrRtpPayload.buildRtpPacketFromStorageFrame(
            audioCodec = amrNb,
            octetAligned = true,
            payloadType = 96,
            sequenceNumber = 1,
            timestamp = 160,
            storageFrame = storage122,
        )!!

        val payload = packet.copyOfRange(rtpHeaderBytes, packet.size)
        assertArrayEquals(byteArrayOf(0xF0.toByte(), 0x3C) + speech122, payload)
    }

    @Test
    fun `octet aligned packet parses back to the storage frame`() {
        val packet = rtpPacket(byteArrayOf(0xF0.toByte(), 0x3C) + speech122)

        val frame = SipAmrRtpPayload.storageFrameFromRtp(amrNb, octetAligned = true, packet, packet.size)!!

        assertEquals(7, frame.ft)
        assertEquals(1, frame.q)
        assertArrayEquals(storage122, frame.codecFrame)
    }

    @Test
    fun `octet aligned packet with more frames following is rejected`() {
        val followBitSet = (0x80 or 0x3C).toByte()
        val packet = rtpPacket(byteArrayOf(0xF0.toByte(), followBitSet) + speech122)

        assertNull(SipAmrRtpPayload.storageFrameFromRtp(amrNb, octetAligned = true, packet, packet.size))
    }

    @Test
    fun `truncated octet aligned packet is rejected`() {
        val packet = rtpPacket(byteArrayOf(0xF0.toByte(), 0x3C) + speech122.copyOf(10))

        assertNull(SipAmrRtpPayload.storageFrameFromRtp(amrNb, octetAligned = true, packet, packet.size))
    }

    @Test
    fun `bandwidth efficient path is unchanged`() {
        val viaDispatcher = SipAmrRtpPayload.buildRtpPacketFromStorageFrame(
            amrNb, octetAligned = false, payloadType = 96, sequenceNumber = 1, timestamp = 160, storageFrame = storage122,
        )
        val direct = SipAmrRtpPayload.buildBandwidthEfficientRtpPacketFromStorageFrame(
            amrNb, payloadType = 96, sequenceNumber = 1, timestamp = 160, storageFrame = storage122,
        )

        assertArrayEquals(direct, viaDispatcher)
    }

    @Test
    fun `octet aligned no-data packet keeps CMR 7 and uses FT 15`() {
        val packet = SipAmrRtpPayload.buildNoDataRtpPacket(
            amrNb, payloadType = 96, sequenceNumber = 1, timestamp = 160, octetAligned = true,
        )

        assertArrayEquals(byteArrayOf(0x70, 0x7C), packet.copyOfRange(rtpHeaderBytes, packet.size))
    }

    @Test
    fun `outgoing offer advertises octet-align=1 when the carrier requires it`() {
        DatagramSocket().use { socket ->
            val body = SipOutgoingInviteSdp.build(
                logTag = "test",
                rtpSocket = socket,
                localHost = "192.0.2.1",
                ipType = "IP4",
                amrWbMediaCodecAvailable = false,
                singtelStockOutgoingCarrier = false,
                amrOctetAligned = true,
            ).inviteBody.toString(Charsets.US_ASCII)

            assertTrue(body.contains("octet-align=1"))
            assertFalse(body.contains("octet-align=0"))
        }
    }
}
