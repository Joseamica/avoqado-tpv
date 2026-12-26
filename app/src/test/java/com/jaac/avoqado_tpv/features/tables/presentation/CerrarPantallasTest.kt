package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import android.os.Looper
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CerrarPantallasTest {

    /** Como el QR del ticket. Lo que cambia después de cerrar deja sordas a las pruebas que siguen: caían siete juntas en el CI (hz:6e9bf65f:D18). */
    @Test
    fun `cerrar espera a lo que la pantalla dejo trabajando en un hilo de fondo`() {
        val dibujo = mutableStateOf("sin dibujar")
        val termino = AtomicBoolean(false)
        nodos {
            LaunchedEffect(Unit) {
                launch(Dispatchers.IO) {
                    Thread.sleep(300)
                    dibujo.value = "listo"
                    termino.set(true)
                }
            }
            Text(dibujo.value)
        }

        cerrarPantallas()

        assertThat(termino.get()).isTrue()
        assertThat(shadowOf(Looper.getMainLooper()).isIdle).isTrue()
    }
}
