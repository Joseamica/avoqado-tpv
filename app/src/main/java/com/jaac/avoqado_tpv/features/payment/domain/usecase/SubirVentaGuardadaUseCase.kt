package com.jaac.avoqado_tpv.features.payment.domain.usecase

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.features.checkout.domain.model.RenglonDeTicket
import com.jaac.avoqado_tpv.features.payment.data.api.PagoDeVentaGuardadaRequest
import com.jaac.avoqado_tpv.features.payment.data.api.VentaGuardadaApi
import com.jaac.avoqado_tpv.features.payment.data.repository.toQueuedPayment
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import com.jaac.avoqado_tpv.features.payment.domain.model.QueuedPayment
import com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome
import com.jaac.avoqado_tpv.features.payment.domain.sync.classifySyncFailure
import com.jaac.avoqado_tpv.features.payment.domain.sync.nadieContesto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.Response
import java.math.BigDecimal
import java.math.RoundingMode
import javax.inject.Inject

class SubirVentaGuardadaUseCase @Inject constructor(
    private val api: VentaGuardadaApi,
    private val dao: PendingPaymentDao,
    @ApplicationContext private val context: Context,
    private val shiftReplayGate: com.jaac.avoqado_tpv.features.shift.data.repository.ShiftReplayGate? = null,
) {
    private val gson = Gson()

    /**
     * Desenlace de una subida y si el SERVIDOR contestó (encargo 29ef3d). [sinRespuesta] sólo es `true` con
     * [SyncOutcome.Retryable] y cuando el último intento no tuvo respuesta ([nadieContesto]): la cola no cuenta ese intento.
     */
    data class Subida(
        val desenlace: SyncOutcome,
        val sinRespuesta: Boolean,
        /** D2 (hz:0bf412ef:D2): el último fallo fue un 401; la cola decide si fue porque cambió la sesión. */
        val rechazoDeSesion: Boolean = false,
        /** hz:6e9bf65f:D12: el ticket que ya viene en la respuesta del pago; null si no subió o si no hubo pago (cortesía en $0). */
        val recibo: PaymentReceipt? = null,
    )

    /** No cierra/suelta el claim: la pantalla y el worker conservan esa responsabilidad. Nunca registra por /fast. */
    suspend operator fun invoke(fila: QueuedPayment): SyncOutcome = subirConPista(fila) {}

    /** Igual que [invoke], y además dice si el servidor no contestó (lo usa la cola para no gastar el intento). */
    suspend fun subir(fila: QueuedPayment): Subida {
        var sinRespuesta = false
        var rechazoDeSesion = false
        var recibo: PaymentReceipt? = null
        val desenlace = subirConPista(fila, alRechazarLaSesion = { rechazoDeSesion = true }, alTraerRecibo = { recibo = it }) { sinRespuesta = true }
        val retryable = desenlace is SyncOutcome.Retryable
        return Subida(desenlace, sinRespuesta && retryable, rechazoDeSesion && retryable, recibo.takeIf { desenlace is SyncOutcome.Synced })
    }

    private suspend fun subirConPista(
        fila: QueuedPayment,
        alRechazarLaSesion: () -> Unit = {},
        alTraerRecibo: (PaymentReceipt) -> Unit = {},
        alNoContestar: () -> Unit,
    ): SyncOutcome {
        val token = fila.claimToken?.takeIf { it.isNotBlank() } ?: return SyncOutcome.Retryable
        try {
            val guardada = dao.findByReference(fila.referenceNumber, fila.venueId)
                ?: return SyncOutcome.Permanent("No se encontró la venta guardada")
            if (guardada.id != fila.queueId || guardada.claimToken != token) return SyncOutcome.Retryable
            // El dinero, la identidad y las marcas salen de Room, también al reintentar sólo el pago.
            val actual = guardada.toQueuedPayment()
            val mapping = if (guardada.shiftMembership == "MANAGED") {
                (shiftReplayGate ?: throw com.jaac.avoqado_tpv.features.shift.data.repository.ShiftMappingPendingException()).sale(guardada, token)
            } else null
            val pedido = mapping?.requestJson ?: actual.orderRequestJson ?: return SyncOutcome.Permanent("La venta no tiene su pedido guardado")
            val resolvedShift = mapping?.shiftId ?: actual.shiftId
            val llave = actual.idempotencyKey?.takeIf { it.isNotBlank() }
                ?: return SyncOutcome.Permanent("La venta no tiene su llave de reintento")
            val amount = actual.amount.movePointRight(2).intValueExact()
            val tip = actual.tip.movePointRight(2).intValueExact()
            if (amount < 0 || tip < 0) return SyncOutcome.Permanent("La venta tiene un importe inválido")
            val renglones = runCatching {
                gson.fromJson<List<RenglonDeTicket>>(actual.ticketJson, object : TypeToken<List<RenglonDeTicket>>() {}.type)
            }.getOrNull()
            if (renglones.isNullOrEmpty() || renglones.any { it.cantidad <= 0 }) {
                return SyncOutcome.Permanent("La venta no tiene un ticket válido")
            }
            val cobradoCents = actual.amount.add(actual.tip).movePointRight(2)
            val tolerancia = BigDecimal.valueOf(renglones.sumOf { it.cantidad.toLong() })
            var revision = actual.requiereRevision
            var orderId = actual.orderId
            var orderNumber = actual.orderNumber
            var omitirPago = false
            // Una cortesía puede haber quedado PAID sin Payment. Recuperar con la misma llave sobrevive a morir tras el CAS.
            if (orderId.isNullOrBlank() || (amount == 0 && tip == 0)) {
                val respuesta = api.crearOrden(actual.venueId, pedido.toRequestBody("application/json; charset=utf-8".toMediaType()))
                falloHttp(respuesta, alRechazarLaSesion)?.let { return it }
                val cuerpo = respuesta.body()
                val orden = cuerpo?.get("order")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?: return SyncOutcome.Permanent("El servidor no devolvió la orden creada")
                val idRecibido = orden.texto("id")
                if (cuerpo?.get("success")?.asBoolean != true || idRecibido.isNullOrBlank()) {
                    return SyncOutcome.Permanent("El servidor no devolvió el id de la orden creada")
                }
                if (!orderId.isNullOrBlank() && orderId != idRecibido) {
                    return SyncOutcome.Permanent("El servidor devolvió otra orden para esta venta guardada")
                }
                orderId = idRecibido
                orderNumber = orden.texto("orderNumber")
                revision = revision || renglonesDifieren(orden, renglones) ||
                    (orden.get("priceChanges")?.takeIf { !it.isJsonNull }?.let { !it.isJsonArray || it.asJsonArray.size() > 0 } == true)
                omitirPago = amount == 0 && tip == 0 && orden.texto("paymentStatus") == "PAID"
                if (omitirPago) {
                    val total = orden.centavosDesdePesos("total")
                    revision = revision || total == null || total.subtract(cobradoCents).abs() > tolerancia
                }
                // La revisión y la orden se comprometen juntas ANTES del pago: un fallo de red no borra esa evidencia.
                if (dao.guardarOrdenDeVentaGuardada(actual.queueId, token, orderId, orderNumber, revision) != 1) {
                    return SyncOutcome.Retryable
                }
            }

            val idDeLaOrden = orderId ?: return SyncOutcome.Permanent("La venta no tiene orden")
            if (!omitirPago) {
                if (mapping != null) shiftReplayGate!!.sale(guardada, token)
                val respuesta = api.pagar(actual.venueId, idDeLaOrden, PagoDeVentaGuardadaRequest(
                    venueId = actual.venueId, amount = amount, tip = tip, staffId = actual.staffId, idempotencyKey = llave,
                    shiftIdDeLaVenta = resolvedShift, createdAtLocal = actual.createdAt, edadDeLaVentaMs = edadDeLaVenta(actual),
                ))
                falloHttp(respuesta, alRechazarLaSesion)?.let { return it }
                val cuerpo = respuesta.body()
                val pago = cuerpo?.get("payment")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?: return SyncOutcome.Permanent("El servidor no devolvió el pago")
                if (cuerpo?.get("success")?.asBoolean != true || pago.texto("paymentId").isNullOrBlank() ||
                    pago.texto("orderId") != idDeLaOrden || pago.texto("status") != "COMPLETED") {
                    return SyncOutcome.Permanent("El servidor no confirmó el pago de esta venta")
                }
                val total = runCatching { pago.get("orderTotalCents")?.asBigDecimal }.getOrNull()
                revision = revision || total == null || total.subtract(cobradoCents).abs() > tolerancia
                // Sin `digitalReceipt` el pago sí quedó: la liga va vacía y la pantalla no pinta QR.
                val ticket = pago.get("digitalReceipt")?.takeIf { it.isJsonObject }?.asJsonObject
                alTraerRecibo(PaymentReceipt(
                    paymentId = pago.texto("paymentId").orEmpty(), receiptUrl = ticket?.texto("receiptUrl").orEmpty(),
                    accessKey = ticket?.texto("accessKey").orEmpty(), amount = actual.amount, tipAmount = actual.tip,
                    autofacturaAvailable = runCatching { ticket?.get("autofacturaAvailable")?.asBoolean }.getOrNull() == true,
                ))
            }
            if (revision && dao.guardarOrdenDeVentaGuardada(actual.queueId, token, idDeLaOrden, orderNumber, true) != 1) {
                return SyncOutcome.Retryable
            }
            if (mapping != null) shiftReplayGate!!.sale(guardada, token)
            return SyncOutcome.Synced
        } catch (e: CancellationException) {
            throw e
        } catch (e: ArithmeticException) {
            return SyncOutcome.Permanent("El importe guardado no se puede expresar en centavos")
        } catch (e: Exception) {
            if (nadieContesto(e)) alNoContestar()
            if (e is BackendHttpException && e.statusCode == 401) alRechazarLaSesion()
            return classifySyncFailure(e)
        }
    }

    private fun edadDeLaVenta(fila: QueuedPayment): Long? {
        val inicio = fila.relojMonotonoAlVender ?: return null
        val arranque = fila.arranqueAlVender ?: return null
        val actual = runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrNull()
        if (actual == null || actual < 0 || actual != arranque || inicio < 0) return null
        return (SystemClock.elapsedRealtime() - inicio).takeIf { it >= 0 }
    }

    private fun renglonesDifieren(orden: JsonObject, ticket: List<RenglonDeTicket>): Boolean {
        val items = orden.get("items")?.takeIf { it.isJsonArray }?.asJsonArray ?: return true
        val locales = ticket.associateBy { it.externalId }
        val vistos = mutableSetOf<String>()
        if (locales.size != ticket.size || items.size() != ticket.size) return true
        // hz:0dc01bdd:D10: la creó «Cobrar» en línea y se perdió la respuesta. `with-items` no guarda la llave de cada renglón, pero la de la
        // venta sólo se repite con el mismo carrito: basta el mismo producto, extras, cantidad e importe exacto. Con una sola llave, manda la regla de abajo.
        if (items.all { it.isJsonObject && it.asJsonObject.texto("externalId") == null }) {
            return sinLlaveDifieren(items.map { it.asJsonObject }, ticket)
        }
        return items.any { item ->
            val linea = item.takeIf { it.isJsonObject }?.asJsonObject ?: return@any true
            val id = linea.texto("externalId") ?: return@any true
            val local = locales[id] ?: return@any true
            val total = linea.centavosDesdePesos("total") ?: return@any true
            !vistos.add(id) || total.subtract(BigDecimal(local.brutoCents)).abs() > BigDecimal.ONE
        } || vistos.size != locales.size
    }

    /** Lo que falte o no se entienda del servidor queda en null y ya no es igual al ticket. */
    private fun sinLlaveDifieren(lineas: List<JsonObject>, ticket: List<RenglonDeTicket>): Boolean {
        val delServidor = lineas.map { linea ->
            listOf(
                linea.texto("productName"),
                runCatching { linea.get("quantity")?.asBigDecimal?.intValueExact() }.getOrNull(),
                runCatching { linea.centavosDesdePesos("total")?.intValueExact() }.getOrNull(),
                runCatching { linea.getAsJsonArray("modifiers").map { it.asJsonObject.get("id").asString }.sorted() }.getOrNull(),
            )
        }
        val delTicket = ticket.map { r -> listOf(r.nombre, r.cantidad, r.brutoCents, r.extras.map { it.id }.sorted()) }
        return delServidor.groupingBy { it }.eachCount() != delTicket.groupingBy { it }.eachCount()
    }

    private fun JsonObject.texto(nombre: String): String? =
        get(nombre)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it.isNotBlank() }

    private fun JsonObject.centavosDesdePesos(nombre: String): BigDecimal? =
        runCatching { get(nombre)?.asBigDecimal?.movePointRight(2)?.setScale(0, RoundingMode.HALF_UP) }.getOrNull()

    private fun falloHttp(respuesta: Response<JsonObject>, alRechazarLaSesion: () -> Unit): SyncOutcome? {
        if (respuesta.isSuccessful) return null
        if (respuesta.code() == 401) alRechazarLaSesion()
        respuesta.errorBody()?.close()
        return classifySyncFailure(BackendHttpException(respuesta.code(), respuesta.message()))
    }
}
