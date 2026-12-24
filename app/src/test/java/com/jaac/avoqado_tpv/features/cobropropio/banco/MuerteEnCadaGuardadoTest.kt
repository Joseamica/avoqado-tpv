package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CajaDelFolio
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.libreta.Compuerta
import com.avoqado.cobropropio.libreta.Compuerta.ANTES_DE_ABRIR
import com.avoqado.cobropropio.libreta.Compuerta.DESPUES_DEL_COMMIT
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.EstadoDelReporte
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.LoQueVe
import com.avoqado.cobropropio.libreta.ResultadoParaReportar
import com.avoqado.cobropropio.libreta.TextoDeLaCajera
import com.avoqado.cobropropio.libreta.obligaAlCierre
import com.avoqado.cobropropio.libreta.textoDeLaCajera
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher.Companion.REVERSO
import com.avoqado.cobropropio.simulador.ServidorSimuladoDispatcher.PostFast
import com.google.gson.Gson
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.data.repository.FastPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.data.repository.OrderPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.math.BigDecimal
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.MILLISECONDS

/**
 * Task 8 (§8.2, §5 e invariante 3), sobre el banco (motor real, base real de la app, Blumon simulado por HTTPS):
 * - el `PENDIENTE` está en el disco antes de que salga el primer byte de la venta;
 * - la muerte antes y después de cada guardado (una copia `VACUUM INTO` en la compuerta, Task 4) se recupera como dice §5, y la
 *   base reabierta no repite ni la venta ni el reverso: su único tráfico es el `/fast` del aprobado.
 *
 * Cada renglón de la tabla: el original termina su venta, la copia se reabre con `p2`, `recuperar()` y luego el registrador
 * (`recoverDelMotor`; en todas, para ver que sólo el aprobado manda `/fast`). Las muertes van por compuertas, que cortan ENTRE
 * escrituras; ninguna depende de `EjecutorQueMuere`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class MuerteEnCadaGuardadoTest {

    @get:Rule val carpeta = TemporaryFolder()

    private fun banco(bloque: (BancoSobreLaBase) -> Unit) = BancoSobreLaBase(carpeta.newFolder()).use(bloque)

    // ───────────── Invariante 3 ─────────────

    @Test(timeout = T) fun `el pendiente esta confirmado antes del primer byte`() = banco { b ->
        val enElCommit = CountDownLatch(1)
        val suelta = CountDownLatch(1)
        val escrituras = CopyOnWriteArrayList<Long>()
        b.antesDelCommit = { op ->
            if (op == MARCAR && enElCommit.count == 1L) {
                b.antesDeEscribir = { escrituras += it } // desde aquí, cualquier byte hacia Blumon sería de la venta
                enElCommit.countDown()
                suelta.await(T, MILLISECONDS)
            }
        }
        val t0 = b.reloj.ahora()
        val s = b.venta(0)
        val cobro = b.cobrar(s)
        try {
            b.bombearHasta("marcarEnviado llegó a su commit") { enElCommit.count == 0L }

            b.bombearDurante(DOS_SEGUNDOS) // de reloj real, con el commit detenido
            assertEquals("sin el commit del pendiente no sale la venta", 0, b.ventas)
            assertTrue("ni un byte de la venta del lado emisor: $escrituras", escrituras.isEmpty())
            assertEquals("en el disco sigue ANOTADO", EstadoDelIntento.ANOTADO, b.fila(s.id)?.estado)
        } finally {
            suelta.countDown() // revisión final D3 (Task 8 M4): un rojo de la ventana no deja a Room parado detrás del latch
        }
        assertTrue(b.esperar(cobro).last() is EventoDeCobro.Aprobado)
        assertEquals(1, b.ventas)
        assertTrue("con el commit, el emisor sí escribió la venta", escrituras.isNotEmpty())
        val (folio, enElDisco) = b.alRecibirVenta.single()
        assertEquals(s.id.valor, folio)
        assertEquals("al llegar a Blumon la fila ya estaba ENVIADO", EstadoDelIntento.ENVIADO, enElDisco?.estado)
        assertEquals("con el pendiente", EstadoDelReverso.PENDIENTE, enElDisco?.reverso)
        assertEquals("y su t0", t0, enElDisco?.enviadoEnMs)
    }

    // ───────────── §8.2: la muerte antes y después de cada guardado (la tabla de §5) ─────────────

    @Test(timeout = T) fun `aprobada, anotar antes de abrir`() = muere(Recorrido.APROBADA, ANOTAR, ANTES_DE_ABRIR, Queda.SIN_FILA)
    @Test(timeout = T) fun `aprobada, anotar despues del commit`() = muere(Recorrido.APROBADA, ANOTAR, DESPUES_DEL_COMMIT, Queda.NO_SALIO)
    @Test(timeout = T) fun `aprobada, marcarEnviado antes de abrir`() = muere(Recorrido.APROBADA, MARCAR, ANTES_DE_ABRIR, Queda.NO_SALIO)
    @Test(timeout = T) fun `aprobada, marcarEnviado despues del commit`() = muere(Recorrido.APROBADA, MARCAR, DESPUES_DEL_COMMIT, Queda.INCIERTA)
    @Test(timeout = T) fun `aprobada, guardarAprobacion antes de abrir`() = muere(Recorrido.APROBADA, APROBACION, ANTES_DE_ABRIR, Queda.INCIERTA)
    @Test(timeout = T) fun `aprobada, guardarAprobacion despues del commit`() = muere(Recorrido.APROBADA, APROBACION, DESPUES_DEL_COMMIT, Queda.APROBADO)

    @Test(timeout = T) fun `sin respuesta, anotar antes de abrir`() = muere(Recorrido.SIN_RESPUESTA, ANOTAR, ANTES_DE_ABRIR, Queda.SIN_FILA)
    @Test(timeout = T) fun `sin respuesta, anotar despues del commit`() = muere(Recorrido.SIN_RESPUESTA, ANOTAR, DESPUES_DEL_COMMIT, Queda.NO_SALIO)
    @Test(timeout = T) fun `sin respuesta, marcarEnviado antes de abrir`() = muere(Recorrido.SIN_RESPUESTA, MARCAR, ANTES_DE_ABRIR, Queda.NO_SALIO)
    @Test(timeout = T) fun `sin respuesta, marcarEnviado despues del commit`() = muere(Recorrido.SIN_RESPUESTA, MARCAR, DESPUES_DEL_COMMIT, Queda.INCIERTA)
    @Test(timeout = T) fun `sin respuesta, comprometerYReclamar antes de abrir`() = muere(Recorrido.SIN_RESPUESTA, COMPROMISO, ANTES_DE_ABRIR, Queda.INCIERTA)
    @Test(timeout = T) fun `sin respuesta, comprometerYReclamar despues del commit`() = muere(Recorrido.SIN_RESPUESTA, COMPROMISO, DESPUES_DEL_COMMIT, Queda.PUDO_ENTRAR)
    @Test(timeout = T) fun `sin respuesta, cerrarVuelta 1 antes de abrir`() = muere(Recorrido.SIN_RESPUESTA, CIERRE, ANTES_DE_ABRIR, Queda.PUDO_ENTRAR)
    @Test(timeout = T) fun `sin respuesta, cerrarVuelta 1 despues del commit`() = muere(Recorrido.SIN_RESPUESTA, CIERRE, DESPUES_DEL_COMMIT, Queda.SALIO_SIN_ENTRAR)
    @Test(timeout = T) fun `sin respuesta, reclamarReverso de la vuelta 2 antes de abrir`() = muere(Recorrido.SIN_RESPUESTA, RECLAMO, ANTES_DE_ABRIR, Queda.SALIO_SIN_ENTRAR)
    @Test(timeout = T) fun `sin respuesta, reclamarReverso de la vuelta 2 despues del commit`() = muere(Recorrido.SIN_RESPUESTA, RECLAMO, DESPUES_DEL_COMMIT, Queda.PUDO_ENTRAR_Y_SALIO)
    @Test(timeout = T) fun `sin respuesta, cerrarVuelta 3 antes de abrir`() = muere(Recorrido.SIN_RESPUESTA, CIERRE, ANTES_DE_ABRIR, Queda.PUDO_ENTRAR_Y_SALIO, pasada = 3)
    @Test(timeout = T) fun `sin respuesta, cerrarVuelta 3 despues del commit`() = muere(Recorrido.SIN_RESPUESTA, CIERRE, DESPUES_DEL_COMMIT, Queda.NO_SE_COBRO, pasada = 3)

    /** Lo que el original le hace a Blumon: `$100.00` se aprueba; `$100.40` se calla y su reverso da `RQ_006`, `RQ_006` y `REVERSADA`. */
    private enum class Recorrido(val centavos: Int) { APROBADA(0), SIN_RESPUESTA(40) }

    /** Lo que queda en la copia tras `recuperar()`, según su último guardado (§5). */
    private enum class Queda {
        /** Sin fila ⇒ sin fila. */
        SIN_FILA,

        /** `ANOTADO` ⇒ `NO_SALIO(INTERRUMPIDO)`. */
        NO_SALIO,

        /** `ENVIADO` + `PENDIENTE` ⇒ `NO_SE` + `NINGUNO`, sin reporte, `reversoSalio = false`. */
        INCIERTA,

        /** `ENVIADO` + `RECLAMADO`, sin vuelta cerrada con el cuerpo salido ⇒ `NO_SE` + `NO_CONCLUYENTE` + `pudoEntrar` + `PUDO_ENTRAR`. */
        PUDO_ENTRAR,

        /** Igual, con `reversoSalio = true` porque así lo dejó la última `cerrarVuelta`. */
        PUDO_ENTRAR_Y_SALIO,

        /**
         * Fuera de la tabla de §5: `ENVIADO` + `NO_CONCLUYENTE` tras una vuelta con el cuerpo salido que Blumon contestó `RQ_006`
         * («no entró»). `comoHuerfana` lo deja `NO_SE` + `NO_CONCLUYENTE`, sin `pudoEntrar` y, desde la revisión final B1, con su
         * reporte `PUDO_ENTRAR` («sin confirmar»), como `alPlazo` en vivo.
         */
        SALIO_SIN_ENTRAR,

        /** `APROBADO` ⇒ queda; tras `recoverDelMotor`, `REGISTRADO` con UN `/fast` de llave = folio. */
        APROBADO,

        /** `NO_SE_COBRO` ⇒ igual. */
        NO_SE_COBRO,
    }

    private fun muere(r: Recorrido, op: String, cuando: Compuerta, queda: Queda, pasada: Int = 1) = banco { p1 ->
        val copia = p1.copiarEn(op, cuando, pasada)
        val s = ventaConCaja(p1, r.centavos)
        terminar(p1, s, r)
        assertEquals("el original mandó UNA venta", 1, p1.ventas)
        val aBlumon = p1.blumon.simulador.registro.value.size
        val vueltas = p1.reversos.size

        p1.reabrir(copia, "p2").use { p2 ->
            p2.recuperar()
            val recuperada = p2.fila(s.id)
            afirmar(queda, recuperada)
            if (queda == Queda.APROBADO) assertTrue("el aprobado sin registrar retiene la caja", obligaAlCierre(recuperada!!))

            val registrados = registrarAprobados(p2)

            assertEquals("p2 no le manda nada a Blumon: ni venta, ni reverso", aBlumon, p2.blumon.simulador.registro.value.size)
            assertEquals("ni un byte de reverso del lado emisor", vueltas, p2.reversos.size)
            assertEquals("una sola venta en todo el banco", 1, p2.ventas)
            val f = p2.fila(s.id)
            if (queda == Queda.APROBADO) {
                assertEquals(1, registrados)
                assertEquals(EstadoDelRegistro.REGISTRADO, f!!.registro)
                assertNotNull("con el pago del SERVIDOR", f.servidorPagoId)
                assertEquals("UN POST /fast", 1, p2.postsFast.size)
                assertEquals("con el folio como llave y referencia", listOf(PostFast(VENUE, s.id.valor, s.id.valor)), p2.servidor.postsFast.toList())
            } else {
                assertEquals("sólo un aprobado se registra", 0, registrados)
                assertTrue("ningún /fast", p2.postsFast.isEmpty())
                assertEquals("el registrador no cambia la fila", recuperada, f)
            }
            if (f != null) assertFalse("en su estado final no retiene la caja", obligaAlCierre(f))
        }
    }

    /** El estado de §5, lo que ve la cajera (Task 2) y la propiedad: lo que pudo llegar al banco nunca es «No se cobró» sin reverso salido. */
    private fun afirmar(q: Queda, f: IntentoEntity?) {
        if (q == Queda.SIN_FILA) return assertNull("no aparece fila", f)
        assertNotNull("la fila sigue ahí", f)
        f!!
        val visto = textoDeLaCajera(f, trabajoVivo = false)
        if (f.enviadoEnMs != null && !f.reversoSalio) assertNotEquals("pudo llegar al banco: nunca «No se cobró»", TextoDeLaCajera.NO_SE_COBRO, visto.texto)
        when (q) {
            Queda.SIN_FILA -> Unit
            Queda.NO_SALIO -> {
                assertEquals(EstadoDelIntento.NO_SALIO, f.estado)
                assertEquals(MotivoNoSalio.INTERRUMPIDO, f.motivoNoSalio)
                assertNull("la venta nunca salió desde esta base", f.enviadoEnMs)
                assertEquals("aquí «No se cobró» sí se puede", LoQueVe(TextoDeLaCajera.NO_SE_COBRO, efectivo = true, otraTarjeta = true), visto)
            }
            Queda.INCIERTA -> {
                assertEquals(EstadoDelIntento.NO_SE, f.estado)
                assertEquals(EstadoDelReverso.NINGUNO, f.reverso)
                assertEquals("sin reporte de reverso", EstadoDelReporte.NO_APLICA, f.reporte)
                assertNull(f.resultadoParaReportar)
                assertFalse(f.pudoEntrar)
                assertFalse(f.reversoSalio)
                assertEquals(LoQueVe(TextoDeLaCajera.NO_SE_PUDO_TERMINAR, efectivo = false, otraTarjeta = true), visto)
            }
            Queda.PUDO_ENTRAR, Queda.PUDO_ENTRAR_Y_SALIO -> {
                val salio = q == Queda.PUDO_ENTRAR_Y_SALIO
                assertEquals(EstadoDelIntento.NO_SE, f.estado)
                assertEquals(EstadoDelReverso.NO_CONCLUYENTE, f.reverso)
                assertTrue(f.pudoEntrar)
                assertEquals(ResultadoParaReportar.PUDO_ENTRAR, f.resultadoParaReportar)
                assertNotEquals("con su reporte", EstadoDelReporte.NO_APLICA, f.reporte)
                assertEquals("reversoSalio, como lo dejó la última cerrarVuelta", salio, f.reversoSalio)
                val esperado = if (salio) LoQueVe(TextoDeLaCajera.NO_SE_COBRO, efectivo = true, otraTarjeta = true)
                else LoQueVe(TextoDeLaCajera.NO_SE_PUDO_TERMINAR, efectivo = false, otraTarjeta = true)
                assertEquals(esperado, visto)
            }
            Queda.SALIO_SIN_ENTRAR -> {
                assertEquals(EstadoDelIntento.NO_SE, f.estado)
                assertEquals(EstadoDelReverso.NO_CONCLUYENTE, f.reverso)
                assertFalse("RQ_006 prueba que no entró", f.pudoEntrar)
                // Revisión final B1 (§3): el reverso salió y no hay confirmación: su reporte «sin confirmar» se encola (y la cola lo entrega).
                assertNotEquals("como alPlazo en vivo: con su reporte", EstadoDelReporte.NO_APLICA, f.reporte)
                assertEquals(ResultadoParaReportar.PUDO_ENTRAR, f.resultadoParaReportar)
                assertTrue(f.reversoSalio)
                assertEquals(LoQueVe(TextoDeLaCajera.NO_SE_COBRO, efectivo = true, otraTarjeta = true), visto)
            }
            Queda.APROBADO -> {
                assertEquals(EstadoDelIntento.APROBADO, f.estado)
                assertEquals(EstadoDelRegistro.PENDIENTE, f.registro)
                assertEquals(LoQueVe(TextoDeLaCajera.COBRADO, efectivo = false, otraTarjeta = true), visto)
            }
            Queda.NO_SE_COBRO -> {
                assertEquals(EstadoDelIntento.NO_SE_COBRO, f.estado)
                assertEquals(EstadoDelReverso.CONFIRMADO, f.reverso)
                assertTrue(f.reversoSalio)
                // Revisión final D3 (Task 8 M3): §5 pide entregar su reporte CONFIRMADO.
                assertEquals(ResultadoParaReportar.CONFIRMADO, f.resultadoParaReportar)
                assertNotEquals(EstadoDelReporte.NO_APLICA, f.reporte)
                assertEquals(LoQueVe(TextoDeLaCajera.NO_SE_COBRO, efectivo = true, otraTarjeta = true), visto)
            }
        }
    }

    /** El original termina su venta: aprobada, o callada con sus tres vueltas hasta `NO_SE_COBRO`. */
    private fun terminar(b: BancoSobreLaBase, s: SolicitudDeVenta, r: Recorrido) {
        val cobro = b.cobrar(s)
        if (r == Recorrido.APROBADA) {
            assertTrue(b.esperar(cobro).last() is EventoDeCobro.Aprobado)
            return
        }
        val t0 = b.reloj.ahora()
        b.bombearHasta("la venta llegó a Blumon") { b.ventas == 1 }
        b.reloj.avanzar(15_000) // sin respuesta a los 15 s: compromiso y vuelta 1
        while (b.fila(s.id)?.estado != EstadoDelIntento.NO_SE_COBRO) {
            assertTrue("el reverso terminó antes del techo", b.reloj.ahora() < t0 + 45_000)
            b.bombearDurante(50)
            b.reloj.avanzar(250)
        }
        b.bombearHasta("el cobro terminó") { cobro.isCompleted }
        assertEquals("tres vueltas en el original", 3, b.blumon.simulador.pedidas(REVERSO, s.id).size)
    }

    private companion object {
        const val T = 60_000L
        const val DOS_SEGUNDOS = 2_000L
        const val ANOTAR = "anotar"
        const val MARCAR = "marcarEnviado"
        const val APROBACION = "guardarAprobacion"
        const val COMPROMISO = "comprometerYReclamar"
        const val RECLAMO = "reclamarReverso"
        const val CIERRE = "cerrarVuelta"
    }
}

