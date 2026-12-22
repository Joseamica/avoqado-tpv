package com.avoqado.motorlab

import com.avoqado.cobropropio.dominio.Red

/**
 * La red que enseña la cabeza. La pregunta un bucle fuera del hilo de la pantalla y la cabeza sólo lee lo que ya se supo: si Android
 * dejara de contestar, la pantalla sigue pintando y lo dice, en vez de repetir el «sí» de antes junto a un lector colgado.
 */
internal class RedParaLaCabeza(private val red: Red, private val ahora: () -> Long) {
    @Volatile private var ultima = "sin leer"

    /** Desde cuándo está sin contestar la pregunta en curso; null = no hay ninguna. */
    @Volatile private var desde: Long? = null

    /** Nunca lanza: lo que lance Android sale «ilegible», sólo con el nombre de su clase (como en [lineaDeLaSerie]). */
    fun preguntar() {
        desde = ahora()
        ultima = runCatching { if (red.hayRed()) "sí" else "no" }
            .getOrElse { "ilegible (${it.javaClass.simpleName.ifEmpty { "?" }})" }
        desde = null
    }

    /** No le pregunta nada a Android. */
    fun texto(): String {
        val d = desde
        return if (d != null && ahora() - d > PLAZO_DE_SERIE_MS) "ilegible (SinRespuesta)" else ultima
    }
}
