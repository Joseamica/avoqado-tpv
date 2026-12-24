package com.jaac.avoqado_tpv.features.onlineorders.data

import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import java.math.BigDecimal

/**
 * Tienda híbrida: los folios («Pedidos por pagar») en la terminal. SOLO `tpv/…`; el SERVIDOR monta estas rutas en
 * `routes/tpv/onlineOrders.tpv.routes.ts`. `orderId` es siempre la CUENTA, no el `onlineOrderId`.
 */
interface OnlineOrdersApiService {

    /**
     * Lista y latido. [puedeCobrar] se manda como `x-online-orders-to-pay: 1` SÓLO cuando la terminal puede cobrar
     * ahora mismo; `null` no manda la cabecera (Retrofit la omite). [section] + [cursor] piden más de una sección.
     * D661 (Ruling 45): [avisaTarjetas] (`x-online-orders-card-alert: 1`) sólo la manda el sondeo del vigía con la app al frente.
     */
    @GET("tpv/venues/{venueId}/online-orders/to-pay")
    suspend fun toPay(
        @Path("venueId") venueId: String,
        @Header("x-online-orders-to-pay") puedeCobrar: String?,
        @Query("section") section: String? = null,
        @Query("cursor") cursor: String? = null,
        @Header("x-online-orders-card-alert") avisaTarjetas: String? = null,
        // «Se prepara al llegar»: el default "1" hace que TODA lectura la mande (con o sin permiso de cobro); el SERVIDOR escribe la señal.
        @Header("x-online-orders-al-llegar") alLlegar: String? = "1",
        // Búsqueda de guardados; el SERVIDOR sólo la lee con section=alLlegar.
        @Query("q") q: String? = null,
        // hz:a5bfc2b4:D1: «esta caja enseña y adelanta los pagados que esperan la salida de su clase»; en TODA lectura, como la de arriba.
        @Header("x-online-orders-salida") salida: String? = "1",
        // hz:be9ff982:D1: «esta caja enseña y marca los que ya se pagaron en línea y esperan a la clienta»; en TODA lectura, como las otras.
        @Header("x-online-orders-pagados-al-llegar") pagadosAlLlegar: String? = "1",
    ): Response<ToPayEnvelope>

    /** «Ya llegó»: convierte el guardado en una cuenta. 200 con `outcome` para TODO desenlace; 404/403/400 son errores HTTP. */
    @POST("tpv/venues/{venueId}/online-orders/guardados/{guardadoId}/ya-llego")
    suspend fun yaLlego(
        @Path("venueId") venueId: String,
        @Path("guardadoId") guardadoId: String,
        @Body body: YaLlegoBody,
    ): Response<YaLlegoEnvelope>

    /** hz:be9ff982:D1: «Ya llegó» de uno que la clienta ya pagó en línea: va por su cuenta y sólo lleva el PIN, si lo hay. */
    @POST("tpv/venues/{venueId}/online-orders/{orderId}/ya-llego")
    suspend fun yaLlegoPagado(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body body: Map<String, String> = emptyMap(),
    ): Response<YaLlegoEnvelope>

    @POST("tpv/venues/{venueId}/online-orders/guardados/{guardadoId}/cancel")
    suspend fun cancelarGuardado(
        @Path("venueId") venueId: String,
        @Path("guardadoId") guardadoId: String,
        @Body body: Map<String, String> = emptyMap(),
    ): Response<CancelarGuardadoEnvelope>

    /**
     * El cuerpo `{}` es obligatorio: el esquema del SERVIDOR exige un objeto. D661: `{ "abrirPagadoEnLinea": true }` abre (y el
     * SERVIDOR cobra) un pedido pagado con tarjeta en línea; sólo lo manda el botón «Abrir y cobrar».
     */
    @POST("tpv/venues/{venueId}/online-orders/{orderId}/accept")
    suspend fun accept(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body body: Map<String, Boolean> = emptyMap(),
    ): Response<Unit>

    /** D661 (Ruling 14): UN pedido por su propio camino (la comanda de uno que no está en la página de «Por entregar»). */
    @GET("tpv/venues/{venueId}/online-orders/{orderId}")
    suspend fun order(@Path("venueId") venueId: String, @Path("orderId") orderId: String): Response<OrderEnvelope>

