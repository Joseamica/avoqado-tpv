package com.jaac.avoqado_tpv.features.timeclock.data.remote

import com.google.gson.annotations.SerializedName
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.POST
import retrofit2.http.Path

/** El reloj checador del SERVIDOR, el mismo del POS. No pide sesión: la persona sale de la `firma` de cada checada. */
interface ChecadorApi {
    @POST("mobile/venues/{venueId}/time-clock/registrar")
    suspend fun registrar(@Path("venueId") venueId: String, @Body checada: ChecadaDto): Response<ResponseBody>
}

data class ChecadaDto(
    @SerializedName("tipo") val tipo: String,
    @SerializedName("llave") val llave: String,
    @SerializedName("firma") val firma: String,
    @SerializedName("ocurrioAt") val ocurrioAt: String,
    /** Cuánto esperó en la terminal, con el reloj que nadie mueve. `null` si se reinició: el SERVIDOR usa `ocurrioAt` y `x-device-time`. */
    @SerializedName("edadMs") val edadMs: Long?,
    // Sólo uno de los dos: el SERVIDOR rechaza los dos juntos.
    @SerializedName("timeEntryId") val timeEntryId: String?,
    @SerializedName("llaveEntrada") val llaveEntrada: String?,
    /** Con [timeEntryId]: la llave de la entrada que la persona tocó aquí justo antes. La salida es del último de los dos que empezó. */
    @SerializedName("entradaDeAntes") val entradaDeAntes: String?,
    /** En una SALIDA: las entradas que tocó aquí antes y que el SERVIDOR no ha dado por buenas. Si eran repetidas lo sabe él. */
    @SerializedName("entradasSinConfirmar") val entradasSinConfirmar: List<String>?,
    @SerializedName("latitude") val latitude: Double?,
    @SerializedName("longitude") val longitude: Double?,
    @SerializedName("accuracy") val accuracy: Float?,
    @SerializedName("checkInPhotoUrl") val checkInPhotoUrl: String?,
    @SerializedName("facadePhotoUrl") val facadePhotoUrl: String?,
    @SerializedName("checkOutPhotoUrl") val checkOutPhotoUrl: String?,
    @SerializedName("depositPhotoUrl") val depositPhotoUrl: String?,
    @SerializedName("skipReason") val skipReason: String?,
)
