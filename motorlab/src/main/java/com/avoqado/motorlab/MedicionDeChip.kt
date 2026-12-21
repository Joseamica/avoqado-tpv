package com.avoqado.motorlab

import com.avoqado.cobropropio.dominio.AttemptId
import com.pax.jemv.clcommon.ACType
import com.pax.jemv.clcommon.OnlineResult
import com.pax.jemv.clcommon.RetCode
import com.paxsz.module.emv.process.contact.CandidateAID
import com.paxsz.module.emv.process.contact.EmvProcess
import com.paxsz.module.emv.process.contact.IEmvTransProcessListener
import com.paxsz.module.emv.process.entity.IssuerRspData
import com.paxsz.module.emv.process.enums.AidsEnum
import com.paxsz.module.emv.process.enums.CvmResultEnum
import com.paxsz.module.emv.process.enums.TransResultEnum
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.reflect.Method
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

// Medición de chip (rumbo A del 26-nov, `docs/audit/2026-11-21-sdk-propio-fase-3/motor-chip-parada.md`): cómo se porta el kernel
// de CONTACTO de la PAX antes de diseñar el chip del motor. Sin dinero y sin red: nada sale a Blumon y la segunda generación se
// cierra con una respuesta inventada. La pantalla sólo enseña tiempos, códigos y los tags de [TAGS_QUE_SE_ENSENAN] en hex: nunca
// la banda, el PAN, el nombre, un criptograma, el ARPC, un script ni el NIP. El NIP nunca se salta: fuera de línea lo pide el
// kernel en el teclado seguro de la terminal (la app no ve los dígitos); en línea no se puede y la medición termina la lectura.
// No toca el motor.

internal enum class ModoDeSondeo(val texto: String) { CHIP("sólo chip"), CHIP_Y_ANTENA("chip + antena") }

internal enum class ModoDeCierre(val texto: String) {
    BANCO_NO_CONTESTO("banco no contestó"),
    APROBADO_DE_MENTIRA("aprobado con datos de mentira"),
    RECHAZO_DE_MENTIRA("rechazo con datos de mentira"),
}

/** Qué lector ganó el sondeo. */
internal enum class Gano { CHIP, ANTENA, VENCIO, PARADO, OTRO }

/**
 * La segunda generación: lo que regresó, el retorno nativo de `EMVCompleteTrans`, el tipo de criptograma (TC/AAC; null si la
 * llamada falló: el `ACType` sería el inicial), si la regla cargó el 91 al kernel (null = no había 91) y cada `EMVSetTLVData`
 * (8A, 89, 91) que regresó ≠ 0, como «8A (código N)».
 */
internal class Completado(
    val kernel: Kernel,
    val ac: String?,
    val entrego91: Boolean?,
    val retNativo: Int,
    val cargasFallidas: List<String> = emptyList(),
)

/** Como lo arma [ChipDeLaTerminal]: sin `EMV_OK` no hay criptograma que valga. */
internal fun completadoDe(ret: Int, ac: Int, entrego91: Boolean?, cargasFallidas: List<String> = emptyList()) =
    Completado(resultadoDeLaSegunda(ret, ac), if (ret == RetCode.EMV_OK) tipoDeAc(ac) else null, entrego91, ret, cargasFallidas)

/**
 * Lo nativo de la medición; lo de verdad es [ChipDeLaTerminal]. Todo corre en el hilo del kernel de la medición, salvo
 * [cancelarNip] y [pararSondeo], que llegan de «Cancelar medición».
 */
internal interface ChipDePrueba {
    /** `getIcc().detect(0)`. Si lanza, NO es «retirada». */
    fun tarjetaPuesta(): Boolean

    /** `EmvProcess.preTransProcess` con la lista de AID de contacto. 0 = bien. */
    fun prepararContacto(importeCentavos: Long): Int

    /** `ClssProcess.preTransProcess`, la misma preparación de la lectura seca. */
    fun prepararAntena(importeCentavos: Long): Int

    /** `polling(ICC, …)` o `polling(ICC_PICC, …)`. */
    fun sondearChip(conAntena: Boolean, esperaMs: Long): Gano

    /** `setIDevice`, el oyente y `startTransProcess(false)`: hasta la primera generación (pedir en línea). */
    fun leerChip(oyente: IEmvTransProcessListener): Kernel

    /** `EmvProcess.getTlv`. La medición sólo pide los de [TAGS_QUE_SE_ENSENAN] (lo vigila `PrivacidadTest`). */
    fun tagDelChip(tag: Int): ByteArray?

    /** La segunda generación: llama [alEntrar] justo antes de `EMVCompleteTrans` y [alSalir] justo después. */
    fun completar(respuesta: IssuerRspData, alEntrar: () -> Unit, alSalir: () -> Unit): Completado

    fun pararSondeo()
    fun cerrarIcc()
    fun cerrarPicc()

    /** `getPed(EPedType.INTERNAL).cancelInput()`. */
    fun cancelarNip()
}

/** ARPC inventado y obvio (el del plan del motor): nunca uno de una tarjeta. */
internal const val ARPC_DE_MENTIRA = "0A1B2C3D4E5F6A7B"

/** Autorización (89) inventada. */
internal const val AUTORIZACION_DE_MENTIRA = "LAB001"

/**
 * Lo único que la medición le pide a la tarjeta al terminar la primera generación, y lo enseña en hex (lo vigila `PrivacidadTest`):
 * 9F34 resultado del CVM · 95 TVR · 9B TSI · 9F33 capacidades de la terminal · 9F27 tipo de criptograma · 9F17 intentos de NIP.
 */
