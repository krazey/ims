// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SipSmsRequestUriPolicyTest {
    private val lguRealm = "lte-lguplus.co.kr"
    private val lguIpSmGw = "sip:ipsmgw.lte-lguplus.co.kr"

    private fun lguPolicyWithRequestUri(value: String): SipCarrierPolicy =
        SipCarrierPolicyOverlay(strings = mapOf("sms_request_uri" to value))
            .applyTo(SipCarrierPolicy.defaultFor("450", "006"))

    @Test
    fun `overlay stores configured sms request uri`() {
        val policy = lguPolicyWithRequestUri(lguIpSmGw)

        assertEquals(lguIpSmGw, policy.smsPolicy.requestUri)
    }

    @Test
    fun `overlay ignores sms request uri without sip scheme`() {
        val policy = lguPolicyWithRequestUri("ipsmgw.lte-lguplus.co.kr")

        assertNull(policy.smsPolicy.requestUri)
    }

    @Test
    fun `configured request uri is used when isim provides no smsc identity`() {
        val policy = lguPolicyWithRequestUri(lguIpSmGw)

        val requestUri = policy.smsRequestUri(lguRealm, smsc = "821080000000", smscSipIdentity = null)

        assertEquals(lguIpSmGw, requestUri)
    }

    @Test
    fun `isim smsc identity still wins over configured request uri`() {
        val policy = lguPolicyWithRequestUri(lguIpSmGw)
        val isimIdentity = "sip:+821080000000@lte-lguplus.co.kr"

        val requestUri = policy.smsRequestUri(lguRealm, smsc = null, smscSipIdentity = isimIdentity)

        assertEquals(isimIdentity, requestUri)
    }

    @Test
    fun `default request uri stays realm when nothing is configured`() {
        val policy = SipCarrierPolicy.defaultFor("262", "003")

        val requestUri = policy.smsRequestUri("ims.example.org", smsc = null, smscSipIdentity = null)

        assertEquals("sip:ims.example.org", requestUri)
    }

    @Test
    fun `configured request uri does not change the sms To header`() {
        val policy = lguPolicyWithRequestUri(lguIpSmGw)
        val requestUri = policy.smsRequestUri(lguRealm, smsc = "821080000000", smscSipIdentity = null)

        val toUri = policy.smsToUri(lguRealm, requestUri, smsc = "821080000000", smscSipIdentity = null)

        assertEquals("sip:+821080000000@lte-lguplus.co.kr", toUri)
    }
}
