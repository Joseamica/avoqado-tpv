package com.jaac.avoqado_tpv.features.payment.data.ledger

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelIntento.ANOTADO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.APROBADO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.ENVIADO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.NO_SALIO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.NO_SE
import com.avoqado.cobropropio.libreta.EstadoDelIntento.NO_SE_COBRO
import com.avoqado.cobropropio.libreta.EstadoDelIntento.RECHAZADO
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.EstadoDelRegistro.PENDIENTE
import com.avoqado.cobropropio.libreta.EstadoDelRegistro.REGISTRADO
import com.avoqado.cobropropio.libreta.EvidenciaDelServidor
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.features.checkout.data.RetiroDeVentaSinCobroCore
import com.jaac.avoqado_tpv.features.cobropropio.laCuentaSigueLibre
import com.jaac.avoqado_tpv.features.tables.data.DineroDeTarjetaDeLaCuenta
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_REGISTRANDOSE
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_SIN_REGISTRAR
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Hito 3, entrega 1 (D-1, D-2): la venta del motor vive sólo en `intentos`, así que las preguntas «¿esta cuenta tiene dinero de tarjeta que el
 * SERVIDOR todavía no tiene?» (Mesas, también para el efectivo, y «Pedidos por pagar») y «¿alguien intentó cobrar esta venta?» («atrás» en
 * Cobrar) la miran ahí. Un `NO_SE` no aparta la cuenta: una duda se avisa y no traba (founder, 25-sep y 2-nov).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CercaDeLaCuentaConElMotorRoomTest {

    private lateinit var db: AvoqadoDatabase
    private lateinit var ledger: PaymentAttemptLedger

    @Before fun abrir() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AvoqadoDatabase::class.java).allowMainThreadQueries().build()
        ledger = PaymentAttemptLedger(db.paymentAttemptDao(), mockk(relaxed = true))
    }

    @After fun cerrar() = db.close()

    private class Caso(
        val estado: EstadoDelIntento, val registro: EstadoDelRegistro?, val aparta: Boolean,
        val evidencia: EvidenciaDelServidor? = null, val reversoSalio: Boolean = false,
    ) {
        override fun toString() = "$estado/$registro/$evidencia/reversoSalio=$reversoSalio"
    }

    private val casos = listOf(
        Caso(ANOTADO, null, aparta = true),
        Caso(ENVIADO, null, aparta = true),
        Caso(ENVIADO, null, aparta = true, reversoSalio = true),
        Caso(APROBADO, PENDIENTE, aparta = true),
        Caso(APROBADO, REGISTRADO, aparta = false),
        Caso(NO_SE, null, aparta = false),
        Caso(NO_SE, PENDIENTE, aparta = true, evidencia = EvidenciaDelServidor.APROBADO),
        Caso(NO_SE, REGISTRADO, aparta = false, evidencia = EvidenciaDelServidor.APROBADO),
        Caso(RECHAZADO, null, aparta = false),
        Caso(NO_SALIO, null, aparta = false),
        Caso(NO_SE_COBRO, null, aparta = false),
    )

    @Test fun `la tabla de la cerca vale igual para las cuatro preguntas`() = runTest {
        casos.forEachIndexed { n, caso ->
            val orden = "cm1orden00$n"
            val folio = fila(orden, caso)
            assertEquals("$caso: folio de Pedidos por pagar", caso.aparta, ledger.hayDineroEnJuegoDeLaVenta(orden))
            assertEquals("$caso: Mesas, con tarjeta y en efectivo", TARJETA_REGISTRANDOSE.takeIf { caso.aparta },
                DineroDeTarjetaDeLaCuenta(ledger).motivo(VENUE, orden))
            assertEquals("$caso: la foto de Mesas", listOf(folio to caso.aparta), ledger.intentosDeLaVenta(orden).map { it.id to it.cerca })
            assertEquals("$caso: anotar otra venta de la cuenta", !caso.aparta, laCuentaSigueLibre(db, venta(orden)))
        }
    }

    /** Con la misma cuenta que el cierre de Caja: al quinto intento deja de decir que se registra solo y manda con el gerente. */
    @Test fun `al quinto intento fallido Mesas manda a avisar al gerente`() = runTest {
        for ((intentos, texto) in listOf(4 to TARJETA_REGISTRANDOSE, 5 to TARJETA_SIN_REGISTRAR)) {
            val orden = "cm1orden00$intentos"
            db.libretaDao().insertar(venta(orden).copy(estado = APROBADO, registro = PENDIENTE, registroIntentos = intentos))
            assertEquals(texto, DineroDeTarjetaDeLaCuenta(ledger).motivo(VENUE, orden))
        }
    }

    @Test fun `cualquier intento del motor deja rastro y atras no retira la venta`() = runTest {
        casos.forEachIndexed { n, caso ->
            val orden = "cm1orden00$n"
            fila(orden, caso)
            assertTrue("$caso", rastro(orden))
        }
    }

    @Test fun `otra cuenta o una venta sin cuenta no la apartan`() = runTest {
        fila("cm1orden0010", casos.first())
        fila(orden = null, casos.first())
        db.libretaDao().insertar(venta("cm1orden001").copy(contextoJson = null))

        assertFalse(ledger.hayDineroEnJuegoDeLaVenta("cm1orden001"))
        assertNull(ledger.dineroDeTarjetaSinConfirmarDeLaCuenta(VENUE, "cm1orden001"))
        assertTrue(ledger.intentosDeLaVenta("cm1orden001").isEmpty())
        assertFalse(rastro("cm1orden001"))
        assertTrue(laCuentaSigueLibre(db, venta("cm1orden001")))
        assertTrue("una venta sin cuenta no espera a nadie", laCuentaSigueLibre(db, venta(null)))
    }

    @Test fun `una cancelacion del motor no aparta la cuenta`() = runTest {
        db.libretaDao().insertar(venta("cm1orden001").copy(operacion = Operacion.CANCELACION, estado = ENVIADO))

        assertFalse(ledger.hayDineroEnJuegoDeLaVenta("cm1orden001"))
        assertNull(ledger.dineroDeTarjetaSinConfirmarDeLaCuenta(VENUE, "cm1orden001"))
    }

    /** `HECHO` en la foto de «Tarjeta» de Mesas: si no, un aprobado que se registra mientras se relee la cuenta parecería que no movió dinero. */
    @Test fun `la foto de Mesas dice HECHO para un aprobado ya registrado y SIN_DINERO para un rechazo`() = runTest {
        val hecho = fila("cm1orden001", Caso(APROBADO, REGISTRADO, aparta = false))
        val rechazo = fila("cm1orden001", Caso(RECHAZADO, null, aparta = false))

        val foto = DineroDeTarjetaDeLaCuenta(ledger).fotoDeLaLibreta("cm1orden001")

        assertEquals("HECHO", foto.getValue("libreta:$hecho").estado)
        assertEquals("SIN_DINERO", foto.getValue("libreta:$rechazo").estado)
    }

    /** El mismo folio que se está anotando no se estorba a sí mismo. */
    @Test fun `la propia fila no se cerca`() = runTest {
        val propia = venta("cm1orden001")
        db.libretaDao().insertar(propia)

        assertTrue(laCuentaSigueLibre(db, propia))
    }

    private suspend fun rastro(orden: String) =
        db.paymentAttemptDao().hayRastroDeCobroDeLaVenta(orden, RetiroDeVentaSinCobroCore.fragmentoDeLaVenta(orden))

    private fun fila(orden: String?, caso: Caso): String = venta(orden).copy(
        estado = caso.estado, registro = caso.registro, servidorEvidencia = caso.evidencia, reversoSalio = caso.reversoSalio,
    ).also { db.libretaDao().insertar(it) }.attemptId

    private fun venta(orden: String?) = IntentoEntity(
        attemptId = AttemptId.nuevo().valor, operacion = Operacion.VENTA, venueId = VENUE, importeCentavos = 10_000L, vinculado = false,
        posId = "376", serieBlumon = "serie-prueba", ambiente = Ambiente.SANDBOX, versionSdk = "v-prueba", origen = Origen.LOCAL_SIN_SOLICITUD,
        contextoJson = """{"venueId":"$VENUE",${if (orden == null) "" else "\"orderId\":\"$orden\","}"amount":100.00}""",
    )

    private companion object {
        const val VENUE = "venue-1"
    }
}
