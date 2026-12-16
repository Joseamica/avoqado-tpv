package com.avoqado.cobropropio.motor

import com.avoqado.cobropropio.admision.MotivoNoAdmitida
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CampoDelBanco.Presente
import com.avoqado.cobropropio.dominio.CausaDelChip
import com.avoqado.cobropropio.dominio.CierreDelLector.ACREDITADO
import com.avoqado.cobropropio.dominio.CierreDelLector.SIN_ACREDITAR
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.EventoDeCobro.Aprobado
import com.avoqado.cobropropio.dominio.EventoDeCobro.NoSalioAlBanco
import com.avoqado.cobropropio.dominio.EventoDeCobro.PideTarjeta
import com.avoqado.cobropropio.dominio.Lectura
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.RespuestaDelBanco
import com.avoqado.cobropropio.dominio.RespuestaDelBanco.SinRespuesta
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.con
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.toque
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.LibretaDatabase
import com.avoqado.cobropropio.red.Respuesta
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File
import java.util.UUID

/**
 * Bloque 2 · T14: el motor cobra por chip, sólo con el parámetro de la fábrica. Dos garantías: una venta que no salió le contesta a la
 * tarjeta ANTES de tocar Room, y una que salió le contesta el banco sólo con lo ya guardado. Reloj virtual y la libreta real; el
 * lector y Blumon, de mentira.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class MotorChipTest {

    @get:Rule val carpeta = TemporaryFolder()

    private val abiertas = mutableListOf<LibretaDatabase>()

    @After fun cerrar() {
        abiertas.forEach { if (it.isOpen) it.close() }
    }

    private fun prueba(chipAbierto: Boolean = true, bloque: suspend MundoDelDueno.() -> Unit) = runTest {
        val m = MundoDelDueno(this, File(carpeta.root, "${UUID.randomUUID()}.db"), chipAbierto = chipAbierto).also { abiertas += it.db }
        m.motor.recuperar()
        m.orden.clear()
        try {
            m.bloque()
        } finally {
            m.cerrar()
        }
    }

    /** El chip gana el sondeo de cada folio y su `Leida` llega con la ranura abierta. `orden` cuenta desde esa `Leida`. */
    private fun MundoDelDueno.porChip(cambio: (Lectura) -> Lectura = { it }) {
        lector.chip = { it in lector.reservados }
        lector.lectura = { importe ->
            orden.clear()
            ResultadoDeLectura.Leida(cambio(LecturasDePrueba.mastercardChipVenta(importe).toque(lector.lecturas)), SIN_ACREDITAR)
        }
    }

    private fun MundoDelDueno.fila(s: SolicitudDeVenta): IntentoEntity = requireNotNull(libreta.buscar(s.id))

    private fun MundoDelDueno.dejadas(s: SolicitudDeVenta): List<RespuestaDelBanco> = lector.dejados.filter { it.first == s.id }.map { it.second }

    private fun MundoDelDueno.soloSinRespuesta(caso: String, s: SolicitudDeVenta) {
        val d = dejadas(s)
        assertTrue("$caso: el lector no recibió nada", d.isNotEmpty())
        assertTrue("$caso: $d", d.all { it == SinRespuesta })
    }

    private suspend fun MundoDelDueno.noSale(caso: String, motivo: MotivoNoSalio, admision: MotivoNoAdmitida? = null) {
        val s = solicitud()
        assertEquals(caso, NoSalioAlBanco(motivo, admision), cobrar(s).last())
        prueba.advanceUntilIdle()
        assertEquals(caso, EstadoDelIntento.NO_SALIO, fila(s).estado)
        assertEquals(caso, motivo, fila(s).motivoNoSalio)
        assertEquals(caso, 0, blumon.ventas)
        soloSinRespuesta(caso, s)
    }

    private fun http(codigo: Int, cuerpo: String) = Respuesta.Http(codigo, cuerpo, true)

    // ───────────── El lector siempre recibe una respuesta ─────────────

    @Test fun `a0 cada corrida deja SinRespuesta y la primera va antes del primer room+`() {
        val corridas = listOf<Pair<String, MundoDelDueno.() -> Unit>>(
            "aprobada" to {},
            "rechazada" to { blumon.venta = { http(200, RECHAZADA) } },
            "sin respuesta" to { blumon.venta = { SIN_RESPUESTA } },
            "cero bytes" to { blumon.venta = { Respuesta.NoEnviada } },
            "sin red" to { hayRed = false },
            "lector vencido" to { lector.lectura = { ResultadoDeLectura.Vencida(ACREDITADO) } },
            "fondo cancelado" to { motor.antesDelPuntoSinRetorno = { trabajo.cancel() } },
        )
        for ((caso, arma) in corridas) prueba(chipAbierto = false) {
            arma()
            val s = solicitud()
            cobrar(s)
            prueba.advanceUntilIdle()
            assertTrue(caso, SinRespuesta in dejadas(s))
            val puerta = orden.indexOf("room+")
            if (puerta >= 0) assertTrue("$caso: $orden", orden.indexOf("dejar") in 0 until puerta)
        }
    }

    @Test fun `a1 NIP bien y banco aprueba deja Aprobada una vez justo despues de guardarla y la fila queda APROBADO`() = prueba {
        porChip()
        blumon.venta = { http(200, APROBADA_CON_CHIP.replace("@REF@", it)) }
        alCommit = { if (it == "guardarAprobacion") orden += it }
        val s = solicitud()
        assertTrue(cobrar(s).last() is Aprobado)
        prueba.advanceUntilIdle()
        val aprobadas = dejadas(s).filterIsInstance<RespuestaDelBanco.Aprobada>()
        assertEquals(1, aprobadas.size)
        assertTrue("es la primera: las que siguen ya no cuentan", dejadas(s).first() === aprobadas.single())
        assertEquals(
            listOf(Presente("00"), Presente("ABC123"), Presente(ARPC)),
            aprobadas.single().let { listOf(it.codigoEmv, it.autorizacion, it.arpc) },
        )
        assertEquals("justo después de guardarla: $orden", "dejar", orden[orden.indexOf("guardarAprobacion") + 1])
        val f = fila(s)
        assertEquals(EstadoDelIntento.APROBADO, f.estado)
        assertEquals(Entrada.CHIP, f.entrada)
        assertNull("el cierre de un chip lo escribe su evidencia", f.lectorCierre)
    }

    @Test fun `a3 rechazo deja Rechazada y la fila queda RECHAZADO`() = prueba {
        porChip()
        blumon.venta = { http(200, RECHAZADA) }
        alCommit = { if (it == "guardarRechazo") orden += it }
        val s = solicitud()
        assertTrue(cobrar(s).last() is EventoDeCobro.Rechazado)
        prueba.advanceUntilIdle()
        assertEquals(Presente("51"), (dejadas(s).first() as RespuestaDelBanco.Rechazada).codigoEmv)
        assertEquals("justo después de guardarlo: $orden", "dejar", orden[orden.indexOf("guardarRechazo") + 1])
        assertEquals(EstadoDelIntento.RECHAZADO, fila(s).estado)
    }

    /** R1. El lector de mentira nunca da evidencia: si el reverso la esperara, saldría segundos después. */
    @Test fun `a4 sin respuesta el reverso sale sin esperar al chip y el chip recibe SIN_RESPUESTA al final`() = reversoSinEsperar(SIN_RESPUESTA)

    @Test fun `a4b un parcial tampoco espera al chip y el chip recibe SIN_RESPUESTA al final`() = reversoSinEsperar(http(200, PARCIAL))

    private fun reversoSinEsperar(respuesta: Respuesta) = prueba {
        porChip()
        blumon.venta = { respuesta }
        var alReversar: Pair<Long, Int>? = null
        alCommit = { if (it == "cerrarVuelta") alReversar = prueba.currentTime to lector.dejados.size }
        val s = solicitud()
        assertEquals(EventoDeCobro.NoSeCobro, cobrar(s).last())
        prueba.advanceUntilIdle()
        assertEquals(1, blumon.reversos)
        assertEquals("la lectura (1 s) y el reverso (1 s), nada más; y el chip todavía sin respuesta", 2_000L to 0, alReversar)
        soloSinRespuesta("reverso", s)
    }

    /** Lo que se leyó del banco no se pudo guardar: al chip nunca se le dice «aprobada» ni «rechazada» con la fila sin decirlo. */
    @Test fun `a5 aprobacion que no se puede guardar deja SIN_RESPUESTA y nunca Aprobada`() =
        sinPoderGuardar("guardarAprobacion") { http(200, APROBADA_CON_CHIP.replace("@REF@", it)) }

    @Test fun `a5b rechazo que no se puede guardar deja SIN_RESPUESTA y nunca Rechazada`() =
        sinPoderGuardar("guardarRechazo") { http(200, RECHAZADA) }

    /** Lo que se le autorizó a medias no se pudo guardar: no hay reverso que esperar y la fila se cierra como huérfana. */
    @Test fun `a5c parcial que no se puede guardar deja SIN_RESPUESTA`() = sinPoderGuardar("transicionar") { http(200, PARCIAL) }

    /**
     * El guardado no falla, pero contesta que la fila ya dice otra cosa: la cambia la prueba mientras el banco contesta. Sólo si la fila
     * dice lo mismo que el banco, la tarjeta lo oye.
     */
    @Test fun `a5d el chip solo oye lo que la fila dice`() {
        val aprobada: (String) -> Respuesta = { http(200, APROBADA_CON_CHIP.replace("@REF@", it)) }
        val rechazada: (String) -> Respuesta = { http(200, RECHAZADA) }
        val aprueba: MundoDelDueno.(AttemptId) -> Unit = { libreta.guardarAprobacion(it, 12345, "ABC123") }
        val rechaza: MundoDelDueno.(AttemptId) -> Unit = { libreta.guardarRechazo(it, "51", "FONDOS") }
        val enDuda: MundoDelDueno.(AttemptId) -> Unit = { motor.ponerNoSe(it) }
        val casos = listOf(
            Triple("aprueba y la fila ya era RECHAZADO", aprobada to rechaza, null),
            Triple("aprueba y la fila ya era NO_SE", aprobada to enDuda, null),
            Triple("aprueba y la fila ya era APROBADO", aprobada to aprueba, RespuestaDelBanco.Aprobada::class),
            Triple("rechaza y la fila ya era APROBADO", rechazada to aprueba, null),
            Triple("rechaza y la fila ya era NO_SE", rechazada to enDuda, null),
            Triple("rechaza y la fila ya era RECHAZADO", rechazada to rechaza, RespuestaDelBanco.Rechazada::class),
        )
        for ((caso, contestaYCambia, oye) in casos) prueba {
            porChip()
            val s = solicitud()
            blumon.venta = { contestaYCambia.second(this, s.id); contestaYCambia.first(it) }
            cobrar(s)
            prueba.advanceUntilIdle()
            if (oye == null) soloSinRespuesta(caso, s) else assertEquals(caso, oye, dejadas(s).first()::class)
        }
    }

    private fun sinPoderGuardar(operacion: String, respuesta: (String) -> Respuesta) = prueba {
        porChip()
        blumon.venta = { respuesta(it) }
        alCommit = { if (it == operacion) throw IllegalStateException("no se guardó") }
        val s = solicitud()
        cobrar(s)
        prueba.advanceUntilIdle()
        soloSinRespuesta(operacion, s)
        assertEquals(EstadoDelIntento.NO_SE, fila(s).estado)
        assertTrue("$orden", orden.indexOf("dejar") in 0 until orden.indexOf("room+"))
    }

    // ───────────── Lo que no sale al banco ─────────────

    @Test fun `a6 Cortada NIP_INCORRECTO es NO_SALIO NIP_INCORRECTO`() = prueba {
        lector.chip = { it in lector.reservados }
        lector.lectura = { ResultadoDeLectura.Cortada(-1, SIN_ACREDITAR, CausaDelChip.NIP_INCORRECTO) }
        noSale("NIP incorrecto", MotivoNoSalio.NIP_INCORRECTO)
    }

    @Test fun `a6b Cortada TARJETA_RETIRADA es NO_SALIO TARJETA_RETIRADA`() = prueba {
        lector.chip = { it in lector.reservados }
        lector.lectura = { ResultadoDeLectura.Cortada(-1, SIN_ACREDITAR, CausaDelChip.TARJETA_RETIRADA) }
        noSale("tarjeta retirada", MotivoNoSalio.TARJETA_RETIRADA)
    }

    @Test fun `a7 NIP no tecleado y tecla roja no salen al banco`() = prueba {
        lector.chip = { it in lector.reservados }
        lector.lectura = { ResultadoDeLectura.Cortada(-1, SIN_ACREDITAR, CausaDelChip.NIP_NO_TECLEADO) }
        noSale("NIP no tecleado", MotivoNoSalio.NIP_NO_TECLEADO)
        lector.lectura = { ResultadoDeLectura.Cancelada(SIN_ACREDITAR) }
        noSale("tecla roja", MotivoNoSalio.CANCELADA_EN_LECTOR)
        lector.lectura = { ResultadoDeLectura.Cortada(-1, SIN_ACREDITAR) }
        noSale("sin causa", MotivoNoSalio.LECTURA_CORTADA)
    }

    @Test fun `a10 corte que gana el CAS deja SIN_RESPUESTA y NO_SALIO`() = prueba {
        porChip()
        val s = solicitud()
        var corte: ResultadoDelCorte? = null
        motor.antesDelPuntoSinRetorno = { withContext(NonCancellable) { corte = motor.cortar(s) } } // el corte cancela este trabajo
        assertTrue(cobrar(s).last() is NoSalioAlBanco)
        prueba.advanceUntilIdle()
        assertEquals(ResultadoDelCorte.CORTADO, corte)
        assertEquals(EstadoDelIntento.NO_SALIO, fila(s).estado)
        assertEquals(0, blumon.ventas)
        soloSinRespuesta("corte", s)
    }

    /** El corte se pide DENTRO de la transacción de `marcarEnviado`, antes de su commit: el CAS ya es del envío. */
    @Test fun `a10b envio que gana el CAS con chip sale una vez y el corte llega tarde`() = prueba {
        porChip()
        val s = solicitud()
        var corte: Deferred<ResultadoDelCorte>? = null
        alCommit = { if (it == "marcarEnviado") corte = prueba.async(start = CoroutineStart.UNDISPATCHED) { motor.cortar(s) } }
        assertTrue(cobrar(s).last() is Aprobado)
        assertEquals(ResultadoDelCorte.YA_SALIO, requireNotNull(corte).await())
        assertEquals(1, blumon.ventas)
        assertTrue(dejadas(s).first() is RespuestaDelBanco.Aprobada)
    }

    @Test fun `a12 Colgada es NO_SALIO LECTOR_COLGADO`() = prueba {
        lector.chip = { it in lector.reservados }
        lector.lectura = { ResultadoDeLectura.Colgada(SIN_ACREDITAR) }
        noSale("colgada", MotivoNoSalio.LECTOR_COLGADO)
    }

    @Test fun `a13 reserva en falso con el lector colgado es NO_SALIO LECTOR_COLGADO`() = prueba {
        lector.alReservar = { false }
        noSale("ocupado", MotivoNoSalio.TERMINAL_OCUPADA)
        lector.estaColgado = true
        noSale("colgado", MotivoNoSalio.LECTOR_COLGADO)
        assertEquals(0, lector.lecturas)
    }

    @Test fun `a14 chip no admitido es NO_SALIO CHIP_NO_ADMITIDO y no sale al banco`() = prueba {
        lector.chip = { it in lector.reservados }
        lector.lectura = { ResultadoDeLectura.Leida(LecturasDePrueba.visaPlasticoVenta(it).con(entrada = Entrada.CHIP), SIN_ACREDITAR) }
        noSale("Visa por chip", MotivoNoSalio.CHIP_NO_ADMITIDO, MotivoNoAdmitida.CHIP_TODAVIA_NO)
    }

    @Test fun `a14b Mastercard por chip con NIP invalido que llega como Leida no sale al banco`() = prueba {
        porChip { it.con(tags = mapOf(0x9F34 to "440301", 0x95 to "0000800000")) }
        noSale("NIP fallido", MotivoNoSalio.NIP_INCORRECTO)
        porChip { it.con(tags = mapOf(0x95 to "0000080000")) }
        noSale("NIP no tecleado", MotivoNoSalio.NIP_NO_TECLEADO)
    }

    /** `fondo` se cancela con el chip ya leído: el gancho corre dentro de la primera escritura del `finally`, antes de su commit. */
    @Test fun `a15 el finally deja SIN_RESPUESTA antes de esperar a Room`() = prueba {
        porChip()
        motor.antesDelPuntoSinRetorno = { awaitCancellation() }
        var alEscribir: List<RespuestaDelBanco>? = null
        val s = solicitud()
        alCommit = { if (it == "vetarPorCorte") alEscribir = dejadas(s) }
        val enCurso = prueba.async { cobrar(s) }
        prueba.advanceTimeBy(2_000)
        assertEquals("todavía nadie le contesta", emptyList<RespuestaDelBanco>(), dejadas(s))
        trabajo.cancel()
        enCurso.await()
        prueba.advanceUntilIdle()
        assertEquals(EstadoDelIntento.NO_SALIO, fila(s).estado)
        assertEquals(SinRespuesta, requireNotNull(alEscribir).first())
        assertTrue("$orden", orden.indexOf("dejar") in 0 until orden.indexOf("room+"))
    }

    // ───────────── El límite del folio ─────────────

    @Test fun `a18 limiteDelFolio da MientrasLeeElChip mientras lee, Hasta Leida mas 15 s despues y DelToque sin chip`() = prueba {
        val s = solicitud()
        assertEquals("sin folio vivo", LimiteDelFolio.DelToque, motor.limiteDelFolio(s.id))
        porChip()
        val ganoElChip = lector.chip
        lector.chip = { false }
        lector.demora = 5_000
        var trasLeer: LimiteDelFolio? = null
        motor.antesDelPuntoSinRetorno = { trasLeer = motor.limiteDelFolio(s.id) }
        val enCurso = prueba.async { cobrar(s) }
        prueba.advanceTimeBy(1_000)
        assertEquals("sondeando", LimiteDelFolio.DelToque, motor.limiteDelFolio(s.id))
        lector.chip = ganoElChip
        assertEquals("el chip ganó", LimiteDelFolio.MientrasLeeElChip, motor.limiteDelFolio(s.id))
        assertEquals("otro folio", LimiteDelFolio.DelToque, motor.limiteDelFolio(AttemptId.nuevo()))
        assertTrue(enCurso.await().last() is Aprobado)
        assertEquals(LimiteDelFolio.Hasta(5_000 + 15_000), trasLeer)
        prueba.advanceUntilIdle()
        assertEquals("terminado", LimiteDelFolio.DelToque, motor.limiteDelFolio(s.id))
    }

    @Test fun `a18c una lectura sin contacto sigue con el limite del toque`() = prueba {
        val s = solicitud()
        var trasLeer: LimiteDelFolio? = null
        motor.antesDelPuntoSinRetorno = { trasLeer = motor.limiteDelFolio(s.id) }
        assertTrue(cobrar(s).last() is Aprobado)
        assertEquals(LimiteDelFolio.DelToque, trasLeer)
    }

    /** El gancho mira el límite DENTRO de la transacción que cierra el folio, antes de su commit: el motor todavía no publica. */
    @Test fun `a18b con el lector colgado el limite del folio vivo es MientrasLeeElChip hasta que el motor publica`() = prueba {
        val s = solicitud()
        lector.lectura = { lector.estaColgado = true; ResultadoDeLectura.Colgada(SIN_ACREDITAR) }
        var alCerrar: LimiteDelFolio? = null
        alCommit = { if (it == "transicionar") alCerrar = motor.limiteDelFolio(s.id) }
        assertEquals(NoSalioAlBanco(MotivoNoSalio.LECTOR_COLGADO, null), cobrar(s).last())
        assertEquals(LimiteDelFolio.MientrasLeeElChip, alCerrar)
        prueba.advanceUntilIdle()
        assertEquals("ya publicó", LimiteDelFolio.DelToque, motor.limiteDelFolio(s.id))
    }

    /** El NIP se tarda 70 s, más que los 60 s del toque: manda `Leida`. La espera se inyecta entre la `Leida` y el CAS. */
    @Test fun `a19 con chip el CAS usa Leida mas 15 s y no el toque`() = prueba {
        porChip()
        lector.demora = 70_000
        motor.antesDelPuntoSinRetorno = { delay(14_999) }
        assertTrue(cobrar(solicitud()).last() is Aprobado)
        prueba.advanceUntilIdle()
        motor.antesDelPuntoSinRetorno = { delay(15_000) }
        val s = solicitud()
        assertEquals(NoSalioAlBanco(MotivoNoSalio.PLAZO, null), cobrar(s).last())
        assertEquals(1, blumon.ventas)
        soloSinRespuesta("plazo", s)
    }

    @Test fun `a20 sin chip nadie llama dejar con Aprobada ni Rechazada`() = prueba {
        val aprobada = solicitud()
        assertTrue(cobrar(aprobada).last() is Aprobado)
        prueba.advanceUntilIdle()
        blumon.venta = { http(200, RECHAZADA) }
        val rechazada = solicitud()
        assertTrue(cobrar(rechazada).last() is EventoDeCobro.Rechazado)
        prueba.advanceUntilIdle()
        soloSinRespuesta("aprobada", aprobada)
        soloSinRespuesta("rechazada", rechazada)
        assertEquals("sin contacto el cierre se guarda como siempre", ACREDITADO, fila(aprobada).lectorCierre)
    }

    // ───────────── Una sola puerta ─────────────

    /** `fondo` se cancela con `leer` sin regresar. El chip sólo se sabe DESPUÉS de `detener`: si se preguntara antes, se escribiría el cierre. */
    @Test fun `a21 continuacion perdida tras LEIDA, dejar va antes del room del catch y nadie escribe lectorCierre`() = prueba {
        lector.lectura = { orden.clear(); awaitCancellation() }
        lector.chip = { it in lector.detenidos }
        val operaciones = mutableListOf<String>()
        alCommit = { operaciones += it }
        val s = solicitud()
        val enCurso = prueba.async { cobrar(s) }
        prueba.advanceTimeBy(2_000)
        trabajo.cancel()
        enCurso.await()
        prueba.advanceUntilIdle()
        assertEquals(listOf(s.id), lector.detenidos)
        assertEquals("$orden", "dejar", orden.first())
        assertFalse("$orden", "room-" in orden)
        assertFalse("$operaciones", "guardarCierreDelLector" in operaciones)
        assertNull(fila(s).lectorCierre)
        assertEquals(EstadoDelIntento.NO_SALIO, fila(s).estado)
    }

    /** El corte se pide dentro de la transacción de `anotar`: el folio ya tiene `Registro` y todavía no tiene fila confirmada. */
    @Test fun `a21b las salidas tempranas de correr dejan SinRespuesta antes de su room`() {
        val casos = listOf<Triple<String, MotivoNoSalio, MundoDelDueno.(SolicitudDeVenta) -> Unit>>(
            Triple("sin red", MotivoNoSalio.SIN_RED) { hayRed = false },
            Triple("cortada al anotar", MotivoNoSalio.INTERRUMPIDO) { s ->
                alCommit = { if (it == "anotar") prueba.launch(start = CoroutineStart.UNDISPATCHED) { motor.cortar(s) } }
            },
        )
        for ((caso, motivo, arma) in casos) prueba {
            val s = solicitud()
            arma(s)
            assertEquals(caso, NoSalioAlBanco(motivo, null), cobrar(s).last())
            prueba.advanceUntilIdle()
            assertTrue("$caso: $orden", "room+" in orden)
            conPuerta(caso)
            assertTrue(caso, lector.reservados.isEmpty())
            soloSinRespuesta(caso, s)
        }
    }

    /** Todo `room+` va pegado a su `dejar`. */
    private fun MundoDelDueno.conPuerta(caso: String) {
        orden.forEachIndexed { i, paso -> if (paso == "room+") assertEquals("$caso: $orden", "dejar", orden.getOrNull(i - 1)) }
    }

    private class Caso(val nombre: String, val motivo: MotivoNoSalio, val sinPuerta: Int, val arma: suspend MundoDelDueno.(SolicitudDeVenta) -> Unit)

    /**
     * Una corrida por llamador de `sinCobro` después de la `Leida`. [Caso.sinPuerta] = cuántas veces tocó Room sin la puerta: nada,
     * `reservarContador`, o también `marcarEnviado`. Falla si una salida toca Room con `enLibreta` a secas.
     */
    @Test fun `a27 cada salida negativa tras LEIDA pasa por sinCobro`() {
        var soltarElVeto = CompletableDeferred<Unit>() // uno por caso
        val casos = listOf(
            Caso("admisión negada", MotivoNoSalio.NIP_INCORRECTO, 0) { porChip { it.con(tags = mapOf(0x9F34 to "440301", 0x95 to "0000800000")) } },
            Caso("plazo vencido", MotivoNoSalio.PLAZO, 1) { motor.antesDelPuntoSinRetorno = { delay(15_000) } },
            Caso("token que no se renueva", MotivoNoSalio.SIN_LLAVES, 1) {
                blumon.sinToken = true
                porChip { it.also { motor.tokenVencido("token-del-dueno") } } // vencido ya con la sesión del paso 2
            },
            // El veto durable del corte se queda esperando: el que escribe es el de `sinRetorno`.
            Caso("veto del corte", MotivoNoSalio.INTERRUMPIDO, 1) { s ->
                val enElVeto = CompletableDeferred<Unit>()
                motor.antesDeVetar = { enElVeto.complete(Unit); soltarElVeto.await() }
                motor.antesDelPuntoSinRetorno = {
                    withContext(NonCancellable) { prueba.launch { motor.cortar(s) }; enElVeto.await() }
                }
            },
            // La misma lectura de la venta anterior: `marcarEnviado` contesta `false`.
            Caso("marcarEnviado en falso", MotivoNoSalio.LECTURA_REPETIDA, 2) {
                porChip { l -> l.con(tags = mapOf(0x9F26 to "C0FFEE0000000001", 0x9F36 to "0001")) }
                assertTrue(cobrar(solicitud()).last() is Aprobado)
                prueba.advanceUntilIdle()
            },
            Caso("falla en correr", MotivoNoSalio.INTERRUMPIDO, 1) { motor.antesDelPuntoSinRetorno = { throw IllegalStateException("tronó") } },
            Caso("leer que lanza", MotivoNoSalio.INTERRUMPIDO, 0) { lector.lectura = { orden.clear(); throw IllegalStateException("la PAX tronó") } },
            Caso("leer que lanza, sin contacto", MotivoNoSalio.INTERRUMPIDO, 0) {
                lector.chip = { false }
                lector.lectura = { orden.clear(); throw IllegalStateException("la PAX tronó") }
            },
            Caso("cero bytes", MotivoNoSalio.INTERRUMPIDO, 2) { blumon.venta = { Respuesta.NoEnviada } },
        )
        for (c in casos) prueba {
            soltarElVeto = CompletableDeferred()
            porChip()
            val s = solicitud()
            c.arma(this, s)
            cobrar(s)
            prueba.advanceUntilIdle()
            val corrida = orden.toList()
            assertEquals("${c.nombre}: $corrida", c.sinPuerta, corrida.count { it == "room-" })
            assertTrue("${c.nombre}: $corrida", "room+" in corrida)
            conPuerta(c.nombre)
            assertEquals(c.nombre, EstadoDelIntento.NO_SALIO, fila(s).estado)
            assertEquals(c.nombre, c.motivo, fila(s).motivoNoSalio)
            soloSinRespuesta(c.nombre, s)
            soltarElVeto.complete(Unit)
            prueba.advanceUntilIdle()
        }
    }

    // ───────────── La reserva ─────────────

    @Test fun `a23 sin red al empezar no reserva ni pide la tarjeta y deja NO_SALIO SIN_RED`() = prueba {
        porChip()
        hayRed = false
        val s = solicitud()
        val eventos = cobrar(s)
        assertEquals(NoSalioAlBanco(MotivoNoSalio.SIN_RED, null), eventos.last())
        assertFalse("$eventos", PideTarjeta in eventos)
        assertTrue(lector.reservados.isEmpty())
        assertEquals(0, lector.lecturas)
        assertEquals(MotivoNoSalio.SIN_RED, fila(s).motivoNoSalio)
    }

    /** La reserva se queda esperando a que la prueba la suelte. */
    @Test fun `a24 PideTarjeta sale despues de que reservar regreso`() = prueba {
        porChip()
        val reservado = CompletableDeferred<Unit>()
        lector.alReservar = { reservado.await(); true }
        val s = solicitud()
        val enCurso = prueba.async { cobrar(s) }
        prueba.advanceTimeBy(3_000)
        prueba.runCurrent()
        assertEquals(listOf(s.id), lector.reservados)
        assertFalse(PideTarjeta in motor.intentos.getValue(s.id).historia.value)
        reservado.complete(Unit)
        prueba.runCurrent()
        assertTrue(PideTarjeta in motor.intentos.getValue(s.id).historia.value)
        assertTrue(enCurso.await().last() is Aprobado)
    }

    @Test fun `a24b con chipAbierto reserva con chip y sin el parametro reserva sin chip`() {
        for (abierto in listOf(true, false)) prueba(chipAbierto = abierto) {
            assertTrue(cobrar(solicitud()).last() is Aprobado)
            assertEquals(listOf(abierto), lector.reservasConChip)
        }
    }

    private companion object {
        const val ARPC = "AABBCCDDEEFF0011"
        const val APROBADA_CON_CHIP = """{"status":true,"id":12345,"dataResponse":{"authorization":"ABC123","batch":"@REF@",""" +
            """"simulation":false,"emvResponseCode":"3030","arpc":"$ARPC"}}"""
        const val RECHAZADA = """{"status":false,"error":{"code":"51"}}"""
        const val PARCIAL = """{"status":true,"id":777,"dataResponse":{"codeResponse":"10","amount":"0.50","simulation":false}}"""
        val SIN_RESPUESTA = Respuesta.SinRespuesta("TIEMPO", true)
    }
}