// ───────────── Lo que comparte con `MuerteConChipTest` ─────────────

private const val VENUE = "venue-1"

/** Una venta con su Caja sin turno, para que el registrador tenga el contexto del `/fast` (como `RegistroPorFolioTest`). */
internal fun ventaConCaja(b: BancoSobreLaBase, centavos: Int): SolicitudDeVenta {
    val id = AttemptId.nuevo()
    val importe = 10_000L + centavos
    val contexto = Gson().toJson(
        PaymentContext.FastPayment(
            venueId = VENUE, staffId = "staff-prueba", amount = BigDecimal(importe).movePointLeft(2),
            merchantAccountId = "cuenta-prueba", deviceSerialNumber = "serie-prueba", idempotencyKey = id.valor,
            shiftMembership = "NO_SHIFT_SYSTEM",
        ),
    )
    val caja = CajaDelFolio("NO_SHIFT_SYSTEM", null, null, null, contexto)
    return SolicitudDeVenta(id, VENUE, importe, Origen.VINCULADO_AL_POS, tocadoEn = b.reloj.ahora(), caja = caja)
}

/** `recoverDelMotor` de ESTE proceso, con los dos registradores REALES contra el SERVIDOR simulado y el reloj de pared del banco. */
internal fun registrarAprobados(b: BancoSobreLaBase): Int {
    val api = Retrofit.Builder().baseUrl(b.urlDelServidor + "api/v1/").addConverterFactory(GsonConverterFactory.create()).build()
        .create(PaymentApiService::class.java)
    val recuperacion = LedgerApprovalRecovery(
        b.db.paymentAttemptDao(), FastPaymentRecorder(api), OrderPaymentRecorder(api), puedeRegistrar = { true },
        libretaDelMotor = { b.libreta }, daoDelMotor = { b.db.libretaDao() }, relojDePared = { b.reloj.pared().toEpochMilli() },
    )
    return runBlocking { recuperacion.recoverDelMotor(VENUE, b.reloj.pared().toEpochMilli()) }
}
