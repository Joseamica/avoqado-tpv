package com.avoqado.cobropropio.motor

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlin.coroutines.CoroutineContext

/**
 * Task 6: el ejecutor de un proceso de prueba, con un interruptor para que MUERA como un proceso (un apagón), no como una
 * cancelación. Vivo, delega todo en [vivo] (también su reloj virtual: `Delay`). Muerto, ninguna continuación de ese proceso
 * vuelve a correr: ni sus `finally`, ni lo que va en `NonCancellable` (la venta, desde el paso 8 de §4), ni lo que regresa de
 * Room o de OkHttp. Cancelar ya no basta para detener al motor, y esperar su `join` esperaría su red de verdad.
 */
@OptIn(InternalCoroutinesApi::class)
public class EjecutorQueMuere(private val vivo: CoroutineDispatcher) : CoroutineDispatcher(), Delay {
    @Volatile public var muerto: Boolean = false

    private val reloj = vivo as Delay

    // Muerto, todo pasa por [dispatch] (también con un ejecutor `Unconfined`, que no despacha), y ahí se tira.
    override fun isDispatchNeeded(context: CoroutineContext): Boolean = muerto || vivo.isDispatchNeeded(context)

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (!muerto) vivo.dispatch(context, block)
    }

    // La reanudación vuelve por este ejecutor (el de la continuación no es [vivo]), así que también se tira si ya murió.
    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>): Unit =
        reloj.scheduleResumeAfterDelay(timeMillis, continuation)

    override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle =
        reloj.invokeOnTimeout(timeMillis, Runnable { if (!muerto) block.run() }, context)
}
