package com.jaac.avoqado_tpv.features.tables.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * hz:518a5782:D1: los cambios de una cuenta (agregar o quitar un descuento o un cargo por servicio) que siguen en camino al SERVIDOR,
 * por cuenta y para toda la app. La hoja ya no traba «atrás» y el guardado termina aunque el MESERO salga de «Cobrar»; por eso no
 * puede vivir en la pantalla: si vuelve a la MISMA cuenta mientras sigue en camino, la pantalla nueva lo sabe y «Cobrar» espera
 * con «La cuenta se está actualizando…» (Codex r1 #1); si el resultado llega con la pantalla ya cerrada, su aviso se guarda y se
 * enseña al volver a esa cuenta (r1 #2). En memoria, como el guardado mismo: si la app muere, los dos se van.
 */
@Singleton
class CambiosDeLaCuentaEnCamino @Inject constructor() {

    data class Aviso(val texto: String, val esError: Boolean)

    private val _enCamino = MutableStateFlow<Map<String, Int>>(emptyMap())
    val enCamino: StateFlow<Map<String, Int>> = _enCamino.asStateFlow()

    private val avisos = ConcurrentHashMap<String, Aviso>()

    fun empieza(orderId: String) = _enCamino.update { it + (orderId to ((it[orderId] ?: 0) + 1)) }

    fun termina(orderId: String) = _enCamino.update {
        val quedan = (it[orderId] ?: 0) - 1
        if (quedan <= 0) it - orderId else it + (orderId to quedan)
    }

    /** El resultado de un cambio que terminó sin pantalla que lo enseñara: el último gana. */
    fun dejarAviso(orderId: String, aviso: Aviso) {
        avisos[orderId] = aviso
    }

    fun tomarAviso(orderId: String): Aviso? = avisos.remove(orderId)
}
