// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import org.junit.Assert.assertEquals
import org.junit.Test

class SipLocalPhoneContextTest {
    private val imsRealm = "ims.mnc006.mcc450.3gppnetwork.org"

    @Test
    fun `carrier home domain overrides the ims realm for local tel uris`() {
        val policy = SipCarrierPolicyOverlay(
            strings = mapOf("local_phone_context" to "lte-lguplus.co.kr"),
        ).applyTo(SipCarrierPolicy.defaultFor("450", "006"))

        assertEquals("lte-lguplus.co.kr", policy.phoneContextForLocalTelUri(imsRealm))
    }

    @Test
    fun `without override the ims realm stays the phone context`() {
        val policy = SipCarrierPolicy.defaultFor("450", "006")

        assertEquals(imsRealm, policy.phoneContextForLocalTelUri(imsRealm))
    }
}
