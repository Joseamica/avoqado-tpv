package com.jaac.avoqado_tpv.features.onlineorders.domain

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant

/** Las dos listas de «Pedidos por pagar»: lo que falta cobrar y lo ya pagado que falta entregar. */
enum class SeccionDeFolios(val clave: String) {
    POR_PAGAR("toPay"),
    POR_ENTREGAR("toDeliver"),
}

// Serializable: viajan en la comanda del cobro ([ComandaDeFolio]) por el `SavedStateHandle` de la navegación.
data class FolioModificador(val nombre: String, val cantidad: Int) : java.io.Serializable

data class FolioProducto(
    val nombre: String,
    val cantidad: Int,
    val nota: String?,
    val extras: List<FolioModificador>,
    /** R76: precio por pieza y total del renglón en pesos; null si el SERVIDOR no los manda. */
    val precioUnitario: BigDecimal? = null,
    val total: BigDecimal? = null,
    /** Un paquete de clases: se cobra y se ve en el folio, pero la cocina no lo prepara (hz:3a184f5b:D7). */
    val esPaquete: Boolean = false,
) : java.io.Serializable {
    /** Lo que se pinta a la derecha del renglón: su total, o la pieza por la cantidad; null si no hay precio. */
    val precioDelRenglon: BigDecimal?
        get() = total ?: precioUnitario?.multiply(BigDecimal(cantidad))?.setScale(2, RoundingMode.HALF_UP)
}

/**
 * Lo que el cobro de un folio lleva consigo (llave `folio` de las pantallas de cobro): basta para aceptarlo e imprimir su
 * comanda de apoyo después de cobrar (P4). Serializable porque viaja por el `SavedStateHandle`.
 */
data class ComandaDeFolio(
    val orderId: String,
    val orderNumber: String,
    val nombre: String?,
    val nota: String?,
    val renglones: List<FolioProducto>,
    /** Parte 2 (mockup 2e·3): lo que se acaba de pagar con saldo en esta pantalla, para «ya pagó $X con saldo»; null si no se sabe. */
    val pagadoConSaldo: BigDecimal? = null,
    /** Parte 2 (Codex r5 F2): lo que la cuenta ya tiene pagado según el SERVIDOR (total − falta); sobrevive a que la app muera. */
    val yaPago: BigDecimal? = null,
    /** hz:a5bfc2b4:D1: es para cuando termine una clase ([Salida]): al cobrarlo no se imprime aquí; su papel lo saca el vigía a su hora. */
    val esDeSalida: Boolean = false,
) : java.io.Serializable

/**
 * hz:a5bfc2b4:D1: un pedido para cuando termine una clase: se paga al llegar y el SERVIDOR lo suelta solo a su hora. [sale] = a qué hora;
 * sólo viene mientras espera, ya pagado (y no si se devolvió completa: ésa ya no se prepara). [prepararA] = a qué hora se prepararía uno
 * por pagar; no espera nada todavía.
 */
data class Salida(val hora: Instant, val clase: String?, val sale: Instant? = null, val prepararA: Instant? = null)

/** S14 (parte 2): una fila de descuento de la cuenta del folio (premio, cupón, puntos…), en pesos. */
data class BeneficioDeFolio(val nombre: String, val monto: BigDecimal)

/**
 * Un folio de la tienda en línea («W7KQ2»). El SERVIDOR manda el dinero en PESOS (número JSON); aquí queda en [BigDecimal]
 * exacto con 2 decimales. [faltaCentavos] es lo que hay que cobrar hoy («Falta $X» si hay abono), nunca el total.
 *
 * `orderId` es la CUENTA: es la llave de aceptar, listo, entregado, cancelar e imprimir.
 */
