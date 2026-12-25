package com.jaac.avoqado_tpv

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * D4 (6-dic, `hz:23731050:D4`): el orden exacto con que el CI tronaba «al azar» (main eae19871, run 47672451523; PR #179).
 *
 * Una prueba cierra su ViewModel y su @After suelta Dispatchers.Main mientras un hilo de IO del ViewModel sigue
 * trabajando. Cuando ese hilo termina, regresa a Main. Con `Dispatchers.resetMain()` ya no hay Main (en una prueba de
 * JVM no hay Looper): truena con «Dispatchers.Main was accessed…» y lo paga la prueba que va después. Aquí ese orden
 * se fija con candados, sin depender de la suerte.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SoltarMainTest {

    @Test
    fun `un ViewModel cerrado que vuelve de IO despues de la prueba no truena`() {
        val (errores, termino) = cerrarConElHiloDeIoTrabajandoY { soltarMain() }
        assertEquals(emptyList<Throwable>(), errores)
        assertTrue("el trabajo se quedó colgado esperando a Main", termino)
    }

    /** Control: con el `resetMain()` de antes, este mismo orden SÍ truena. Si un día deja de tronar, la de arriba ya no prueba nada. */
    @Test
    fun `control - con resetMain el mismo orden si truena`() {
        val (errores, termino) = cerrarConElHiloDeIoTrabajandoY { Dispatchers.resetMain() }
        soltarMain()
        assertTrue("este orden ya no reproduce el error del CI", errores.isNotEmpty() || !termino)
    }

    /**
     * D10 (25-dic, `hz:6e9bf65f:D10`): dejar un Main que no truena no bastaba. El hilo de IO leía Main ya suelto y mandaba su
     * regreso cuando la prueba siguiente ya había puesto el suyo («dispatch can only be used by the yield function»), o justo
     * mientras lo ponía («Dispatchers.Main is used concurrently with setting it»). Main se suelta hasta que ese hilo terminó.
     */
    @Test
    fun `soltarMain espera a que termine el hilo de IO de la prueba`() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val enIo = CountDownLatch(1)
        val trabajo = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            withContext(Dispatchers.IO) { enIo.countDown(); Thread.sleep(200) }
        }
        assertTrue(enIo.await(5, TimeUnit.SECONDS))
        soltarMain()
        assertTrue("se soltó Main con el hilo de IO todavía trabajando", trabajo.isCompleted)
        assertTrue("los hilos ya están libres y no se nota: ¿cambió el texto que lee esperarHilosDeFondo?", esperarHilosDeFondo())
    }

    /** La prueba cierra su ViewModel, su @After suelta Main con [soltar] y DESPUÉS el hilo de IO termina y regresa a Main. */
    private fun cerrarConElHiloDeIoTrabajandoY(soltar: () -> Unit): Pair<List<Throwable>, Boolean> {
        val errores = Collections.synchronizedList(mutableListOf<Throwable>())
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val alcance = CoroutineScope(
            SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> errores += e },
        )
        val enIo = CountDownLatch(1)
        val sigue = CountDownLatch(1)
        val trabajo = alcance.launch { withContext(Dispatchers.IO) { enIo.countDown(); sigue.await() } }
        assertTrue(enIo.await(5, TimeUnit.SECONDS))

        alcance.cancel() // la prueba cierra su ViewModel…
        soltar() // …y su @After suelta Main con el hilo de IO todavía trabajando
        sigue.countDown() // el hilo de IO termina y regresa a Main

        val termino = runBlocking { withTimeoutOrNull(2_000) { trabajo.join(); true } } == true
        return errores.toList() to termino
    }
}
