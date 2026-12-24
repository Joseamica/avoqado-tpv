package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CajaDelFolio
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.avoqado.cobropropio.libreta.Compuerta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.EvidenciaDelServidor
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.libreta.LibretaDao
import com.avoqado.cobropropio.libreta.obligaAlCierre
import com.avoqado.cobropropio.simulador.ServidorSimuladoDispatcher.PostFast
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.features.cobropropio.RegistradorDelMotor
import com.jaac.avoqado_tpv.features.cobropropio.RegistroDelFolio
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery
import com.jaac.avoqado_tpv.features.payment.data.repository.FastPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordPaymentUseCase
import com.jaac.avoqado_tpv.features.payments.domain.models.ResultadoLigaRecibo
import com.jaac.avoqado_tpv.features.shift.data.repository.ConsultaDelCierreDeCaja
import com.jaac.avoqado_tpv.features.shift.domain.LocalShiftObligation
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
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
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit.MILLISECONDS
import kotlin.concurrent.thread

/**
 * Task 7 (§8.2): el aprobado del motor se registra en `/fast` UNA vez, con su folio como llave de idempotencia y como
 * `referenceNumber`, aunque el proceso muera entre el 2xx y `REGISTRADO`. El `FastPaymentRecorder` es el REAL, contra el SERVIDOR
 * simulado del banco (idempotente por llave). La tarjeta sale de la fila (`tarjetaDelAprobado`); estas pruebas nunca la afirman.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class RegistroPorFolioTest {

    @get:Rule val carpeta = TemporaryFolder()

    private fun banco(bloque: (BancoSobreLaBase) -> Unit) = BancoSobreLaBase(carpeta.newFolder()).use(bloque)

    @Test(timeout = T) fun `un aprobado se registra una vez con su folio y suelta la caja`() = banco { b ->
        val folio = ventaAprobada(b)
        assertTrue("antes de registrar, el aprobado obliga al cierre", obligaAlCierre(b.fila(folio)!!))

        assertEquals(1, registrar(b))

        val f = b.fila(folio)!!
        assertEquals(EstadoDelRegistro.REGISTRADO, f.registro)
        assertNotNull("guarda el pago del SERVIDOR", f.servidorPagoId)
        assertFalse("registrado, ya no detiene el cierre de caja", obligaAlCierre(f))
        assertEquals("un solo POST /fast", 1, b.postsFast.size)
        assertEquals("con el folio como llave y como referencia", listOf(PostFast(VENUE, folio.valor, folio.valor)), b.servidor.postsFast.toList())

        assertEquals("otra pasada no lo vuelve a mandar", 0, registrar(b))
        assertEquals(1, b.postsFast.size)
    }

    @Test(timeout = T) fun `muere entre el 2xx y REGISTRADO`() = banco { p1 ->
        val folio = ventaAprobada(p1)
        val copia = p1.copiarEn("marcarRegistrado", Compuerta.ANTES_DE_ABRIR)
        val primera = pared(p1)
        assertEquals(1, registrar(p1, ahora = primera))
        assertTrue("la compuerta hizo la copia", copia.exists())
        assertEquals("el primer POST salió y el SERVIDOR contestó 2xx", 1, p1.postsFast.size)

        p1.reabrir(copia, "p2").use { p2 ->
            val antes = p2.fila(folio)!!
            assertEquals("en la copia el folio sigue PENDIENTE", EstadoDelRegistro.PENDIENTE, antes.registro)
            val arriendo = antes.registroArriendoHastaMs!!
            assertEquals("el arriendo es la pausa de Blumon (5 min)", primera + LedgerApprovalRecovery.pausaBlumon(0), arriendo)

            // 1. Inmediato: el arriendo sigue vigente, CERO POST nuevos.
            assertEquals(0, registrar(p2))
            assertEquals(1, p2.postsFast.size)

            // 2. El reloj de pared pasa el arriendo; 3. la siguiente pasada manda el segundo POST, con la MISMA llave.
            p2.reloj.avanzar(arriendo - pared(p2) + 1)
            assertEquals(1, registrar(p2))

            assertEquals(2, p2.postsFast.size)
            assertEquals("los dos con el folio como llave y referencia", List(2) { PostFast(VENUE, folio.valor, folio.valor) }, p2.servidor.postsFast.toList())
            assertEquals("el SERVIDOR guarda UN solo pago", 1, p2.servidor.pagosFast)
            val f = p2.fila(folio)!!
            assertEquals(EstadoDelRegistro.REGISTRADO, f.registro)
            assertEquals("con el pago que ya tenía el SERVIDOR", "pago-sim-1", f.servidorPagoId)
            assertEquals("dos tomas del registro", 2, f.registroIntentos)
        }
    }

    @Test(timeout = T) fun `dos sucursales no se mezclan`() = banco { b ->
        val deA = insertarAprobado(b, "venue-A", EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val deB = insertarAprobado(b, "venue-B", EstadoDelRegistro.PENDIENTE, creadoEnMs = 2)

        assertEquals(1, registrar(b, "venue-A"))

        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(deA)?.registro)
        val otra = b.fila(deB)!!
        assertEquals("la de B ni se toca", EstadoDelRegistro.PENDIENTE, otra.registro)
        assertEquals(0, otra.registroIntentos)
        assertNull(otra.registroArriendoHastaMs)
        assertEquals(listOf(PostFast("venue-A", deA.valor, deA.valor)), b.servidor.postsFast.toList())
    }

    @Test(timeout = T) fun `los heredados no ocupan el lote`() = banco { b ->
        // 30 aprobados de antes de la 48 (registro NULL), más viejos que el PENDIENTE: el lote es de 25.
        val heredados = (1..30).map { insertarAprobado(b, VENUE, registro = null, creadoEnMs = it.toLong()) }
        val pendiente = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 100)

        assertEquals("el PENDIENTE entra en la primera pasada", 1, registrar(b))

        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(pendiente)?.registro)
        for (h in heredados) {
            val f = b.fila(h)!!
            assertNull("un heredado nunca es candidato", f.registro)
            assertEquals(0, f.registroIntentos)
        }
        assertEquals(1, b.postsFast.size)
    }

    @Test(timeout = T) fun `sin sesion o sin red no gasta intentos`() = banco { b ->
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)

        assertEquals(0, registrar(b, sesion = { false }))

        val f = b.fila(folio)!!
        assertEquals(EstadoDelRegistro.PENDIENTE, f.registro)
        assertEquals("no se gastó ningún intento", 0, f.registroIntentos)
        assertNull("ni se tomó el arriendo", f.registroArriendoHastaMs)
        assertEquals(0, b.postsFast.size)

        // A media pasada: se va la sesión después del primer POST y el segundo folio espera intacto.
        val segundo = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 2)
        assertEquals(1, registrar(b, sesion = { b.postsFast.isEmpty() }))
        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(folio)?.registro)
        val espera = b.fila(segundo)!!
        assertEquals(EstadoDelRegistro.PENDIENTE, espera.registro)
        assertEquals(0, espera.registroIntentos)
        assertEquals(1, b.postsFast.size)
    }

    @Test(timeout = T) fun `con el motor apagado tambien registra`() = banco { b ->
        // La libreta de producción (`Libreta.sobre`) sin ningún MotorDeCobro dueño, como en un arranque sin la bandera del motor.
        val sinMotor = Libreta.sobre(b.db, b.db.libretaDao())
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)

        assertEquals(1, registrar(b, libreta = sinMotor))

        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(folio)?.registro)
        assertEquals(listOf(PostFast(VENUE, folio.valor, folio.valor)), b.servidor.postsFast.toList())
    }

    @Test fun `la pausa es 5, 5, 8, 16, 32, 32 min`() {
        assertEquals(listOf(5L, 5, 8, 16, 32, 32).map { it * 60_000L }, (0..5).map { LedgerApprovalRecovery.pausaBlumon(it) })
        assertEquals("nunca pasa de 32 min ni se abandona", 32 * 60_000L, LedgerApprovalRecovery.pausaBlumon(40))
    }

    /** Arreglo r2 (B.5): un importe cuyos centavos no caben en el `Int` que manda `/fast` no entra al motor (nada sale al banco). */
    @Test fun `un importe que no cabe en lo que manda fast no entra al motor`() {
        fun venta(pesos: String): SolicitudDeVenta {
            val id = AttemptId.nuevo()
            val json = Gson().toJson(PaymentContext.FastPayment(
                venueId = VENUE, staffId = "staff-prueba", amount = BigDecimal(pesos), merchantAccountId = "cuenta-prueba",
                deviceSerialNumber = "serie-prueba", idempotencyKey = id.valor, shiftMembership = "NO_SHIFT_SYSTEM",
            ))
            val centavos = BigDecimal(pesos).movePointRight(2).longValueExact()
            return SolicitudDeVenta(id, VENUE, centavos, Origen.LOCAL_SIN_SOLICITUD, tocadoEn = 0, caja = CajaDelFolio("NO_SHIFT_SYSTEM", null, null, null, json))
        }
        assertTrue("el tope de Int en centavos sí cabe", LedgerApprovalRecovery.seRegistraraSolaDelMotor(venta("21474836.47")))
        assertFalse("un centavo más ya no", LedgerApprovalRecovery.seRegistraraSolaDelMotor(venta("21474836.48")))
        assertFalse("22 millones de pesos", LedgerApprovalRecovery.seRegistraraSolaDelMotor(venta("22000000.00")))
    }

    @Test(timeout = T) fun `registrarYa devuelve el recibo`() = banco { b ->
        val registrador = RegistradorDelMotor(b.libreta, recuperacion(b))

        val conRecibo = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val r1 = runBlocking { registrador.registrarYa(conRecibo) }
        assertNotNull("con el SERVIDOR contestando, llega en su tope", r1)
        assertEquals("el recibo del SERVIDOR viaja a la pantalla", urlDel(b, conRecibo), r1!!.recibo?.receiptUrl)
        assertEquals(b.fila(conRecibo)?.servidorPagoId, r1.paymentId)
        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(conRecibo)?.registro)

        b.servidor.reciboDelFast = null
        val sinRecibo = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 2)
        val r2 = runBlocking { registrador.registrarYa(sinRecibo) }
        assertEquals("sin recibo, la URL va vacía (la pantalla la ignora)", "", r2?.recibo?.receiptUrl)
        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(sinRecibo)?.registro)

        val r3 = runBlocking { registrador.registrarYa(conRecibo) }
        assertEquals("ya registrado contesta de la fila", r1.paymentId, r3?.paymentId)
        assertEquals("con su recibo (arreglo r4)", r1.recibo, r3?.recibo)
        assertEquals("sin otro POST", 2, b.postsFast.size)
    }

    // ── Task 16: rutas A1, A4, A6 y B4 ──

    /** A1: el motor no la cerró `APROBADO`, pero el SERVIDOR dijo que hay pago (sin su id): se registra con el mismo POST por folio. */
    @Test(timeout = T) fun `la venta con evidencia del SERVIDOR sin pago se registra por su folio`() = banco { b ->
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1) {
            it.copy(estado = EstadoDelIntento.NO_SE, operationNumber = null, autorizacion = null, servidorEvidencia = EvidenciaDelServidor.APROBADO)
        }

        assertEquals(1, registrar(b))

        val f = b.fila(folio)!!
        assertEquals(EstadoDelRegistro.REGISTRADO, f.registro)
        assertEquals("el estado del motor no cambia", EstadoDelIntento.NO_SE, f.estado)
        assertEquals(listOf(PostFast(VENUE, folio.valor, folio.valor)), b.servidor.postsFast.toList())
        assertEquals("repetirlo no crea otro POST", 0, registrar(b, ahora = pared(b) + HORA))
        assertEquals(1, b.postsFast.size)
    }

    /** Revisión final A2: un contexto que el registrador no acepta ya no se atora: cuenta el intento y reintenta tras su pausa, sin POST. */
    @Test(timeout = T) fun `un contexto invalido no se atora y reintenta tras su pausa sin POST`() = banco { b ->
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1) {
            it.copy(contextoJson = contexto(AttemptId(it.attemptId), "otra-sucursal"))
        }

        val primera = pared(b)
        assertEquals(0, registrar(b))
        val f = b.fila(folio)!!
        assertEquals("la pausa de siempre, no un arriendo eterno", primera + LedgerApprovalRecovery.pausaBlumon(0), f.registroArriendoHastaMs)
        assertEquals(1, f.registroIntentos)

        assertEquals(0, registrar(b, ahora = pared(b) + HORA))
        assertEquals("vencida la pausa, vuelve a ser candidato", 2, b.fila(folio)!!.registroIntentos)
        assertEquals(EstadoDelRegistro.PENDIENTE, b.fila(folio)!!.registro)
        assertEquals(0, b.postsFast.size)
    }

    /** Revisión final A2: un 4xx definitivo nunca atora el folio: sigue con su pausa y el primer 2xx lo registra. */
    @Test(timeout = T) fun `seis 422 no atoran el folio y el 2xx siguiente lo registra`() = banco { b ->
        b.servidor.codigoDelFast = 422
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        repeat(6) { n -> assertEquals(0, registrar(b, ahora = pared(b) + n * HORA)) }
        assertEquals("los seis salieron", 6, b.servidor.postsFast.count { it.llave == folio.valor })
        assertTrue("el arriendo siempre vence", b.fila(folio)!!.registroArriendoHastaMs!! < pared(b) + 6 * HORA)

        b.servidor.codigoDelFast = null
        assertEquals(1, registrar(b, ahora = pared(b) + 6 * HORA))
        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(folio)!!.registro)
        assertEquals(7, b.servidor.postsFast.count { it.llave == folio.valor })
    }

    /** Revisión final A3: una fila que Room no puede leer (un valor de enum desconocido) no tumba el lote: las sanas se registran. */
    @Test(timeout = T) fun `una fila ilegible entre dos sanas no detiene a las sanas`() = banco { b ->
        val primera = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val ilegible = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 2)
        val tercera = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 3)
        b.db.openHelper.writableDatabase.execSQL("UPDATE intentos SET marca = 'MARCA_DESCONOCIDA' WHERE attemptId = ?", arrayOf(ilegible.valor))

        assertEquals(2, registrar(b))

        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(primera)?.registro)
        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(tercera)?.registro)
        assertEquals(listOf(primera.valor, tercera.valor), b.servidor.postsFast.map { it.llave })
    }

    /** Revisión final A4: el arriendo de cada folio sale del reloj al tomarlo, no de la hora con que empezó la pasada. */
    @Test(timeout = T) fun `el arriendo de cada folio cuenta desde que se toma`() = banco { b ->
        b.servidor.codigoDelFast = 503
        val uno = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val dos = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 2)
        val inicio = pared(b)
        var reloj = inicio
        val avanza = { reloj.also { reloj += 10 * MINUTO } } // cada folio tarda 10 min (red lenta)

        assertEquals(0, runBlocking { recuperacion(b, reloj = avanza).recoverDelMotor(VENUE, inicio) })

        val pausa = LedgerApprovalRecovery.pausaBlumon(0)
        assertEquals(inicio + pausa, b.fila(uno)!!.registroArriendoHastaMs)
        assertEquals("desde que se tomó el segundo", inicio + 10 * MINUTO + pausa, b.fila(dos)!!.registroArriendoHastaMs)
    }

    /**
     * A6 (arreglo r5: lo dice la pasada): sin libreta, la pasada no registra y avisa «sin respuesta» (la Caja nunca dice «se
     * registra solo»); sin candidatos legibles, la pasada regresa 0 sin lanzar y también lo avisa.
     */
    @Test(timeout = T) fun `sin libreta o sin candidatos legibles es sin respuesta`() = banco { b ->
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val sinLibreta = LedgerApprovalRecovery(
            b.db.paymentAttemptDao(), FastPaymentRecorder(api(b)), mockk(), libretaDelMotor = { null }, daoDelMotor = { b.db.libretaDao() },
        )
        var avisos = 0
        assertEquals(0, runBlocking { sinLibreta.recoverDelMotor(VENUE, pared(b), listOf(folio.valor)) { avisos++ } })
        assertEquals("sin libreta: sin respuesta", 1, avisos)

        val sinDao = LedgerApprovalRecovery(
            b.db.paymentAttemptDao(), FastPaymentRecorder(api(b)), mockk(), libretaDelMotor = { b.libreta },
            daoDelMotor = { throw IllegalStateException("la base no contestó") },
        )
        assertEquals(0, runBlocking { sinDao.recoverDelMotor(VENUE, pared(b), listOf(folio.valor)) { avisos++ } })
        assertEquals("la pasada cortada: sin respuesta", 2, avisos)
        assertEquals(0, b.servidor.postsFast.size)
        val caja = ConsultaDelCierreDeCaja(mockk(), mockk(), dagger.Lazy { mockk<SocketManager>() }, dagger.Lazy { sinLibreta })
        assertTrue("la Caja: «sin respuesta»", runBlocking { caja.preguntar(VENUE, delMotor(listOf(folio))) })
    }

    /** B4: sin sesión, `registrarYa` no toma el arriendo (no gasta un intento) ni manda nada. */
    @Test(timeout = T) fun `registrarYa sin sesion no gasta intentos`() = banco { b ->
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        assertNull(runBlocking { RegistradorDelMotor(b.libreta, recuperacion(b, sesion = { false })).registrarYa(folio) })
        val f = b.fila(folio)!!
        assertEquals(0, f.registroIntentos)
        assertNull(f.registroArriendoHastaMs)
        assertEquals(0, b.postsFast.size)
    }

    /**
     * B4 · r4 · b (R4.1): el tope vence DESPUÉS del commit de `REGISTRADO` (con su recibo) y antes de que el registro regrese: la
     * pantalla recibe el recibo (el QR) de la fila, no «quedó en cola». Tarda su tope más la lectura, nunca más.
     */
    @Test(timeout = T) fun `el tope que vence tras REGISTRADO entrega el recibo`() = banco { b ->
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val recibo = PaymentReceipt("cpagodelaprueba0000000001", "https://recibos.ejemplo/r/tarde", "llave", BigDecimal.ONE, BigDecimal.ZERO)
        val lenta = mockk<LedgerApprovalRecovery>()
        coEvery { lenta.registrarFolio(any(), folio, any()) } coAnswers {
            assertTrue(b.libreta.marcarRegistrado(folio, recibo.paymentId, Gson().toJson(recibo))) // el commit
            delay(T) // …y el registro no regresa antes del tope
            RegistroDelFolio(recibo.paymentId, recibo)
        }
        val t0 = System.nanoTime()
        val r = runBlocking { RegistradorDelMotor(b.libreta, lenta, 2_000).registrarYa(folio) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(recibo, r?.recibo)
        assertTrue("esperó $ms ms con un tope de 2 s", ms < 2_000 + RegistradorDelMotor.TOPE_DE_LA_LECTURA_MS + 400)
    }

    /**
     * r4 · b (R4.1): el registro de esta llamada no registró (el arriendo era de otro proceso) y ese otro hace el commit de `REGISTRADO`
     * antes de la lectura final: la pantalla igual trae el recibo de la fila, sin esperar el tope.
     */
    @Test(timeout = T) fun `el commit de otro antes de la lectura final entrega el recibo`() = banco { b ->
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val recibo = PaymentReceipt("cpagodelaprueba0000000002", "https://recibos.ejemplo/r/otro", "llave2", BigDecimal.ONE, BigDecimal.ZERO)
        val sinArriendo = mockk<LedgerApprovalRecovery>()
        coEvery { sinArriendo.registrarFolio(any(), folio, any()) } coAnswers {
            assertTrue(b.libreta.marcarRegistrado(folio, recibo.paymentId, Gson().toJson(recibo))) // el commit del otro proceso
            null
        }
        val r = runBlocking { RegistradorDelMotor(b.libreta, sinArriendo).registrarYa(folio) }
        assertEquals(recibo.paymentId, r?.paymentId)
        assertEquals(recibo, r?.recibo)
    }

    // ── Arreglo r2 (B.1): UN registro en vuelo por folio en el proceso; quien llega después se une a él ──

    /**
     * 1 · Dos ventas: la pasada (la vuelta periódica) toma el folio de la SEGUNDA antes que su pantalla. La pantalla se une al registro
     * en vuelo y trae su recibo (el QR); un solo POST para ese folio.
     */
    @Test(timeout = T) fun `la pasada toma el folio de la segunda venta y la pantalla igual trae su recibo`() = banco { b ->
        val rec = recuperacion(b)
        val registrador = RegistradorDelMotor(b.libreta, rec)
        val uno = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val primera = runBlocking { registrador.registrarYa(uno) }
        assertEquals("la primera venta trae SU recibo", urlDel(b, uno), primera?.recibo?.receiptUrl)
        val dos = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 2)
        val (enVuelo, soltar) = detenerElFast(b, dos)

        val pasada = thread { runBlocking { rec.recoverDelMotor(VENUE, pared(b)) } }
        assertTrue("la pasada tomó el folio de la segunda y su POST está en el SERVIDOR", enVuelo.await(T, MILLISECONDS))
        val r = unirseYSoltar(soltar) { registrador.registrarYa(dos) }
        pasada.join()

        assertEquals("la pantalla trae el recibo del registro que empezó la pasada: el de la SEGUNDA venta", urlDel(b, dos), r?.recibo?.receiptUrl)
        assertEquals("y es el pago de la SEGUNDA venta", b.fila(dos)?.servidorPagoId, r?.recibo?.paymentId)
        assertNotEquals("no el de la primera", b.fila(uno)?.servidorPagoId, r?.recibo?.paymentId)
        assertNotEquals("ni su recibo (r4 · c, R4.7)", urlDel(b, uno), r?.recibo?.receiptUrl)
        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(dos)?.registro)
        assertEquals("un solo POST para la segunda", 1, b.servidor.postsFast.count { it.llave == dos.valor })
    }

    /** 2 · El tope de `registrarYa` vence con el POST todavía en vuelo: null (aviso ámbar), pero el POST NO se cancela y la fila queda REGISTRADO. */
    @Test(timeout = T) fun `el tope de registrarYa no cancela el POST en vuelo`() = banco { b ->
        val rec = recuperacion(b)
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val (enVuelo, soltar) = detenerElFast(b, folio)

        assertNull("vence su tope: «quedó en cola»", runBlocking { RegistradorDelMotor(b.libreta, rec, tope = 1_000).registrarYa(folio) })
        assertTrue(enVuelo.await(T, MILLISECONDS))
        soltar.countDown()

        hastaQue("el registro siguió y terminó") { b.fila(folio)?.registro == EstadoDelRegistro.REGISTRADO }
        assertEquals("un solo POST", 1, b.servidor.postsFast.count { it.llave == folio.valor })
    }

    /**
     * 3 · Cerrar caja: el registro tarda 6 s y el cierre espera 5 s y dice «sin respuesta». El registro termina (REGISTRADO, un POST) y otra
     * pregunta en seguida no manda otro POST. Por el constructor de Hilt de la Caja (su `recoverDelMotor` de producción).
     */
    @Test(timeout = T) fun `el tope del cierre de caja no cancela el registro`() = banco { b ->
        val rec = recuperacion(b)
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        b.servidor.alRecibirFast = { if (it == folio.valor) Thread.sleep(6_000) }
        val caja = ConsultaDelCierreDeCaja(mockk(), mockk(), dagger.Lazy { mockk<SocketManager>() }, dagger.Lazy { rec })
        val pendientes = listOf(LocalShiftObligation(ConsultaDelCierreDeCaja.OBLIGACION_DEL_MOTOR, folio.valor, 1, "NO_SHIFT_SYSTEM", null))

        val t0 = System.nanoTime()
        assertTrue("a los 5 s, «sin respuesta»", runBlocking { caja.preguntar(VENUE, pendientes) })
        assertTrue("sólo espera su tope", (System.nanoTime() - t0) / 1_000_000 < ConsultaDelCierreDeCaja.TOPE_MS + 900)
        runBlocking { caja.preguntar(VENUE, pendientes) }

        hastaQue("el registro siguió y terminó") { b.fila(folio)?.registro == EstadoDelRegistro.REGISTRADO }
        assertEquals("un solo POST, también con la segunda pregunta", 1, b.servidor.postsFast.count { it.llave == folio.valor })
    }

    /**
     * Arreglo r3 (B2.2) · La lectura de candidatos del cierre no contesta (Room, síncrona: aquí 6 s). El cierre regresa a sus 5 s (reloj
     * virtual) con «sin respuesta», sin esperar esa lectura; la pasada sigue sola en el alcance del proceso y termina el registro.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test(timeout = T) fun `el tope del cierre corta la espera aunque la lectura de candidatos no conteste`() = banco { b ->
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val soltarLectura = CountDownLatch(1)
        val rec = recuperacion(b, dao = alLeerCandidatos(b) { soltarLectura.await(6_000, MILLISECONDS) })
        val caja = ConsultaDelCierreDeCaja(mockk(), mockk(), dagger.Lazy { mockk<SocketManager>() }, dagger.Lazy { rec })
        val pendientes = listOf(LocalShiftObligation(ConsultaDelCierreDeCaja.OBLIGACION_DEL_MOTOR, folio.valor, 1, "NO_SHIFT_SYSTEM", null))

        var dijo = false
        var aLos = 0L
        val t0 = System.nanoTime()
        runTest { dijo = caja.preguntar(VENUE, pendientes); aLos = currentTime }
        val ms = (System.nanoTime() - t0) / 1_000_000
        soltarLectura.countDown()

        assertTrue("«sin respuesta»", dijo)
        assertEquals("regresó en su tope", ConsultaDelCierreDeCaja.TOPE_MS, aLos)
        assertTrue("sin esperar la lectura colgada: $ms ms de pared", ms < 3_000)
        hastaQue("la pasada siguió sola y registró") { b.fila(folio)?.registro == EstadoDelRegistro.REGISTRADO }
        assertEquals("un solo POST", 1, b.servidor.postsFast.count { it.llave == folio.valor })
    }

    /** 4 · Dos que piden el mismo folio a la vez: un POST y los dos reciben el mismo resultado. */
    @Test(timeout = T) fun `dos a la vez por el mismo folio hacen un POST y reciben lo mismo`() = banco { b ->
        val rec = recuperacion(b)
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val (enVuelo, soltar) = detenerElFast(b, folio)

        val (a, c) = runBlocking {
            val primero = async(start = CoroutineStart.UNDISPATCHED) { rec.registrarFolio(b.libreta, folio, pared(b)) }
            assertTrue(enVuelo.await(T, MILLISECONDS))
            val segundo = async(start = CoroutineStart.UNDISPATCHED) { rec.registrarFolio(b.libreta, folio, pared(b)) } // ya se unió
            soltar.countDown()
            primero.await() to segundo.await()
        }

        assertEquals(urlDel(b, folio), a?.recibo?.receiptUrl)
        assertEquals(b.fila(folio)?.servidorPagoId, a?.recibo?.paymentId)
        assertEquals("el mismo resultado para los dos", a, c)
        assertEquals("un solo POST", 1, b.servidor.postsFast.count { it.llave == folio.valor })
    }

    /**
     * Arreglo r3 (B2.3) · r4 · g (R4.6): dos pasadas (la vuelta y la Caja) eligen el mismo folio pendiente antes de que alguna tome el
     * arriendo. Arreglo r5 (R5.8): el POST se suelta justo cuando una pasada se UNE al registro de la otra (la compuerta de prueba
     * `alUnirse`). Un solo POST, un solo registro (5 preguntas por la sesión: 2 al empezar, 2 por folio y la del registro; ninguna
     * sexta) y sólo la pasada que lo arrancó lo cuenta (1 y 0).
     */
    @Test(timeout = T) fun `dos pasadas con el mismo folio cuentan 1 y 0`() = banco { b ->
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val lasDosLeyeron = CyclicBarrier(2)
        val preguntas = AtomicInteger()
        val seUnio = CountDownLatch(1)
        val rec = recuperacion(
            b, sesion = { preguntas.incrementAndGet(); true },
            dao = alLeerCandidatos(b) { lasDosLeyeron.await(T, MILLISECONDS) },
            alUnirse = { if (it == folio.valor) seUnio.countDown() },
        )
        val (enVuelo, soltar) = detenerElFast(b, folio)

        val cuentas = CopyOnWriteArrayList<Int>()
        val pasadas = List(2) { thread { cuentas += runBlocking { rec.recoverDelMotor(VENUE, pared(b)) } } }
        assertTrue(enVuelo.await(T, MILLISECONDS))
        assertTrue("una pasada se unió al registro de la otra", seUnio.await(T, MILLISECONDS))
        soltar.countDown()
        pasadas.forEach { it.join() }

        assertEquals("la segunda se unió: un solo registro", 5, preguntas.get())
        assertEquals("sólo una cuenta el registro", listOf(0, 1), cuentas.sorted())
        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(folio)?.registro)
        assertEquals("un solo POST", 1, b.servidor.postsFast.count { it.llave == folio.valor })
    }

    /** 5 · Un registro que lanza, o que falla (no 2xx), no deja nada en vuelo: el siguiente arranca otro (tras la pausa, si tomó el arriendo). */
    @Test(timeout = T) fun `un registro que lanza o falla no queda en vuelo`() = banco { b ->
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        var preguntas = 0
        val rec = recuperacion(b, sesion = { if (preguntas++ == 0) throw IllegalStateException("prueba") else true })

        assertNull("lanzó", runBlocking { rec.registrarFolio(b.libreta, folio, pared(b)) })
        assertNull("sin arriendo", b.fila(folio)!!.registroArriendoHastaMs)
        b.servidor.codigoDelFast = 503
        assertNull("otro registro, que falla", runBlocking { rec.registrarFolio(b.libreta, folio, pared(b)) })
        assertEquals(PRIMERA_TOMA, b.servidor.postsFast.count { it.llave == folio.valor })

        b.servidor.codigoDelFast = null
        val r = runBlocking { rec.registrarFolio(b.libreta, folio, pared(b) + HORA) }
        assertEquals("vencida la pausa, otro registro que sí entra", urlDel(b, folio), r?.recibo?.receiptUrl)
        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(folio)?.registro)
        assertEquals(PRIMERA_TOMA + 1, b.servidor.postsFast.count { it.llave == folio.valor })
    }

    // ── Arreglo r4: un registro que YA terminó contesta de su fila a quien llega tarde ──

    /** a · La pasada registra el folio completo (2xx, REGISTRADO) y DESPUÉS la pantalla pide el suyo: trae el recibo, sin otro POST. */
    @Test(timeout = T) fun `la pasada termina antes que la pantalla y la pantalla igual trae su recibo`() = banco { b ->
        val rec = recuperacion(b)
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        assertEquals(1, runBlocking { rec.recoverDelMotor(VENUE, pared(b)) })
        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(folio)?.registro)

        val r = runBlocking { RegistradorDelMotor(b.libreta, rec).registrarYa(folio) }

        assertEquals("el recibo del registro que ya terminó", urlDel(b, folio), r?.recibo?.receiptUrl)
        assertEquals(b.fila(folio)?.servidorPagoId, r?.paymentId)
        assertEquals("un solo POST", 1, b.servidor.postsFast.count { it.llave == folio.valor })
    }

    // ── Arreglo r3 (B1): la pantalla no pierde el recibo de un registro que termina mientras ella llega ──

    /**
     * B1 orden 1 · ANTES de que la pantalla se una, la pasada registra el folio completo y sale de los registros en vuelo. La pantalla
     * igual trae su recibo (de la fila); un POST. La compuerta es la llamada de la pantalla a `registrarFolio`.
     */
    @Test(timeout = T) fun `B1 orden 1 el registro termina y sale antes de que la pantalla se una`() = banco { b ->
        val rec = spyk(recuperacion(b))
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val antesDeUnirse = CountDownLatch(1)
        val pasadaTermino = CountDownLatch(1)
        val primera = AtomicBoolean(true)
        coEvery { rec.registrarFolio(any(), folio, any()) } coAnswers {
            if (primera.compareAndSet(true, false)) {
                antesDeUnirse.countDown()
                check(pasadaTermino.await(T, MILLISECONDS))
            }
            callOriginal()
        }

        var r: RegistroDelFolio? = null
        val pantalla = thread { r = runBlocking { RegistradorDelMotor(b.libreta, rec).registrarYa(folio) } }
        assertTrue("la pantalla está por unirse", antesDeUnirse.await(T, MILLISECONDS))
        runBlocking { rec.recoverDelMotor(VENUE, pared(b)) }
        assertEquals("la pasada ya registró el folio", EstadoDelRegistro.REGISTRADO, b.fila(folio)?.registro)
        pasadaTermino.countDown()
        pantalla.join()

        assertEquals("la pantalla trae el recibo", urlDel(b, folio), r?.recibo?.receiptUrl)
        assertEquals(b.fila(folio)?.servidorPagoId, r?.recibo?.paymentId)
        assertEquals("un solo POST", 1, b.servidor.postsFast.count { it.llave == folio.valor })
    }

    /**
     * B1 orden 2 · r4 · b (R4.1): la fila ya es `REGISTRADO` con su recibo (la pasada pasó el commit de `marcarRegistrado`) y el registro
     * sigue en vuelo. La pantalla se une y trae su recibo; un POST.
     */
    @Test(timeout = T) fun `B1 orden 2 la fila ya es REGISTRADO y el registro sigue en vuelo`() = banco { b ->
        val rec = recuperacion(b)
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val enLaCompuerta = CountDownLatch(1)
        val soltar = CountDownLatch(1)
        b.enCompuerta = { cuando, op ->
            if (op == "marcarRegistrado" && cuando == Compuerta.DESPUES_DEL_COMMIT) { enLaCompuerta.countDown(); soltar.await(T, MILLISECONDS) }
        }

        val pasada = thread { runBlocking { rec.recoverDelMotor(VENUE, pared(b)) } }
        assertTrue(enLaCompuerta.await(T, MILLISECONDS))
        assertEquals("la fila ya es REGISTRADO", EstadoDelRegistro.REGISTRADO, b.fila(folio)?.registro)
        val r = unirseYSoltar(soltar) { RegistradorDelMotor(b.libreta, rec).registrarYa(folio) }
        pasada.join()

        assertEquals("la pantalla trae el recibo", urlDel(b, folio), r?.recibo?.receiptUrl)
        assertEquals(b.fila(folio)?.servidorPagoId, r?.recibo?.paymentId)
        assertEquals("un solo POST", 1, b.servidor.postsFast.count { it.llave == folio.valor })
    }

    // ── Arreglo r3 (B2.1) · r4: el cierre también espera el registro de SUS folios que ya va en vuelo (con el arriendo de otro) ──

    /**
     * Otro llamador tiene el arriendo del folio y su POST en vuelo; el cierre pregunta y sus candidatos salen vacíos. Ese POST falla
     * (503: Avoqado no contestó bien) dentro de los 5 s: el cierre dice «sin respuesta», no «se registra solo».
     */
    @Test(timeout = T) fun `el cierre oye el sin respuesta del registro en vuelo de otro`() = banco { b ->
        val (dijo, alRegresar, folio) = cerrarConElRegistroDeOtroEnVuelo(b) { b.servidor.codigoDelFast = 503 }
        assertTrue("«sin respuesta»", dijo)
        assertEquals(EstadoDelRegistro.PENDIENTE, alRegresar)
        assertEquals("los de una sola toma", PRIMERA_TOMA, b.servidor.postsFast.count { it.llave == folio.valor })
    }

    /** Lo mismo con un POST que entra dentro de los 5 s: cuando `preguntar` regresa, el folio ya es `REGISTRADO` y Avoqado contestó. */
    @Test(timeout = T) fun `el cierre espera el registro en vuelo de otro que si entra`() = banco { b ->
        val (dijo, alRegresar, folio) = cerrarConElRegistroDeOtroEnVuelo(b) {}
        assertFalse("Avoqado contestó", dijo)
        assertEquals("ya registrado al regresar", EstadoDelRegistro.REGISTRADO, alRegresar)
        assertEquals("un solo POST", 1, b.servidor.postsFast.count { it.llave == folio.valor })
    }

    /**
     * Otro llamador (la pantalla) toma el folio y deja su POST detenido en el SERVIDOR; el cierre (constructor de Hilt) pregunta y,
     * cuando se UNE a ese registro (arreglo r5, R5.8: la compuerta `alUnirse`; sus candidatos salen vacíos porque el arriendo es del
     * otro), se aplica [antesDeSoltar] y se suelta el POST. Devuelve lo que dijo el cierre, el registro de la fila en cuanto
     * `preguntar` regresó y el folio.
     */
    private fun cerrarConElRegistroDeOtroEnVuelo(b: BancoSobreLaBase, antesDeSoltar: () -> Unit): Triple<Boolean, EstadoDelRegistro?, AttemptId> {
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val seUnio = CountDownLatch(1)
        val rec = recuperacion(b, alUnirse = { if (it == folio.valor) seUnio.countDown() })
        val (enVuelo, soltar) = detenerElFast(b, folio)
        // Con la hora de pared del sistema, como la pantalla y el cierre de producción: su arriendo sigue vigente para el cierre.
        val otro = thread { runBlocking { rec.registrarFolio(b.libreta, folio, System.currentTimeMillis()) } }
        assertTrue(enVuelo.await(T, MILLISECONDS))
        val caja = ConsultaDelCierreDeCaja(mockk(), mockk(), dagger.Lazy { mockk<SocketManager>() }, dagger.Lazy { rec })
        val pendientes = listOf(LocalShiftObligation(ConsultaDelCierreDeCaja.OBLIGACION_DEL_MOTOR, folio.valor, 1, "NO_SHIFT_SYSTEM", null))

        var dijo: Boolean? = null
        var alRegresar: EstadoDelRegistro? = null
        val cierre = thread {
            dijo = runBlocking { caja.preguntar(VENUE, pendientes) }
            alRegresar = b.fila(folio)?.registro
        }
        assertTrue("el cierre se unió al registro del otro", seUnio.await(T, MILLISECONDS))
        antesDeSoltar()
        soltar.countDown()
        cierre.join()
        otro.join()
        return Triple(checkNotNull(dijo), alRegresar, folio)
    }

    /** El DAO del banco que corre [despues] cada vez que alguien lee los candidatos al registro (y antes de devolverlos). */
    private fun alLeerCandidatos(b: BancoSobreLaBase, despues: () -> Unit): LibretaDao {
        val real = b.db.libretaDao()
        return object : LibretaDao by real {
            override fun candidatosAlRegistro(venueId: String, ahoraParedMs: Long) =
                real.candidatosAlRegistro(venueId, ahoraParedMs).also { despues() }
        }
    }

    /** Detiene en el SERVIDOR el `/fast` de [folio] (llegó = el primer latch; contesta al soltar el segundo). */
    private fun detenerElFast(b: BancoSobreLaBase, folio: AttemptId): Pair<CountDownLatch, CountDownLatch> {
        val enVuelo = CountDownLatch(1)
        val soltar = CountDownLatch(1)
        b.servidor.alRecibirFast = { if (it == folio.valor) { enVuelo.countDown(); soltar.await(T, MILLISECONDS) } }
        return enVuelo to soltar
    }

    /**
     * Arreglo r3 (B7): corre [pedir] sin suspender (UNDISPATCHED) hasta que espera el registro en vuelo, que sigue detenido en el
     * SERVIDOR; o sea, ya se unió. Sólo entonces suelta el `/fast` detenido. Sin reloj de pared.
     */
    private fun unirseYSoltar(soltar: CountDownLatch, pedir: suspend () -> RegistroDelFolio?): RegistroDelFolio? = runBlocking {
        val esperando = async(start = CoroutineStart.UNDISPATCHED) { pedir() }
        soltar.countDown()
        esperando.await()
    }

    private fun hastaQue(que: String, cumple: () -> Boolean) {
        val limite = System.nanoTime() + 15_000L * 1_000_000
        while (!cumple()) {
            if (System.nanoTime() > limite) throw AssertionError("No se cumplió: $que")
            Thread.sleep(50)
        }
    }

    // ── Arreglo r4: el recibo vive en la fila del folio ──

    /** r4 · a · El recibo sobrevive al proceso: otro proceso (la app reiniciada) lo lee de la fila, sin otro POST. */
    @Test(timeout = T) fun `r4 a el recibo sobrevive al proceso`() = banco { b ->
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val antes = checkNotNull(runBlocking { RegistradorDelMotor(b.libreta, recuperacion(b)).registrarYa(folio) }?.recibo)

        b.reabrir().use { p2 ->
            val r = runBlocking { RegistradorDelMotor(p2.libreta, recuperacion(p2)).registrarYa(folio) }
            assertEquals(p2.fila(folio)?.servidorPagoId, r?.paymentId)
            assertEquals("la URL que mandó el SERVIDOR", antes.receiptUrl, r?.recibo?.receiptUrl)
            assertEquals("y su llave de acceso", antes.accessKey, r?.recibo?.accessKey)
            assertEquals("sin otro POST", 1, p2.servidor.postsFast.size)
        }
    }

    /**
     * r4 · d (R4.3), reescrita en el arreglo r5: el cierre tiene dos aprobados. Mientras espera el POST del primero, otro llamador
     * registra el segundo y su POST falla sin respuesta, y TERMINA antes de que el cierre llegue a él (el segundo queda en su pausa).
     * El primero entra. Ese fallo no fue de la espera de ESTE cierre: no dice «sin respuesta» (la Caja dice «se registra solo»).
     */
    @Test(timeout = T) fun `r4 d el fallo de otro llamador que termino antes no es sin respuesta del cierre`() = banco { b ->
        val rec = recuperacion(b)
        val uno = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        // Ya tuvo su primera toma: ésta manda UN envío y termina antes que el tope del cierre (5 s).
        val dos = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 2) { it.copy(registroIntentos = 1) }
        val (enVuelo, soltar) = detenerElFast(b, uno)
        val caja = ConsultaDelCierreDeCaja(mockk(), mockk(), dagger.Lazy { mockk<SocketManager>() }, dagger.Lazy { rec })

        var dijo: Boolean? = null
        val cierre = thread { dijo = runBlocking { caja.preguntar(VENUE, delMotor(listOf(uno, dos))) } }
        assertTrue("el cierre espera el POST del primero", enVuelo.await(T, MILLISECONDS))
        b.servidor.codigoDelFast = 503
        assertNull("otro llamador registra el segundo y Avoqado no contesta bien", runBlocking { rec.registrarFolio(b.libreta, dos, System.currentTimeMillis()) })
        b.servidor.codigoDelFast = null
        soltar.countDown()
        cierre.join()

        assertFalse("no fue su espera", checkNotNull(dijo))
        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(uno)?.registro)
        assertEquals(EstadoDelRegistro.PENDIENTE, b.fila(dos)?.registro)
        assertEquals("en su pausa", 2, b.fila(dos)?.registroIntentos)
        assertEquals("un solo envío del segundo", 1, b.servidor.postsFast.count { it.llave == dos.valor })
    }

    /**
     * r4 · e (R4.4) · Un registro de un folio que NO es del cierre (otra sucursal) está en vuelo y no contesta: el cierre no lo espera
     * ni lo oye. Su folio entra y dice que Avoqado contestó, en mucho menos que su tope.
     */
    @Test(timeout = T) fun `r4 e un registro en vuelo que no es del cierre no cambia su respuesta ni su espera`() = banco { b ->
        val rec = recuperacion(b)
        val ajeno = insertarAprobado(b, "venue-B", EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val propio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 2)
        val (enVuelo, soltar) = detenerElFast(b, ajeno)
        val otro = thread { runBlocking { rec.registrarFolio(b.libreta, ajeno, System.currentTimeMillis()) } }
        assertTrue("el registro ajeno está en vuelo", enVuelo.await(T, MILLISECONDS))
        val caja = ConsultaDelCierreDeCaja(mockk(), mockk(), dagger.Lazy { mockk<SocketManager>() }, dagger.Lazy { rec })

        val t0 = System.nanoTime()
        val dijo = runBlocking { caja.preguntar(VENUE, delMotor(listOf(propio))) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        soltar.countDown()
        otro.join()

        assertFalse("Avoqado contestó por SU folio", dijo)
        assertTrue("sin esperar al ajeno: $ms ms", ms < ConsultaDelCierreDeCaja.TOPE_MS)
        assertEquals(EstadoDelRegistro.REGISTRADO, b.fila(propio)?.registro)
    }

    // ── Arreglo r5: «sin respuesta» es lo que le pasó a ESTE cierre; el recibo nunca se pierde por el otro escritor ──

    /**
     * r5 · 3 (R5.6): el SERVIDOR rechaza el registro (400) en el PRIMER intento de un folio y en el quinto de otro: Avoqado sí contestó.
     * El cierre no dice «sin respuesta» (el texto lo eligen sus intentos: «se registra solo» o soporte).
     */
    @Test(timeout = T) fun `r5 un rechazo en cualquier intento no es sin respuesta`() = banco { b ->
        val rec = recuperacion(b)
        val primero = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        val quinto = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 2) { it.copy(registroIntentos = 4) }
        b.servidor.codigoDelFast = 400
        val caja = ConsultaDelCierreDeCaja(mockk(), mockk(), dagger.Lazy { mockk<SocketManager>() }, dagger.Lazy { rec })

        assertFalse("Avoqado contestó", runBlocking { caja.preguntar(VENUE, delMotor(listOf(primero, quinto))) })
        assertEquals(1, b.fila(primero)?.registroIntentos)
        assertEquals(5, b.fila(quinto)?.registroIntentos)
        assertEquals(EstadoDelRegistro.PENDIENTE, b.fila(primero)?.registro)
        assertEquals("un POST por folio", 2, b.servidor.postsFast.size)
    }

    /**
     * r5 · 5 (cambio C): mientras el POST va en vuelo, la evidencia del SERVIDOR registra la fila con el MISMO pago. El POST regresa con
     * el recibo: la fila se queda con él y la pantalla lo muestra. Con OTRO pago, la fila no se toca.
     */
    @Test(timeout = T) fun `r5 la evidencia registra antes que el POST y el recibo igual queda en la fila`() = banco { b ->
        val rec = recuperacion(b)
        fun conEvidenciaEnVuelo(folio: AttemptId, pago: () -> String): Pair<RegistroDelFolio?, IntentoEntity?> {
            val (enVuelo, soltar) = detenerElFast(b, folio)
            var r: RegistroDelFolio? = null
            val pantalla = thread { r = runBlocking { RegistradorDelMotor(b.libreta, rec).registrarYa(folio) } }
            assertTrue(enVuelo.await(T, MILLISECONDS))
            assertTrue(b.libreta.guardarEvidenciaDelServidor(folio, pago()))
            val antes = b.fila(folio)
            assertEquals("la evidencia la registró primero", EstadoDelRegistro.REGISTRADO, antes?.registro)
            assertNull(antes?.registroRecibo)
            soltar.countDown()
            pantalla.join()
            return r to antes
        }

        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1)
        // El pago que el SERVIDOR simulado va a crear para esta llave (cuenta los que ya creó).
        val (r, _) = conEvidenciaEnVuelo(folio) { "pago-sim-${b.servidor.pagosFast + 1}" }
        assertEquals("la pantalla trae el recibo del POST", urlDel(b, folio), r?.recibo?.receiptUrl)
        assertNotNull("y la fila lo guarda", b.fila(folio)?.registroRecibo)
        assertEquals(1, b.servidor.postsFast.count { it.llave == folio.valor })

        val otro = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 2)
        val (r2, antes) = conEvidenciaEnVuelo(otro) { "pago-de-otra-fuente" }
        assertEquals("con otro pago, la fila no se toca", antes, b.fila(otro))
        assertNull("sin la liga de ese pago (aquí no hay red para pedirla) no hay recibo que pintar", r2)
    }

    /**
     * hz:6e9bf65f:D8: el SERVIDOR registró el folio por su cuenta. El ticket es la liga de ESE pago, con el importe y la propina de la fila, y
     * pedirlo nunca manda el cobro. Sin sesión ni se pregunta; sin red o con un error del SERVIDOR, todavía no hay ticket.
     */
    @Test(timeout = T) fun `el ticket de lo que registro el SERVIDOR sale de su liga con el importe de la fila`() = banco { b ->
        val folio = insertarAprobado(b, VENUE, EstadoDelRegistro.PENDIENTE, creadoEnMs = 1) {
            it.copy(contextoJson = contexto(AttemptId(it.attemptId), VENUE, propina = BigDecimal("15.00")))
        }
        assertTrue(b.libreta.guardarEvidenciaDelServidor(folio, "pago-del-servidor"))
        var sesion = true
        var contesta: ResultadoLigaRecibo = ResultadoLigaRecibo.SinRed
        val pedidas = mutableListOf<Pair<String, String>>()
        val registrador = RegistradorDelMotor(
            b.libreta, recuperacion(b, sesion = { sesion }, liga = { venue, pago -> pedidas += venue to pago; contesta }),
        )
        fun ticket() = runBlocking { registrador.registrarYa(folio) }

        assertNull("sin red", ticket())
        contesta = ResultadoLigaRecibo.FalloDelServidor(404)
        assertNull("con un error del SERVIDOR", ticket())
        assertEquals(List(2) { VENUE to "pago-del-servidor" }, pedidas)
        contesta = ResultadoLigaRecibo.Obtenida("https://recibos.ejemplo/r/1?k=llave-1", autofacturaAvailable = true, accessKey = "llave-1")
        sesion = false
        assertNull("sin sesión", ticket())
        assertEquals("sin sesión ni se pregunta", 2, pedidas.size)
        sesion = true
        assertEquals(
            RegistroDelFolio(
                "pago-del-servidor",
                PaymentReceipt("pago-del-servidor", "https://recibos.ejemplo/r/1?k=llave-1", "llave-1", BigDecimal("85.00"), BigDecimal("15.00"), true),
            ),
            ticket(),
        )
        assertEquals("nunca manda el cobro", 0, b.servidor.postsFast.size)
    }

    /** Las obligaciones del motor de un cierre, por folio. */
    private fun delMotor(folios: List<AttemptId>) =
        folios.map { LocalShiftObligation(ConsultaDelCierreDeCaja.OBLIGACION_DEL_MOTOR, it.valor, 1, "NO_SHIFT_SYSTEM", null) }

    /**
     * r4 · c (R4.7): el SERVIDOR simulado manda un recibo distinto por pago; éste es el del pago de la fila de [folio]. Arreglo r5 (R5.1):
     * la URL lleva la llave de acceso, como la del SERVIDOR.
     */
    private fun urlDel(b: BancoSobreLaBase, folio: AttemptId) = b.fila(folio)?.servidorPagoId.let { "https://recibos.ejemplo/r/sim/$it?k=llave-$it" }

    // ── el registrador del banco ──

    /** La recuperación sobre ESTE proceso del banco, con el `FastPaymentRecorder` REAL contra el SERVIDOR simulado. */
    private fun recuperacion(
        b: BancoSobreLaBase, libreta: Libreta = b.libreta, sesion: () -> Boolean = { true }, reloj: () -> Long = { pared(b) },
        dao: LibretaDao = b.db.libretaDao(), alUnirse: (String) -> Unit = {},
        liga: suspend (String, String) -> ResultadoLigaRecibo = { _, _ -> ResultadoLigaRecibo.SinRed },
    ) = LedgerApprovalRecovery(
        b.db.paymentAttemptDao(), FastPaymentRecorder(api(b)), mockk(), puedeRegistrar = sesion,
        libretaDelMotor = { libreta }, daoDelMotor = { dao }, relojDePared = reloj, alUnirse = alUnirse, liga = liga,
    )

    private fun registrar(
        b: BancoSobreLaBase,
        venue: String = VENUE,
        ahora: Long = pared(b),
        libreta: Libreta = b.libreta,
        sesion: () -> Boolean = { true },
    ): Int = runBlocking { recuperacion(b, libreta, sesion).recoverDelMotor(venue, ahora) }

    private fun api(b: BancoSobreLaBase): PaymentApiService = Retrofit.Builder().baseUrl(b.urlDelServidor + "api/v1/")
        .addConverterFactory(GsonConverterFactory.create()).build().create(PaymentApiService::class.java)

    /** El reloj de PARED del banco: el que decide el arriendo del registro. */
    private fun pared(b: BancoSobreLaBase): Long = b.reloj.pared().toEpochMilli()

    /** Una venta REAL del motor, con su Caja sin turno: Blumon la aprueba y la libreta deja el registro `PENDIENTE` (Task 6). */
    private fun ventaAprobada(b: BancoSobreLaBase): AttemptId {
        val id = AttemptId.nuevo()
        val caja = CajaDelFolio("NO_SHIFT_SYSTEM", null, null, null, contexto(id, VENUE))
        val s = SolicitudDeVenta(id, VENUE, IMPORTE, Origen.VINCULADO_AL_POS, tocadoEn = b.reloj.ahora(), caja = caja)
        assertTrue(b.esperar(b.cobrar(s)).last() is EventoDeCobro.Aprobado)
        assertEquals(EstadoDelRegistro.PENDIENTE, b.fila(id)?.registro)
        return id
    }

    /** Un aprobado escrito directo en `intentos`, con la tarjeta sintética de [LecturasDePrueba] (nunca un número nuevo). */
    private fun insertarAprobado(
        b: BancoSobreLaBase, venue: String, registro: EstadoDelRegistro?, creadoEnMs: Long, ajustar: (IntentoEntity) -> IntentoEntity = { it },
    ): AttemptId {
        val id = AttemptId.nuevo()
        val lectura = LecturasDePrueba.visaPlasticoVenta()
        val fila = IntentoEntity(
            attemptId = id.valor, operacion = Operacion.VENTA, venueId = venue, importeCentavos = IMPORTE, vinculado = true,
            posId = "pos-prueba", serieBlumon = "serie-prueba", ambiente = Ambiente.SANDBOX, versionSdk = "v-prueba",
            origen = Origen.VINCULADO_AL_POS, estado = EstadoDelIntento.APROBADO, operationNumber = 4242L, autorizacion = "AUT42",
            marca = lectura.kernel, bin = lectura.bin(), ultimos4 = lectura.ultimos4(), procesoId = "p0",
            creadoEnMs = creadoEnMs, actualizadoEnMs = creadoEnMs, shiftMembership = "NO_SHIFT_SYSTEM",
            contextoJson = contexto(id, venue), creadoEnParedMs = pared(b), registro = registro,
        )
        assertNotEquals(-1L, b.db.libretaDao().insertar(ajustar(fila)))
        return id
    }

    /** El contexto que guarda la Caja al anotar: el `FastPayment` completo, con el folio como llave de idempotencia. */
    private fun contexto(id: AttemptId, venue: String, propina: BigDecimal = BigDecimal.ZERO): String = Gson().toJson(
        PaymentContext.FastPayment(
            venueId = venue, staffId = "staff-prueba", amount = BigDecimal(IMPORTE).movePointLeft(2) - propina, tip = propina,
            merchantAccountId = "cuenta-prueba", deviceSerialNumber = "serie-prueba", idempotencyKey = id.valor,
            shiftMembership = "NO_SHIFT_SYSTEM",
        ),
    )

    private companion object {
        /** Hito 3: lo que manda la primera toma de un folio si Avoqado no contesta bien; las siguientes, uno. */
        const val PRIMERA_TOMA = RecordPaymentUseCase.MAX_RETRIES

        const val T = 60_000L
        const val VENUE = "venue-1"
        const val HORA = 3_600_000L
        const val MINUTO = 60_000L
        const val TOPE_CORTO = 200L

        /** $100.00: el Blumon simulado aprueba (centavos `00`). */
        const val IMPORTE = 10_000L
    }
}
