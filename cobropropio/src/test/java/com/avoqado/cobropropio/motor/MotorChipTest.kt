package com.avoqado.cobropropio.motor

import android.database.sqlite.SQLiteException
import com.avoqado.cobropropio.admision.MotivoNoAdmitida
import com.avoqado.cobropropio.blumon.noDelBanco
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CampoDelBanco.Presente
import com.avoqado.cobropropio.dominio.CausaDelChip
import com.avoqado.cobropropio.dominio.CierreDelLector.ACREDITADO
import com.avoqado.cobropropio.dominio.CierreDelLector.SIN_ACREDITAR
import com.avoqado.cobropropio.dominio.Cvm
import com.avoqado.cobropropio.dominio.EntregaAlChip
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.EventoDeCobro.Aprobado
import com.avoqado.cobropropio.dominio.EventoDeCobro.NoSalioAlBanco
import com.avoqado.cobropropio.dominio.EventoDeCobro.PideTarjeta
import com.avoqado.cobropropio.dominio.EventoDeCobro.PorConfirmar
import com.avoqado.cobropropio.dominio.EvidenciaCapturada
import com.avoqado.cobropropio.dominio.EvidenciaDelChip
import com.avoqado.cobropropio.dominio.Lectura
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.RegresoDelChip
import com.avoqado.cobropropio.dominio.RespuestaDelBanco
import com.avoqado.cobropropio.dominio.RespuestaDelBanco.SinRespuesta
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.dominio.TipoDeCriptograma
import com.avoqado.cobropropio.dominio.entrega
import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.con
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.toque
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.LibretaDatabase
import com.avoqado.cobropropio.libreta.ResultadoParaReportar
import com.avoqado.cobropropio.red.Respuesta
import com.google.gson.JsonParser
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
    private fun MundoDelDueno.porChip(tarjeta: (Long) -> Lectura = LecturasDePrueba::mastercardChipVenta, cambio: (Lectura) -> Lectura = { it }) {
        lector.chip = { it in lector.reservados }
        lector.lectura = { importe ->
            orden.clear()
            ResultadoDeLectura.Leida(cambio(tarjeta(importe).toque(lector.lecturas)), SIN_ACREDITAR)
        }
    }

    /** La tarjeta pide que el banco revise el NIP: ninguna marca lo admite por chip. */
    private fun conNipEnLinea(l: Lectura) = l.con(tags = mapOf(0x9F34 to "420302"))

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

    /** El `51` del banco a este cobro, con el sobre medido: uno corto, sin su folio, es una duda y se reversa (hz:2de177a6:D3). */
    private fun sinFondos(folio: String) = http(200, noDelBanco("51", simulacion = true, folio = folio))

    // ───────────── El lector siempre recibe una respuesta ─────────────

    @Test fun `a0 cada corrida deja SinRespuesta y la primera va antes del primer room+`() {
        val corridas = listOf<Pair<String, MundoDelDueno.() -> Unit>>(
            "aprobada" to {},
            "rechazada" to { blumon.venta = { sinFondos(it) } },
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

    /**
     * Lo que dice el lector no puede contradecir a la pantalla: cuando ésta recibe el final de una venta por chip, la tarjeta ya tiene su
     * respuesta o la recibe en ese instante. Una salida nueva de la venta va en esta lista.
     */
    @Test fun `a0b ninguna venta por chip da su final antes de contestarle a la tarjeta`() {
        val salidas = listOf<Triple<String, EstadoDelIntento, MundoDelDueno.(SolicitudDeVenta) -> Unit>>(
            Triple("aprobada", EstadoDelIntento.APROBADO) { bancoAprueba() },
            Triple("rechazada", EstadoDelIntento.RECHAZADO) { blumon.venta = { sinFondos(it) } },
            Triple("parcial", EstadoDelIntento.NO_SE_COBRO) { blumon.venta = { http(200, PARCIAL) } },
            Triple("sin respuesta, reverso confirmado", EstadoDelIntento.NO_SE_COBRO) { blumon.venta = { SIN_RESPUESTA } },
            Triple("sin respuesta, reverso mudo", EstadoDelIntento.NO_SE) { bancoMudo() },
            Triple("aprobación que no se puede guardar", EstadoDelIntento.NO_SE) {
                bancoAprueba()
                alCommit = { if (it == "guardarAprobacion") throw IllegalStateException("no se guardó") }
            },
            Triple("aprobación con la base ocupada más de 30 s", EstadoDelIntento.APROBADO) { bancoAprueba(); baseOcupadaAlAprobar(35_000) },
            Triple("cero bytes", EstadoDelIntento.NO_SALIO) { blumon.venta = { Respuesta.NoEnviada } },
            Triple("chip no admitido", EstadoDelIntento.NO_SALIO) { porChip(cambio = ::conNipEnLinea) },
            Triple("corte antes de salir", EstadoDelIntento.NO_SALIO) { s ->
                motor.antesDelPuntoSinRetorno = { withContext(NonCancellable) { motor.cortar(s) } }
            },
        )
        val tarde = mutableListOf<String>()
        for ((caso, estado, arma) in salidas) prueba {
            porChip()
            val s = solicitud()
            arma(s)
            cobrar(s)
            val final = prueba.currentTime
            prueba.advanceUntilIdle()
            assertEquals(caso, estado, fila(s).estado)
            val tarjeta = lector.horasDeDejar.first()
            if (tarjeta > final) tarde += "$caso: el final a los $final ms y la tarjeta a los $tarjeta"
        }
        assertEquals(emptyList<String>(), tarde)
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
        blumon.venta = { sinFondos(it) }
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

    /** Blumon recibe la venta y cada vuelta del reverso y no contesta: el transporte las corta a los 15 y a los 10 s. */
    private fun MundoDelDueno.bancoMudo(alReversar: () -> Unit = {}) {
        blumon.venta = { delay(15_000); SIN_RESPUESTA }
        blumon.reverso = { alReversar(); delay(10_000); SIN_RESPUESTA }
    }

    /** La hora de la tarjeta se comprueba al último: todo lo de antes ya era así. */
    @Test fun `a4d sin respuesta ni del reverso el chip recibe SIN_RESPUESTA a los 30 s, con el final de la pantalla`() = prueba {
        porChip()
        val vueltas = mutableListOf<Long>()
        bancoMudo { vueltas += prueba.currentTime }
        val s = solicitud()
        assertEquals(PorConfirmar(10_000), cobrar(s).last())
        assertEquals("la lectura (1 s) y los 30 s de la cajera", 31_000L, prueba.currentTime)
        assertTrue("la corrida sigue con el reverso", motor.trabajaEn(s.id))
        prueba.advanceUntilIdle()
        assertEquals("ninguna vuelta esperó a la tarjeta", listOf(16_000L, 27_000L, 38_000L), vueltas)
        val f = fila(s)
        assertEquals(EstadoDelIntento.NO_SE, f.estado)
        assertTrue(f.reversoSalio)
        assertEquals(ResultadoParaReportar.PUDO_ENTRAR, f.resultadoParaReportar)
        soloSinRespuesta("reverso mudo", s)
        assertEquals("la tarjeta puede salir cuando la pantalla da su final", 31_000L, lector.horasDeDejar.first())
    }

    /** Lo que se leyó del banco no se pudo guardar: al chip nunca se le dice «aprobada» ni «rechazada» con la fila sin decirlo. */
    @Test fun `a5 aprobacion que no se puede guardar deja SIN_RESPUESTA y nunca Aprobada`() =
        sinPoderGuardar("guardarAprobacion") { http(200, APROBADA_CON_CHIP.replace("@REF@", it)) }

    @Test fun `a5b rechazo que no se puede guardar deja SIN_RESPUESTA y nunca Rechazada`() =
        sinPoderGuardar("guardarRechazo") { sinFondos(it) }

    /** Lo que se le autorizó a medias no se pudo guardar: no hay reverso que esperar y la fila se cierra como huérfana. */
    @Test fun `a5c parcial que no se puede guardar deja SIN_RESPUESTA`() = sinPoderGuardar("transicionar") { http(200, PARCIAL) }

    /**
     * El guardado no falla, pero contesta que la fila ya dice otra cosa: la cambia la prueba mientras el banco contesta. Sólo si la fila
     * dice lo mismo que el banco, la tarjeta lo oye.
     */
    @Test fun `a5d el chip solo oye lo que la fila dice`() {
        val aprobada: (String) -> Respuesta = { http(200, APROBADA_CON_CHIP.replace("@REF@", it)) }
        val rechazada: (String) -> Respuesta = ::sinFondos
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

    /** hz:9fdee65f:D1: volver a entrar sin internet con el lector ya colgado pide reiniciar, no «sin conexión» con un «Reintentar» que no sirve. */
    @Test fun `a13b el lector colgado se dice antes que la falta de red`() = prueba {
        lector.estaColgado = true
        hayRed = false
        noSale("colgado y sin red", MotivoNoSalio.LECTOR_COLGADO)
        assertEquals(0, lector.lecturas)
    }

    @Test fun `a14 chip no admitido es NO_SALIO CHIP_NO_ADMITIDO y no sale al banco`() = prueba {
        porChip(LecturasDePrueba::visaChipVenta, ::conNipEnLinea)
        noSale("Visa con NIP en línea", MotivoNoSalio.CHIP_NO_ADMITIDO, MotivoNoAdmitida.NIP_NO_PERMITIDO)
        porChip { it.con(sin = setOf(0x84)) }
        noSale("sin 84 no se sabe la marca", MotivoNoSalio.CHIP_NO_ADMITIDO, MotivoNoAdmitida.CHIP_TODAVIA_NO)
    }

    @Test fun `a14b Mastercard por chip con NIP invalido que llega como Leida no sale al banco`() = prueba {
        porChip { it.con(tags = mapOf(0x9F34 to "440301", 0x95 to "0000800000")) }
        noSale("NIP fallido", MotivoNoSalio.NIP_INCORRECTO)
        porChip { it.con(tags = mapOf(0x95 to "0000080000")) }
        noSale("NIP no tecleado", MotivoNoSalio.NIP_NO_TECLEADO)
    }

    /** D2: la tarjeta que su banco deja pasar sin NIP, por más del límite sin contacto. */
    @Test fun `a14c un chip que no pide NIP sale una vez al banco y se cobra`() {
        for ((tag9F34, cvm) in listOf("1E0300" to Cvm.FIRMA, "1F0302" to Cvm.SIN_CVM)) prueba {
            porChip(LecturasDePrueba::visaChipVenta) { it.con(cvm = cvm, tags = mapOf(0x9F34 to tag9F34, 0x95 to "0000000000", 0x82 to "3000")) }
            val s = solicitud().copy(importeCentavos = 250_000)
            val final = cobrar(s).last()
            assertTrue("$tag9F34: $final", final is Aprobado)
            prueba.advanceUntilIdle()
            assertEquals(tag9F34, 1, blumon.ventas)
            assertEquals(Entrada.CHIP, fila(s).entrada)
            val cuerpo = JsonParser.parseString(blumon.cuerpos.single()).asJsonObject
            assertEquals(listOf("2500.00", "chip", "signature"), listOf("amount", "entryMode", "authentication").map { cuerpo.get(it).asString })
            val tags = cuerpo.getAsJsonObject("presentCardData").get("emvTags").asString
            assertTrue(tags, "9F0212000000250000" in tags && "9F3406$tag9F34" in tags)
        }
    }

    @Test fun `a14d un chip sin NIP con la comprobacion fallida no sale al banco`() = prueba {
        porChip { it.con(cvm = Cvm.FIRMA, tags = mapOf(0x9F34 to "1E0300", 0x95 to "0000800000")) }
        noSale("comprobación fallida", MotivoNoSalio.CHIP_NO_ADMITIDO, MotivoNoAdmitida.NIP_NO_PERMITIDO)
        porChip { it.con(cvm = Cvm.FIRMA, tags = mapOf(0x9F34 to "1E0300", 0x95 to "0080208000")) }
        noSale("NIP bloqueado", MotivoNoSalio.NIP_INCORRECTO)
        porChip { it.con(cvm = Cvm.OTRO, tags = mapOf(0x9F34 to "1E0300", 0x95 to "0000000000", 0x82 to "3000")) }
        noSale("pidió el NIP y acabó en firma", MotivoNoSalio.CHIP_NO_ADMITIDO, MotivoNoAdmitida.PERFIL_NO_MEDIDO)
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

    // ───────────── La evidencia del chip: sólo en puntos seguros, y sin perderla ─────────────

    private fun evidencia(folio: AttemptId, regreso: RegresoDelChip = RegresoDelChip.Retirada, entrega: EntregaAlChip = EntregaAlChip.COMPLETA) =
        EvidenciaCapturada(folio, EvidenciaDelChip(entrega, regreso), ACREDITADO)

    /**
     * Como el lector de verdad: la PRIMERA respuesta de un folio corre su segunda generación y, cuando [segundaGeneracion] termina (1 s),
     * deja [regreso] con la ranura cerrada. Sin llamar a esto, el chip nunca da evidencia.
     */
    private fun MundoDelDueno.elChipContesta(regreso: RegresoDelChip, segundaGeneracion: suspend () -> Unit = { delay(1_000) }) {
        val contestados = mutableSetOf<AttemptId>()
        lector.alDejar = {
            orden += "dejar"
            val (folio, respuesta) = lector.dejados.last()
            if (contestados.add(folio)) prueba.launch {
                segundaGeneracion()
                lector.evidencias[folio] = evidencia(folio, regreso, respuesta.entrega())
            }
        }
    }

    private fun MundoDelDueno.bancoAprueba() {
        blumon.venta = { http(200, APROBADA_CON_CHIP.replace("@REF@", it)) }
    }

    /** Una venta por chip cuya evidencia no llegó a tiempo: termina sin ella. */
    private suspend fun MundoDelDueno.vendidaSinEvidencia(): SolicitudDeVenta {
        val s = solicitud()
        assertTrue(cobrar(s).last() is Aprobado)
        prueba.advanceUntilIdle()
        assertNull(fila(s).cierreDelChip)
        assertEquals(Ocupacion.LIBRE, motor.ocupacion.value)
        return s
    }

    @Test fun `a2 aprobado con la tarjeta retirada sigue APROBADO con COMPLETA RETIRADA`() =
        conEvidencia(RegresoDelChip.Retirada, EstadoDelIntento.APROBADO, "COMPLETA|RETIRADA")

    @Test fun `a2b aprobado con -11 sigue APROBADO y guarda CODIGO -11`() =
        conEvidencia(RegresoDelChip.Codigo(-11), EstadoDelIntento.APROBADO, "COMPLETA|CODIGO:-11")

    @Test fun `a3b rechazo deja su evidencia de segunda generacion`() =
        conEvidencia(RegresoDelChip.Ok(TipoDeCriptograma.AAC), EstadoDelIntento.RECHAZADO, "COMPLETA|OK:AAC") { blumon.venta = { sinFondos(it) } }

    private fun conEvidencia(regreso: RegresoDelChip, estado: EstadoDelIntento, texto: String, arma: MundoDelDueno.() -> Unit = {}) = prueba {
        porChip()
        elChipContesta(regreso)
        bancoAprueba()
        arma()
        val s = solicitud()
        cobrar(s)
        prueba.advanceUntilIdle()
        assertEquals(estado, fila(s).estado)
        assertEquals(texto, fila(s).cierreDelChip)
        assertEquals("el cierre real de la ranura", ACREDITADO, fila(s).lectorCierre)
        assertEquals("nada del chip pide un reverso", 0, blumon.reversos)
    }

    @Test fun `a1b la evidencia que llega en 2 s se escribe antes de soltar el turno y se marca guardada`() = prueba {
        porChip()
        elChipContesta(RegresoDelChip.Ok(TipoDeCriptograma.TC))
        bancoAprueba()
        val s = solicitud()
        var alMarcarla: Triple<String?, Ocupacion, Boolean>? = null
        lector.alGuardarEvidencia = { alMarcarla = Triple(libreta.buscar(it)?.cierreDelChip, motor.ocupacion.value, motor.intentos.containsKey(it)) }
        assertTrue(cobrar(s).last() is Aprobado)
        assertEquals("la cajera ve el resultado al terminar la lectura (1 s), sin esperar a la tarjeta", 1_000L, prueba.currentTime)
        assertTrue(lector.guardadas.isEmpty())
        prueba.advanceUntilIdle()
        assertEquals(listOf(s.id), lector.guardadas)
        assertEquals("ya confirmada en la base, y con el turno todavía tomado", Triple("COMPLETA|OK:TC", Ocupacion.COBRANDO, true), alMarcarla)
        assertEquals(Ocupacion.LIBRE, motor.ocupacion.value)
        assertFalse(motor.intentos.containsKey(s.id))
    }

    @Test fun `a4b parcial manda el reverso con la segunda generacion detenida`() = segundaGeneracionDetenida(http(200, PARCIAL))

    @Test fun `a4c respuesta perdida manda el reverso con la segunda generacion detenida`() = segundaGeneracionDetenida(SIN_RESPUESTA)

    /** La compuerta detiene la segunda generación hasta que la prueba la abre, con el reverso y la venta ya terminados. */
    private fun segundaGeneracionDetenida(respuesta: Respuesta) = prueba {
        porChip()
        val compuerta = CompletableDeferred<Unit>()
        elChipContesta(RegresoDelChip.Codigo(-11)) { compuerta.await() }
        blumon.venta = { respuesta }
        val reversosAlPedirla = mutableListOf<Int>()
        lector.alPedirEvidencia = { reversosAlPedirla += blumon.reversos }
        val s = solicitud()
        assertEquals(EventoDeCobro.NoSeCobro, cobrar(s).last())
        prueba.advanceUntilIdle()
        assertEquals(1, blumon.reversos)
        assertEquals("el motor sólo pregunta por la tarjeta con el reverso ya hecho", listOf(1), reversosAlPedirla)
        assertEquals("y no la espera más de 2 s", Ocupacion.LIBRE, motor.ocupacion.value)
        assertNull(fila(s).cierreDelChip)
        compuerta.complete(Unit)
        prueba.advanceUntilIdle()
        assertTrue("se queda en el lector para el siguiente punto seguro", s.id in lector.evidencias)
        assertEquals(EstadoDelIntento.NO_SE_COBRO, fila(s).estado)
    }

    @Test fun `a16 con chip noSalio no escribe NO_SE_ABRIO y la evidencia escribe el cierre de la ranura`() = prueba {
        porChip { it.con(tags = mapOf(0x9F34 to "440301", 0x95 to "0000800000")) }
        elChipContesta(RegresoDelChip.NoSeLlamo)
        val s = solicitud()
        assertTrue(cobrar(s).last() is NoSalioAlBanco)
        assertNull("la ranura sigue abierta", fila(s).lectorCierre)
        prueba.advanceUntilIdle()
        assertEquals(ACREDITADO, fila(s).lectorCierre)
        assertEquals("SIN_RESPUESTA|NO_SE_LLAMO", fila(s).cierreDelChip)
        assertEquals(EstadoDelIntento.NO_SALIO, fila(s).estado)

        // El chip terminó antes de la `Leida`: no hay segunda generación que contar, sólo cómo quedó la ranura.
        lector.alDejar = {}
        val c = solicitud()
        lector.lectura = {
            lector.evidencias[c.id] = EvidenciaCapturada(c.id, null, ACREDITADO)
            ResultadoDeLectura.Cortada(-1, SIN_ACREDITAR, CausaDelChip.TARJETA_RETIRADA)
        }
        cobrar(c)
        prueba.advanceUntilIdle()
        assertEquals(ACREDITADO, fila(c).lectorCierre)
        assertNull(fila(c).cierreDelChip)
    }

    /** La evidencia de A llega entre dos ventas; la de B, dentro de la transacción de `marcarEnviado` de C. */
    @Test fun `a17 la evidencia de A se escribe antes del anotar de B y nunca durante B`() = prueba {
        porChip()
        val operaciones = mutableListOf<String>()
        val a = vendidaSinEvidencia()
        lector.evidencias[a.id] = evidencia(a.id)
        alCommit = { operaciones += it }
        val b = vendidaSinEvidencia()
        assertEquals("$operaciones", listOf("guardarCierreDelChip", "anotar"), operaciones.take(2))
        assertEquals("$operaciones", 1, operaciones.count { it == "guardarCierreDelChip" })
        assertEquals("COMPLETA|RETIRADA", fila(a).cierreDelChip)
        assertEquals(listOf(a.id), lector.guardadas)

        operaciones.clear()
        alCommit = { operaciones += it; if (it == "marcarEnviado") lector.evidencias[b.id] = evidencia(b.id) }
        vendidaSinEvidencia()
        assertTrue("$operaciones", "marcarEnviado" in operaciones)
        assertFalse("$operaciones", "guardarCierreDelChip" in operaciones)
        assertTrue("la de B espera al siguiente punto seguro", b.id in lector.evidencias)
    }

    @Test fun `a17b la primera vuelta de recuperar, duena, escribe la evidencia que tenga el lector y las siguientes no`() = runTest {
        val archivo = File(carpeta.root, "${UUID.randomUUID()}.db")
        val p1 = MundoDelDueno(this, archivo, "p1", chipAbierto = true).also { abiertas += it.db }
        p1.motor.recuperar()
        val a = with(p1) { porChip(); vendidaSinEvidencia() }
        p1.cerrar()
        p1.db.close()
        with(MundoDelDueno(this, archivo, "p2", chipAbierto = true).also { abiertas += it.db }) {
            lector.evidencias[a.id] = evidencia(a.id)
            var alMarcarla: Ocupacion? = null
            lector.alGuardarEvidencia = { alMarcarla = motor.ocupacion.value }
            motor.recuperar()
            assertEquals(listOf(a.id), lector.guardadas)
            assertEquals("antes de abrirle el paso a una venta", Ocupacion.PREPARANDO_TERMINAL, alMarcarla)
            assertEquals("COMPLETA|RETIRADA", fila(a).cierreDelChip)
            lector.evidencias[a.id] = evidencia(a.id)
            motor.recuperar()
            assertEquals(listOf(a.id), lector.guardadas)
            cerrar()
        }
    }

    /** `recuperar` corre a media espera de la respuesta de B (15 s), con la evidencia de A recién llegada. */
    @Test fun `a25 una vuelta de recuperar durante B ENVIADO con la respuesta perdida no escribe evidencias y el reverso de B sale`() = prueba {
        porChip()
        val a = vendidaSinEvidencia()
        blumon.venta = { delay(15_000); SIN_RESPUESTA }
        val b = solicitud()
        val enCurso = prueba.async { cobrar(b) }
        prueba.advanceTimeBy(5_000)
        assertEquals(EstadoDelIntento.ENVIADO, fila(b).estado)
        lector.evidencias[a.id] = evidencia(a.id)
        motor.recuperar()
        assertTrue(lector.guardadas.isEmpty())
        assertEquals(EstadoDelIntento.ENVIADO, fila(b).estado)
        assertEquals(EventoDeCobro.NoSeCobro, enCurso.await().last())
        assertEquals(1, blumon.reversos)
        prueba.advanceUntilIdle()
        assertTrue(lector.guardadas.isEmpty())
        assertNull(fila(a).cierreDelChip)
    }

    /** El primer commit de `guardarCierreDelChip` lanza; los demás pasan. */
    @Test fun `a26 si falla el primer guardado de la evidencia de A la siguiente corrida la escribe una vez antes del anotar de B`() = prueba {
        porChip()
        elChipContesta(RegresoDelChip.Retirada)
        bancoAprueba()
        val operaciones = mutableListOf<String>()
        var guardados = 0
        alCommit = { operaciones += it; if (it == "guardarCierreDelChip" && guardados++ == 0) throw IllegalStateException("no se guardó") }
        val a = solicitud()
        cobrar(a)
        prueba.advanceUntilIdle()
        assertEquals(1, guardados)
        assertTrue("sin commit no se marca", lector.guardadas.isEmpty())
        assertNull(fila(a).cierreDelChip)
        assertEquals(EstadoDelIntento.APROBADO, fila(a).estado)
        operaciones.clear()
        val b = solicitud()
        cobrar(b)
        prueba.advanceUntilIdle()
        assertEquals("$operaciones", listOf("guardarCierreDelChip", "anotar"), operaciones.take(2))
        assertEquals("la de A y la de B, una vez cada una", listOf(a.id, b.id), lector.guardadas)
        assertEquals("COMPLETA|RETIRADA", fila(a).cierreDelChip)
        assertEquals("COMPLETA|RETIRADA", fila(b).cierreDelChip)
    }

    /** Dos cortes con el chip ya leído: se cancela `fondo` y «Cancelar» de la cajera. La tarjeta tarda 1 s más en soltar la ranura. */
    @Test fun `a15b una corrida cortada tras LEIDA escribe su evidencia, sale de intentos y suelta el turno`() {
        val cortes = listOf<Pair<String, suspend MundoDelDueno.(SolicitudDeVenta) -> Unit>>(
            "fondo cancelado" to { trabajo.cancel() },
            "Cancelar" to { assertEquals(ResultadoDelCorte.CORTADO, motor.cortar(it)) },
        )
        for ((caso, corta) in cortes) prueba {
            porChip()
            elChipContesta(RegresoDelChip.NoSeLlamo)
            motor.antesDelPuntoSinRetorno = { awaitCancellation() }
            val s = solicitud()
            // Se comprueba afuera: el motor se traga lo que lance el lector.
            val alPedirla = mutableListOf<EstadoDelIntento>()
            lector.alPedirEvidencia = { alPedirla += fila(s).estado }
            val enCurso = prueba.async { cobrar(s) }
            prueba.advanceTimeBy(2_000)
            corta(s)
            assertTrue(caso, enCurso.await().last() is NoSalioAlBanco)
            prueba.advanceUntilIdle()
            assertEquals("$caso: la fila se cierra antes de esperar a la tarjeta", listOf(EstadoDelIntento.NO_SALIO), alPedirla)
            assertEquals(caso, EstadoDelIntento.NO_SALIO, fila(s).estado)
            assertEquals(caso, "SIN_RESPUESTA|NO_SE_LLAMO", fila(s).cierreDelChip)
            assertEquals(caso, listOf(s.id), lector.guardadas)
            assertFalse(caso, motor.intentos.containsKey(s.id))
            assertEquals(caso, Ocupacion.LIBRE, motor.ocupacion.value)
        }
    }

    /** El lector lanza justo cuando el motor le pide la evidencia. */
    @Test fun `a15c si el lector lanza al pedirle la evidencia el folio sale de intentos y suelta el turno`() = prueba {
        porChip()
        lector.alPedirEvidencia = { throw IllegalStateException("la PAX tronó") }
        val s = vendidaSinEvidencia()
        assertFalse(motor.intentos.containsKey(s.id))
        assertEquals(EstadoDelIntento.APROBADO, fila(s).estado)
        vendidaSinEvidencia() // y la siguiente entra
    }

    /** La aprobación llegó, pero la base está ocupada [durante] ms: se guarda después de los 30 s de la cajera y el final sale tarde. */
    private fun MundoDelDueno.baseOcupadaAlAprobar(durante: Long) {
        val hasta = prueba.currentTime + durante
        alCommit = { if (it == "guardarAprobacion" && prueba.currentTime < hasta) throw SQLiteException("ocupada") }
    }

    /** El buzón se inyecta vencido a los 20 s, con la aprobación leída y todavía sin guardar. */
    @Test fun `a22 tras vencer el buzon un aprobado tardio conserva su estado y la evidencia dice OMITIDO_POR_PLAZO`() = prueba {
        porChip()
        bancoAprueba()
        baseOcupadaAlAprobar(35_000)
        val s = solicitud()
        prueba.launch { delay(20_000); lector.evidencias[s.id] = evidencia(s.id, RegresoDelChip.OmitidoPorPlazo, EntregaAlChip.SIN_RESPUESTA) }
        assertEquals(PorConfirmar(10_000), cobrar(s).last())
        prueba.advanceUntilIdle()
        assertEquals(EstadoDelIntento.APROBADO, fila(s).estado)
        assertEquals("SIN_RESPUESTA|OMITIDO_POR_PLAZO", fila(s).cierreDelChip)
        assertEquals(0, blumon.reversos)
    }

    @Test fun `p9c el Aprobado en vivo y el tardio traen la entrada de la fila`() = prueba {
        val tardias = mutableListOf<Pair<AttemptId, EventoDeCobro>>()
        val oyente = prueba.launch(start = CoroutineStart.UNDISPATCHED) { motor.resolucionesTardias.collect { tardias += it } }
        val sinContacto = cobrar(solicitud()).last() as Aprobado
        assertEquals(Entrada.SIN_CONTACTO, sinContacto.entrada)
        prueba.advanceUntilIdle()
        porChip()
        bancoAprueba()
        val enVivo = cobrar(solicitud()).last() as Aprobado
        assertEquals(Entrada.CHIP, enVivo.entrada)
        assertTrue("$enVivo", "entrada=CHIP" in "$enVivo")
        prueba.advanceUntilIdle()
        baseOcupadaAlAprobar(35_000)
        val s = solicitud()
        assertTrue(cobrar(s).last() is PorConfirmar)
        prueba.advanceUntilIdle()
        assertEquals(Entrada.CHIP, (tardias.last { it.first == s.id }.second as Aprobado).entrada)
        oyente.cancel()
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
        blumon.venta = { sinFondos(it) }
        val rechazada = solicitud()
        assertTrue(cobrar(rechazada).last() is EventoDeCobro.Rechazado)
        prueba.advanceUntilIdle()
        soloSinRespuesta("aprobada", aprobada)
        soloSinRespuesta("rechazada", rechazada)
        assertEquals("sin contacto el cierre se guarda como siempre", ACREDITADO, fila(aprobada).lectorCierre)
    }

    /** Lo que enseña el laboratorio. Que su aviso lance no cambia la venta. */
    @Test fun `a30 con chip el motor entrega la forma del sobre una vez y sin contacto nunca`() = prueba {
        val formas = mutableListOf<Pair<AttemptId, String>>()
        formaDelSobre = { id, forma -> formas += id to forma; error("el aviso del laboratorio truena") }
        val sinContacto = solicitud()
        assertTrue(cobrar(sinContacto).last() is Aprobado)
        prueba.advanceUntilIdle()
        assertEquals("sin contacto", emptyList<Pair<AttemptId, String>>(), formas)

        porChip()
        val conChip = solicitud()
        assertTrue(cobrar(conChip).last() is Aprobado)
        prueba.advanceUntilIdle()
        val (folio, forma) = formas.single()
        assertEquals(conChip.id, folio)
        assertTrue(forma, "dataResponse.authorization:texto:6" in forma)
        assertFalse(forma, "ABC123" in forma)
        assertEquals(EstadoDelIntento.APROBADO, fila(conChip).estado)

        blumon.venta = { SIN_RESPUESTA }
        cobrar(solicitud())
        prueba.advanceUntilIdle()
        assertEquals("sin cuerpo no hay forma", 1, formas.size)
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

    // ───────────── Visa y Amex por chip (bloque 4B): el mismo camino que la Mastercard de arriba ─────────────

    private val visaYAmex = listOf<Pair<Marca, (Long) -> Lectura>>(
        Marca.VISA to LecturasDePrueba::visaChipVenta, Marca.AMEX to LecturasDePrueba::amexChipVenta,
    )

    @Test fun `a31 una venta Visa y una Amex por chip salen al banco, se aprueban y dan CHIP`() {
        for ((marca, tarjeta) in visaYAmex) prueba {
            porChip(tarjeta)
            bancoAprueba()
            val s = solicitud()
            val final = cobrar(s).last()
            assertEquals("$final", marca to Entrada.CHIP, (final as? Aprobado)?.let { it.marca to it.entrada })
            prueba.advanceUntilIdle()
            assertEquals("$marca", 1, blumon.ventas)
            assertTrue("$marca: ${dejadas(s)}", dejadas(s).first() is RespuestaDelBanco.Aprobada)
            val f = fila(s)
            assertEquals(Triple(EstadoDelIntento.APROBADO, marca, Entrada.CHIP), Triple(f.estado, f.marca, f.entrada))
            assertEquals("$marca: sólo la Amex no gasta contador", marca == Marca.AMEX, f.contadorUsado == null)
        }
    }

    /** Blumon encuentra por folio y contador la venta que se reversa; el de la Amex sólo va en `plainData`, así que su reverso lo tiene que copiar. */
    @Test fun `a32 con la respuesta perdida sale el reverso de la Visa y el de la Amex, con el mismo contador de su venta`() {
        for ((marca, tarjeta) in visaYAmex) prueba {
            porChip(tarjeta)
            blumon.venta = { SIN_RESPUESTA }
            val s = solicitud()
            assertEquals("$marca", EventoDeCobro.NoSeCobro, cobrar(s).last())
            prueba.advanceUntilIdle()
            val (venta, reverso) = listOf(blumon.cuerpos, blumon.cuerposDeReverso).map { JsonParser.parseString(it.single()).asJsonObject }
            for (campo in listOf("reference", "entryMode", "authentication", "presentCardData", "dukptData", "plainData"))
                assertEquals("$marca $campo", venta.get(campo), reverso.get(campo))
            assertEquals("$marca", if (marca == Marca.AMEX) 1 else null, reverso.getAsJsonObject("plainData")?.get("realCounter")?.asInt)
            assertEquals("$marca", marca != Marca.AMEX, reverso.has("dukptData"))
            soloSinRespuesta("$marca", s)
        }
    }

    // ───────────── Meses sin intereses (bloque 3): sólo por chip ─────────────

    /** La reserva del lector va después de anotar: lo que se lee ahí es la fila tal como nació. */
    @Test fun `msi7 cada plazo llega igual a la fila y al banco`() = prueba {
        porChip()
        var alAnotar: IntentoEntity? = null
        lector.alReservar = { alAnotar = libreta.buscar(it); true }
        for ((i, plazo) in SolicitudDeVenta.PLAZOS.withIndex()) {
            val s = solicitud().copy(meses = plazo)
            assertTrue("$plazo", cobrar(s).last() is Aprobado)
            prueba.advanceUntilIdle()
            assertEquals("$plazo: una sola venta", i + 1, blumon.ventas)
            assertEquals("la fila al anotar", plazo, alAnotar?.meses)
            val promotion = JsonParser.parseString(blumon.cuerpos.last()).asJsonObject.getAsJsonObject("promotion")
            assertEquals("lo que salió al banco", plazo, promotion?.get("month")?.asInt)
            assertEquals("la fila final", plazo, fila(s).meses)
        }

        val deContado = solicitud()
        assertTrue(cobrar(deContado).last() is Aprobado)
        assertFalse("promotion" in blumon.cuerpos.last())
        assertNull(alAnotar?.meses)
        assertNull(fila(deContado).meses)
    }

    /** El segundo filtro: aunque el lector entregue un toque, a meses no sale, y antes de gastar contador. */
    @Test fun `msi8 a meses una lectura sin contacto no sale al banco`() = prueba {
        val s = solicitud().copy(meses = 3)
        assertEquals(NoSalioAlBanco(MotivoNoSalio.NO_ADMITIDA, null), cobrar(s).last())
        prueba.advanceUntilIdle()
        assertEquals(0, blumon.ventas)
        val contadores = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM contadores").use { it.moveToFirst(); it.getInt(0) }
        assertEquals(0, contadores)
        assertEquals(EstadoDelIntento.NO_SALIO, fila(s).estado)

        assertTrue("la misma de contado sí sale", cobrar(solicitud()).last() is Aprobado)
        assertEquals(1, blumon.ventas)
    }

    /** El primer filtro: con esto el lector ni prende la antena. También con el chip cerrado, donde su respuesta es «no». */
    @Test fun `msi18 a meses el motor reserva solo chip y de contado no`() {
        for (abierto in listOf(true, false)) prueba(chipAbierto = abierto) {
            cobrar(solicitud().copy(meses = 3))
            prueba.advanceUntilIdle()
            cobrar(solicitud())
            assertEquals("chip abierto $abierto", listOf(true, false), lector.reservasSoloChip)
            assertEquals(listOf(abierto, abierto), lector.reservasConChip)
        }
    }

    private companion object {
        const val ARPC = "AABBCCDDEEFF0011"
        const val APROBADA_CON_CHIP = """{"status":true,"id":12345,"dataResponse":{"authorization":"ABC123","batch":"@REF@",""" +
            """"simulation":false,"emvResponseCode":"3030","arpc":"$ARPC"}}"""
        const val PARCIAL = """{"status":true,"id":777,"dataResponse":{"codeResponse":"10","amount":"0.50","simulation":false}}"""
        val SIN_RESPUESTA = Respuesta.SinRespuesta("TIEMPO", true)
    }
}
