package com.avoqado.cobropropio.blumon

import com.avoqado.cobropropio.red.LimitesDelEnvio
import com.avoqado.cobropropio.red.Respuesta
import kotlin.time.Duration

/**
 * Bloque 2, sólo el laboratorio, un APK depurable de la app (`CompuertasDeQa`) y las pruebas; nunca el APK de los negocios. El cobro sale
 * completo, llega su respuesta y se tira, como si se hubiera perdido en la red. El token, las llaves y el reverso no pasan por [cobrar],
 * así que nunca pierden la suya. [perder] se pregunta una vez por cobro, antes de mandarlo. Un cobro sin respuesta, o que no salió, pasa
 * tal cual.
 */
internal class CobroQuePierdeLaRespuesta(private val real: PuertoBlumon, private val perder: () -> Boolean) : PuertoBlumon by real {
    override suspend fun cobrar(sesion: SesionBlumon, cuerpo: CuerpoDeBlumon, espera: Duration, limites: LimitesDelEnvio): Respuesta {
        val seTira = perder()
        val r = real.cobrar(sesion, cuerpo, espera, limites)
        return if (seTira && r is Respuesta.Http) Respuesta.SinRespuesta("RED", r.cuerpoVaciado) else r
    }
}

/** Lo que las dos fábricas le dan al motor. Con [perder] null regresa [cliente] tal cual: así va el APK de los negocios. */
internal fun conRespuestaPerdida(cliente: ClienteBlumon, perder: (() -> Boolean)?): PuertoBlumon =
    if (perder == null) cliente else CobroQuePierdeLaRespuesta(cliente, perder)
