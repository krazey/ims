// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

/**
 * RFC 3261 17.1.1.3 ACK for a non-2xx final response to an INVITE.
 *
 * Unlike the 2xx ACK, it belongs to the INVITE transaction: same Request-URI,
 * same top Via branch and Route set, To tag from the response. Without it the
 * network keeps retransmitting the final response.
 */
internal object SipInviteFailureAck {
    fun build(
        requestUri: String,
        inviteHeaders: SipHeadersMap,
        response: SipResponse,
    ): SipRequest {
        val cseqNumber = inviteHeaders["cseq"]?.getOrNull(0)?.substringBefore(' ').orEmpty()
        val headers = mutableMapOf<String, List<SipHeader>>(
            "via" to inviteHeaders["via"].orEmpty().take(1),
            "from" to inviteHeaders["from"].orEmpty(),
            "to" to (response.headers["to"] ?: inviteHeaders["to"].orEmpty()),
            "call-id" to inviteHeaders["call-id"].orEmpty(),
            "cseq" to listOf("$cseqNumber ACK"),
        )
        inviteHeaders["route"]?.let { headers["route"] = it }
        return SipRequest(SipMethod.ACK, requestUri, headers)
    }
}
