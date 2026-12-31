package com.jaac.avoqado_tpv.core.data.network.interceptors

import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.features.payment.domain.sync.PERMANENT_HTTP_CODES
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.util.UUID

/**
 * hz:5cb412ad:D1 · Sólo Avoqado puede dar por rechazado el registro de un cobro. Un 400/404/422 saca el cobro de los
 * reintentos para siempre ([PERMANENT_HTTP_CODES]), y también los contesta algo del camino: el borde de Render, sin servidor
 * detrás, da un 404 «Not Found» (medido el 15-dic).
 *
 * Las peticiones que registran un cobro llevan [REGISTRA_UN_COBRO]. A cada envío se le pone un `X-Correlation-ID` nuevo, que el
 * SERVIDOR regresa en toda respuesta. Un rechazo que no regrese ese mismo número con un `message` de texto sale como
 * [IOException]: las colas ya la reintentan con la misma llave, como un fallo de red. Es la regla de los reembolsos
 * (`RefundRecorder`, hz:ac5a6c53:D2).
 */
object PruebaDeOrigenInterceptor : Interceptor {

    /** Señal interna, como [TokenAuthenticator.SEGUNDO_PLANO]: se quita aquí y no sale del aparato. */
    const val REGISTRA_UN_COBRO = "X-Avq-Registra-Un-Cobro"
    /**
     * hz:5930cb52:D1: entrar con PIN, renovar la sesión y leer los permisos. Con ésta basta el número, sin pedir `message` (el 403 de los permisos trae
     * `error`), y vale para cualquier 4xx: el «no» de un WiFi con portal o del borde de Render no saca a nadie ni olvida su PIN.
     */
    const val SOLO_RECHAZA_AVOQADO = "X-Avq-Solo-Rechaza-Avoqado"
    private const val MARCA = "X-Correlation-ID"

    override fun intercept(chain: Interceptor.Chain): Response {
        val peticion = chain.request()
        val soloAvoqado = peticion.header(SOLO_RECHAZA_AVOQADO) != null
        if (!soloAvoqado && peticion.header(REGISTRA_UN_COBRO) == null) return chain.proceed(peticion)

        val marca = UUID.randomUUID().toString()
        val respuesta = chain.proceed(peticion.newBuilder().removeHeader(REGISTRA_UN_COBRO).removeHeader(SOLO_RECHAZA_AVOQADO).header(MARCA, marca).build())
        val ajena = if (soloAvoqado) respuesta.code in 400..499 && respuesta.header(MARCA) != marca
        else respuesta.code in PERMANENT_HTTP_CODES && !esDeAvoqado(respuesta, marca)
        if (!ajena) return respuesta
        respuesta.close()
        throw RespuestaAjenaException(respuesta.code)
    }

    /** `peekBody` deja el cuerpo sin leer para quien registra el cobro: ahí vienen el motivo y `ORDER_NOT_FOUND`. */
    private fun esDeAvoqado(respuesta: Response, marca: String): Boolean =
        respuesta.header(MARCA) == marca && runCatching {
            JsonParser.parseString(respuesta.peekBody(1L shl 20).string()).asJsonObject.getAsJsonPrimitive("message")
                .let { it.isString && it.asString.isNotBlank() }
        }.getOrDefault(false)
}

/**
 * Un rechazo que no dio Avoqado. No dice nada del cobro: la cola no le cuenta el intento
 * ([com.jaac.avoqado_tpv.features.payment.domain.sync.nadieContesto]) y el cobro en vivo no insiste, se guarda y sigue.
 */
class RespuestaAjenaException(codigo: Int) : IOException("Respuesta $codigo que no es de Avoqado")
