package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.simulador.ServidorSimuladoDispatcher.PostFast
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordPaymentUseCase
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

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
}
