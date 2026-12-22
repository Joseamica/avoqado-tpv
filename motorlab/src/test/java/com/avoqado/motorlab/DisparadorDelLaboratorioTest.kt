package com.avoqado.motorlab

import android.app.Application
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import androidx.core.content.ContextCompat
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** El disparador que cancela desde la computadora, registrado como lo hace la pantalla. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF) // OkHttp se queda con el TLS de la primera prueba del proceso (MotorConLectorPaxTest)
class DisparadorDelLaboratorioTest {
    private val ordenes = mutableListOf<Orden>()
    private val app = RuntimeEnvironment.getApplication()

    private fun manda(intent: Intent) {
        app.sendBroadcast(intent)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun registra() {
        ContextCompat.registerReceiver(
            app, DisparadorDelLaboratorio { ordenes += it }, IntentFilter(DisparadorDelLaboratorio.ACCION), ContextCompat.RECEIVER_EXPORTED,
        )
    }

    @Test fun `el broadcast cancelar entra como Orden Cancelar`() {
        registra()
        manda(Intent("com.avoqado.motorlab.ORDEN").putExtra("orden", "cancelar"))
        assertEquals(listOf<Orden>(Orden.Cancelar), ordenes)
    }

    @Test fun `otra orden no hace nada`() {
        registra()
        for (orden in listOf("cobrar", "CANCELAR", "cancelar ", "lectura", "", null)) manda(Intent("com.avoqado.motorlab.ORDEN").putExtra("orden", orden))
        manda(Intent("com.avoqado.motorlab.ORDEN"))
        manda(Intent("com.avoqado.motorlab.ORDEN").putExtra("orden", 1))
        // El receptor no confía en el filtro: con otra acción tampoco.
        DisparadorDelLaboratorio { ordenes += it }.onReceive(app, Intent("otra").putExtra("orden", "cancelar"))
        assertEquals(emptyList<Orden>(), ordenes)
    }
}