    @POST("tpv/venues/{venueId}/online-orders/{orderId}/ready")
    suspend fun ready(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body body: Map<String, String> = emptyMap(),
    ): Response<AccionEnvelope>

    @POST("tpv/venues/{venueId}/online-orders/{orderId}/delivered")
    suspend fun delivered(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body body: Map<String, String> = emptyMap(),
    ): Response<AccionEnvelope>

    /** hz:a5bfc2b4:D1: «Preparar ya»: adelanta un pagado que espera la hora de su salida; su comanda sale por el camino de siempre. */
    @POST("tpv/venues/{venueId}/online-orders/{orderId}/preparar-ya")
    suspend fun prepararYa(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body body: Map<String, String> = emptyMap(),
    ): Response<AccionEnvelope>

    @POST("tpv/venues/{venueId}/online-orders/{orderId}/cancel")
    suspend fun cancel(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body body: Map<String, String> = emptyMap(),
    ): Response<AccionEnvelope>

    /**
     * Exige `x-device-id` (400 `DEVICE_ID_REQUIRED` sin ella). D661 (Ruling 37): [imprimeLaMarca] (`x-online-orders-card-alert: 1`)
     * dice «esta caja imprime POSIBLE REPETIDA»; sin ella el SERVIDOR no le da el reclamo REPETIDO de un pedido pagado en línea.
     */
    @POST("tpv/venues/{venueId}/online-orders/{orderId}/print/claim")
    suspend fun printClaim(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Header("x-device-id") deviceId: String,
        @Header("x-online-orders-card-alert") imprimeLaMarca: String? = null,
    ): Response<PrintClaimEnvelope>

    @POST("tpv/venues/{venueId}/online-orders/{orderId}/print/confirm")
    suspend fun printConfirm(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Header("x-device-id") deviceId: String,
    ): Response<PrintConfirmEnvelope>
}

// Todo opcional: un campo que falte o llegue null nunca tumba la lista; los campos desconocidos los ignora Gson.
// El dinero es BigDecimal para que 66.10 llegue como 66.10 y no pase nunca por Double.

data class ToPayEnvelope(@SerializedName("data") val data: ToPayDto?)

data class ToPayDto(
    @SerializedName("serverTime") val serverTime: String?,
    @SerializedName("showTile") val showTile: Boolean?,
    @SerializedName("pollSeconds") val pollSeconds: Int?,
    @SerializedName("counts") val counts: CountsDto?,
    @SerializedName("toPay") val toPay: List<FolioDto?>?,
    @SerializedName("toDeliver") val toDeliver: List<FolioDto?>?,
    @SerializedName("nextCursors") val nextCursors: NextCursorsDto?,
    // D661, opcionales: un SERVIDOR viejo no los manda.
    @SerializedName("tarjetasPorAbrir") val tarjetasPorAbrir: List<TarjetaPorAbrirDto?>? = null,
    @SerializedName("comandasPorImprimir") val comandasPorImprimir: List<ComandaPorImprimirDto?>? = null,
    // «Se prepara al llegar», opcional: un SERVIDOR viejo no lo manda.
    @SerializedName("alLlegar") val alLlegar: List<GuardadoDto?>? = null,
    // hz:a5bfc2b4:D1, opcional y crudo: a qué hora sale lo más próximo que espera; una que no se entiende queda como si no viniera.
    @SerializedName("proximaSalida") val proximaSalida: JsonElement? = null,
)

/** Todo opcional y el dinero crudo: un guardado raro se descarta (no tumba la lista). `desenlace` llega como texto para que uno nuevo no rompa Gson. */
data class GuardadoDto(
    @SerializedName("guardadoId") val guardadoId: String?,
    @SerializedName("folio") val folio: String?,
    @SerializedName("customerName") val customerName: String?,
    @SerializedName("total") val total: JsonElement?,
    @SerializedName("lines") val lines: List<ItemDto?>?,
    @SerializedName("valeHasta") val valeHasta: String?,
    @SerializedName("abrimos") val abrimos: String?,
    @SerializedName("createdAt") val createdAt: String?,
    @SerializedName("desenlace") val desenlace: String?,
    // hz:a5bfc2b4:D1, opcional: `{ hora, clase }`. Llega crudo: uno raro queda como sin salida, nunca tumba la lista.
    @SerializedName("salida") val salida: JsonElement? = null,
    // hz:be9ff982:D1, opcionales: uno ya pagado en línea trae su cuenta en vez de `guardadoId`. `pagado` llega crudo: uno raro es «todavía no».
    @SerializedName("orderId") val orderId: String? = null,
    @SerializedName("pagado") val pagado: JsonElement? = null,
)

