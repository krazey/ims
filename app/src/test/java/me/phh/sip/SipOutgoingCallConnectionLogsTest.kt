// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import org.junit.Test

class SipOutgoingCallConnectionLogsTest {
    @Test
    fun `duplicate connection log describes blank call id without recursion`() {
        require(
            SipOutgoingCallConnectionLogs.duplicateConnectedNotifyLog("", "RTP") ==
                "Ignoring duplicate outgoing connected notification: " +
                "callId=<blank> reason=RTP",
        )
    }

    @Test
    fun `no-RTP releases are routable before the framework knows the call id`() {
        val timeout = SipOutgoingCallConnectionLogs.postAnswerRtpTimeoutCancellationExtras("call")
        val remoteBye = SipRemoteEndExtrasBuilder.build(
            logTag = "test",
            callId = "call",
            isBye = true,
            isOutgoingCall = true,
            outgoingConnectedNotified = false,
        )
        for (extras in listOf(timeout, remoteBye)) {
            check(extras["outgoingCall"] == "true") { extras }
            check(extras["call-id"] == "call") { extras }
        }
    }
}