data class Folio(
    val orderId: String,
    val onlineOrderId: String?,
    /** El folio que dice la clienta, tal como llega («W7KQ2»). */
    val folio: String,
    val estado: String,
    val nombre: String?,
    val telefono: String?,
    val nota: String?,
    val creadoEn: Instant?,
    /** Cuándo vence si nadie lo paga; la pantalla lo compara con la hora del SERVIDOR ([EstadoDeFolios.desfaseDelServidorMs]). */
    val venceEn: Instant?,
    /** Cuándo se pagó (para «Pagado a las HH:MM»); null si el SERVIDOR no lo manda. */
    val pagadoEn: Instant? = null,
    val total: BigDecimal,
    val falta: BigDecimal,
    val estadoDePago: String?,
    val necesitaImprimir: Boolean,
    val productos: List<FolioProducto>,
    /** S14 (parte 2): el nombre corto de la clienta dueña de la cuenta («Ana L.»); null sin cuenta o con un SERVIDOR viejo. */
    val cliente: String? = null,
    /** S14: las filas de descuento de la cuenta (hasta 10, en el orden en que se aplicaron). */
    val beneficios: List<BeneficioDeFolio> = emptyList(),
    /** S14: cuántas filas de descuento tiene la cuenta; si pasa de [beneficios], se dice «y N más». */
    val beneficiosTotal: Int = 0,
    /** D661 (Ruling 36): «No lo recogió», «Devolviendo…» o «Devuelto»; null sin marca o con un SERVIDOR viejo. */
    val marca: MarcaDeCierre? = null,
    /** hz:a5bfc2b4:D1: se paga al llegar y se prepara a la salida de su clase; con la clase cancelada llega sin [salida]. */
    val esDeSalida: Boolean = false,
    val salida: Salida? = null,
) {
    val totalCentavos: Long get() = total.centavos()
    val faltaCentavos: Long get() = falta.centavos()

    /** Lo que ya abonó (total - falta), nunca negativo. */
    val abono: BigDecimal get() = (total - falta).coerceAtLeast(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP)
    val tieneAbono: Boolean get() = abono.signum() > 0 && falta.signum() > 0

    /**
     * hz:a5bfc2b4:D1: en «Por entregar», ya pagado y esperando la hora de su salida: el SERVIDOR lo manda con [salida] hasta que lo suelta
     * (uno por pagar también la trae). Todavía no se prepara ni se entrega, y no cuenta como «Por entregar».
     */
    val esperaSuHora: Boolean get() = salida != null
}

private fun BigDecimal.centavos(): Long = setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact()

/** D661 (Ruling 36): cómo se cerró un pedido pagado en línea. Con cualquiera, ya no se ofrece «Listo» ni «Entregado». */
enum class MarcaDeCierre(val texto: String) {
    DEVUELTO("Reembolsado"),
    DEVOLVIENDO("Reembolsando…"),
    NO_LO_RECOGIO("No lo recogió"),
}

/** Ruling 36: `refundedAt` > `refundRequestedAt` > `notPickedUpAt`. PURA. */
fun marcaDeCierre(noLoRecogio: Boolean, devolviendo: Boolean, devuelto: Boolean): MarcaDeCierre? = when {
    devuelto -> MarcaDeCierre.DEVUELTO
    devolviendo -> MarcaDeCierre.DEVOLVIENDO
    noLoRecogio -> MarcaDeCierre.NO_LO_RECOGIO
    else -> null
}

/**
 * D661: un pedido pagado con tarjeta en línea en «No, entran solos» que espera que una caja lo abra (abrirlo = cobrarlo; lo cobra el
 * SERVIDOR, nunca el lector de esta terminal). [cobrando] = otra caja lo está cobrando ahora: no se abre otra vez.
 */
data class TarjetaPorAbrir(
    val orderId: String,
    val folio: String,
    val nombre: String?,
    /** En pesos, como lo manda el SERVIDOR. */
    val total: BigDecimal,
    val creadoEn: Instant?,
    val cobrando: Boolean,
)

/** D661: un pedido cobrado cuya comanda falta (`comandasPorImprimir`); sus renglones se leen aparte. */
data class ComandaPorImprimir(val orderId: String, val folio: String)

/** Lo que dice la lista de un pagado en línea es de una lectura EN VIVO si llegó hace menos de esto (la ventana del SERVIDOR, 90 s). */
const val EDAD_MAXIMA_PARA_AVISAR_MS = 90_000L

/**
 * D661 (Ruling 19): los pagados en línea que AVISAN (los que suenan y dicen el recuadro y la banda): sólo de una lectura en vivo —sin
 * red, tras un 4xx o con la copia vieja, nada— y sin los que otra caja está cobrando. PURA.
 */