internal val TAGS_QUE_SE_ENSENAN = listOf(0x9F34, 0x95, 0x9B, 0x9F33, 0x9F27, 0x9F17)

/** Lo que la pantalla enseña en grande mientras el kernel captura el NIP fuera de línea. */
internal const val TECLEA_TU_NIP = "TECLEA TU NIP EN EL TECLADO DE LA TERMINAL"

/** El aviso de «Medir» rechazado mientras el Cancelar anterior no regresa; se quita cuando regresa. */
private const val CANCELAR_SIN_REGRESAR =
    "no se acepta «Medir»: el «Cancelar» de la medición anterior no ha regresado; si no regresa, fuerza el cierre de la app y ábrela"

private const val IMPORTE_DE_MEDICION = 2_550L // el de la lectura seca; no cobra
private const val REAPERTURA_MS = 500L
private const val CADA_RETIRO_MS = 200L
private const val CADA_CONSULTA_MS = 1_000L // en la espera del banco: cada cuánto se pregunta si la tarjeta sigue puesta
private const val VISTAZO_MS = 100L // cada cuánto el vigilante vuelve a ver el reloj (un aviso de NIP lo reinicia)

/**
 * Lo que el kernel recibe como «respuesta del banco», sin red. Sin script: con el banco que aprueba, 8A = «00» y 91 = ARPC + 8A,
 * como el SDK; con el que rechaza, 8A = «05» sin autorización ni 91 (un rechazo no trae ARPC).
 */
internal fun respuestaDeMentira(c: ModoDeCierre): IssuerRspData = IssuerRspData().apply {
    when (c) {
        ModoDeCierre.BANCO_NO_CONTESTO -> onlineResult = OnlineResult.ONLINE_FAILED.toByte()
        ModoDeCierre.APROBADO_DE_MENTIRA -> {
            onlineResult = OnlineResult.ONLINE_APPROVE.toByte()
            respCode = "00".toByteArray(Charsets.US_ASCII)
            authCode = AUTORIZACION_DE_MENTIRA.toByteArray(Charsets.US_ASCII)
            authData = (ARPC_DE_MENTIRA + "3030").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        }
        ModoDeCierre.RECHAZO_DE_MENTIRA -> {
            onlineResult = OnlineResult.ONLINE_DENIAL.toByte()
            respCode = "05".toByteArray(Charsets.US_ASCII)
        }
    }
}

/**
 * La regla con la que `EmvProcess.completeTransProcess` decide si le entrega el 91 a la tarjeta (por el AIP según la marca, o
 * porque el CDOL2 lo pide): sus métodos privados, por reflexión, para usar LA MISMA regla y poder decir si se entregó.
 * ponytail: si `:emv` les cambia el nombre, el paso sale «falló» y `MedicionDeChipTest` lo avisa antes.
 */
internal object ReglaDel91 {
    private fun privado(nombre: String, vararg tipos: Class<*>): Method =
        EmvProcess::class.java.getDeclaredMethod(nombre, *tipos).apply { isAccessible = true }

    private val tipoDeAid = privado("getAidType")
    private val porAip = privado("validateIsArpcSupportedByAIP", AidsEnum::class.java)
    private val porCdol2 = privado("isArpcSupportedByCDOL2")

    fun pide(emv: EmvProcess): Boolean = porAip.invoke(emv, tipoDeAid.invoke(emv)) == true || porCdol2.invoke(emv) == true
}

/** El resultado tal como lo arma `completeTransProcess`: ret ≠ 0 ⇒ rechazada con ese código; TC ⇒ aprobada; AAC ⇒ rechazada con 1. */
internal fun resultadoDeLaSegunda(ret: Int, ac: Int): Kernel {
    val aprobada = ret == RetCode.EMV_OK && ac == ACType.AC_TC
    val codigo = if (ret == RetCode.EMV_OK && ac == ACType.AC_AAC) 1 else ret
    val r = if (aprobada) TransResultEnum.RESULT_ONLINE_APPROVED else TransResultEnum.RESULT_ONLINE_CARD_DENIED
    return Kernel(null, codigo, r, CvmResultEnum.CVM_NO_CVM)
}

internal fun tipoDeAc(ac: Int): String = when (ac) {
    ACType.AC_TC -> "TC"
    ACType.AC_AAC -> "AAC"
    ACType.AC_ARQC -> "ARQC"
    else -> "otro ($ac)"
}

/** «Abrió» sólo si el sondeo regresó algo que lo prueba: vencido sin tarjeta, o una tarjeta. PARADO y OTRO, tal cual. */
internal fun textoDeLaReapertura(r: Result<Gano>): String = r.fold(
    { g -> if (g == Gano.VENCIO || g == Gano.CHIP || g == Gano.ANTENA) "abrió · $g" else "$g (no prueba que abrió)" },
    { "no abrió (${it.javaClass.simpleName})" },
)

internal fun hex(b: ByteArray?): String = b?.takeIf { it.isNotEmpty() }?.joinToString("") { "%02X".format(it) } ?: "—"

