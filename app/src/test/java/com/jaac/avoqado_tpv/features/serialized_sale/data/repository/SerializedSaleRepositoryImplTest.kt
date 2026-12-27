package com.jaac.avoqado_tpv.features.serialized_sale.data.repository

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.network.ApiService
import io.mockk.coEvery
import io.mockk.mockk
import java.math.BigDecimal
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import retrofit2.Response

/** Si el SERVIDOR rechaza la venta, la terminal dice SU razón: el texto fijo decía «ya fue vendido» de una serie dañada (hz:3d4be3d8:D4). */
class SerializedSaleRepositoryImplTest {

    private val api = mockk<ApiService>()

    private suspend fun alVender(codigo: Int, cuerpo: String): String? {
        coEvery { api.quickSellSerializedItem(any()) } returns
            Response.error(codigo, cuerpo.toResponseBody("application/json".toMediaType()))
        return SerializedSaleRepositoryImpl(api).quickSell("8952140000000000001", null, BigDecimal(100)).exceptionOrNull()?.message
    }

    @Test
    fun `la serie se marco danada con la venta en pantalla`() = runTest {
        val razon = "«8952140000000000001» está marcado como dañado y no se puede vender. Avísale a tu gerente."
        assertThat(alVender(409, """{"message":"$razon","code":"ITEM_DAMAGED"}""")).isEqualTo(razon)
    }

    @Test
    fun `la vendieron en otro aparato`() = runTest {
        assertThat(alVender(400, """{"message":"Producto 8952140000000000001 ya fue vendido"}"""))
            .isEqualTo("Producto 8952140000000000001 ya fue vendido")
    }

    @Test
    fun `sin una razon legible no inventa que ya se vendio ni culpa a la red`() = runTest {
        for (codigo in listOf(400, 409)) {
            assertThat(alVender(codigo, "<html>")).isEqualTo("No se pudo vender. Escanéalo otra vez.")
        }
    }
}