fun tarjetasQueAvisan(estado: EstadoDeFolios, ahoraMs: Long): List<TarjetaPorAbrir> {
    val leidaEn = estado.actualizadoEnMs ?: return emptyList()
    if (estado.sinConexion || estado.desactualizado || ahoraMs - leidaEn > EDAD_MAXIMA_PARA_AVISAR_MS) return emptyList()
    return estado.tarjetasPorAbrir.filterNot { it.cobrando }
}

/**
 * [alLlegar] = cuántos «Se prepara al llegar» vivos; [alLlegarCoincidencias] sólo viene con una búsqueda (`q`). Un SERVIDOR viejo: 0 y null.
 * hz:a5bfc2b4:D1: [enEspera] = de [porEntregar], los que esperan su hora; [yaTocaEntregar], los demás.
 */
data class ConteoDeFolios(
    val porPagar: Int = 0,
    val porEntregar: Int = 0,
    val alLlegar: Int = 0,
    val alLlegarCoincidencias: Int? = null,
    val enEspera: Int = 0,
) {
    val yaTocaEntregar: Int get() = porEntregar - enEspera
}

/** Cómo terminó un guardado que ya no espera: venció su vale o lo canceló la clienta. Sin desenlace = vivo. */
enum class DesenlaceDeGuardado { VENCIDO, CANCELADO }

/**
 * «Se prepara al llegar»: un pedido guardado antes de abrir caja, sin cuenta todavía. Va aparte de [Folio] (no tiene `orderId`) y NO
 * entra a [SeccionDeFolios]: el vigía recorre sus valores y un guardado ahí rompería `de(seccion)`. [total] en pesos, 2 decimales.
 *
 * hz:be9ff982:D1: también uno que la clienta YA pagó con tarjeta en línea y espera a que llegue. Ése trae [orderId] (su cuenta) y no
 * [guardadoId]; uno guardado, al revés. Qué renglón es lo dice [orderId], nunca [pagado]: con cuenta no se cobra ni se cancela en caja.
 */
data class Guardado(
    val guardadoId: String?,
    val folio: String,
    val nombre: String?,
    val total: BigDecimal,
    val productos: List<FolioProducto>,
    val valeHasta: Instant?,
    val abrimos: Instant?,
    val creadoEn: Instant?,
    val desenlace: DesenlaceDeGuardado?,
    /** hz:a5bfc2b4:D1: para qué salida de clase lo pidió; null en uno para cuando llegue. */
    val salida: Salida? = null,
    val orderId: String? = null,
    /** Sólo con el cargo ya cobrado. Con [orderId] y `false`, el banco todavía no lo confirma. */
    val pagado: Boolean = false,
) {
    /** La llave del renglón, la misma `clave` del SERVIDOR: [folio] se puede repetir y [guardadoId] falta en uno pagado. */
    val clave: String get() = if (orderId != null) "p:$orderId" else "g:$guardadoId"
}