internal enum class Paso(val texto: String) {
    AL_EMPEZAR("Tarjeta puesta al empezar (icc.detect)"),
    PREPARAR_CHIP("Preparar el kernel de contacto"),
    PREPARAR_ANTENA("Preparar el kernel sin contacto"),
    SONDEO("Sondeo (tope 60 s)"),
    PRIMERA("Lectura y primera generación"),
    CODIGOS("Códigos"),
    EN_LA_ESPERA("Tarjeta puesta en la espera del banco (icc.detect)"),
    SEGUNDA("Segunda generación (paso completo)"),
    NATIVA("EMVCompleteTrans (sólo la llamada nativa)"),
    RETIRO("Retiro de la tarjeta (tope 60 s)"),
    CIERRE("Cierre del lector"),
    REAPERTURA("Segundo sondeo inmediato (0.5 s)"),
    CIERRE_PENDIENTE("Cierre pendiente (reintento)"),
}

/** Una llamada nativa medida, en ms desde el toque. [abandonada] = la medición dejó de esperarla en el tope. */
internal class Llamada(val paso: Paso, val desde: Long, val aviso: Long) {
    var hasta: Long? = null
    var resultado: String? = null
    var abandonada = false
}

/** Cómo terminó: el lector se soltó con un cierre acreditado, o se quedó apartado porque no se pudo cerrar bien. */
internal enum class Desenlace { SUELTO, CIERRE_PENDIENTE }

/** El registro de una medición: sólo tiempos (ms desde el toque) y códigos. Se lee y se escribe bajo su propio candado. */
internal class Medicion(
    val numero: Int,
    val sondeo: ModoDeSondeo,
    val cierre: ModoDeCierre,
    private val t0: Long,
    val tope: Long,
    /** Cuánto se simula que el banco tarda en contestar antes de la segunda generación (0 = nada). */
    val esperaDelBancoMs: Long = 0,
    /** El folio con el que la medición aparta el lector de [LectorPax]. */
    val folio: AttemptId = AttemptId.nuevo(),
) {
    val llamadas = mutableListOf<Llamada>()
    val notas = mutableListOf<String>()

    /** Cuándo el kernel confirmó la tarjeta (`showConfirmCard`, después de leer los datos de la aplicación). */
    var msLectura: Long? = null
    val nip = mutableListOf<String>()

    /** El primer aviso de NIP fuera de línea (ms desde el toque): desde ahí el kernel espera el teclado seguro. */
    var nipPedidoA: Long? = null

    /** El último aviso de NIP (ms desde el toque): el aviso y el tope de la llamada en curso se cuentan desde ahí. */
    var ultimoNipA: Long? = null

    /** La tarjeta pidió un NIP fuera de línea en esta medición, aunque la medición no lo haya pedido en el teclado. */
    var tarjetaPidioNip = false
    var nativa: Llamada? = null

    @Volatile var cancelada = false
    var msCancelar: Long? = null

    /** La llamada que corría al tocar Cancelar (la más adentro: la nativa, si estaba dentro), tomada en ese instante. */
    var vivaAlCancelar: Llamada? = null
    var cancelInput: String? = null
    var stopPolling: String? = null
    var fin: Long? = null

    /** El último cierre del lector salió bien en todos sus pasos (sólo en el hilo del kernel). */
    @Volatile var cierreOk = false
    @Volatile var desenlace: Desenlace? = null

    fun ms(ahora: Long) = ahora - t0
}

internal enum class Ocupacion { A_TIEMPO, TARDE, EN_CURSO, SIGUE_OCUPADA, NO_REGRESO }

/** ¿Siguió ocupando el hilo? `TARDE` = regresó, pero después de [aviso] (también la que regresó ya abandonada). */
internal fun ocupacion(dura: Long, regreso: Boolean, abandonada: Boolean, aviso: Long): Ocupacion = when {
    regreso -> if (dura >= aviso) Ocupacion.TARDE else Ocupacion.A_TIEMPO
    abandonada -> Ocupacion.NO_REGRESO
    dura >= aviso -> Ocupacion.SIGUE_OCUPADA
    else -> Ocupacion.EN_CURSO
}

