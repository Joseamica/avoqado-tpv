package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import com.avoqado.cobropropio.dominio.CausaDelChip
import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.LectorDeTarjeta
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.dominio.Toque
import com.avoqado.cobropropio.libreta.Compuerta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.motor.LimiteDelFolio
import com.avoqado.cobropropio.motor.ResultadoDelCorte
import com.jaac.avoqado_tpv.features.cobropropio.CausaDelNoSeCobro
import com.jaac.avoqado_tpv.features.cobropropio.CobroConElMotor
import com.jaac.avoqado_tpv.features.cobropropio.FinalDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.RelojDelCobro
import com.jaac.avoqado_tpv.features.cobropropio.salidaPorLaFilaDelMotor
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Bloque 2 · T20: la pantalla, por la fila, contra el motor REAL cuando el NIP sigue abierto pasados los 60 s del toque. Mientras el chip
 * lee no corta; cuando el motor suelta el folio, la pregunta siguiente ya trae vencido el límite del toque y sí corta, y aun así dice lo
 * que dice la fila. La pantalla corre en el reloj del banco, que sólo mueve la prueba.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class PantallaConChipTest {

    @get:Rule val carpeta = TemporaryFolder()

    @Test(timeout = 60_000L) fun `z12a el NIP que nadie teclea dice su causa aunque la pantalla corte`() = assertEquals(
        FinalDelMotor.NoSeCobroPor(CausaDelNoSeCobro.NIP_NO_TECLEADO),
        elNipTermina(ResultadoDeLectura.Cortada(-8, CierreDelLector.SIN_ACREDITAR, CausaDelChip.NIP_NO_TECLEADO)),
    )

    @Test(timeout = 60_000L) fun `z12b la tecla roja a los 75 s dice No se cobro aunque la pantalla corte`() =
        assertEquals(FinalDelMotor.NoSeCobro, elNipTermina(ResultadoDeLectura.Cancelada(CierreDelLector.SIN_ACREDITAR)))

    /** En vivo: el motor se atora entre leer el chip y enviar, y a los 15 s corta la propia pantalla. «Reintentar» es otro folio. */
    @Test(timeout = 60_000L) fun `z12c una venta por chip que corta la propia pantalla no llega al banco y Reintentar cobra una vez`() =
        BancoSobreLaBase(carpeta.newFolder(), lector = LectorDeChipDePrueba(), abrirChipMastercard = true).use { b ->
            val detenido = CountDownLatch(1)
            val sigue = CountDownLatch(1)
            b.enCompuerta = { cuando, operacion ->
                if (operacion == "reservarContador" && cuando == Compuerta.ANTES_DE_ABRIR) {
                    detenido.countDown()
                    sigue.await(60, TimeUnit.SECONDS)
                }
            }
            val reloj = StandardTestDispatcher(b.fondo.testScheduler)
            val pantalla = CoroutineScope(SupervisorJob() + reloj)
            val cobro = CobroConElMotor(b.motor, b.libreta, mockk(relaxed = true), pantalla, {}, b.reloj::ahora, reloj)
            fun cobrar(s: SolicitudDeVenta) = pantalla.async { cobro.cobrar(s, RelojDelCobro(Toque(s.id, s.tocadoEn))) {} }

            val s = ventaConCaja(b, 0)
            val final = cobrar(s)
            b.bombearHasta("el motor se atoró antes de enviar") { detenido.count == 0L }
            assertEquals("el chip ya se leyó", LimiteDelFolio.Hasta(s.tocadoEn + 15_000), b.motor.limiteDelFolio(s.id))
            b.reloj.avanzar(14_999)
            assertFalse("cortó antes de los 15 s", final.isCompleted)
            b.reloj.avanzar(1)
            assertEquals(FinalDelMotor.NoSeCobro, b.esperar(final))
            val fila = b.fila(s.id)!!
            assertEquals(EstadoDelIntento.NO_SALIO to MotivoNoSalio.INTERRUMPIDO, fila.estado to fila.motivoNoSalio)
            assertEquals(0, b.ventas)

            sigue.countDown()
            b.bombearHasta("el motor soltó el folio") { !b.motor.trabajaEn(s.id) }
            assertEquals("el motor, ya suelto, no la manda", 0, b.ventas)

            assertTrue(b.esperar(cobrar(ventaConCaja(b, 0))) is FinalDelMotor.Cobrado)
            assertEquals(1, b.ventas)
        }

    /** El teclado del NIP abierto: `leer` no regresa hasta que la prueba diga con qué. */
    private class NipAbierto(chip: LectorDeChipDePrueba = LectorDeChipDePrueba()) : LectorDeTarjeta by chip {
        val abierto = CompletableDeferred<Unit>()
        val regreso = CompletableDeferred<ResultadoDeLectura>()

        override suspend fun leer(operacion: Operacion, importeCentavos: Long, espera: Long): ResultadoDeLectura {
            abierto.complete(Unit)
            return regreso.await()
        }
    }

    /** Lo que dice la pantalla si el NIP termina en [regreso] a los 75 s del toque. */
    private fun elNipTermina(regreso: ResultadoDeLectura): FinalDelMotor {
        val lector = NipAbierto()
        return BancoSobreLaBase(carpeta.newFolder(), lector = lector, abrirChipMastercard = true).use { b ->
            val s = ventaConCaja(b, 0)
            val venta = b.cobrar(s)
            b.bombearHasta("el teclado del NIP está abierto") { lector.abierto.isCompleted }
            assertEquals(EstadoDelIntento.ANOTADO, b.fila(s.id)!!.estado)

            val reloj = StandardTestDispatcher(b.fondo.testScheduler)
            val pantalla = CoroutineScope(SupervisorJob() + reloj)
            val cobro = CobroConElMotor(b.motor, b.libreta, mockk(relaxed = true), pantalla, {}, b.reloj::ahora, reloj)
            val cortes = mutableListOf<ResultadoDelCorte?>()
            val final = pantalla.async {
                salidaPorLaFilaDelMotor(
                    b.libreta, RelojDelCobro(Toque(s.id, s.tocadoEn)), false, b.motor.resolucionesTardias, pantalla, {}, b.reloj::ahora,
                    trabajoVivo = { b.motor.trabajaEn(s.id) }, cortar = { cobro.cortarFolio(s).also { cortes += it } },
                    limite = { b.motor.limiteDelFolio(s.id) }, io = reloj,
                )
            }
            b.reloj.avanzar(75_000)
            assertFalse("la pantalla cortó con el NIP abierto: $cortes", final.isCompleted)

            lector.regreso.complete(regreso)
            b.esperar(venta)
            b.bombearHasta("el motor soltó el folio") { !b.motor.trabajaEn(s.id) }
            b.reloj.avanzar(1_000)
            b.esperar(final).also { assertEquals("cortó una vez, a un folio que ya no salió", listOf(ResultadoDelCorte.CORTADO), cortes) }
        }
    }
}
