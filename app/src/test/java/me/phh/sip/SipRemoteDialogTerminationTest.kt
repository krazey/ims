// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertSame
import org.junit.Test

class SipRemoteDialogTerminationTest {
    @Test
    fun `incoming dialog writer wins over dormant main flow`() {
        val incomingWriter = ByteArrayOutputStream()
        val registeredWriter = ByteArrayOutputStream()
        var fallbackCalled = false

        val selected = SipRemoteDialogTermination.localDialogRequestWriter(
            incomingResponseWriter = incomingWriter,
            registeredDialogWriter = registeredWriter,
            fallbackWriter = {
                fallbackCalled = true
                ByteArrayOutputStream()
            },
        )

        assertSame(incomingWriter, selected)
        check(!fallbackCalled)
    }

    @Test
    fun `registered dialog writer wins when call has no stored writer`() {
        val registeredWriter = ByteArrayOutputStream()

        val selected = SipRemoteDialogTermination.localDialogRequestWriter(
            incomingResponseWriter = null,
            registeredDialogWriter = registeredWriter,
            fallbackWriter = { ByteArrayOutputStream() },
        )

        assertSame(registeredWriter, selected)
    }

    @Test
    fun `main flow is used only without a dialog writer`() {
        val fallbackWriter = ByteArrayOutputStream()

        val selected = SipRemoteDialogTermination.localDialogRequestWriter(
            incomingResponseWriter = null,
            registeredDialogWriter = null,
            fallbackWriter = { fallbackWriter },
        )

        assertSame(fallbackWriter, selected)
    }
}

class SipRemoteDialogTerminationReasonTest {
    @Test
    fun `reason header is included in remote termination log`() {
        val headers = "Reason: Q.850;cause=16;text=\"Normal call clearing\"".toSipHeadersMap()

        org.junit.Assert.assertEquals(
            "reason=Q.850;cause=16;text=\"Normal call clearing\"",
            SipRemoteDialogTermination.remoteReasonLog(headers),
        )
    }

    @Test
    fun `missing reason header is logged as none`() {
        org.junit.Assert.assertEquals("reason=<none>", SipRemoteDialogTermination.remoteReasonLog(emptyMap()))
    }

    @Test
    fun `long reason header is truncated`() {
        val headers = "Reason: SIP;cause=500;text=\"${"x".repeat(300)}\"".toSipHeadersMap()

        val log = SipRemoteDialogTermination.remoteReasonLog(headers)

        org.junit.Assert.assertEquals("reason=".length + 160, log.length)
    }
}
