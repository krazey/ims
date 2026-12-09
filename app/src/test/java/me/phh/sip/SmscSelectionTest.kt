// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmscSelectionTest {
    @Test
    fun `device override is used only when every other source is empty`() {
        assertEquals("821000000001", selectSmscNumber(null, null, null, deviceOverride = "+821000000001"))
    }

    @Test
    fun `framework identity and manager sources win over the device override`() {
        assertEquals("111111", selectSmscNumber("111111", "222222", "333333", deviceOverride = "444444"))
        assertEquals("222222", selectSmscNumber(null, "222222", "333333", deviceOverride = "444444"))
        assertEquals("333333", selectSmscNumber(null, null, "333333", deviceOverride = "444444"))
    }

    @Test
    fun `blank or invalid device override yields no smsc`() {
        assertNull(selectSmscNumber(null, null, null, deviceOverride = ""))
        assertNull(selectSmscNumber(null, null, null, deviceOverride = "abc"))
    }
}
