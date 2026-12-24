package com.avoqado.motorlab

import com.avoqado.cobropropio.dominio.Operacion
import com.pax.jemv.clcommon.ACType
import com.pax.jemv.clcommon.KernType
import com.pax.jemv.clcommon.RetCode
import com.paxsz.module.emv.process.contact.IEmvTransProcessListener
import com.paxsz.module.emv.process.entity.IssuerRspData
import com.paxsz.module.emv.process.enums.CvmResultEnum
import com.paxsz.module.emv.process.enums.TransResultEnum
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong

/**
 * La PAX de mentira: anota cada llamada y deja guionizar lo que contesta. Lo del contacto se anota con «chip:» ([pasosConChip]) y por
 * omisión falla al preparar, así que el lector recorre sólo la antena.
 */
internal class PaxDeMentira : Pax {
    val llamadas: MutableList<String> = Collections.synchronizedList(mutableListOf())
    var codigoDePreparacion = 0
    var alPreparar: () -> Unit = {}

    /** El hilo en el que corre el guion de un chip, desde que el kernel lee. */
    @Volatile var guion: Thread? = null
    var sondeo: () -> Sondeo = { Sondeo.TARJETA }
    var kernel = Kernel(KernType.KERNTYPE_VIS, 0, TransResultEnum.RESULT_REQ_ONLINE, CvmResultEnum.CVM_NO_CVM)
    var alLeer: () -> Unit = {}
    var tags: Map<Int, ByteArray> = VISA
    var fallaAlParar = false
    var fallaAlCerrar = false
    var alCerrar: () -> Unit = {}

    /** Se abre con el primer `pararSondeo`: así un sondeo «activo» de mentira sabe que lo pararon. */
    val parado = CountDownLatch(1)

    override fun preparar(importeCentavos: Long, operacion: Operacion): Int {
        llamadas += "preparar $importeCentavos" + if (operacion == Operacion.CANCELACION) " para devolver" else ""
        alPreparar()
        return codigoDePreparacion
    }

    override fun sondear(esperaMs: Long): Sondeo {
        llamadas += "sondear $esperaMs"
        return sondeo()
    }

    override fun pararSondeo() {
        llamadas += "pararSondeo"
        parado.countDown()
        alPararSondeo()
        check(!fallaAlParar)
    }

    override fun leerConElKernel(): Kernel {
        llamadas += "kernel"
        alLeer()
        return kernel
    }

    override fun tag(tag: Int): ByteArray? {
        llamadas += "tag"
        return tags[tag]
    }

    override fun cerrarPicc() {
        llamadas += "cerrarPicc"
        alCerrar()
        check(!fallaAlCerrar)
    }

    /** El reloj que los ganchos adelantan, si la prueba lo usa. */
    var reloj: RelojFalso? = null
    var alIniciar: () -> Unit = {}
    var ranura: () -> Boolean = { false }
    var codigoDeContacto = -1
    var alPrepararContacto: () -> Unit = {}
    var alPararSondeo: () -> Unit = {}
    var alCancelarNip: () -> Unit = {}
    var alCerrarIcc: () -> Unit = {}
    var ambos: () -> Gano = { Gano.CHIP }

    /** Un chip que pide el NIP fuera de línea una vez y termina pidiendo el banco. */
    var lecturaDelChip: (IEmvTransProcessListener) -> Kernel = { oyente ->
        oyente.showConfirmCard()
        oyente.onCardHolderPwd(false, 3, byteArrayOf(0))
        Kernel(null, RetCode.EMV_OK, TransResultEnum.RESULT_REQ_ONLINE, CvmResultEnum.CVM_OFFLINE_PIN)
    }
    var tagsDelChip: Map<Int, ByteArray> = MASTERCARD_CON_NIP
    var cargas: (IssuerRspData) -> Cargas = { rsp -> Cargas(if (rsp.authData.isEmpty()) null else true, emptyList()) }
    var segunda: (IssuerRspData) -> Completado? = { completadoDe(RetCode.EMV_OK, ACType.AC_TC, null) }

