package com.jaac.avoqado_tpv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * JUnit Rule that replaces Dispatchers.Main with a TestDispatcher.
 *
 * Required for testing ViewModels whose viewModelScope uses Dispatchers.Main.
 * Without this rule, tests will crash with "Module with the Main dispatcher had
 * failed to initialize" because there is no Android Looper in unit tests.
 *
 * Usage:
 * ```kotlin
 * @get:Rule
 * val mainDispatcherRule = MainDispatcherRule()
 * ```
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val testDispatcher: TestDispatcher = UnconfinedTestDispatcher()
) : TestWatcher() {

    override fun starting(description: Description) {
        Dispatchers.setMain(testDispatcher)
    }

    override fun finished(description: Description) {
        soltarMain()
    }
}

/**
 * Lo que va en el @After de toda prueba en lugar de `Dispatchers.resetMain()` (D4, 6-dic, `hz:23731050:D4`).
 *
 * Una prueba cancela su ViewModel, pero lo que ese ViewModel tenía a medias en un hilo real (`Dispatchers.IO`, Room)
 * sigue hasta terminar y, al terminar, regresa a `Dispatchers.Main`. En una prueba de JVM no hay Looper: si el @After
 * ya hizo `resetMain()`, ese regreso truena con «Dispatchers.Main was accessed…» y lo paga la prueba que va después
 * (el CI de `main` eae19871 y el del PR #179; antes se arregló clase por clase: D4 del PR #33, D15 y D35).
 *
 * Aquí, en vez de dejar Main vacío, queda uno que manda a `Dispatchers.Default`: el regreso tardío termina sin tronar.
 * Ojo: en las pruebas de JVM que vienen después, Main ya no truena, manda a Default (cada prueba que lo usa pone el suyo
 * en su @Before). Con Robolectric sí hay Looper y se suelta como siempre. [SoltarMainTest] fija ese orden con candados.
 *
 * D10 (25-dic, `hz:6e9bf65f:D10`): eso no bastaba, porque el regreso tardío también puede llegar mientras la prueba siguiente
 * pone SU Main (`main` 60f3e38e y 41bd4c5c, AngelPaySdk119ViewModelTest). Por eso primero se espera a que nadie siga trabajando.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun soltarMain() {
    esperarHilosDeFondo()
    val hayLooper = runCatching { android.os.Looper.getMainLooper() != null }.getOrDefault(false)
    if (hayLooper) Dispatchers.resetMain() else Dispatchers.setMain(Dispatchers.Default)
}

/**
 * Espera a que los hilos de fondo (`Dispatchers.IO` y `Default`, que son el mismo grupo) terminen lo que traen. Contesta `false`
 * si a los [topeMs] alguno seguía ocupado.
 *
 * Sirve también a media prueba: un hilo de IO pinta la pantalla, o llama al mock, y DESPUÉS termina lo suyo. Quien lea eso
 * último tiene que esperar aquí, no a la pantalla ni al `verify(timeout = …)`. No ve lo que duerme en un `delay` ni hilos propios.
 */
fun esperarHilosDeFondo(topeMs: Long = 2_000): Boolean {
    val hilos = (Dispatchers.Default as ExecutorCoroutineDispatcher).executor
    val fin = System.nanoTime() + topeMs * 1_000_000
    while (!TODOS_LIBRES.containsMatchIn(hilos.toString())) {
        if (System.nanoTime() > fin) return false
        Thread.sleep(1)
    }
    return true
}

// ponytail: kotlinx-coroutines (1.10.1) sólo dice si sus hilos están libres en este texto. Si al subirla cambia, truena SoltarMainTest.
private val TODOS_LIBRES =
    Regex("""workers queues = \[], global CPU queue size = 0, .*blocking tasks = 0, CPUs acquired = 0}""")
