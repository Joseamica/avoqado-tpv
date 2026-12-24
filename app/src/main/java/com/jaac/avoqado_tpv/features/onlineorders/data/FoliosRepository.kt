package com.jaac.avoqado_tpv.features.onlineorders.data

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.network.parseBackendErrorCode
import com.jaac.avoqado_tpv.core.data.network.parseBackendErrorMessage
import com.jaac.avoqado_tpv.core.data.network.permisoRequeridoDe
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.features.onlineorders.domain.BeneficioDeFolio
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaPorImprimir
import com.jaac.avoqado_tpv.features.onlineorders.domain.ConteoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.DesenlaceDeGuardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.Folio
import com.jaac.avoqado_tpv.features.onlineorders.domain.FolioModificador
import com.jaac.avoqado_tpv.features.onlineorders.domain.FolioProducto
import com.jaac.avoqado_tpv.features.onlineorders.domain.Guardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.MarcaDeCierre
import com.jaac.avoqado_tpv.features.onlineorders.domain.PaginaDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.ResultadoCancelarGuardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.ResultadoYaLlego
import com.jaac.avoqado_tpv.features.onlineorders.domain.Salida
import com.jaac.avoqado_tpv.features.onlineorders.domain.SeccionDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.TarjetaPorAbrir
import com.jaac.avoqado_tpv.features.onlineorders.domain.marcaDeCierre
import com.jaac.avoqado_tpv.features.onlineorders.presentation.TextosPorPagar
import kotlinx.coroutines.CancellationException
import retrofit2.Response
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Los folios de la tienda en línea («Pedidos por pagar») contra el SERVIDOR. Todo regresa `kotlin.Result`: sin red o con un
 * error nunca lanza (la cancelación sí se repropaga). Un error HTTP llega como [BackendHttpException] con su `errorCode`
 * (`PAYMENT_REQUIRED`, `ORDER_HAS_PAYMENTS`…); el 409 `ORDER_STATE_CHANGED` llega como [PedidoYaCambio], con el estado real.
 */
