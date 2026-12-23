package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Bloque 2: el botón «Reiniciar». El lector colgado vive en el proceso: abrir la app sin matarlo lo dejaría igual. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class ReinicioDeLaAppTest {
    @Test fun `reiniciar abre la actividad de arranque con CLEAR_TOP y NEW_TASK y luego mata el proceso`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val arranque = ComponentName(app, "PantallaDeArranque")
        shadowOf(app.packageManager).run {
            addActivityIfNotPresent(arranque)
            addIntentFilterForActivity(arranque, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        }
        val alMorir = mutableListOf<Intent?>()

        // El orden: al matar, la actividad ya tiene que estar pedida. Un proceso muerto no abre nada.
        reiniciarLaApp(app) { alMorir += shadowOf(app).nextStartedActivity }

        val abierta = alMorir.single()
        assertNotNull("murió sin haber abierto nada", abierta)
        assertEquals(arranque, abierta!!.component)
        val banderas = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        assertEquals(banderas, abierta.flags and banderas)
    }

    /** Matar sin tener qué abrir dejaría la terminal sin la app. */
    @Test fun `si Android no da la actividad de arranque no mata el proceso`() {
        var murio = false
        reiniciarLaApp(ApplicationProvider.getApplicationContext()) { murio = true }
        assertFalse("murió sin haber abierto nada", murio)
    }
}
