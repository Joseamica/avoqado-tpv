package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.simulador.ServidorSimuladoDispatcher.PostFast
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordPaymentUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.math.BigDecimal

/** Bloque 2 · T20: el registro que se reintenta sale de la fila, así que también dice que la venta fue por chip. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class RegistroConChipTest {

    @get:Rule val carpeta = TemporaryFolder()

    @Test(timeout = 60_000L) fun `p9d al volver la red el registro del folio manda entryMode CHIP`() =
        BancoSobreLaBase(carpeta.newFolder(), lector = LectorDeChipDePrueba(), abrirChip = true).use { b ->
            val s = ventaConCaja(b, 0)
            val final = b.esperar(b.cobrar(s)).last()
            assertEquals("cobró por chip: $final", Entrada.CHIP, (final as EventoDeCobro.Aprobado).entrada)

            b.servidor.codigoDelFast = 503 // el SERVIDOR, caído
            assertEquals(0, registrarAprobados(b))
            assertEquals(EstadoDelRegistro.PENDIENTE, b.fila(s.id)!!.registro)

            b.servidor.codigoDelFast = null
            b.reloj.avanzar(LedgerApprovalRecovery.pausaBlumon(0) + 1)
            assertEquals(1, registrarAprobados(b))

            val modos = b.postsFast.map { JsonParser.parseString(it.body.clone().readUtf8()).asJsonObject["entryMode"].asString }
            val envios = RecordPaymentUseCase.MAX_RETRIES + 1 // los de la primera toma y el de la vuelta de la red
            assertEquals(List(envios) { "CHIP" }, modos)
            assertEquals("con el folio original", List(envios) { PostFast(s.venueId, s.id.valor, s.id.valor) }, b.servidor.postsFast.toList())
            assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(s.id)!!.registro)
        }

    /**
     * hz:4583764e:D3: el plazo sale de la fila, no de la sesión ni del contexto congelado (que no lo trae): lo dice también el registro que se
     * manda al volver la red, suelto o en su cuenta. De contado no viaja la llave: el SERVIDOR la distingue de un plazo mal mandado.
     */
    @Test(timeout = 60_000L) fun `una venta a meses se registra con su plazo, suelta y en su cuenta, y de contado sin la llave`() {
        for (meses in listOf(3, null)) for (conCuenta in listOf(false, true))
            BancoSobreLaBase(carpeta.newFolder(), lector = LectorDeChipDePrueba(), abrirChip = true).use { b ->
                val s = ventaConCaja(b, 0).copy(meses = meses).let { if (conCuenta) it.copy(caja = it.caja!!.copy(contextoJson = enSuCuenta(it))) else it }
                val final = b.esperar(b.cobrar(s)).last()
                assertEquals("$final", meses, (final as EventoDeCobro.Aprobado).meses)
                b.servidor.codigoDelFast = 503 // el SERVIDOR, caído
                b.servidor.rechazoDeLaOrden = { 503 to null }
                assertEquals(0, registrarAprobados(b))

                b.servidor.codigoDelFast = null
                b.servidor.rechazoDeLaOrden = { null }
                b.reloj.avanzar(LedgerApprovalRecovery.pausaBlumon(0) + 1)
                assertEquals(1, registrarAprobados(b))

                val posts = if (conCuenta) b.postsOrden else b.postsFast
                val cuerpos = posts.map { JsonParser.parseString(it.body.clone().readUtf8()).asJsonObject }
                assertTrue("se mandó antes y después de la caída", cuerpos.size > 1)
                assertFalse("el contexto congelado no lo trae", "installments" in s.caja!!.contextoJson)
                for (cuerpo in cuerpos) assertEquals("meses=$meses cuenta=$conCuenta", meses, cuerpo["installments"]?.asInt)
                if (meses == null) assertTrue(cuerpos.none { it.has("installments") })
            }
    }

    private fun enSuCuenta(s: SolicitudDeVenta): String = Gson().toJson(
        PaymentContext.OrderPayment(
            venueId = s.venueId, staffId = "staff-prueba", orderId = "cm1orden0001", amount = BigDecimal("100.00"),
            merchantAccountId = "cuenta-prueba", deviceSerialNumber = "serie-prueba", idempotencyKey = s.id.valor,
            shiftMembership = "NO_SHIFT_SYSTEM",
        ),
    )

    /** Hito 3: el motor registraba todo como crédito nacional. Lo que dijo Blumon y el país de la tarjeta llegan al SERVIDOR desde la fila. */
    @Test(timeout = 60_000L) fun `un debito llega al SERVIDOR como DEBIT_CARD con el pais de la tarjeta`() =
        BancoSobreLaBase(carpeta.newFolder(), lector = LectorDeChipDePrueba(), abrirChip = true).use { b ->
            b.blumon.simulador.tipoDeTarjeta = "DEBITO"
            val s = ventaConCaja(b, 0)
            b.esperar(b.cobrar(s))
            assertEquals(1, registrarAprobados(b))

            val cuerpo = JsonParser.parseString(b.postsFast.single().body.clone().readUtf8()).asJsonObject
            assertEquals("DEBIT_CARD", cuerpo["method"].asString)
            val pais = b.fila(s.id)!!.paisEmisor
            assertNotNull("la lectura de prueba trae país", pais)
            assertEquals(pais to "EMV_5F28", cuerpo["issuerCountryCode"].asString to cuerpo["issuerCountrySource"].asString)
        }
}
