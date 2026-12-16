package com.avoqado.cobropropio.motor

import android.database.sqlite.SQLiteException
import com.avoqado.cobropropio.libreta.FallaPasajera
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * §4 «Guardar un resultado leído» (#6, #7; C6: el único). Lo leído de Blumon (la respuesta saneada, el acuse o el compromiso)
 * ya está en una `val` de quien llama: aquí sólo se repite el GUARDADO, nunca el POST.
 * - Falla pasajera ([FallaPasajera] al leer la fila, o una `SQLiteException` de la escritura: base ocupada, E/S, disco): otra
 *   vez cada [Relojes.pausaDelGuardado], y la última justo en `t0 + guardadoHasta`.
 * - Falla permanente de esa fila (`FilaIlegible`, una validación) o pasar de `t0 + guardadoHasta`: relanza. El `catch` de `correr`
 *   suelta a la cajera desde la memoria y cierra el folio como huérfano desde su último estado guardado (`cerrarHuerfana`, que
 *   §3 pinta: un aprobado conocido queda, a lo más, «No se pudo terminar el cobro.»); el intento termina y el dueño se suelta
 *   sin esperar la lectura tardía de la venta (L10).
 *
 * [sinCobroDe] (bloque 2): el folio de una venta que salió con cero bytes; cada intento pasa por [MotorDeCobro.sinCobro].
 *
 * ponytail: toda `SQLiteException` cuenta como pasajera (también una restricción, que no lo es): el techo de +60 acota la espera;
 * separarlas por subclase si alguna vez aparece una en la PAX.
 */
internal suspend fun <T> MotorDeCobro.guardarLeido(t0: Long, sinCobroDe: MotorDeCobro.Registro? = null, bloque: () -> T): T {
    while (true) {
        try {
            return if (sinCobroDe != null) sinCobro(sinCobroDe, bloque) else enLibreta(bloque = bloque)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val quedan = t0 + relojes.guardadoHasta - ahora()
            if ((e !is FallaPasajera && e !is SQLiteException) || quedan <= 0) throw e
            delay(minOf(relojes.pausaDelGuardado, quedan))
        }
    }
}
