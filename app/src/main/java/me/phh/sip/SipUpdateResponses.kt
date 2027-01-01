package me.phh.sip

import android.telephony.Rlog
import java.io.OutputStream


internal object SipUpdateDialogValidator {
    fun nonCurrentDialogLog(
        requestCallId: String,
        requestCseq: String,
        currentCallId: String?,
    ): String =
        "Rejecting UPDATE for non-current dialog: callId=$requestCallId cseq=$requestCseq current=$currentCallId"

    fun nonCurrentDialogStatus(): Int = 481


    fun isSdpUpdate(request: SipRequest): Boolean =
        request.headers["content-type"]
            ?.getOrNull(0)
            ?.startsWith("application/sdp", ignoreCase = true) == true &&
            request.body.isNotEmpty()

}

internal object SipUpdateResponseBuilder {
    private const val TAG = "PHH SipUpdate"

    private fun dialogContactHeaders(contact: String): SipHeadersMap {
        val sanitized = SipContactHeaders.dialogContact(contact)
        return if (sanitized.isNotEmpty()) {
            mapOf("contact" to listOf(sanitized))
        } else {
            emptyMap()
        }
    }

    fun okWithoutSdp(
        request: SipRequest,
        requestCallId: String,
        contact: String,
    ): SipResponse {
        val sessionTimerHeaders =
            SipSessionTimerNegotiation.responseHeadersForIncomingRequest(
                requestHeaders = request.headers,
                logTag = TAG,
            )
        return SipResponse(
            statusCode = 200,
            statusString = "OK",
            headersParam = request.headers.filter { (k, _) ->
                k in listOf("cseq", "via", "from", "to", "call-id")
            } + """
                Supported: 100rel, replaces, timer
                Call-ID: $requestCallId
                Content-Length: 0
            """.toSipHeadersMap() +
                dialogContactHeaders(contact) +
                sessionTimerHeaders,
            autofill = false,
        )
    }

    fun okWithSdp(
        request: SipRequest,
        callId: String,
        contact: String,
        answerSdp: ByteArray,
    ): SipResponse {
        val sessionTimerHeaders =
            SipSessionTimerNegotiation.responseHeadersForIncomingRequest(
                requestHeaders = request.headers,
                logTag = TAG,
            )
        val responseHeaders =
            """
                Content-Type: application/sdp
                Supported: 100rel, replaces, timer
                Require: precondition
                Call-ID: $callId
            """.toSipHeadersMap()
        val requiredExtensions =
            (responseHeaders["require"].orEmpty() +
                sessionTimerHeaders["require"].orEmpty())
                .distinct()
        return SipResponse(
            statusCode = 200,
            statusString = "OK",
            headersParam = request.headers.filter { (k, _) ->
                k in listOf("cseq", "via", "from", "to", "call-id")
            } + responseHeaders +
                dialogContactHeaders(contact) +
                sessionTimerHeaders +
                mapOf("require" to requiredExtensions),
            body = answerSdp,
        )
    }
}

internal object SipUpdateResponseWriter {

    fun writeOkWithoutSdp(
        request: SipRequest,
        requestCallId: String,
        contact: String,
        updateResponseWriter: OutputStream,
        logTag: String,
    ): Boolean {
        val reply = SipUpdateResponseBuilder.okWithoutSdp(
            request = request,
            requestCallId = requestCallId,
            contact = contact,
        )
        return writeReply(
            updateResponseWriter = updateResponseWriter,
            reply = reply,
            logTag = logTag,
        )
    }

    fun writeReply(
        updateResponseWriter: OutputStream,
        reply: SipResponse,
        logTag: String,
    ): Boolean {
        Rlog.d(logTag, "Replying to UPDATE with ${reply.safeLogSummary()}")
        return SipMessageWriter.write(
            updateResponseWriter,
            reply.toByteArray(),
            "UPDATE response ${reply.statusCode}",
        )
    }


    fun writeSdpAnswerAndRingingIfNeeded(
        request: SipRequest,
        call: SipHandler.Call,
        contact: String,
        updateResponseWriter: OutputStream,
        updatedCallId: String,
        answerSdp: ByteArray,
        logTag: String,
    ): Boolean {
        val reply = SipUpdateResponseBuilder.okWithSdp(
            request = request,
            callId = updatedCallId,
            contact = contact,
            answerSdp = answerSdp,
        )
        if (!writeReply(
                updateResponseWriter = updateResponseWriter,
                reply = reply,
                logTag = logTag,
            )
        ) {
            return false
        }

        sendIncomingRingingIfNeeded(
            call = call,
            updateResponseWriter = updateResponseWriter,
            logTag = logTag,
        )
        return true
    }

    fun sendIncomingRingingIfNeeded(
        call: SipHandler.Call,
        updateResponseWriter: OutputStream,
        logTag: String,
    ) {
        if (call.outgoing) {
            return
        }

        val myHeaders2 = call.callHeaders - "rseq" - "content-type" - "require"
        val msg2 = SipResponse(
            statusCode = 180,
            statusString = "Ringing",
            headersParam = myHeaders2,
        )
        Rlog.d(logTag, "Sending ${msg2.safeLogSummary()}")
        SipMessageWriter.write(
            updateResponseWriter,
            msg2.toByteArray(),
            "incoming ringing after UPDATE",
        )
    }
}
