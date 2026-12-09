// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

/**
 * Remembers recently sent initial INVITEs so a non-2xx final response
 * (e.g. 400, 486, 487 after CANCEL) is ACKed even after the call setup state
 * was cleared, including each retransmission of that response.
 */
internal class SipInviteFailureAckTracker(private val capacity: Int = DEFAULT_CAPACITY) {
    companion object {
        private const val DEFAULT_CAPACITY = 8
        private const val MIN_FAILURE_STATUS = 300
    }

    private data class Invite(val requestUri: String, val headers: SipHeadersMap)

    private val invites = LinkedHashMap<String, Invite>()

    @Synchronized
    fun remember(requestUri: String, inviteHeaders: SipHeadersMap) {
        val key = key(inviteHeaders) ?: return
        invites.remove(key)
        invites[key] = Invite(requestUri, inviteHeaders)
        while (invites.size > capacity) invites.remove(invites.keys.first())
    }

    @Synchronized
    fun ackFor(response: SipResponse): SipRequest? {
        if (response.statusCode < MIN_FAILURE_STATUS) return null
        val cseq = response.headers["cseq"]?.getOrNull(0) ?: return null
        if (!cseq.substringAfter(' ').trim().equals("INVITE", ignoreCase = true)) return null
        val invite = key(response.headers)?.let { invites[it] } ?: return null
        return SipInviteFailureAck.build(invite.requestUri, invite.headers, response)
    }

    private fun key(headers: SipHeadersMap): String? {
        val callId = headers["call-id"]?.getOrNull(0) ?: return null
        val cseqNumber = headers["cseq"]?.getOrNull(0)?.substringBefore(' ') ?: return null
        return "$callId|$cseqNumber"
    }
}
