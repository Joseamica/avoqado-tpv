package com.jaac.avoqado_tpv.core.di

import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import javax.inject.Qualifier

/**
 * hz:41d22374:D2 · Codex r15–r17: el ticket del negocio (texto del pie, régimen…) que la terminal vuelve a pedir en segundo
 * plano tras cada latido va por su propio carril. OkHttp deja 5 a la vez por servidor en cada fila, y la terminal habla con un
 * solo servidor: en la fila general, ese pedido podía hacer esperar un cobro, la renovación de la sesión o la subida del
 * efectivo guardado. Con su carril no ocupa lugar en ninguna otra fila. El pedido del PIN sigue por la general.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class TicketDeFondo

object CarrilDeFondo {
    /** El cliente general con su MISMA configuración (cabeceras, sesión, versión, topes), pero con su propia fila. */
    fun cliente(general: OkHttpClient): OkHttpClient = general.newBuilder().dispatcher(Dispatcher()).build()
}
