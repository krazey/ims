//SPDX-License-Identifier: GPL-2.0
package me.phh.sip

/**
 * RFC 4867 payload format negotiated for the AMR speech track.
 *
 * The negotiated SDP (our answer for incoming calls, the remote answer for outgoing calls)
 * carries the agreed `octet-align` value on the speech track's fmtp line.
 */
internal object SipAmrPayloadFormat {
    private val OCTET_ALIGN_ON = Regex("""(^|[;\s])octet-align\s*=\s*1(\s*($|;))""", RegexOption.IGNORE_CASE)

    fun isOctetAligned(sdp: ByteArray, track: Int): Boolean {
        val prefix = "a=fmtp:$track "
        return sdp.toString(Charsets.US_ASCII)
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith(prefix) }
            ?.substring(prefix.length)
            ?.let { OCTET_ALIGN_ON.containsMatchIn(it) }
            ?: false
    }
}
