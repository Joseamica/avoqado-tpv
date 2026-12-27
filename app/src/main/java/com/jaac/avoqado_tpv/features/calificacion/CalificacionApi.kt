package com.jaac.avoqado_tpv.features.calificacion

import com.google.gson.annotations.SerializedName
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path

/** La reseña del ticket digital, por su llave: la misma que contesta el cliente en su celular. Rutas públicas, sin sesión. */
interface CalificacionApi {
    /** `pantalla`: el SERVIDOR decide si esta venta se califica en la terminal (hz:736a17d8:D1); si no, contesta `canSubmit: false`. */
    @GET("public/receipt/{ticket}/review/status?pantalla=terminal")
    suspend fun estado(@Path("ticket") ticket: String): Response<EstadoDeCalificacion>

    @POST("public/receipt/{ticket}/review")
    suspend fun calificar(@Path("ticket") ticket: String, @Body nota: NotaDelCliente): Response<ResponseBody>
}

data class EstadoDeCalificacion(@SerializedName("data") val data: Datos? = null) {
    /** Todo opcional: un SERVIDOR anterior no manda `reasons`. */
    data class Datos(
        @SerializedName("canSubmit") val canSubmit: Boolean? = null,
        /** Sólo dice si el TICKET trae estrellas (Pro); la terminal pregunta de todos modos. */
        @SerializedName("reviewsEnabled") val reviewsEnabled: Boolean? = null,
        @SerializedName("googleReviewUrl") val googleReviewUrl: String? = null,
        @SerializedName("reasons") val reasons: List<String>? = null,
    )
}

data class NotaDelCliente(
    @SerializedName("overallRating") val overallRating: Int,
    @SerializedName("comment") val comment: String?,
    @SerializedName("fromDevice") val fromDevice: Boolean = true,
)
