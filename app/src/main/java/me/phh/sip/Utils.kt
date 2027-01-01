//SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import android.telephony.Rlog
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.MessageDigest
import kotlin.random.Random

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

fun ByteArray.toMD5(): String = MessageDigest.getInstance("MD5").digest(this).toHex()

fun String.toMD5(): String = toByteArray().toMD5()

fun String.hexToByteArray(): ByteArray {
    // from https://stackoverflow.com/a/66614516
    check(length % 2 == 0) { "Must have an even length" }

    return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}

fun randomBytes(count: Int): ByteArray = Random.Default.nextBytes(count)

fun openEvenRtpDatagramSocket(localAddr: InetAddress): DatagramSocket =
    openEvenRtpDatagramSocket(localAddr) { addr -> DatagramSocket(0, addr) }

internal inline fun openEvenRtpDatagramSocket(
    localAddr: InetAddress,
    openSocket: (InetAddress) -> DatagramSocket,
): DatagramSocket {
    // RFC 3550 recommends even local ports for RTP; some IMS cores (e.g., NTT DOCOMO)
    // reject INVITE offers carrying an odd RTP port with 500.
    val maxAttempts = 64
    var lastSocket: DatagramSocket? = null
    repeat(maxAttempts) { attempt ->
        val socket = openSocket(localAddr)
        if (socket.localPort % 2 == 0) {
            return socket
        }
        if (attempt == maxAttempts - 1) {
            lastSocket = socket
        } else {
            try {
                socket.close()
            } catch (_: Throwable) {
            }
        }
    }
    val fallback = checkNotNull(lastSocket)
    Rlog.w(
        "PHH SipRtp",
        "Could not allocate even RTP port after $maxAttempts attempts; falling back to odd port ${fallback.localPort}",
    )
    return fallback
}
