//SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import java.net.DatagramSocket
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UtilsTests {
    @Test
    fun toHex() {
        require("test".toByteArray().toHex() == "74657374")
    }

    @Test
    fun toMD5() {
        require("test".toMD5() == "098f6bcd4621d373cade4e832627b4f6")
    }

    @Test
    fun ranodmBytes() {
        require(randomBytes(8).toHex().length == 16)
    }

    @Test
    fun openEvenRtpDatagramSocketReturnsEvenPort() {
        openEvenRtpDatagramSocket(InetAddress.getLoopbackAddress()).use { socket ->
            assertEquals(0, socket.localPort % 2)
        }
    }

    @Test
    fun openEvenRtpDatagramSocketFallsBackAfter64OddAttempts() {
        val sockets = mutableListOf<DatagramSocket>()
        val selected = openEvenRtpDatagramSocket(InetAddress.getLoopbackAddress()) { addr ->
            object : DatagramSocket(0, addr) {
                override fun getLocalPort(): Int = 4001
            }.also { sockets += it }
        }
        try {
            assertEquals(64, sockets.size)
            assertSame(sockets.last(), selected)
            sockets.dropLast(1).forEach { assertTrue(it.isClosed) }
            assertFalse(selected.isClosed)
        } finally {
            selected.close()
        }
    }
}
