package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.libreta.Compuerta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.EstadoDelReporte
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.LoQueVe
import com.avoqado.cobropropio.libreta.TextoDeLaCajera
import com.avoqado.cobropropio.libreta.textoDeLaCajera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * Bloque 2 · T15 (P9): la app muere a media venta por CHIP. El proceso nuevo deja lo mismo que sin contacto (`MuerteEnCadaGuardadoTest`):
 * nunca vuelve a mandar la venta ni arma un reverso, y la evidencia del chip se perdió con el proceso (`cierreDelChip` queda `null`).
 * La muerte es una copia de la base en la compuerta de ESE guardado.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class MuerteConChipTest {

    @get:Rule val carpeta = TemporaryFolder()

    @Test(timeout = T) fun `a11a marcarEnviado antes de abrir queda NO_SALIO INTERRUMPIDO`() =
        muere("marcarEnviado", Compuerta.ANTES_DE_ABRIR, registrados = 0) { f ->
            assertEquals(EstadoDelIntento.NO_SALIO, f.estado)
            assertEquals(MotivoNoSalio.INTERRUMPIDO, f.motivoNoSalio)
            assertNull("la venta nunca salió desde esta base", f.enviadoEnMs)
            assertNull("la entrada se escribe con el envío", f.entrada)
        }

    @Test(timeout = T)
    fun `a11b marcarEnviado despues del commit queda NO_SE con reverso NINGUNO, sin reporte y la cajera ve No se pudo terminar el cobro`() =
        muere("marcarEnviado", Compuerta.DESPUES_DEL_COMMIT, registrados = 0) { f ->
            assertEquals(EstadoDelIntento.NO_SE, f.estado)
            assertEquals(EstadoDelReverso.NINGUNO, f.reverso)
            assertEquals(EstadoDelReporte.NO_APLICA, f.reporte)
            assertEquals(Entrada.CHIP, f.entrada)
            assertEquals(LoQueVe(TextoDeLaCajera.NO_SE_PUDO_TERMINAR, efectivo = false, otraTarjeta = true), textoDeLaCajera(f, trabajoVivo = false))
        }

    @Test(timeout = T) fun `a11c guardarAprobacion despues del commit queda APROBADO y se registra una vez`() =
        muere("guardarAprobacion", Compuerta.DESPUES_DEL_COMMIT, registrados = 1) { f ->
            assertEquals(EstadoDelIntento.APROBADO, f.estado)
            assertEquals(EstadoDelRegistro.PENDIENTE, f.registro)
            assertEquals(Entrada.CHIP, f.entrada)
        }

    private fun muere(op: String, cuando: Compuerta, registrados: Int, queda: (IntentoEntity) -> Unit) =
        BancoSobreLaBase(carpeta.newFolder(), lector = LectorDeChipDePrueba(), abrirChipMastercard = true).use { p1 ->
            val copia = p1.copiarEn(op, cuando)
            val s = ventaConCaja(p1, 0)
            val final = p1.esperar(p1.cobrar(s)).last()
            assertTrue("el original sí cobró por chip: $final", final is EventoDeCobro.Aprobado)
            assertEquals(1, p1.ventas)
            val aBlumon = p1.blumon.simulador.registro.value.size

            p1.reabrir(copia, "p2").use { p2 ->
                p2.recuperar()
                val f = requireNotNull(p2.fila(s.id))
                queda(f)
                assertNull("la evidencia se fue con el proceso", f.cierreDelChip)
                assertEquals(registrados, registrarAprobados(p2))
                assertEquals("y no se registra dos veces", 0, registrarAprobados(p2))
                assertEquals(registrados, p2.postsFast.size)
                assertEquals("p2 no le manda nada a Blumon: ni venta, ni reverso", aBlumon, p2.blumon.simulador.registro.value.size)

                val otra = p2.esperar(p2.cobrar(ventaConCaja(p2, 0))).last()
                assertEquals("el proceso nuevo sigue cobrando por chip", Entrada.CHIP, (otra as EventoDeCobro.Aprobado).entrada)
            }
        }

    private companion object {
        const val T = 60_000L
    }
}
