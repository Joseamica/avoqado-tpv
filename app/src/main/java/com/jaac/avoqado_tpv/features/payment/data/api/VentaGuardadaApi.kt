package com.jaac.avoqado_tpv.features.payment.data.api

import com.google.gson.JsonObject
import com.jaac.avoqado_tpv.core.data.network.interceptors.PruebaDeOrigenInterceptor
import okhttp3.RequestBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.Path

/** Usa el Retrofit por defecto de ApiService, cuya base ya incluye /api/v1/. */
interface VentaGuardadaApi {
    @Headers("${PruebaDeOrigenInterceptor.REGISTRA_UN_COBRO}: 1")
    @POST("mobile/venues/{venueId}/orders")
    suspend fun crearOrden(@Path("venueId") venueId: String, @Body cuerpo: RequestBody): Response<JsonObject>

    @Headers("${PruebaDeOrigenInterceptor.REGISTRA_UN_COBRO}: 1")
    @POST("mobile/venues/{venueId}/orders/{orderId}/pay")
    suspend fun pagar(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body cuerpo: PagoDeVentaGuardadaRequest,
    ): Response<JsonObject>

    /** ¿Existe la cuenta con esta llave? `released: true` ⇒ no existe y ya no podrá crearse; si no, `order` dice cómo está. */
    @Headers("${PruebaDeOrigenInterceptor.REGISTRA_UN_COBRO}: 1")
    @POST("mobile/venues/{venueId}/orders/by-external-id/{llave}/release")
    suspend fun cerrarLlave(
        @Path("venueId") venueId: String,
        @Path("llave") llave: String,
        @Body cuerpo: CerrarLlaveRequest,
    ): Response<JsonObject>
}

data class CerrarLlaveRequest(val customerId: String?, val payLater: Boolean = true)

/** Mobile habla centavos; Room guarda pesos. Los opcionales nulos se omiten con el Gson existente. */
data class PagoDeVentaGuardadaRequest(
    val venueId: String,
    val amount: Int,
    val tip: Int,
    val staffId: String,
    val idempotencyKey: String,
    val shiftIdDeLaVenta: String?,
    val createdAtLocal: Long,
    val edadDeLaVentaMs: Long?,
    val status: String = "COMPLETED",
    val method: String = "CASH",
    val source: String = "TPV",
    val isOfflineReplay: Boolean = true,
)
