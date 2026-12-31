package com.jaac.avoqado_campo.checada

import com.jaac.avoqado_campo.cola.TurnoLocal

/** Lo más que dura la comida: ahí se cierra sola. El SERVIDOR usa el mismo tope. */
const val TOPE_DE_COMIDA_MS = 45 * 60_000L

/** La comida del turno (una por turno), con la hora del toque en el reloj de las checadas. */
sealed interface Comida {
    data object Pendiente : Comida

    data class EnCurso(val inicioAt: Long) : Comida {
        val cierraAt: Long get() = inicioAt + TOPE_DE_COMIDA_MS
    }

    data class Registrada(val inicioAt: Long, val finAt: Long) : Comida
}

/**
 * Sale sólo de las horas guardadas: nadie tiene que tener la app abierta para que se cierre a los 45 minutos. Con el reloj del
 * celular atrasado (se reinició sin señal) cuenta como registrada: si no, Vender se quedaría en gris más de lo que dura.
 */
fun comidaDe(t: TurnoLocal, ahoraMs: Long): Comida {
    val inicio = t.comidaInicioAt ?: return Comida.Pendiente
    val tope = inicio + TOPE_DE_COMIDA_MS
    val fin = t.comidaFinAt
    return when {
        fin != null -> Comida.Registrada(inicio, fin.coerceIn(inicio, tope))
        ahoraMs in inicio until tope -> Comida.EnCurso(inicio)
        else -> Comida.Registrada(inicio, tope)
    }
}

/** Mientras come no se vende. */
fun enComida(t: TurnoLocal?, ahoraMs: Long): Boolean = t != null && t.abierto && comidaDe(t, ahoraMs) is Comida.EnCurso