@Singleton
class FoliosRepository @Inject constructor(
    private val api: OnlineOrdersApiService,
    private val deviceInfoManager: DeviceInfoManager,
) {

    /**
     * La lista de siempre. [puedeCobrar] manda el latido (`x-online-orders-to-pay: 1`); false no manda la cabecera.
     * D661 (Ruling 45): [avisaTarjetas] manda `x-online-orders-card-alert: 1` («esta caja suena y enseña los pagados en línea»);
     * sólo lo pide el sondeo del vigía con la app al frente. La pantalla y «Cargar más» nunca.
     */
    suspend fun listar(venueId: String, puedeCobrar: Boolean, avisaTarjetas: Boolean = false): Result<PaginaDeFolios> =
        llamar { api.toPay(venueId, if (puedeCobrar) "1" else null, avisaTarjetas = if (avisaTarjetas) "1" else null) }
            .mapCatching { it.aPagina() }

    /** Más de una sección, desde su cursor. Paginar nunca late. */
    suspend fun cargarMas(venueId: String, seccion: SeccionDeFolios, cursor: String): Result<PaginaDeFolios> =
        llamar { api.toPay(venueId, null, seccion.clave, cursor) }.mapCatching { it.aPagina() }

    /** «Cargar más» (y la búsqueda con [q]) de «Se prepara al llegar», desde su cursor. Como toda lectura, manda la cabecera `x-online-orders-al-llegar`. */
    suspend fun cargarMasAlLlegar(venueId: String, cursor: String?, q: String? = null): Result<PaginaDeFolios> =
        llamar { api.toPay(venueId, null, "alLlegar", cursor, q = q) }.mapCatching { it.aPagina() }

    /**
     * «Ya llegó» sobre un guardado. Nunca lanza (la cancelación sí se repropaga). El 403 se lee aquí, sin interceptores de por medio
     * (ver [TokenAuthenticator]: sólo atiende 401), así que nunca abre el PIN de gerente: es [ResultadoYaLlego.SinPermiso].
     * [totalAceptado] es el texto `ahora` tal como llegó; [quitar] los beneficios de `CAMBIO_DE_TOTAL`.
     */
    suspend fun yaLlego(
        venueId: String,
        guardadoId: String,
        totalAceptado: String? = null,
        quitar: List<String>? = null,
        autorizacion: String? = null,
    ): ResultadoYaLlego =
        llamar { api.yaLlego(venueId, guardadoId, YaLlegoBody(totalAceptado, quitar, autorizacion)) }.aYaLlego { it.aResultado() }

    /** hz:be9ff982:D1: «Ya llegó» de uno que la clienta ya pagó en línea. Nunca contesta [ResultadoYaLlego.Cobrar]. */
    suspend fun yaLlegoPagado(venueId: String, orderId: String, autorizacion: String? = null): ResultadoYaLlego =
        llamar { api.yaLlegoPagado(venueId, orderId, conAutorizacion(autorizacion)) }.aYaLlego { it.aResultadoDePagado() }

    private fun Result<YaLlegoEnvelope?>.aYaLlego(leer: (YaLlegoDto) -> ResultadoYaLlego): ResultadoYaLlego = fold(
        onSuccess = { it?.data?.let(leer) ?: ResultadoYaLlego.SinRespuesta },
        onFailure = { e ->
            val http = e as? BackendHttpException
            when {
                http == null -> ResultadoYaLlego.SinRespuesta
                http.errorCode == AUTORIZACION_NO_SIRVE -> ResultadoYaLlego.NoSirveElPin(http.message)
                http.statusCode == 403 -> ResultadoYaLlego.SinPermiso(conPin = http.overridable)
                http.statusCode == 404 && http.errorCode in setOf("GUARDADO_NOT_FOUND", "ORDER_NOT_FOUND") -> ResultadoYaLlego.YaNoEsta
                http.errorCode == "PAYMENT_REQUIRED" -> ResultadoYaLlego.FaltaUnPago(http.message)
                http.statusCode >= 500 -> ResultadoYaLlego.SinRespuesta
                else -> ResultadoYaLlego.Rechazo(http.message)
            }
        },
    )

    suspend fun cancelarGuardado(venueId: String, guardadoId: String, autorizacion: String? = null): ResultadoCancelarGuardado =
        llamar { api.cancelarGuardado(venueId, guardadoId, conAutorizacion(autorizacion)) }.fold(
            onSuccess = {
                when (it?.data?.outcome) {
                    "CANCELADO" -> ResultadoCancelarGuardado.CANCELADO
                    "CANCELADO_POR_CLIENTA" -> ResultadoCancelarGuardado.CANCELADO_POR_CLIENTA
                    "YA_LLEGO" -> ResultadoCancelarGuardado.YA_LLEGO
                    "VENCIDO" -> ResultadoCancelarGuardado.VENCIDO
                    // Un desenlace que esta versión no conoce no se da por cancelado: se pide revisar.
                    else -> ResultadoCancelarGuardado.SIN_RESPUESTA
                }
            },
            onFailure = { e ->
                val http = e as? BackendHttpException
                when {
                    http == null -> ResultadoCancelarGuardado.SIN_RESPUESTA
                    http.errorCode == AUTORIZACION_NO_SIRVE -> ResultadoCancelarGuardado.NoSirveElPin(http.message)
                    http.statusCode == 403 -> ResultadoCancelarGuardado.SIN_PERMISO(conPin = http.overridable)
                    http.statusCode == 404 && http.errorCode == "GUARDADO_NOT_FOUND" -> ResultadoCancelarGuardado.YA_NO_ESTA
                    http.statusCode >= 500 -> ResultadoCancelarGuardado.SIN_RESPUESTA
                    else -> ResultadoCancelarGuardado.RECHAZO
                }
            },
        )

    /**
     * Aceptar con el cuerpo `{}` de siempre. D661: [abrirPagadoEnLinea] = «Abrir y cobrar» un pedido pagado con tarjeta en línea (el
     * SERVIDOR cobra la tarjeta apartada); sólo lo manda ese botón.
     */
    suspend fun aceptar(venueId: String, orderId: String, abrirPagadoEnLinea: Boolean = false): Result<Unit> =
        llamar { api.accept(venueId, orderId, if (abrirPagadoEnLinea) mapOf("abrirPagadoEnLinea" to true) else emptyMap()) }.map { }
    /**
     * «Listo», «Entregado» y «Cancelar folio». Permisos 4d-2: [autorizacion] es el token del PIN del gerente atado a ESE folio y ESA
     * acción; sin él, el cuerpo `{}` de siempre. Un PIN que ya no sirve llega como [BackendHttpException] con
     * [AUTORIZACION_NO_SIRVE] y el texto del SERVIDOR.
     */
    suspend fun listo(venueId: String, orderId: String, autorizacion: String? = null): Result<Unit> =
        llamar { api.ready(venueId, orderId, conAutorizacion(autorizacion)) }.mapCatching { siguioOtroEstado(it?.data) { e -> e == "READY" } }
    suspend fun entregado(venueId: String, orderId: String, autorizacion: String? = null): Result<Unit> =
        llamar { api.delivered(venueId, orderId, conAutorizacion(autorizacion)) }.mapCatching { siguioOtroEstado(it?.data) { e -> e == "COMPLETED" } }
    suspend fun cancelar(venueId: String, orderId: String, autorizacion: String? = null): Result<Unit> =
        llamar { api.cancel(venueId, orderId, conAutorizacion(autorizacion)) }.mapCatching { siguioOtroEstado(it?.data) { e -> e.startsWith("CANCELLED") } }

    /**
     * hz:a5bfc2b4:D1: «Preparar ya»: adelanta uno pagado que espera su hora (su comanda la saca el vigía de una lectura fresca, nunca de
     * esta respuesta). Que otra caja o su propia hora ya lo hayan mandado es «hecho»; con `refundedAt` la venta se devolvió: no se prepara.
     */
    suspend fun prepararYa(venueId: String, orderId: String, autorizacion: String? = null): Result<Unit> =
        llamar { api.prepararYa(venueId, orderId, conAutorizacion(autorizacion)) }.mapCatching {
            if (!it?.data?.refundedAt.isNullOrBlank()) {
                throw PedidoYaCambio(it?.data?.status, MarcaDeCierre.DEVUELTO, TextosPorPagar.REEMBOLSADO_NO_SE_PREPARA)
            }
            siguioOtroEstado(it?.data) { e -> e == "ACCEPTED" }
        }.recoverCatching { e ->
            if (e !is PedidoYaCambio || e.cerradoSinEntregar || (e.estado != null && e.estado != "ACCEPTED")) throw e
        }

    /**
     * Codex código r1 #2: el reenvío con el MISMO PIN que ya lo había hecho (`aplicadoAqui`) trae el estado de HOY; si ya no es el de la
     * acción (otra caja lo entregó o lo canceló después), no es «hecho»: es [PedidoYaCambio], como el 409 de siempre.
     */
    private fun siguioOtroEstado(d: AccionDto?, esElDeLaAccion: (String) -> Boolean) {
        val estado = d?.status?.takeIf { it.isNotBlank() } ?: return
        if (d.aplicadoAqui == true && !esElDeLaAccion(estado)) throw PedidoYaCambio(estado, null, "Este folio ya cambió")
    }

    private fun conAutorizacion(token: String?): Map<String, String> = token?.let { mapOf("autorizacion" to it) } ?: emptyMap()

    /** D661 (Ruling 14): UN pedido, completo (con renglones y `needsPrint`), por su propio camino. */
    suspend fun leerPedido(venueId: String, orderId: String): Result<Folio> =
        llamar { api.order(venueId, orderId) }.mapCatching { it?.data?.aFolio() ?: throw IllegalStateException("Respuesta del pedido sin datos") }

    /**
     * [ReclamoDeComanda.reclamado] = este aparato ganó el reclamo y debe imprimir. Ruling 37: siempre dice «esta caja imprime POSIBLE
     * REPETIDA» (`x-online-orders-card-alert: 1`), porque [ComandaDeApoyo] la imprime en cualquier reclamo repetido.
     */
    suspend fun reclamarImpresion(venueId: String, orderId: String): Result<ReclamoDeComanda> =
        conSerie { serie ->
            llamar { api.printClaim(venueId, orderId, serie, imprimeLaMarca = "1") }
                .map { ReclamoDeComanda(it?.data?.claimed == true, it?.data?.posibleRepetida == true) }
        }

    /** false = ya estaba sellada o este aparato perdió el reclamo; NO significa «reimprime». */
    suspend fun confirmarImpresion(venueId: String, orderId: String): Result<Boolean> =
        conSerie { serie -> llamar { api.printConfirm(venueId, orderId, serie) }.map { it?.data?.ok == true } }

    private suspend fun <T> conSerie(bloque: suspend (String) -> Result<T>): Result<T> {
        val serie = try {
            deviceInfoManager.getSerialNumber()
        } catch (e: SecurityException) {
            return Result.failure(e)
        }
        return bloque(serie)
    }

    private suspend fun <T> llamar(peticion: suspend () -> Response<T>): Result<T?> = try {
        val respuesta = peticion()
        if (respuesta.isSuccessful) {
            Result.success(respuesta.body())
        } else {
            val cuerpo = respuesta.errorBody()?.string()
            val codigo = parseBackendErrorCode(cuerpo)
            val mensaje = parseBackendErrorMessage(cuerpo, respuesta.message())
            Result.failure(
                // Ruling 71: `ORDER_CLOSED_NOT_DELIVERED` (cerrado por devolución o «No lo recogió») se lee igual, y nunca es «hecho».
                if (codigo == "ORDER_CLOSED_NOT_DELIVERED" || (respuesta.code() == 409 && codigo == "ORDER_STATE_CHANGED")) {
                    pedidoYaCambio(cuerpo, mensaje, cerradoSinEntregar = codigo == "ORDER_CLOSED_NOT_DELIVERED")
                } else {
                    BackendHttpException(
                        statusCode = respuesta.code(), message = mensaje, errorCode = codigo,
                        overridable = permisoRequeridoDe(respuesta.code(), cuerpo, mensaje)?.overridable == true,
                    )
                },
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/** El 403 de un PIN de gerente que ya no sirve (Permisos 4d-2): su `message` es el texto que se le dice a la cajera. */
const val AUTORIZACION_NO_SIRVE = "AUTORIZACION_NO_SIRVE"

/** El reclamo de la comanda. [posibleRepetida] (Ruling 9): se concedió sobre otro que venció sin confirmarse; el papel pudo haber salido. */
data class ReclamoDeComanda(val reclamado: Boolean, val posibleRepetida: Boolean = false)

/**
 * D661 (Ruling 36): un 409 `ORDER_STATE_CHANGED`: el SERVIDOR no aplicó la acción. [estado] es el estado real del pedido y [marca], si se
 * cerró o se está devolviendo («No lo recogió», «Devolviendo…», «Devuelto»); [message] es su texto, en español.
 */
class PedidoYaCambio(
    val estado: String?,
    val marca: MarcaDeCierre?,
    override val message: String,
    /** Ruling 71: se cerró sin entregarse (devuelto, devolviéndose o «No lo recogió»): nunca es «hecho». */
    val cerradoSinEntregar: Boolean = marca != null,
) : Exception(message)

/** El 409 trae `status` y, opcionales, las marcas de cierre (ISO o null): un SERVIDOR viejo sólo `status`, y entonces no hay marca. */
private fun pedidoYaCambio(cuerpo: String?, mensaje: String, cerradoSinEntregar: Boolean): PedidoYaCambio {
    val json = runCatching { JsonParser.parseString(cuerpo.orEmpty()).asJsonObject }.getOrNull()
    fun texto(llave: String) = json?.get(llave)?.takeUnless { it.isJsonNull }?.let { runCatching { it.asString }.getOrNull() }
    fun fecha(llave: String) = texto(llave).aInstante() != null
    val marca = marcaDeCierre(fecha("notPickedUpAt"), fecha("refundRequestedAt"), fecha("refundedAt"))
    return PedidoYaCambio(texto("status"), marca, mensaje, cerradoSinEntregar = cerradoSinEntregar || marca != null)
}

private fun ToPayEnvelope?.aPagina(): PaginaDeFolios {
    val d = this?.data ?: throw IllegalStateException("Respuesta de folios sin datos")
    val porPagar = d.toPay.orEmpty().mapNotNull { it?.aFolio() }
    val porEntregar = d.toDeliver.orEmpty().mapNotNull { it?.aFolio() }
    val deEntregar = d.counts?.toDeliver ?: porEntregar.size
    return PaginaDeFolios(
        horaDelServidor = d.serverTime.aInstante(),
        showTile = d.showTile == true,
        pollSeconds = d.pollSeconds,
        conteo = ConteoDeFolios(
            d.counts?.toPay ?: porPagar.size,
            deEntregar,
            alLlegar = d.counts?.alLlegar ?: 0,
            alLlegarCoincidencias = d.counts?.alLlegarCoincidencias,
            // hz:a5bfc2b4:D1: sin el conteo (o si no se lee), los que esperan de esta página.
            enEspera = (d.counts?.enEspera.aTexto()?.toIntOrNull() ?: porEntregar.count { it.esperaSuHora }).coerceAtMost(deEntregar).coerceAtLeast(0),
        ),
        porPagar = porPagar,
        porEntregar = porEntregar,
        siguientes = buildMap {
            d.nextCursors?.toPay?.takeIf { it.isNotBlank() }?.let { put(SeccionDeFolios.POR_PAGAR, it) }
            d.nextCursors?.toDeliver?.takeIf { it.isNotBlank() }?.let { put(SeccionDeFolios.POR_ENTREGAR, it) }
        },
        alLlegar = d.alLlegar.orEmpty().mapNotNull { it?.aGuardado() },
        siguienteAlLlegar = d.nextCursors?.alLlegar?.takeIf { it.isNotBlank() },
        proximaSalida = d.proximaSalida.aTexto().aInstante(),
        tarjetasPorAbrir = d.tarjetasPorAbrir.orEmpty().mapNotNull { it?.aTarjeta() },
        comandasPorImprimir = d.comandasPorImprimir.orEmpty().mapNotNull { c ->
            c?.orderId?.takeIf { it.isNotBlank() }?.let { ComandaPorImprimir(it, c.orderNumber.orEmpty()) }
        },
    )
}

/**
 * Un guardado sin id, sin folio, sin total legible o con un `desenlace` que esta versión no conoce se descarta (null) en vez de tumbar la
 * lista: sin id no se puede tocar «Ya llegó», y un desenlace nuevo no se debe pintar como si siguiera vivo.
 * hz:be9ff982:D1: con `orderId` es uno ya pagado en línea y su id es ése; `pagado` nunca decide qué renglón es.
 */
private fun GuardadoDto.aGuardado(): Guardado? {
    val cuenta = orderId?.takeIf { it.isNotBlank() }
    val id = if (cuenta != null) null else guardadoId?.takeIf { it.isNotBlank() } ?: return null
    val numero = folio?.takeIf { it.isNotBlank() } ?: return null
    val importe = total.aPesos() ?: return null
    val resultado = when (desenlace) {
        null -> null
        "VENCIDO" -> DesenlaceDeGuardado.VENCIDO
        "CANCELADO" -> DesenlaceDeGuardado.CANCELADO
        else -> return null
    }
    return Guardado(
        guardadoId = id,
        folio = numero,
        nombre = customerName?.takeIf { it.isNotBlank() },
        total = importe,
        productos = lines.orEmpty().filterNotNull().map { i ->
            FolioProducto(
                nombre = i.name?.takeIf { it.isNotBlank() } ?: TextosPorPagar.PRODUCTO_NO_DISPONIBLE,
                cantidad = i.quantity ?: 1,
                nota = i.note?.takeIf { it.isNotBlank() },
                // Un extra sin nombre se omite: la tarjeta sigue.
                extras = i.modifiers.orEmpty().filterNotNull().mapNotNull { m ->
                    m.name?.takeIf { it.isNotBlank() }?.let { FolioModificador(it, m.quantity ?: 1) }
                },
            )
        },
        valeHasta = valeHasta.aInstante(),
        abrimos = abrimos.aInstante(),
        creadoEn = createdAt.aInstante(),
        desenlace = resultado,
        salida = salida.aSalida(),
        orderId = cuenta,
        pagado = cuenta != null && pagado.aTexto() == "true",
    )
}

/**
 * hz:be9ff982:D1: la tabla de «Ya llegó» de uno ya pagado en línea, aparte para que NADA de lo que conteste el SERVIDOR abra el cobro.
 * Sólo se manda a entregar con `pagado: true`; una cuenta por pagar, o algo que no se conoce, es [ResultadoYaLlego.Desconocido].
 */
private fun YaLlegoDto.aResultadoDePagado(): ResultadoYaLlego = when (outcome) {
    "OK", "YA_LLEGO" -> when (estadoFolio) {
        "POR_ENTREGAR" ->
            if (pagado == true && !orderId.isNullOrBlank() && !folio.isNullOrBlank()) ResultadoYaLlego.Entregar(orderId, folio, enCero = false)
            else ResultadoYaLlego.Desconocido
        "ENTREGADO" -> ResultadoYaLlego.YaEntregado
        "CANCELADO" -> ResultadoYaLlego.SeCancelo
        else -> ResultadoYaLlego.Desconocido
    }
    "VENCIDO_PAGADO" -> ResultadoYaLlego.VencidoPagado
    "CONFIRMANDO_PAGO" -> ResultadoYaLlego.ConfirmandoPago
    "CANCELADO" -> ResultadoYaLlego.SeCancelo
    else -> ResultadoYaLlego.Desconocido
}

/**
 * La tabla de «Ya llegó». Sólo `OK` y `YA_LLEGO` con su cuenta y su folio dejan cobrar o entregar; sin ellos, o con un `outcome` nuevo,
 * [ResultadoYaLlego.Desconocido] (la cuenta pudo nacer: nunca se invita a cobrarlo como venta nueva).
 */
private fun YaLlegoDto.aResultado(): ResultadoYaLlego {
    val cuenta = orderId?.takeIf { it.isNotBlank() }
    val numero = folio?.takeIf { it.isNotBlank() }
    // La cuenta ya existía: lo que diga su estado de HOY (también el reenvío con el mismo PIN, que nunca es «no hay nada por cobrar»).
    fun segunSuEstado() = when {
        cuenta == null || numero == null -> ResultadoYaLlego.Desconocido
        estadoFolio == "POR_PAGAR" -> ResultadoYaLlego.Cobrar(cuenta, numero, puedeCobrar)
        estadoFolio == "POR_ENTREGAR" -> ResultadoYaLlego.Entregar(cuenta, numero, enCero = false)
        estadoFolio == "EN_ESPERA" -> ResultadoYaLlego.EnEspera(cuenta, numero, salida.aSalida())
        estadoFolio == "ENTREGADO" -> ResultadoYaLlego.YaEntregado
        estadoFolio == "CANCELADO" -> ResultadoYaLlego.SeCancelo
        else -> ResultadoYaLlego.Desconocido
    }
    return when (outcome) {
        "OK" -> when {
            cuenta == null || numero == null -> ResultadoYaLlego.Desconocido
            // hz:a5bfc2b4:D1: el que espera su hora viene pagado, pero no es «no hay nada por cobrar».
            aplicadoAqui == true || estadoFolio == "EN_ESPERA" -> segunSuEstado()
            pagado == true -> ResultadoYaLlego.Entregar(cuenta, numero, enCero = true)
            else -> ResultadoYaLlego.Cobrar(cuenta, numero, puedeCobrar)
        }
        "YA_LLEGO" -> segunSuEstado()
        "CANCELADO" -> ResultadoYaLlego.SeCancelo
        "VENCIDO" -> ResultadoYaLlego.Vencido
        "CAMBIO_DE_TOTAL" -> {
            val antesTexto = antes?.takeIf { it.isNotBlank() }
            val ahoraTexto = ahora?.takeIf { it.isNotBlank() }
            if (antesTexto == null || ahoraTexto == null) {
                ResultadoYaLlego.Desconocido
            } else {
                ResultadoYaLlego.CambioDeTotal(antesTexto, ahoraTexto, quitar.orEmpty().filterNotNull(), fichaInactiva = motivo == "FICHA_INACTIVA")
            }
        }
        "PRODUCTO_NO_DISPONIBLE" -> ResultadoYaLlego.NoDisponible(productos.orEmpty().filterNotNull().filter { it.isNotBlank() })
        "NO_SE_PUEDE_CONVERTIR" -> ResultadoYaLlego.NoSePuede
        else -> ResultadoYaLlego.Desconocido
    }
}

/** Un pagado en línea sin cuenta o sin folio no se puede abrir: se descarta (null) en vez de tumbar la lista. */
private fun TarjetaPorAbrirDto.aTarjeta(): TarjetaPorAbrir? {
    val cuenta = orderId?.takeIf { it.isNotBlank() } ?: return null
    val numero = orderNumber?.takeIf { it.isNotBlank() } ?: return null
    return TarjetaPorAbrir(
        orderId = cuenta,
        folio = numero,
        nombre = customerName?.takeIf { it.isNotBlank() },
        total = (total ?: BigDecimal.ZERO).enPesos(),
        creadoEn = createdAt.aInstante(),
        cobrando = cobrando == true,
    )
}

/** Un folio sin cuenta o sin folio no se puede cobrar ni buscar: se descarta (null) en vez de tumbar la lista. */
private fun FolioDto.aFolio(): Folio? {
    val cuenta = orderId?.takeIf { it.isNotBlank() } ?: return null
    val numero = orderNumber?.takeIf { it.isNotBlank() } ?: return null
    return Folio(
        orderId = cuenta,
        onlineOrderId = onlineOrderId,
        folio = numero,
        estado = status.orEmpty(),
        nombre = customerName?.takeIf { it.isNotBlank() },
        telefono = customerPhone,
        nota = note?.takeIf { it.isNotBlank() },
        creadoEn = createdAt.aInstante(),
        venceEn = acceptDeadlineAt.aInstante(),
        pagadoEn = paidAt.aInstante(),
        total = (total ?: BigDecimal.ZERO).enPesos(),
        falta = (remaining ?: BigDecimal.ZERO).enPesos(),
        estadoDePago = paymentStatus,
        necesitaImprimir = needsPrint == true,
        productos = items.orEmpty().filterNotNull().map { i ->
            FolioProducto(
                nombre = i.name.orEmpty(),
                cantidad = i.quantity ?: 1,
                nota = i.note?.takeIf { it.isNotBlank() },
                extras = i.modifiers.orEmpty().filterNotNull().map { FolioModificador(it.name.orEmpty(), it.quantity ?: 1) },
                precioUnitario = i.unitPrice.aPesos(),
                total = i.total.aPesos(),
                esPaquete = i.creditPackId != null,
            )
        },
        cliente = cliente?.nombre?.takeIf { it.isNotBlank() },
        beneficios = beneficios.orEmpty().filterNotNull().mapNotNull { b ->
            b.monto.aPesos()?.let { BeneficioDeFolio(b.nombre?.takeIf { it.isNotBlank() } ?: "Descuento", it) }
        },
        beneficiosTotal = beneficiosTotal ?: 0,
        // Ruling 36: una fecha que no se lee cuenta como ausente (igual que el POS).
        marca = marcaDeCierre(notPickedUpAt.aInstante() != null, refundRequestedAt.aInstante() != null, refundedAt.aInstante() != null),
        esDeSalida = esDeSalida.aTexto().toBoolean(),
        salida = salida.aSalida(),
    )
}

private fun BigDecimal.enPesos(): BigDecimal = setScale(2, RoundingMode.HALF_UP)

/** Un número (o texto numérico) en pesos con 2 decimales; null si falta, es null o no es un número. Sin pasar por Double. */
private fun JsonElement?.aPesos(): BigDecimal? =
    this?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asBigDecimal.enPesos() }.getOrNull() }

private fun String?.aInstante(): Instant? = this?.let { runCatching { Instant.parse(it) }.getOrNull() }

/** El texto de un valor suelto; null si falta, es null o viene con otra forma (un objeto, una lista). */
private fun JsonElement?.aTexto(): String? = this?.takeIf { it.isJsonPrimitive }?.asString

/** hz:a5bfc2b4:D1: sin una hora legible no hay salida (el renglón sigue, como uno sin ella); lo demás que no se lea se omite. */
private fun JsonElement?.aSalida(): Salida? {
    val s = this?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
    return s.get("hora").aTexto().aInstante()
        ?.let {
            Salida(
                it, s.get("clase").aTexto()?.takeIf { c -> c.isNotBlank() }, s.get("sale").aTexto().aInstante(),
                s.get("prepararA").aTexto().aInstante(),
            )
        }
}