/** Lo que enseña la pantalla (y lee `uiautomator`). [ahora] es del mismo reloj que el toque. */
internal fun textoDeLaMedicion(m: Medicion, ahora: Long): String = synchronized(m) {
    val t = m.ms(ahora)
    buildString {
        val espera = if (m.esperaDelBancoMs > 0) " · espera del banco: ${m.esperaDelBancoMs / 1000} s" else ""
        appendLine("Medición n.º ${m.numero} · ${m.sondeo.texto} · cierre: ${m.cierre.texto}$espera · sin dinero, sin red")
        for (l in m.llamadas) {
            if (l.paso == Paso.EN_LA_ESPERA && rutinaria(l, t)) continue // una línea por segundo taparía lo demás: sólo las raras
            if (l.paso == Paso.NATIVA) {
                appendLine("  ${l.paso.texto}: ${tiempo(l, t, m.tope)}${restoDelPaso(m, l)}")
                continue
            }
            appendLine("${l.paso.texto}: ${l.resultado ?: "…"} · ${tiempo(l, t, m.tope, l.paso == Paso.PRIMERA && m.nipPedidoA != null)}")
            if (l.paso == Paso.PRIMERA) {
                val insercion = m.llamadas.firstOrNull { it.paso == Paso.SONDEO }?.hasta
                appendLine(
                    "  inserción → lectura: ${entre(insercion, m.msLectura)} · " +
                        "lectura → fin (autenticación, CVM, riesgo y primera generación): ${entre(m.msLectura, l.hasta)}",
                )
                appendLine("Oyente de NIP: " + m.nip.ifEmpty { listOf("no se llamó") }.joinToString("; "))
                m.nipPedidoA?.let { appendLine("  aviso de NIP → regresó la primera generación: ${entre(it, l.hasta)}") }
            }
        }
        m.notas.forEach { appendLine(it) }
        m.msCancelar?.let { c ->
            val viva = m.vivaAlCancelar
            val efecto = when {
                viva == null -> "no había llamada en curso"
                viva.hasta == null -> "«${viva.paso.texto}» sigue sin regresar"
                else -> "«${viva.paso.texto}» regresó a los ${viva.hasta} ms"
            }
            appendLine("Cancelar: a los $c ms · cancelInput ${m.cancelInput ?: "…"} · stopPolling ${m.stopPolling ?: "…"} · $efecto")
        }
        append(
            when {
                m.fin == null -> "En curso ($t ms)"
                m.desenlace == Desenlace.SUELTO -> "Terminada a los ${m.fin} ms · cierre acreditado · lector suelto"
                m.desenlace == Desenlace.CIERRE_PENDIENTE ->
                    "CIERRE PENDIENTE: el lector sigue apartado (la lectura seca y «Medir» se rechazan; «Cobrar» se queda esperando); " +
                        "fuerza el cierre de la app (salir de la pantalla no basta) y ábrela"
                m.llamadas.any { it.abandonada && it.hasta == null } ->
                    "Se dejó de esperar a los ${m.fin} ms · cierre pendiente: el lector sigue apartado hasta que la llamada regrese y se cierre " +
                        "bien; si no regresa, fuerza el cierre de la app (salir de la pantalla no basta) y ábrela"
                else ->
                    "Cerrando el lector antes de soltarlo (${m.fin} ms); si se queda aquí, fuerza el cierre de la app (salir de la pantalla no " +
                        "basta) y ábrela"
            },
        )
    }
}

private fun restoDelPaso(m: Medicion, nativa: Llamada): String {
    val paso = m.llamadas.lastOrNull { it.paso == Paso.SEGUNDA } ?: return ""
    val finNativa = nativa.hasta ?: return ""
    val finPaso = paso.hasta ?: return ""
    return " · resto del paso: ${(finPaso - paso.desde) - (finNativa - nativa.desde)} ms"
}

/** Una consulta de la espera del banco que regresó a tiempo (o que apenas corre) y no falló: no se enseña. */
private fun rutinaria(l: Llamada, t: Long): Boolean {
    val o = ocupacion((l.hasta ?: t) - l.desde, l.hasta != null, l.abandonada, l.aviso)
    return l.resultado?.startsWith("falló") != true && (o == Ocupacion.A_TIEMPO || o == Ocupacion.EN_CURSO)
}

private fun entre(a: Long?, b: Long?): String = if (a != null && b != null) "${b - a} ms" else "—"

/** [nip] = la tarjeta ya pidió el NIP en esta llamada: mientras no regrese, el kernel espera a la persona en el teclado. */
private fun tiempo(l: Llamada, t: Long, tope: Long, nip: Boolean = false): String {
    val dura = (l.hasta ?: t) - l.desde
    return when (ocupacion(dura, l.hasta != null, l.abandonada, l.aviso)) {
        Ocupacion.A_TIEMPO -> "$dura ms"
        Ocupacion.TARDE -> "$dura ms · SIGUIÓ OCUPADA más de ${l.aviso / 1000} s" +
            if (l.abandonada) " y regresó después del tope de ${tope / 1000} s (ALTO)" else ""
        Ocupacion.EN_CURSO -> "en curso ($dura ms)"
        Ocupacion.SIGUE_OCUPADA -> if (nip) "esperando el NIP en el teclado ($dura ms)" else "SIGUE OCUPADA ($dura ms, más de ${l.aviso / 1000} s)"
        Ocupacion.NO_REGRESO -> "NO REGRESÓ en ${tope / 1000} s (ALTO)"
    }
}

private fun textoDelKernel(k: Kernel) = "código ${k.codigo} · ${k.resultado ?: "—"} · CVM ${k.cvm ?: "—"}"

/** Cada tag de [TAGS_QUE_SE_ENSENAN] en hex, en su orden, y lo que dicen 9F34 y 95 del NIP ([nipPedido]: la tarjeta lo pidió). */
private fun textoDeLosCodigos(tags: Map<Int, ByteArray?>, nipPedido: Boolean) =
    tags.entries.joinToString(" · ") { (tag, valor) -> "%X".format(tag) + " " + hex(valor) } +
        " · veredicto del NIP: ${veredictoDelNip(tags[0x9F34], tags[0x95], nipPedido)}"

/**
 * [cierre] = con el que de verdad se cerró (tras Cancelar, «banco no contestó» aunque se hubiera elegido otro). Si
 * `EMVCompleteTrans` falló no se enseña resultado ni criptograma: el SDK le pone «rechazada» a cualquier retorno ≠ 0.
 */
private fun textoDeLaSegunda(c: Completado, cierre: ModoDeCierre): String {
    val el91 = when (c.entrego91) {
        null -> if (cierre == ModoDeCierre.RECHAZO_DE_MENTIRA) "no hay (el rechazo no lo trae)" else "no hay (banco no contestó)"
        true -> if (c.cargasFallidas.any { it.startsWith("91 ") }) "no se pudo cargar al kernel" else "cargado al kernel"
        false -> "no se entregó (el SDK lo omite: ni el AIP ni el CDOL2 lo piden)"
    }
    val fallidas = if (c.cargasFallidas.isEmpty()) "" else " · EMVSetTLVData falló: " + c.cargasFallidas.joinToString()
    val desenlace = if (c.retNativo == RetCode.EMV_OK) {
        "código ${c.kernel.codigo} · ${c.kernel.resultado ?: "—"} · AC ${c.ac ?: "—"}"
    } else {
        "la llamada falló: no hay resultado ni criptograma que valgan"
    }
    return "retorno nativo ${c.retNativo} · $desenlace · 91: $el91$fallidas"
}