/** Gson omite los null: sin cambio de total el cuerpo es `{}`. `totalAceptado` es el texto `ahora` tal como llegó. */
data class YaLlegoBody(
    @SerializedName("totalAceptado") val totalAceptado: String? = null,
    @SerializedName("quitarBeneficios") val quitarBeneficios: List<String>? = null,
    /** Permisos 4d-2: el token del PIN del gerente, atado a este guardado y a [totalAceptado] y [quitarBeneficios]. */
    @SerializedName("autorizacion") val autorizacion: String? = null,
)

data class YaLlegoEnvelope(@SerializedName("data") val data: YaLlegoDto?)

/** `antes`/`ahora` son TEXTO en pesos, nunca Double. */
data class YaLlegoDto(
    @SerializedName("outcome") val outcome: String?,
    @SerializedName("orderId") val orderId: String?,
    @SerializedName("folio") val folio: String?,
    @SerializedName("pagado") val pagado: Boolean?,
    @SerializedName("estadoFolio") val estadoFolio: String?,
    @SerializedName("antes") val antes: String?,
    @SerializedName("ahora") val ahora: String?,
    @SerializedName("quitar") val quitar: List<String?>?,
    @SerializedName("motivo") val motivo: String?,
    @SerializedName("productos") val productos: List<String?>?,
    /** Permisos 4d-2: el reenvío con el MISMO PIN ya convirtió este guardado; `estadoFolio` dice cómo está hoy. */
    @SerializedName("aplicadoAqui") val aplicadoAqui: Boolean? = null,
    /** Codex código r1 #1: con el PIN de un gerente, si ESTA sesión puede cobrar según el SERVIDOR ahora; sin el campo, no se sabe. */
    @SerializedName("puedeCobrar") val puedeCobrar: Boolean? = null,
    /** hz:a5bfc2b4:D1: con `estadoFolio: EN_ESPERA`, `{ hora, clase, sale }`. */
    @SerializedName("salida") val salida: JsonElement? = null,
)

/**
 * Permisos 4d-2 (Codex código r1 #2): «Listo», «Entregado» y «Cancelar folio» contestan el estado de HOY del pedido y, si el MISMO PIN
 * ya lo había hecho antes (reenvío), `aplicadoAqui`. Un SERVIDOR viejo contesta `{}`: nada de esto.
 */
data class AccionEnvelope(@SerializedName("data") val data: AccionDto?)
data class AccionDto(
    @SerializedName("status") val status: String?,
    @SerializedName("aplicadoAqui") val aplicadoAqui: Boolean? = null,
    /** hz:a5bfc2b4:D1: «Preparar ya» de una venta que se devolvió completa (ISO): no se prepara. */
    @SerializedName("refundedAt") val refundedAt: String? = null,
)

data class CancelarGuardadoEnvelope(@SerializedName("data") val data: CancelarGuardadoDto?)
data class CancelarGuardadoDto(@SerializedName("outcome") val outcome: String?)

/** D661: `total` en PESOS (Ruling 13), como los montos de los folios. */
data class TarjetaPorAbrirDto(
    @SerializedName("orderId") val orderId: String?,
    @SerializedName("orderNumber") val orderNumber: String?,
    @SerializedName("customerName") val customerName: String?,
    @SerializedName("total") val total: BigDecimal?,
    @SerializedName("createdAt") val createdAt: String?,
    @SerializedName("cobrando") val cobrando: Boolean?,
)

data class ComandaPorImprimirDto(@SerializedName("orderId") val orderId: String?, @SerializedName("orderNumber") val orderNumber: String?)

data class OrderEnvelope(@SerializedName("data") val data: FolioDto?)

