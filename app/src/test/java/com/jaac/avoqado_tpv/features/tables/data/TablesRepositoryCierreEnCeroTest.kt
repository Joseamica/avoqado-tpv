package com.jaac.avoqado_tpv.features.tables.data

import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.features.tables.data.api.CierreEnCeroApi
import com.jaac.avoqado_tpv.features.tables.data.api.CierreEnCeroRequest
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import retrofit2.Response
import java.io.IOException

/** hz:f0b1dac7:D1 (founder «A», 11-dic): el cierre en $0.00 va en vivo al SERVIDOR y nunca toca la cola. */
class TablesRepositoryCierreEnCeroTest {

    private val cierreApi = mockk<CierreEnCeroApi>()
    private val outbox = mockk<com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox>() // estricto: si se usa, truena
    private val repo = TablesRepository(mockk(), outbox, mockk(relaxed = true), cierreApi, mockk(relaxed = true))

    private fun error(codigo: Int, cuerpo: String) =
        Response.error<com.google.gson.JsonObject>(codigo, cuerpo.toResponseBody("application/json".toMediaTypeOrNull()))

    @Test
    fun cierra_en_vivo_con_cero_y_cero_y_su_llave() = runTest {
        val cuerpo = slot<CierreEnCeroRequest>()
        coEvery { cierreApi.cerrar("venue-1", "orden-1", capture(cuerpo)) } returns Response.success(
            JsonParser.parseString(
                """{"success":true,"payment":{"paymentId":"pay-0","orderNumber":"A-1","digitalReceipt":{"receiptUrl":"https://r","autofacturaAvailable":true}}}""",
            ).asJsonObject,
        )

        val resultado = repo.cerrarEnCero("venue-1", "orden-1", "llave-1", caja = "caja-1").getOrThrow()

        assertThat(cuerpo.captured)
            .isEqualTo(CierreEnCeroRequest(idempotencyKey = "llave-1", amount = 0, tip = 0, method = "CASH", cashDrawerSessionId = "caja-1"))
        assertThat(resultado.queued).isFalse()
        assertThat(resultado.orderNumber).isEqualTo("A-1")
        assertThat(resultado.receiptUrl).isEqualTo("https://r")
        assertThat(resultado.autofacturaAvailable).isTrue()
        coVerify(exactly = 0) { outbox.enqueue(any(), any(), any(), any()) }
    }

    @Test
    fun un_rechazo_del_servidor_trae_su_texto() = runTest {
        coEvery { cierreApi.cerrar(any(), any(), any()) } returns
            error(400, """{"message":"Esta cuenta debe 45.00. Un cobro en ${'$'}0 sólo cierra cuentas cortesiadas al 100%."}""")

        val e = repo.cerrarEnCero("venue-1", "orden-1", "llave-1").exceptionOrNull()

        assertThat(e).isInstanceOf(TablesRepository.PayCashRejectedException::class.java)
        assertThat(e?.message).isEqualTo("Esta cuenta debe 45.00. Un cobro en \$0 sólo cierra cuentas cortesiadas al 100%. No se cerró.")
    }

    @Test
    fun ya_pagada_en_ingles_se_dice_en_espanol() = runTest {
        coEvery { cierreApi.cerrar(any(), any(), any()) } returns error(400, """{"message":"Order is already paid"}""")

        assertThat(repo.cerrarEnCero("venue-1", "orden-1", "llave-1").exceptionOrNull()?.message)
            .isEqualTo(TablesRepository.CUENTA_YA_CERRADA)
    }

    @Test
    fun sin_respuesta_o_un_500_no_se_sabe_y_se_reintenta_con_la_misma_llave() = runTest {
        coEvery { cierreApi.cerrar(any(), any(), any()) } throws IOException("timeout")
        assertThat(repo.cerrarEnCero("venue-1", "orden-1", "llave-1").exceptionOrNull())
            .isInstanceOf(TablesRepository.CierreSinRespuestaException::class.java)

        coEvery { cierreApi.cerrar(any(), any(), any()) } returns error(502, "Bad Gateway")
        assertThat(repo.cerrarEnCero("venue-1", "orden-1", "llave-1").exceptionOrNull())
            .isInstanceOf(TablesRepository.CierreSinRespuestaException::class.java)
    }
}