/** Lo que pasó al tocar «Ya llegó». Sólo [Cobrar], [Entregar] y [EnEspera] llevan cuenta: ninguna otra rama invita a cobrar una venta nueva si pudo nacer la cuenta. */
sealed interface ResultadoYaLlego {
    /**
     * `OK` sin pagar · `YA_LLEGO` + `POR_PAGAR`: la cuenta ya existe y se cobra como un folio de «Por pagar». Permisos 4d-2 (Codex código
     * r1 #1): con el PIN de un gerente, [puedeCobrar] = si ESTA sesión puede cobrar según el SERVIDOR ahora; null = no lo dijo.
     */
    data class Cobrar(val orderId: String, val folio: String, val puedeCobrar: Boolean? = null) : ResultadoYaLlego
    /** `OK` pagado ([enCero]: total en $0) · `YA_LLEGO` + `POR_ENTREGAR`. */
    data class Entregar(val orderId: String, val folio: String, val enCero: Boolean) : ResultadoYaLlego
    /** hz:a5bfc2b4:D1 · `EN_ESPERA`: ya está pagado y el SERVIDOR lo suelta solo a la hora de su salida: ni se cobra ni se entrega ahora. */
    data class EnEspera(val orderId: String, val folio: String, val salida: Salida?) : ResultadoYaLlego
    data object YaEntregado : ResultadoYaLlego
    data object SeCancelo : ResultadoYaLlego
    data object Vencido : ResultadoYaLlego
    /** hz:be9ff982:D1 · `VENCIDO_PAGADO`: pasó su hora y ya está pagado: lo resuelve el dueño desde el panel. */
    data object VencidoPagado : ResultadoYaLlego
    /** hz:be9ff982:D1 · `CONFIRMANDO_PAGO`: el banco todavía no contesta; se puede volver a tocar. */
    data object ConfirmandoPago : ResultadoYaLlego
    /** hz:be9ff982:D1 · 409 `PAYMENT_REQUIRED`: su cuenta cambió. [mensaje] es el del SERVIDOR y se enseña tal cual; nunca se cobra en caja. */
    data class FaltaUnPago(val mensaje: String) : ResultadoYaLlego
    /** [antes] y [ahora] llegan como texto en pesos y se reenvían tal cual; [quitar] = beneficios que ya no aplican. */
    data class CambioDeTotal(val antes: String, val ahora: String, val quitar: List<String>, val fichaInactiva: Boolean) : ResultadoYaLlego
    data class NoDisponible(val productos: List<String>) : ResultadoYaLlego
    data object NoSePuede : ResultadoYaLlego
    /** Un `outcome` (o una respuesta sin sus campos) que esta versión no entiende: la cuenta pudo nacer, se revisa con el gerente. */
    data object Desconocido : ResultadoYaLlego
    data object YaNoEsta : ResultadoYaLlego
    data object SinRespuesta : ResultadoYaLlego
    /** 403 de permiso. [conPin]: el negocio tiene prendido el PIN de gerente (el SERVIDOR lo dice en ese mismo 403); sin él no se promete. */
    data class SinPermiso(val conPin: Boolean) : ResultadoYaLlego
    data class Rechazo(val mensaje: String) : ResultadoYaLlego
    /** Permisos 4d-2: el PIN del gerente ya no sirve (vencido, usado, de otro gerente que ya no puede); [texto] es el del SERVIDOR. */
    data class NoSirveElPin(val texto: String) : ResultadoYaLlego
}

/** [NoSirveElPin] (Permisos 4d-2): el PIN del gerente ya no sirve; se pide otro. [NoSirveElPin.texto] es el del SERVIDOR (Codex código r1 #5). */
sealed interface ResultadoCancelarGuardado {
    data object CANCELADO : ResultadoCancelarGuardado
    data object CANCELADO_POR_CLIENTA : ResultadoCancelarGuardado
    data object YA_LLEGO : ResultadoCancelarGuardado
    data object VENCIDO : ResultadoCancelarGuardado
    data object YA_NO_ESTA : ResultadoCancelarGuardado
    data object SIN_RESPUESTA : ResultadoCancelarGuardado
    /** Como [ResultadoYaLlego.SinPermiso]. */
    data class SIN_PERMISO(val conPin: Boolean) : ResultadoCancelarGuardado
    data object RECHAZO : ResultadoCancelarGuardado
    data class NoSirveElPin(val texto: String) : ResultadoCancelarGuardado
}

/** La sección «Se prepara al llegar» se pinta con la lista o con el conteo, nunca con `showTile` (el SERVIDOR no cuenta guardados ahí). */
fun hayAlLlegar(e: EstadoDeFolios): Boolean = e.alLlegar.isNotEmpty() || e.counts.alLlegar > 0

