// SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

class SipLguCarrierPolicyTest {
    private fun lguValues(tag: String): Map<String, String> {
        val carriers = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/xml/sip_carrier_policies.xml"))
            .getElementsByTagName("carrier")
        val lgu = (0 until carriers.length)
            .map { carriers.item(it) as Element }
            .single { it.getAttribute("mccmnc") == "450006" }
        val entries = lgu.getElementsByTagName(tag)
        return (0 until entries.length)
            .map { entries.item(it) as Element }
            .associate { it.getAttribute("name") to it.getAttribute("value") }
    }

    @Test
    fun `lg uplus routes sms to the ip-sm-gw`() {
        assertEquals("sip:ipsmgw.lte-lguplus.co.kr", lguValues("string")["sms_request_uri"])
    }

    @Test
    fun `lg uplus offers octet aligned amr`() {
        assertEquals("true", lguValues("boolean")["amr_octet_align"])
    }

    @Test
    fun `lg uplus skips the reg-event subscribe`() {
        assertEquals("false", lguValues("boolean")["subscribe_reg_event"])
    }
}