private fun falla(t: Throwable) = "falló (${t.javaClass.simpleName})" // sólo la clase: el mensaje puede traer la tarjeta

/**
 * El oyente del kernel de contacto: anota cuándo confirmó la tarjeta y cada vez que pide el NIP, y avisa con [alPedirNip]. Nunca
 * salta el NIP: fuera de línea contesta `EMV_OK` para que el kernel lo pida en el teclado seguro de la terminal; en línea no se
 * puede (no hay banco), así que termina la lectura con `EMV_USER_CANCEL` y lo anota. Si ya se tocó «Cancelar medición» o la
 * medición ya dejó de esperar una llamada, tampoco lo pide: `EMV_USER_CANCEL`, sin aviso y sin marcar el NIP como pedido (sólo
 * [Medicion.tarjetaPidioNip], para el veredicto).
 */
internal class OyenteDeMedicion(
    private val m: Medicion,
    private val ahora: () -> Long,
    private val alPedirNip: (fueraDeLinea: Boolean, intentos: Int) -> Unit,
) : IEmvTransProcessListener {
    override fun onWaitAppSelect(isFirstSelect: Boolean, candList: MutableList<CandidateAID>?): Int = 0 // la primera

    override fun showConfirmCard(): Int {
        synchronized(m) { if (m.msLectura == null) m.msLectura = m.ms(ahora()) }
        return RetCode.EMV_OK
    }

    /**
     * Nunca mira [pinData] (en modo PCI la app no ve dígitos): sólo si es en línea y los intentos que quedan. Decide bajo el candado
     * de la medición, el mismo con el que la medición decide abandonar una llamada: o el NIP se anota primero, o el abandono.
     * Un Cancelar que llega después de esta comprobación ya es «Cancelar con el NIP pedido»: lo atiende el `cancelInput` de `cancelar()`.
     */
    override fun onCardHolderPwd(bOnlinePin: Boolean, leftTimes: Int, pinData: ByteArray?): Int {
        synchronized(m) {
            if (!bOnlinePin) m.tarjetaPidioNip = true
            val porQueNo = when {
                m.cancelada -> "ya se había tocado Cancelar"
                m.llamadas.any { it.abandonada } -> "la medición ya había dejado de esperar"
                else -> null
            }
            if (porQueNo != null) {
                m.nip += "no se pidió: $porQueNo (intentos $leftTimes) a los ${m.ms(ahora())} ms"
                return RetCode.EMV_USER_CANCEL
            }
            val ms = m.ms(ahora())
            m.ultimoNipA = ms
            if (bOnlinePin) {
                m.nip += "en línea: no se puede, la medición termina la lectura (intentos $leftTimes) a los $ms ms"
            } else {
                m.nip += "fuera de línea (intentos $leftTimes) a los $ms ms"
                if (m.nipPedidoA == null) m.nipPedidoA = ms
            }
        }
        // El kernel espera este regreso para seguir (`setCallBackResult`): una falla de la pantalla nunca lo deja sin respuesta, y
        // queda anotada sólo por su clase (su mensaje podría traer algo de la tarjeta).
        runCatching { alPedirNip(!bOnlinePin, leftTimes) }.onFailure {
            synchronized(m) { m.notas += "la pantalla falló al avisar el NIP: ${it.javaClass.simpleName}" }
        }
        return if (bOnlinePin) RetCode.EMV_USER_CANCEL else RetCode.EMV_OK
    }
}

/**
 * «Medir chip (sin dinero)»: una medición a la vez, dueña del lector como un cobro (el folio de [LectorPax]: mientras mide, la
 * lectura seca y «Medir» se rechazan y «Cobrar» se queda esperando; con el lector de otro, «Medir» se rechaza). Cada llamada
 * nativa corre en UN hilo del kernel; la medición la espera hasta [aviso] (la pantalla dice «sigue ocupada», o «esperando el NIP»
 * si la tarjeta lo pidió) y hasta [tope] (dice «no regresó» y ya no toca el lector), contados desde el último aviso de NIP. El folio se suelta en ese mismo hilo y SÓLO con un cierre acreditado: tras una llamada que
 * regresó tarde o un cierre que falló se cierra una vez más, y si tampoco sale bien el lector se queda apartado («cierre
 * pendiente»). Mientras el kernel captura un NIP fuera de línea, [avisoDeNip] dice [TECLEA_TU_NIP].
 */