/** Una respuesta de `GET …/to-pay`, ya traducida. */
data class PaginaDeFolios(
    val horaDelServidor: Instant?,
    val showTile: Boolean,
    /** Cada cuántos segundos debe volver a preguntar (30 con el recuadro, 600 sin él). */
    val pollSeconds: Int?,
    val conteo: ConteoDeFolios,
    val porPagar: List<Folio>,
    val porEntregar: List<Folio>,
    /** Cursor de la página siguiente de cada sección; sin llave = no hay más. */
    val siguientes: Map<SeccionDeFolios, String>,
    /** D661: los pagados en línea por abrir (tope 50 del SERVIDOR, del más viejo al más nuevo). */
    val tarjetasPorAbrir: List<TarjetaPorAbrir> = emptyList(),
    /** D661: lo cobrado en línea cuya comanda falta (últimas 24 h, tope 50); no depende de la página. */
    val comandasPorImprimir: List<ComandaPorImprimir> = emptyList(),
    /** «Se prepara al llegar»: los guardados de esta página (vivos, vencidos y cancelados recientes) y el cursor de la siguiente. */
    val alLlegar: List<Guardado> = emptyList(),
    val siguienteAlLlegar: String? = null,
    /** hz:a5bfc2b4:D1: la hora más próxima de lo ya pagado que espera su salida en este negocio; null = nada espera. */
    val proximaSalida: Instant? = null,
)

/**
 * Lo que las pantallas leen del vigía. Sin red se conserva la última lista y [sinConexion] es true; [actualizadoEnMs]
 * (hora de ESTE aparato) permite el «(de hace N min)».
 */
data class EstadoDeFolios(
    val showTile: Boolean = false,
    val counts: ConteoDeFolios = ConteoDeFolios(),
    /** Del más viejo al más nuevo. */
    val porPagar: List<Folio> = emptyList(),
    val porEntregar: List<Folio> = emptyList(),
    val nextCursors: Map<SeccionDeFolios, String> = emptyMap(),
    val sinConexion: Boolean = false,
    /** Última vez que el servidor contestó, en hora de este aparato; null = nunca. */
    val actualizadoEnMs: Long? = null,
    /** Hora del servidor menos la de este aparato al contestar: `ahora + desfase` = «ahora» del servidor. */
    val desfaseDelServidorMs: Long = 0L,
    /** El servidor contestó con un 4xx: la lista de arriba es la última buena, pero ya no es fiable. */
    val desactualizado: Boolean = false,
    /** El último «Cargar más» falló (se limpia en el siguiente intento). */
    val errorAlCargarMas: Boolean = false,
    /** D661: los pagados en línea por abrir de la última lista buena (si avisan o no lo dice [tarjetasQueAvisan]). */
    val tarjetasPorAbrir: List<TarjetaPorAbrir> = emptyList(),
    /** D661 (Ruling 67): con turnos encendidos, esta terminal no tiene turno abierto: sigue sonando y el aviso dice cómo entrar. */
    val sinTurno: Boolean = false,
    /**
     * D661 (Ruling 67): la checada es obligatoria y no hay entrada registrada (con o sin turno): igual, el aviso dice cómo entrar. Ronda 4:
     * va antes que [sinTurno], como en el recuadro del Inicio.
     */
    val sinEntrada: Boolean = false,
    /** Con [sinEntrada]: su entrada sí está, pero en descanso; la banda le pide terminarlo, no registrarla otra vez (hz:784afc7f:D1). */
    val enDescanso: Boolean = false,
    /** Entró otra persona y todavía no se lee su asistencia: [enDescanso] y [sinEntrada] son de la anterior, y la banda espera. */
    val asistenciaDeOtro: Boolean = false,
    /**
     * D661 (Ruling 69): lo que ESTA terminal abrió y cuya comanda no salió aquí, mientras el SERVIDOR siga pidiendo su papel.
     * hz:a5bfc2b4:D1: y las de salida que no han salido, las haya cobrado quien las haya cobrado (también sin red). Uno
     * de «Por pagar» sólo está aquí si esta terminal lo cobró sin red y ya es su hora.
     */
    val comandasSinSalir: List<ComandaPorImprimir> = emptyList(),
    /** «Se prepara al llegar»: fuera de [SeccionDeFolios] a propósito (ver [Guardado]). */
    val alLlegar: List<Guardado> = emptyList(),
    val siguienteAlLlegar: String? = null,
    /**
     * Sin ninguna lectura buena todavía (la app arrancó sin red): este negocio ya había visto el recuadro del Inicio (marca de
     * `SecureStorage`). El recuadro sale con «Sin conexión»; un negocio sin tienda en línea no ve nada nuevo.
     */
    val recuadroVistoAntes: Boolean = false,
)
