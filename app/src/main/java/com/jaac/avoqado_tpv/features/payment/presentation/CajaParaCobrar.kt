package com.jaac.avoqado_tpv.features.payment.presentation

import com.jaac.avoqado_tpv.features.shift.domain.Shift

/**
 * Lo que la PAX sabe de la caja antes de cobrar (hz:6e9bf65f:D1). Con [sinRespuesta] el servidor no contestó y no hay una última
 * caja que valga: [shift] es null o una ya cerrada, pero NO se puede decir «No hay caja abierta».
 */
internal class CajaParaCobrar(val shift: Shift?, val sinRespuesta: Boolean = false)
