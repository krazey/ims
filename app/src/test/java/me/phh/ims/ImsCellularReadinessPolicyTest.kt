// SPDX-License-Identifier: GPL-2.0
package me.phh.ims

import android.telephony.ServiceState
import android.telephony.TelephonyManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImsCellularReadinessPolicyTest {
    private val lguPlmn = "45006"

    @Test
    fun `voice in service with plmn is ready`() {
        assertTrue(
            ImsCellularReadinessPolicy.isReady(
                voiceState = ServiceState.STATE_IN_SERVICE,
                dataState = ServiceState.STATE_IN_SERVICE,
                registeredPlmn = lguPlmn,
                psWwanRat = TelephonyManager.NETWORK_TYPE_LTE,
            ),
        )
    }

    @Test
    fun `eps only lte registration without cs voice is ready`() {
        assertTrue(
            ImsCellularReadinessPolicy.isReady(
                voiceState = ServiceState.STATE_OUT_OF_SERVICE,
                dataState = ServiceState.STATE_IN_SERVICE,
                registeredPlmn = lguPlmn,
                psWwanRat = TelephonyManager.NETWORK_TYPE_LTE,
            ),
        )
    }

    @Test
    fun `ps only nr registration without cs voice is ready`() {
        assertTrue(
            ImsCellularReadinessPolicy.isReady(
                voiceState = ServiceState.STATE_OUT_OF_SERVICE,
                dataState = ServiceState.STATE_IN_SERVICE,
                registeredPlmn = lguPlmn,
                psWwanRat = TelephonyManager.NETWORK_TYPE_NR,
            ),
        )
    }

    @Test
    fun `ps only registration on non ims capable rat is not ready`() {
        assertFalse(
            ImsCellularReadinessPolicy.isReady(
                voiceState = ServiceState.STATE_OUT_OF_SERVICE,
                dataState = ServiceState.STATE_IN_SERVICE,
                registeredPlmn = lguPlmn,
                psWwanRat = TelephonyManager.NETWORK_TYPE_UMTS,
            ),
        )
    }

    @Test
    fun `data out of service without voice is not ready`() {
        assertFalse(
            ImsCellularReadinessPolicy.isReady(
                voiceState = ServiceState.STATE_OUT_OF_SERVICE,
                dataState = ServiceState.STATE_OUT_OF_SERVICE,
                registeredPlmn = lguPlmn,
                psWwanRat = TelephonyManager.NETWORK_TYPE_LTE,
            ),
        )
    }

    @Test
    fun `missing registered plmn is not ready`() {
        assertFalse(
            ImsCellularReadinessPolicy.isReady(
                voiceState = ServiceState.STATE_IN_SERVICE,
                dataState = ServiceState.STATE_IN_SERVICE,
                registeredPlmn = null,
                psWwanRat = TelephonyManager.NETWORK_TYPE_LTE,
            ),
        )
    }
}