internal class MedidorDeChip(
    private val chip: ChipDePrueba,
    private val lector: LectorPax,
    private val ahora: () -> Long,
    private val aviso: Long = 10_000,
    private val tope: Long = 120_000,
    private val esperaTarjeta: Long = 60_000,
    private val esperaRetiro: Long = 60_000,
    /** Sólo para las pruebas: corre en el hilo del kernel justo antes de decidir con qué cierre va la segunda generación. */
    private val antesDeCompletar: () -> Unit = {},
) {
    private val kernel = Executors.newSingleThreadExecutor { Thread(it, "motorlab-medicion").apply { isDaemon = true } }
    private val corriendo = AtomicBoolean(false)

    /** Hilos de «Cancelar» que no han regresado: su `cancelInput` le cortaría el teclado a la medición siguiente. */
    private val cancelesVivos = AtomicInteger(0)
    private val _texto = MutableStateFlow("Medir chip: sin tocar")
    val texto: StateFlow<String> = _texto.asStateFlow()
    private val _avisoDeNip = MutableStateFlow<String?>(null)

    /** [TECLEA_TU_NIP] desde que el kernel pide el NIP fuera de línea hasta que regresa la primera generación; si no, null. */
    val avisoDeNip: StateFlow<String?> = _avisoDeNip.asStateFlow()

    @Volatile private var actual: Medicion? = null
    @Volatile private var avisoDeLaPantalla: String? = null
    @Volatile private var medidas = 0

    /** [esperaDelBancoMs] = cuánto se simula que el banco tarda en contestar entre la primera y la segunda generación. */
    fun medir(sondeo: ModoDeSondeo, cierre: ModoDeCierre, esperaDelBancoMs: Long = 0) {
        if (!corriendo.compareAndSet(false, true)) return avisar("no se acepta «Medir»: hay una medición en curso")
        if (cancelesVivos.get() > 0) {
            corriendo.set(false)
            return avisar(CANCELAR_SIN_REGRESAR)
        }
        thread(isDaemon = true, name = "motorlab-medidor") {
            try {
                correr(sondeo, cierre, esperaDelBancoMs)
            } finally {
                corriendo.set(false)
            }
        }
    }

    /**
     * `cancelInput` y luego `stopPolling`, desde otro hilo, para medir qué destraba al kernel; cada uno con la hora en que regresó.
     * Vale mientras la medición no haya terminado; mientras su hilo no regrese, «Medir» se rechaza.
     * Un Cancelar que llega después de que el oyente contestó `EMV_OK` y antes de que el teclado seguro abra puede perderse; lo
     * acota el plazo del teclado (60 s). Se mide en la PAX.
     */
    fun cancelar() {
        val m = actual?.takeIf { it.desenlace == null } ?: return avisar("no hay medición que cancelar")
        val ya = synchronized(m) {
            (m.msCancelar != null).also {
                if (!it) {
                    m.msCancelar = m.ms(ahora())
                    m.vivaAlCancelar = m.llamadas.lastOrNull { l -> l.hasta == null } // en ese instante, no por horas en ms
                }
            }
        }
        if (ya) return avisar("ya se pidió cancelar")
        m.cancelada = true
        publicar()
        cancelesVivos.incrementAndGet()
        thread(isDaemon = true, name = "motorlab-cancelar") {
            var sondeo = "no se llamó: el lector ya no era de esta medición"
            try {
                val nip = intento { chip.cancelarNip() }
                synchronized(m) { m.cancelInput = "$nip a los ${m.ms(ahora())} ms" }
                publicar()
                // Justo antes y bajo el candado del lector: si la medición ya lo soltó, este stopPolling no cae en el sondeo de otro.
                lector.siEsDueno(m.folio) { sondeo = intento { chip.pararSondeo() } + " a los ${m.ms(ahora())} ms" }
            } finally {
                cancelesVivos.decrementAndGet() // antes de escribir que regresó: cuando la pantalla lo dice, «Medir» ya se acepta
            }
            synchronized(m) { m.stopPolling = sondeo }
            publicar()
        }
    }

    private fun correr(sondeo: ModoDeSondeo, cierre: ModoDeCierre, esperaDelBancoMs: Long) {
        val m = Medicion(medidas + 1, sondeo, cierre, ahora(), tope, esperaDelBancoMs)
        if (!lector.siguienteFolio(m.folio)) {
            return avisar("no se acepta «Medir»: el lector tiene otro dueño (un cobro, una lectura seca o una medición sin cerrar)")
        }
        medidas++
        avisoDeLaPantalla = null
        actual = m
        try {
            pasos(m)
        } finally {
            corriendo.set(false) // antes de que la pantalla diga que terminó: un «Medir» que llegue después ya no choca con ésta
            synchronized(m) { m.fin = m.ms(ahora()) }
            // En el hilo del kernel, detrás de cualquier llamada que no haya regresado. El lector sólo se suelta con un cierre
            // acreditado: si no lo hubo (una llamada abandonada o un cierre que falló), se intenta una vez más aquí.
            kernel.execute {
                if (!m.cierreOk) anotar(m, nueva(m, Paso.CIERRE_PENDIENTE, aviso), { it }) { cerrar(m, m.sondeo == ModoDeSondeo.CHIP_Y_ANTENA) }
                if (m.cierreOk) lector.soltarFolio(m.folio)
                m.desenlace = if (m.cierreOk) Desenlace.SUELTO else Desenlace.CIERRE_PENDIENTE
                publicar()
            }
            publicar()
        }
    }

    /** En orden; `null` de [llamada] = no regresó en el tope: ya no se toca el lector hasta que regrese. */
    private fun pasos(m: Medicion) {
        val conAntena = m.sondeo == ModoDeSondeo.CHIP_Y_ANTENA
        // Si ya había una tarjeta, se sigue: lo que se mide es qué hace el sondeo con ella.
        llamada(m, Paso.AL_EMPEZAR, { if (it) "sí, ya había una tarjeta puesta" else "no" }) { chip.tarjetaPuesta() } ?: return
        val contacto = llamada(m, Paso.PREPARAR_CHIP, { "código $it" }) { chip.prepararContacto(IMPORTE_DE_MEDICION) } ?: return
        if (conAntena) {
            val antena = llamada(m, Paso.PREPARAR_ANTENA, { "código $it" }) { chip.prepararAntena(IMPORTE_DE_MEDICION) } ?: return
            if (antena.getOrNull() != RetCode.EMV_OK) {
                nota(m, "No medible: falló preparar la antena (no se sondeó)")
                llamada(m, Paso.CIERRE, { it }) { cerrar(m, true) }
                return
            }
        }
        if (contacto.getOrNull() == RetCode.EMV_OK && !m.cancelada && !leer(m, conAntena)) return
        llamada(m, Paso.CIERRE, { it }) { cerrar(m, conAntena) } ?: return
        llamada(m, Paso.REAPERTURA, { it }) { // el mismo modo que el primero
            "${textoDeLaReapertura(runCatching { chip.sondearChip(conAntena, REAPERTURA_MS) })} · cierre: ${cerrar(m, conAntena)}"
        }
    }

    /** `false` = una llamada no regresó. */
    private fun leer(m: Medicion, conAntena: Boolean): Boolean {
        val gano = llamada(m, Paso.SONDEO, { it.name }, esperaTarjeta + aviso) { chip.sondearChip(conAntena, esperaTarjeta) } ?: return false
        if (gano.getOrNull() != Gano.CHIP) return true
        if (m.cancelada) {
            nota(m, "No entró al kernel: se tocó Cancelar")
            return true
        }
        val oyente = OyenteDeMedicion(m, ahora) { fueraDeLinea, _ ->
            _avisoDeNip.value = if (fueraDeLinea) TECLEA_TU_NIP else null
            publicar() // la nota del NIP sale ya, sin esperar el aviso de 10 s
        }
        val primera = llamada(m, Paso.PRIMERA, ::textoDelKernel) {
            try {
                chip.leerChip(oyente)
            } finally {
                _avisoDeNip.value = null // regresó la primera generación (o falló): el teclado seguro ya no espera
            }
        } ?: return false
        val k = primera.getOrNull()
        if (k != null) { // con cualquier código: un NIP que vence o se cancela también deja su 9F34, 95 y 9F17
            // `describir` corre en `anotar`, bajo el candado de la medición: ahí ya es seguro leer `tarjetaPidioNip`.
            llamada(m, Paso.CODIGOS, { textoDeLosCodigos(it, m.tarjetaPidioNip) }) {
                TAGS_QUE_SE_ENSENAN.associateWith(chip::tagDelChip)
            } ?: return false
            val pideEnLinea = k.codigo == RetCode.EMV_OK && k.resultado == TransResultEnum.RESULT_REQ_ONLINE
            if (pideEnLinea && m.cancelada) {
                nota(m, "Sin segunda generación: se tocó Cancelar")
            } else if (pideEnLinea) {
                val elegido = if (m.esperaDelBancoMs > 0) esperarAlBanco(m) ?: return false else m.cierre
                llamada(m, Paso.SEGUNDA, { (c, usado) -> textoDeLaSegunda(c, usado) }) {
                    // En el hilo del kernel, justo antes de completar: también cuenta un Cancelar que llegó después de la espera.
                    // Decidir aquí ES entrar a la segunda generación: un Cancelar posterior es «Cancelar durante la segunda
                    // generación», y la línea «Cancelar: …» de la pantalla lo dice.
                    antesDeCompletar()
                    val usado = if (m.cancelada && elegido != ModoDeCierre.BANCO_NO_CONTESTO) {
                        nota(m, "Cancelar llegó antes de la segunda generación: se cierra con «${ModoDeCierre.BANCO_NO_CONTESTO.texto}»")
                        ModoDeCierre.BANCO_NO_CONTESTO
                    } else {
                        elegido
                    }
                    chip.completar(respuestaDeMentira(usado), { entraNativa(m) }, { saleNativa(m) }) to usado
                } ?: return false
            }
        }
        return llamada(m, Paso.RETIRO, { it }, esperaRetiro + aviso) { esperarRetiro(m) } != null
    }

    /**
     * La espera del banco, en este hilo (nunca en el del kernel): cada segundo pregunta si la tarjeta sigue puesta, cada consulta
     * con su aviso y su tope como cualquier llamada nativa, y anota cuándo dejó de estar; la segunda generación va igual, puesta o
     * no. Cancelar la corta y entonces se cierra con «banco no contestó», nunca con el aprobado. `null` = una consulta no regresó.
     */
    private fun esperarAlBanco(m: Medicion): ModoDeCierre? {
        val desde = ahora()
        var siguiente = desde
        var consultas = 0
        var retirada = false
        while (!m.cancelada && ahora() - desde < m.esperaDelBancoMs) {
            val t = ahora()
            if (t < siguiente) {
                Thread.sleep(minOf(siguiente - t, VISTAZO_MS)) // Cancelar se nota en menos de VISTAZO_MS
                continue
            }
            siguiente = t + CADA_CONSULTA_MS
            consultas++
            val puesta = llamada(m, Paso.EN_LA_ESPERA, { if (it) "sí" else "no" }) { chip.tarjetaPuesta() } ?: return null
            if (!retirada && puesta.getOrNull() == false) { // si `detect` lanza, NO es «retirada»
                retirada = true
                nota(m, "retirada durante la espera a los ${m.ms(t)} ms")
            }
        }
        nota(m, "Espera del banco: ${ahora() - desde} ms, icc.detect cada segundo ($consultas veces)")
        if (!m.cancelada) return m.cierre
        nota(m, "Cancelar cortó la espera del banco: la segunda generación se cierra con «${ModoDeCierre.BANCO_NO_CONTESTO.texto}»")
        return ModoDeCierre.BANCO_NO_CONTESTO
    }

    private fun entraNativa(m: Medicion) {
        synchronized(m) { m.nativa = nueva(m, Paso.NATIVA, aviso) }
    }

    private fun saleNativa(m: Medicion) {
        synchronized(m) { m.nativa?.hasta = m.ms(ahora()) }
    }

    /** El plazo se revisa también cuando `detect` dice «sin tarjeta» tarde: pasado el plazo nunca es «retirada». */
    private fun esperarRetiro(m: Medicion): String {
        val limite = ahora() + esperaRetiro
        while (true) {
            val puesta = chip.tarjetaPuesta() // si lanza, el paso sale «falló»: un error del lector NO es «retirada»
            when {
                ahora() >= limite -> return "no la retiraron en ${esperaRetiro / 1000} s" +
                    if (puesta) "" else " (detect dijo «sin tarjeta» ya vencido el plazo)"
                !puesta -> return "retirada"
                m.cancelada -> return "dejó de esperar: se tocó Cancelar"
            }
            Thread.sleep(CADA_RETIRO_MS)
        }
    }

    /** Cada paso con su resultado; nunca se traga un error (el laboratorio viejo lo hacía). Anota si quedó acreditado. */
    private fun cerrar(m: Medicion, conAntena: Boolean): String {
        val fallas = listOfNotNull(
            falloDe("stopPolling") { chip.pararSondeo() },
            falloDe("icc.close") { chip.cerrarIcc() },
            if (conAntena) falloDe("picc.close") { chip.cerrarPicc() } else null,
        )
        m.cierreOk = fallas.isEmpty()
        return if (fallas.isEmpty()) "todo bien" else "falló: " + fallas.joinToString()
    }

    private fun falloDe(que: String, b: () -> Unit): String? = runCatching(b).exceptionOrNull()?.let { "$que (${it.javaClass.simpleName})" }

    private fun intento(b: () -> Unit): String = runCatching(b).fold({ "bien" }, ::falla)

    private fun nota(m: Medicion, texto: String) {
        synchronized(m) { m.notas += texto }
    }

    private fun nueva(m: Medicion, paso: Paso, avisoMs: Long): Llamada =
        Llamada(paso, m.ms(ahora()), avisoMs).also { synchronized(m) { m.llamadas += it } }

    /** Corre [b] aquí mismo y anota su resultado y la hora en que regresó. */
    private fun <T> anotar(m: Medicion, l: Llamada, describir: (T) -> String, b: () -> T): Result<T> =
        runCatching(b).also { r ->
            synchronized(m) {
                l.resultado = r.fold(describir, ::falla)
                l.hasta = m.ms(ahora())
            }
        }

    /**
     * Corre [b] en el hilo del kernel y lo espera hasta [avisoMs] y luego hasta [tope], contados desde que empezó o desde el último
     * aviso de NIP (lo que la persona tarda en teclear no es el kernel ocupado). `null` = no regresó (queda abandonada).
     */
    private fun <T> llamada(m: Medicion, paso: Paso, describir: (T) -> String, avisoMs: Long = aviso, b: () -> T): Result<T>? {
        val l = nueva(m, paso, avisoMs)
        val f = kernel.submit(Callable { anotar(m, l, describir, b) })
        publicar()
        var avisado = false
        while (true) {
            // Leer el plazo y abandonar, bajo el candado con el que el oyente anota un NIP: si lo acaba de anotar, ya no está
            // vencido y se sigue esperando; si se abandona primero, el oyente ya no pide el NIP ni pone el aviso.
            val pasado = synchronized(m) {
                val p = m.ms(ahora()) - maxOf(l.desde, m.ultimoNipA ?: l.desde)
                if (p >= maxOf(tope, avisoMs)) m.llamadas.filter { it.hasta == null }.forEach { it.abandonada = true }
                p
            }
            if (pasado >= maxOf(tope, avisoMs)) break
            if (!avisado && pasado >= avisoMs) {
                avisado = true
                publicar() // «sigue ocupada»
            }
            val limite = if (avisado) maxOf(tope, avisoMs) else avisoMs
            esperar(f, minOf(limite - pasado, VISTAZO_MS))?.let { r ->
                publicar()
                return r
            }
        }
        _avisoDeNip.value = null // ya abandonada: la medición ya no espera el teclado
        publicar()
        return null
    }

    private fun <T> esperar(f: Future<T>, ms: Long): T? = try {
        f.get(ms, TimeUnit.MILLISECONDS)
    } catch (_: TimeoutException) {
        null
    }

    private fun avisar(texto: String) {
        avisoDeLaPantalla = texto
        publicar()
    }

    @Synchronized private fun publicar() {
        val medicion = actual?.let { textoDeLaMedicion(it, ahora()) } ?: "Medir chip: sin tocar"
        // Después del texto: si éste ya dice que el Cancelar regresó, aquí ya no queda ninguno vivo y su aviso no sale.
        val aviso = avisoDeLaPantalla?.takeIf { it != CANCELAR_SIN_REGRESAR || cancelesVivos.get() > 0 }
        _texto.value = listOfNotNull(aviso?.let { "Aviso: $it" }, medicion).joinToString("\n")
    }
}