    /** El objeto que recibió cada llamada. */
    val cargadas: MutableList<IssuerRspData> = Collections.synchronizedList(mutableListOf())
    val completadas: MutableList<IssuerRspData> = Collections.synchronizedList(mutableListOf())

    override fun iniciar() {
        llamadas += "chip:iniciar"
        alIniciar()
    }

    override fun ranuraOcupada(): Boolean {
        llamadas += "chip:ranura"
        return ranura()
    }

    override fun prepararContacto(importeCentavos: Long): Int {
        llamadas += "chip:prepararContacto $importeCentavos"
        alPrepararContacto()
        return codigoDeContacto
    }

    override fun cerrarIcc() {
        llamadas += "chip:cerrarIcc"
        alCerrarIcc()
    }

    override fun cancelarNip() {
        llamadas += "chip:cancelarNip"
        alCancelarNip()
    }

    override fun sondearAmbos(esperaMs: Long): Gano {
        llamadas += "chip:sondearAmbos $esperaMs"
        return ambos()
    }

    /** Contesta con el mismo guion que el sondeo de las dos: sólo cambia cómo se anota. */
    override fun sondearRanura(esperaMs: Long): Gano {
        llamadas += "chip:sondearRanura $esperaMs"
        return ambos()
    }

    override fun leerChip(oyente: IEmvTransProcessListener): Kernel {
        llamadas += "chip:leerChip"
        guion = Thread.currentThread()
        return lecturaDelChip(oyente)
    }

    override fun tagDelChip(tag: Int): ByteArray? {
        llamadas += "chip:tag"
        return tagsDelChip[tag]
    }

    override fun cargarRespuesta(rsp: IssuerRspData): Cargas {
        llamadas += "chip:cargarRespuesta"
        cargadas += rsp
        return cargas(rsp)
    }

    /** Como la de verdad: si [antesDeLlamar] da false no hay segunda generación, y no se anota. */
    override fun segundaGeneracion(rsp: IssuerRspData, antesDeLlamar: () -> Boolean): Completado? {
        if (!antesDeLlamar()) return null
        llamadas += "chip:segundaGeneracion"
        completadas += rsp
        return segunda(rsp)
    }

    /** Las llamadas sin las de los tags ni las del contacto: el orden de la secuencia. */
    fun pasos(): List<String> = pasosConChip().filter { !it.startsWith("chip:") }

    /** Como [pasos], con las del contacto. */
    fun pasosConChip(): List<String> = synchronized(llamadas) { llamadas.filter { it != "tag" } }
}

/** Un reloj que sólo avanza cuando la prueba (o un gancho de [PaxDeMentira]) lo adelanta. */
internal class RelojFalso {
    private val ms = AtomicLong()
    fun ahora(): Long = ms.get()
    fun adelantar(ms: Long) {
        this.ms.addAndGet(ms)
    }
}

internal fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

/** Una Visa de plástico como la mide la PAX: el 9F34 relleno 1E0302 y sin 9F03. PAN de prueba público. */
internal val VISA: Map<Int, ByteArray> = mapOf(
    0x57 to "4111111111111111D291210100000000000F", 0x5F28 to "0484", 0x9F27 to "80", 0x9F26 to "A1B2C3D4E5F60718",
    0x9F37 to "A1B2C3D4", 0x9F36 to "0001", 0x9C to "00", 0x82 to "2000", 0x9F34 to "1E0302", 0x5F2A to "0484",
    0x9F02 to "000000002550", 0x9F1A to "0484", 0x95 to "0000000000", 0x9F10 to "06010A03A00000",
).mapValues { hex(it.value) }

/** Una Mastercard de chip con el NIP fuera de línea verificado (9F34 440302, TVR en ceros). PAN de prueba público. */
internal val MASTERCARD_CON_NIP: Map<Int, ByteArray> = VISA + mapOf(
    0x57 to "5555555555554444D291210100000000000F", 0x84 to "A0000000041010", 0x9F34 to "440302", 0x95 to "0000000000", 0x9F27 to "80",
).mapValues { hex(it.value) }
