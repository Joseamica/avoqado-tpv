package com.jaac.avoqado_tpv.features.onlineorders.data

import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dagger.hilt.internal.GeneratedComponent
import dagger.hilt.internal.GeneratedComponentManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration

/** hz:a5bfc2b4:D1: la alarma y lo que pasa al sonar, con Android (Robolectric). A qué hora se pone lo prueba [VigiaDeFoliosTest]. */
@RunWith(RobolectricTestRunner::class)
@Config(
    manifest = Config.NONE, application = DespertadorTest.AppConVigia::class, shadows = [DespertadorTest.EnergiaQueApunta::class], sdk = [28],
)
class DespertadorTest {

    /** Le da el vigía al receptor, como la app con Hilt. */
    class AppConVigia : Application(), GeneratedComponentManager<Any> {
        val elVigia = mockk<VigiaDeFolios>(relaxed = true)

        override fun generatedComponent(): Any = object : GeneratedComponent, ReceptorDelDespertador.Entrada {
            override fun vigia() = elVigia
        }
    }

    private val app = ApplicationProvider.getApplicationContext<AppConVigia>()
    private val alarmas get() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms

    @Test
    fun `cambia la hora y queda una sola alarma, la nueva`() {
        Despertador(app).poner(2_700_000)
        // Otro objeto: la app se cerró y se volvió a abrir, y la alarma de antes sigue en el sistema.
        Despertador(app).poner(840_000)

        val alarma = alarmas.single()
        assertThat(alarma.triggerAtMs).isEqualTo(SystemClock.elapsedRealtime() + 840_000)
        assertThat(alarma.type).isEqualTo(AlarmManager.ELAPSED_REALTIME_WAKEUP)
        assertThat(alarma.windowLengthMs).isEqualTo(ShadowAlarmManager.WINDOW_EXACT)
        assertThat(alarma.isAllowWhileIdle).isTrue()
        val alSonar = shadowOf(alarma.operation)
        assertThat(alSonar.isBroadcast).isTrue()
        assertThat(alSonar.savedIntent.component?.className).isEqualTo(ReceptorDelDespertador::class.java.name)
    }

    @Test
    fun `al quitarla no queda ninguna, y quitarla sin que haya no truena`() {
        Despertador(app).poner(null)
        Despertador(app).poner(2_700_000)
        assertThat(alarmas).hasSize(1)

        Despertador(app).poner(null)

        assertThat(alarmas).isEmpty()
    }

    @Test
    @Config(sdk = [34])
    fun `sin permiso de alarma exacta usa la inexacta, sin tronar, y con permiso la exacta`() {
        for ((conPermiso, ventana) in listOf(false to ShadowAlarmManager.WINDOW_HEURISTIC, true to ShadowAlarmManager.WINDOW_EXACT)) {
            ShadowAlarmManager.setCanScheduleExactAlarms(conPermiso)

            Despertador(app).poner(840_000)

            val alarma = alarmas.single()
            assertThat(alarma.windowLengthMs).isEqualTo(ventana)
            assertThat(alarma.triggerAtMs).isEqualTo(SystemClock.elapsedRealtime() + 840_000)
            assertThat(alarma.type).isEqualTo(AlarmManager.ELAPSED_REALTIME_WAKEUP)
            assertThat(alarma.isAllowWhileIdle).isTrue()
        }
    }

    /** El de Robolectric, que además apunta qué le piden y puede negarlo. */
    @Implements(PowerManager::class)
    class EnergiaQueApunta : ShadowPowerManager() {
        val pedidos = mutableListOf<Int>()
        var niega: (Int) -> Boolean = { false }

        @Implementation
        override fun newWakeLock(flags: Int, tag: String): PowerManager.WakeLock {
            pedidos += flags
            if (niega(flags)) throw SecurityException("no se deja")
            return super.newWakeLock(flags, tag)
        }
    }

    private val energia = Shadow.extract<EnergiaQueApunta>(app.getSystemService(PowerManager::class.java))
    private val pantalla = PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP

    private fun suena(conLaAppAbierta: Boolean = true) {
        every { app.elVigia.corriendo } returns conLaAppAbierta
        ReceptorDelDespertador().onReceive(app, Intent())
    }

    private fun seQuedaDespiertaDosMinutosNoMas() {
        val candado = ShadowPowerManager.getLatestWakeLock()
        assertThat(candado.isHeld).isTrue()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(119))
        assertThat(candado.isHeld).isTrue()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        assertThat(candado.isHeld).isFalse()
    }

    @Test
    fun `al sonar pregunta y prende la pantalla dos minutos`() {
        suena()

        verify(exactly = 1) { app.elVigia.sondearYa() }
        assertThat(energia.pedidos).containsExactly(pantalla)
        seQuedaDespiertaDosMinutosNoMas()
    }

    @Test
    fun `si la pantalla no se deja prender se queda despierta la CPU, con el mismo tope`() {
        energia.niega = { it == pantalla }

        suena()

        verify(exactly = 1) { app.elVigia.sondearYa() }
        assertThat(energia.pedidos).containsExactly(pantalla, PowerManager.PARTIAL_WAKE_LOCK).inOrder()
        seQuedaDespiertaDosMinutosNoMas()
    }

    @Test
    fun `si no se deja nada pregunta igual y no truena`() {
        energia.niega = { true }

        suena()

        verify(exactly = 1) { app.elVigia.sondearYa() }
    }

    @Test
    fun `con la app cerrada no prende la pantalla ni pregunta`() {
        suena(conLaAppAbierta = false)

        verify(exactly = 0) { app.elVigia.sondearYa() }
        assertThat(energia.pedidos).isEmpty()
    }

    @Test
    fun `el manifiesto trae el receptor, cerrado a otras apps, y los permisos para despertar`() {
        val manifiesto = File("src/main/AndroidManifest.xml").readText()

        for (permiso in listOf("WAKE_LOCK", "SCHEDULE_EXACT_ALARM", "USE_EXACT_ALARM", "TURN_SCREEN_ON")) {
            assertThat(manifiesto).contains("""<uses-permission android:name="android.permission.$permiso"""")
        }
        val receptor = Regex.escape(ReceptorDelDespertador::class.java.name.removePrefix("com.jaac.avoqado_tpv"))
        assertThat(manifiesto).containsMatch("""<receiver\s+android:name="$receptor"\s+android:exported="false"""")
    }
}
