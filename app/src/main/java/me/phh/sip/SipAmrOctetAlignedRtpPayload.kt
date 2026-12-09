//SPDX-License-Identifier: GPL-2.0
package me.phh.sip

/**
 * RFC 4867 octet-aligned single-frame AMR payloads.
 *
 * Octet-aligned payload = CMR byte [CMR(4)][R(4)], TOC byte [F][FT(4)][Q][P][P], speech octets.
 * The TOC byte with F=0 is the AMR storage-format frame header, so the speech part maps 1:1.
 */
internal object SipAmrOctetAlignedRtpPayload {
    private const val CMR_NO_REQUEST = 0xF0
    private const val CMR_REQUEST_12_2 = 0x70
    private const val TOC_NO_DATA = 0x7C
    private const val FOLLOW_BIT = 0x80

    fun buildPacket(
        audioCodec: NegotiatedAudioCodec,
        payloadType: Int,
        sequenceNumber: Int,
        timestamp: Int,
        storageFrame: ByteArray,
        marker: Boolean,
    ): ByteArray? {
        if (storageFrame.isEmpty()) return null
        val ft = (storageFrame[0].toInt() shr 3) and 0x0f
        val frameSize = SipAmrRtpPayload.storageFrameSizeBytes(audioCodec, ft) ?: return null
        if (storageFrame.size < frameSize) return null

        val toc = (storageFrame[0].toInt() and 0x7C).toByte()
        return SipAmrRtpPayload.buildRtpHeader(payloadType, sequenceNumber, timestamp, marker) +
            byteArrayOf(CMR_NO_REQUEST.toByte(), toc) +
            storageFrame.copyOfRange(1, frameSize)
    }

    fun buildNoDataPacket(
        audioCodec: NegotiatedAudioCodec,
        payloadType: Int,
        sequenceNumber: Int,
        timestamp: Int,
        marker: Boolean,
    ): ByteArray {
        // Mirror the bandwidth-efficient path: AMR-NB requests 12.2 kbit/s, AMR-WB requests nothing.
        val cmr = if (audioCodec.sdpCodecName == "AMR") CMR_REQUEST_12_2 else CMR_NO_REQUEST
        return SipAmrRtpPayload.buildRtpHeader(payloadType, sequenceNumber, timestamp, marker) +
            byteArrayOf(cmr.toByte(), TOC_NO_DATA.toByte())
    }

    fun parsePacket(
        audioCodec: NegotiatedAudioCodec,
        packet: ByteArray,
        packetLength: Int,
    ): SipAmrStorageFrame? {
        val offset = SipAmrRtpPayload.rtpPayloadOffset(packet, packetLength) ?: return null
        if (packetLength < offset + 2) return null

        val toc = packet[offset + 1].toInt() and 0xff
        // The current media path only supports one AMR frame per RTP packet.
        if (toc and FOLLOW_BIT != 0) return null
        val ft = (toc shr 3) and 0x0f
        val q = (toc shr 2) and 0x01
        val frameSize = SipAmrRtpPayload.storageFrameSizeBytes(audioCodec, ft) ?: return null
        val speechStart = offset + 2
        if (packetLength < speechStart + frameSize - 1) return null

        val storage = byteArrayOf((toc and 0x7C).toByte()) +
            packet.copyOfRange(speechStart, speechStart + frameSize - 1)
        return SipAmrStorageFrame(ft = ft, q = q, codecFrame = storage)
    }
}
