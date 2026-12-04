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
        assertTrue(textoDelCierreBloqueado(0, 0, sinRespuesta = true, aprobadas = 3)
            .contains("3 cobros aprobados que todavía se están registrando en Avoqado. Se registran solos; vuelve a cerrar en unos minutos."))
        for (sinRespuesta in listOf(false, true)) for (aprobadas in 1..3) {
            val texto = textoDelCierreBloqueado(0, 0, sinRespuesta, aprobadas)
            assertFalse(texto, texto.contains("Por revisar"))
            assertFalse(texto, texto.contains("sin confirmar"))
        }
        // Junto a otras: lo de hoy no cambia y la aprobada va al final, con su propio texto.
        val juntas = textoDelCierreBloqueado(1, 0, sinRespuesta = false, aprobadas = 1)
        assertTrue(juntas, juntas.startsWith(textoDelCierreBloqueado(1, 0, sinRespuesta = false)))
        assertTrue(juntas, juntas.endsWith("Además hay 1 cobro aprobado que todavía se está registrando en Avoqado. " +
            "Se registra solo; vuelve a cerrar en unos minutos."))
    }

    @Test fun `la caja cuenta aparte las aprobadas sin registrar`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AvoqadoDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            fun fila(id: String, estado: String, aprobada: Boolean, kind: String = PaymentAttemptEntity.KIND_SALE) = PaymentAttemptEntity(
                attemptId = id, venueId = VENUE, processor = PaymentAttemptEntity.PROCESSOR_BLUMON, state = estado, amountCents = 12_300,
                tipCents = 0, recordingRoute = "FAST", paymentContextJson = "{}", hostApproved = aprobada, kind = kind,
                createdAt = 1, updatedAt = 1,
            )
            val filas = db.paymentAttemptDao()
            filas.insert(fila("en-duda", PaymentAttemptEntity.STATE_INDETERMINADO, aprobada = false))
            filas.insert(fila("aprobada", PaymentAttemptEntity.STATE_HOST_RESPONDIO, aprobada = true))
            filas.insert(fila("sin-registro", PaymentAttemptEntity.STATE_REGISTRO_FALLIDO, aprobada = true))
            filas.insert(fila("devolucion", PaymentAttemptEntity.STATE_HOST_RESPONDIO, aprobada = true, kind = PaymentAttemptEntity.KIND_REFUND))
            val caja = db.localShiftSessionDao()
            assertEquals(4, caja.intentosSinRepresentar(VENUE, SESION))
            assertEquals(2, caja.aprobadasSinRegistrar(VENUE, SESION))
        } finally {
            db.close()
        }
    }

    private companion object {
        const val VENUE = "venue-1"
        const val SESION = "sesion-1"
    }
}