data class CountsDto(
    @SerializedName("toPay") val toPay: Int?,
    @SerializedName("toDeliver") val toDeliver: Int?,
    @SerializedName("alLlegar") val alLlegar: Int? = null,
    @SerializedName("alLlegarCoincidencias") val alLlegarCoincidencias: Int? = null,
    // hz:a5bfc2b4:D1, opcional y crudo: de `toDeliver`, los que esperan su hora (los que traen `salida`).
    @SerializedName("enEspera") val enEspera: JsonElement? = null,
)

data class NextCursorsDto(
    @SerializedName("toPay") val toPay: String?,
    @SerializedName("toDeliver") val toDeliver: String?,
    @SerializedName("alLlegar") val alLlegar: String? = null,
)

data class FolioDto(
    @SerializedName("orderId") val orderId: String?,
    @SerializedName("onlineOrderId") val onlineOrderId: String?,
    @SerializedName("orderNumber") val orderNumber: String?,
    @SerializedName("status") val status: String?,
    @SerializedName("customerName") val customerName: String?,
    @SerializedName("customerPhone") val customerPhone: String?,
    @SerializedName("note") val note: String?,
    @SerializedName("createdAt") val createdAt: String?,
    @SerializedName("acceptDeadlineAt") val acceptDeadlineAt: String?,
    @SerializedName("paidAt") val paidAt: String?,
    @SerializedName("total") val total: BigDecimal?,
    @SerializedName("remaining") val remaining: BigDecimal?,
    @SerializedName("paymentStatus") val paymentStatus: String?,
    @SerializedName("needsPrint") val needsPrint: Boolean?,
    @SerializedName("items") val items: List<ItemDto?>?,
    // S14 (parte 2), opcionales: de quién es la cuenta (nombre corto, nunca su contacto) y sus filas de descuento en PESOS.
    @SerializedName("cliente") val cliente: ClienteDto? = null,
    @SerializedName("beneficios") val beneficios: List<BeneficioDto?>? = null,
    @SerializedName("beneficiosTotal") val beneficiosTotal: Int? = null,
    // D661 (Ruling 36), opcionales: ISO o null.
    @SerializedName("notPickedUpAt") val notPickedUpAt: String? = null,
    @SerializedName("refundRequestedAt") val refundRequestedAt: String? = null,
    @SerializedName("refundedAt") val refundedAt: String? = null,
    // hz:a5bfc2b4:D1, opcionales: un pedido para la salida de su clase; `salida` = `{ hora, clase, sale? }`. Crudos, como los montos.
    @SerializedName("esDeSalida") val esDeSalida: JsonElement? = null,
    @SerializedName("salida") val salida: JsonElement? = null,
)

data class ClienteDto(@SerializedName("id") val id: String?, @SerializedName("nombre") val nombre: String?)

/** El monto llega crudo: un valor raro descarta ese beneficio, nunca la lista. */
data class BeneficioDto(@SerializedName("nombre") val nombre: String?, @SerializedName("monto") val monto: JsonElement?)

data class ItemDto(
    @SerializedName("name") val name: String?,
    @SerializedName("quantity") val quantity: Int?,
    @SerializedName("note") val note: String?,
    @SerializedName("modifiers") val modifiers: List<ModifierDto?>?,
    // R76: precio por renglón en PESOS, opcional (un SERVIDOR viejo no lo manda). Llega crudo: un valor raro no tumba la lista.
    @SerializedName("unitPrice") val unitPrice: JsonElement? = null,
    @SerializedName("total") val total: JsonElement? = null,
    /** Sólo en un paquete de clases (opcional: un SERVIDOR viejo no lo manda). */
    @SerializedName("creditPackId") val creditPackId: String? = null,
)

data class ModifierDto(@SerializedName("name") val name: String?, @SerializedName("quantity") val quantity: Int?)

data class PrintClaimEnvelope(@SerializedName("data") val data: PrintClaimDto?)
data class PrintClaimDto(
    @SerializedName("claimed") val claimed: Boolean?,
    /** Ruling 9: concedido sobre otro reclamo que venció sin confirmarse: el papel pudo haber salido ya. */
    @SerializedName("posibleRepetida") val posibleRepetida: Boolean? = null,
)
data class PrintConfirmEnvelope(@SerializedName("data") val data: PrintConfirmDto?)
data class PrintConfirmDto(@SerializedName("ok") val ok: Boolean?)
