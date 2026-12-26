package com.jaac.avoqado_tpv.core.util

/** Los giros que reservan MESA: ahí se dice «reserva» y no «cita». Los mismos que `recibeMesas` del SERVIDOR y que el POS de Android. */
private val RESERVAN_MESA = setOf(
    "RESTAURANT", "BAR", "CAFE", "BAKERY", "FOOD_TRUCK", "FAST_FOOD", "CATERING", "CLOUD_KITCHEN", "HOTEL_RESTAURANT", "NIGHTCLUB",
)

/** hz:4088e050:D1 · Cómo se le dice en pantalla, según el giro: «reserva» o «cita» (las dos, femeninas). Sin giro guardado, «cita». */
fun cosaQueSeReserva(giro: String?): String = if (giro?.trim()?.uppercase() in RESERVAN_MESA) "reserva" else "cita"
