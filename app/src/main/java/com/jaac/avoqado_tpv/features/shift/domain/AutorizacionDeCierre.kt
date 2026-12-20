package com.jaac.avoqado_tpv.features.shift.domain

/**
 * Permisos 4d-3 (hz:a3cf9914:D28, «como Square»): quien no tiene «Cerrar caja» toca el botón y un gerente pone su PIN. El PIN se pide
 * para ESA caja del servidor ([shiftId]) y ESE cierre ([operationId], el que se guarda), y sólo sirve para la persona que lo pidió
 * ([staffId]). El [token] viaja dentro del cierre guardado.
 */
data class AutorizacionDeCierre(val token: String, val operationId: String, val shiftId: String, val staffId: String)
