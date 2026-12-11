package com.jaac.avoqado_tpv.features.tables.data.api

import com.google.gson.JsonObject
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.POST
import retrofit2.http.Path

/**
 * hz:f0b1dac7:D1: la única ruta de Mesas fuera de `tpv/` (excepción a la regla de [TablesApiService]). El cierre en $0.00 de una
 * cuenta regalada completa va EN VIVO al mismo cobro que usa ANDROID (`/pay`), nunca por la cola: la ruta `tpv/` del cobro exige un
 * monto positivo, y por la cola el cierre podía quedar «guardado» sin enviarse (Codex r3 #2, decisión del founder «A», 11-dic).
 * «Venta guardada» ya usa esta misma ruta (`VentaGuardadaApi`). El SERVIDOR sólo acepta $0 si el saldo real es 0.
 */
interface CierreEnCeroApi {
    @POST("mobile/venues/{venueId}/orders/{orderId}/pay")
    suspend fun cerrar(
        @Path("venueId") venueId: String,
        @Path("orderId") orderId: String,
        @Body cuerpo: CierreEnCeroRequest,
    ): Response<JsonObject>
}

/** Sin `staffId`: el SERVIDOR toma a quien está en la sesión. La misma llave en un reintento devuelve el mismo cierre. */
data class CierreEnCeroRequest(
    val idempotencyKey: String,
    val amount: Int = 0,
    val tip: Int = 0,
    val method: String = "CASH",
    /** La caja abierta de esta terminal (como el efectivo en línea de ANDROID): si el SERVIDOR ya la cerró, la venta queda aparte. */
    val cashDrawerSessionId: String? = null,
)
