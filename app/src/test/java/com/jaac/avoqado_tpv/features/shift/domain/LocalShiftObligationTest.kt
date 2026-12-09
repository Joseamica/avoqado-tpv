package com.jaac.avoqado_tpv.features.shift.domain

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 9e #4c: una venta aprobada por el banco que todavía no se registra en Avoqado (`host_approved = 1`) bloquea el cierre como hoy,
 * pero se cuenta aparte: no está «sin confirmar» y nunca sale en «Por revisar» (V19), así que el texto no manda ahí.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class LocalShiftObligationTest {

    @Test fun `aprobada sin registrar no manda a Por revisar`() {
        val una = textoDelCierreBloqueado(0, 0, sinRespuesta = false, aprobadas = 1)
        assertEquals(
            "No se puede cerrar la caja: hay 1 cobro aprobado que todavía se está registrando en Avoqado. " +
                "Se registra solo; vuelve a cerrar en unos minutos.",
            una,
        )
        assertTrue(textoDelCierreBloqueado(0, 0, sinRespuesta = false, aprobadas = 3)
            .contains("3 cobros aprobados que todavía se están registrando en Avoqado. Se registran solos; vuelve a cerrar en unos minutos."))
        for (aprobadas in 1..3) {
            val texto = textoDelCierreBloqueado(0, 0, sinRespuesta = false, aprobadas = aprobadas)
            assertFalse(texto, texto.contains("Por revisar"))
            assertFalse(texto, texto.contains("sin confirmar"))
        }
        // Junto a otras: lo de hoy no cambia y la aprobada va al final, con su propio texto.
        val juntas = textoDelCierreBloqueado(1, 0, sinRespuesta = false, aprobadas = 1)
        assertTrue(juntas, juntas.startsWith(textoDelCierreBloqueado(1, 0, sinRespuesta = false)))
        assertTrue(juntas, juntas.endsWith("Además hay 1 cobro aprobado que todavía se está registrando en Avoqado. " +
            "Se registra solo; vuelve a cerrar en unos minutos."))
    }

    /** 9e r1 (Codex #5, M-1): sin conexión con Avoqado no se registra nada: el texto sigue siendo el de revisar el internet. */
    @Test fun `sin conexion las aprobadas siguen con el texto del internet`() {
        for ((operaciones, aprobadas) in listOf(0 to 1, 0 to 3, 2 to 1)) {
            assertEquals(
                textoDelCierreBloqueado(operaciones + aprobadas, 1, sinRespuesta = true),
                textoDelCierreBloqueado(operaciones, 1, sinRespuesta = true, aprobadas = aprobadas),
            )
            assertEquals(
                textoDelCierreBloqueado(operaciones + aprobadas, 0, sinRespuesta = true),
                textoDelCierreBloqueado(operaciones, 0, sinRespuesta = true, aprobadas = aprobadas),
            )
        }
    }

    @Test fun `la caja cuenta aparte las aprobadas sin registrar`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AvoqadoDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            fun fila(
                id: String, estado: String, aprobada: Boolean?, kind: String = PaymentAttemptEntity.KIND_SALE,
                procesador: String = PaymentAttemptEntity.PROCESSOR_BLUMON, intentos: Int = 0,
                contexto: String = contextoCompleto(id),
            ) = PaymentAttemptEntity(
                attemptId = id, venueId = VENUE, processor = procesador, state = estado, amountCents = 12_300,
                tipCents = 0, recordingRoute = "FAST", paymentContextJson = contexto, hostApproved = aprobada, kind = kind,
                createdAt = 1, updatedAt = 1, verifyAttempts = intentos,
            )
            val filas = db.paymentAttemptDao()
            // Cuentan (el predicado EXACTO de la recuperación de aprobados): se registran solas.
            filas.insert(fila("aprobada", PaymentAttemptEntity.STATE_HOST_RESPONDIO, aprobada = true))
            filas.insert(fila("sin-registro", PaymentAttemptEntity.STATE_REGISTRO_FALLIDO, aprobada = true))
            filas.insert(fila("autorizada", PaymentAttemptEntity.STATE_AUTORIZADO, aprobada = null))
            filas.insert(fila("nexgo", PaymentAttemptEntity.STATE_HOST_RESPONDIO, aprobada = true, procesador = PaymentAttemptEntity.PROCESSOR_ANGELPAY, intentos = 4))
            // No cuentan: bloquean el cierre, pero la recuperación nunca las toma (siguen con el texto que manda a soporte).
            filas.insert(fila("en-duda", PaymentAttemptEntity.STATE_INDETERMINADO, aprobada = false))
            filas.insert(fila("devolucion", PaymentAttemptEntity.STATE_HOST_RESPONDIO, aprobada = true, kind = PaymentAttemptEntity.KIND_REFUND))
            filas.insert(fila("en-cola-sin-su-pago", PaymentAttemptEntity.STATE_ENTREGADA_A_COLA, aprobada = true))
            filas.insert(fila("descartada-aprobada", PaymentAttemptEntity.STATE_DESCARTADA, aprobada = true))
            filas.insert(fila("nexgo-agotada", PaymentAttemptEntity.STATE_HOST_RESPONDIO, aprobada = true, procesador = PaymentAttemptEntity.PROCESSOR_ANGELPAY, intentos = 5))
            // 9e r4 #4: la aprobada heredada de la 2.9.2 (contexto parcial, sin empleado ni llave de registro) nunca se registra sola.
            filas.insert(fila("heredada-2-9-2", PaymentAttemptEntity.STATE_HOST_RESPONDIO, aprobada = true,
                procesador = PaymentAttemptEntity.PROCESSOR_ANGELPAY,
                contexto = "{\"schema\":1,\"processor\":\"ANGELPAY\",\"orderId\":null,\"orderNumber\":null}"))
            filas.insert(fila("sin-llave", PaymentAttemptEntity.STATE_HOST_RESPONDIO, aprobada = true, contexto = contextoCompleto("otra")))
            // 9e r5a (Codex r5 #6): la Nexgo con lo que el SERVIDOR ya devolvió. La recuperación sólo la libera con los mismos
            // importes y sin veto: con otro importe o un veto nunca se registra sola (texto de soporte); con los mismos, sí.
            fun nexgoConVeredicto(id: String, importe: Long, veto: String? = null) =
                fila(id, PaymentAttemptEntity.STATE_HOST_RESPONDIO, aprobada = true, procesador = PaymentAttemptEntity.PROCESSOR_ANGELPAY)
                    .copy(serverOutcome = "RECORDED", serverPaymentId = "pago-$id", serverAmountCents = importe, serverTipCents = 0, serverVeto = veto)
            filas.insert(nexgoConVeredicto("nexgo-otro-importe", importe = 9_000))
            filas.insert(nexgoConVeredicto("nexgo-con-veto", importe = 12_300, veto = "EVIDENCE_CONTRADICTION"))
            filas.insert(nexgoConVeredicto("nexgo-mismo-importe", importe = 12_300))
            val caja = db.localShiftSessionDao()
            assertEquals("intentos", 14, caja.intentosSinRepresentar(VENUE, SESION))
            assertEquals("aprobadas", 5, caja.aprobadasQueSeRegistranSolas(VENUE, SESION))
        } finally {
            db.close()
        }
    }

    private companion object {
        const val VENUE = "venue-1"
        const val SESION = "sesion-1"

        /** El contexto que escribe hoy la venta: con empleado, comercio, serie y la llave de registro (= el id del intento). */
        fun contextoCompleto(llave: String) = com.google.gson.Gson().toJson(
            com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext.FastPayment(
                venueId = VENUE, staffId = "empleado-1", amount = java.math.BigDecimal("123.00"), merchantAccountId = "comercio-1",
                deviceSerialNumber = "serie-1", idempotencyKey = llave,
            ),
        )
    }
}
