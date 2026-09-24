// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SipAmrOctetAlignPolicyTest {
    @Test
    fun `overlay maps amr_octet_align`() {
        val policy = SipCarrierPolicyOverlay(booleans = mapOf("amr_octet_align" to true))
            .applyTo(SipCarrierPolicy.defaultFor("450", "006"))

        assertTrue(policy.amrOctetAligned)
    }

    @Test
    fun `amr octet align defaults to off`() {
        assertFalse(SipCarrierPolicy.defaultFor("262", "003").amrOctetAligned)
    }
}
