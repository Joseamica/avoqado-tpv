package com.jaac.avoqado_tpv.features.payment.data

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.network.dto.TerminalConfigData
import com.jaac.avoqado_tpv.core.data.network.dto.TerminalConfigResponse
import com.jaac.avoqado_tpv.core.data.network.dto.TerminalDto
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.Test
import retrofit2.Response

/** hz:4c6cc82a:D18: la tercera descarga de la misma configuración, la que mete las llaves de cobro de la PAX. */
class BlumonAuthManagerOtraSucursalTest {
    @Test fun `no toma las llaves de cobro de otra sucursal`() = runBlocking<Unit> {
        val config = mockk<TerminalConfigData> {
            every { terminal } returns TerminalDto("t1", "S1", "Terminal", "TPV_ANDROID", status = "ACTIVE", venueId = "v-nueva", venue = null)
            every { merchantAccounts } returns emptyList()
        }
        val api = mockk<ApiService> { coEvery { getTerminalConfig(any()) } returns Response.success(TerminalConfigResponse(success = true, data = config)) }
        val aparato = mockk<DeviceInfoManager> { every { getVenueId() } returns "v-anterior" }
        val llaves = BlumonAuthManager(aparato, mockk(), mockk(), api)

        assertThat(llaves.fetchCredentialsFromBackend("S1")).isNull()
        verify(exactly = 0) { config.merchantAccounts } // ni las mira

        every { aparato.getVenueId() } returns "v-nueva"
        llaves.fetchCredentialsFromBackend("S1")
        verify { config.merchantAccounts }
    }
}
