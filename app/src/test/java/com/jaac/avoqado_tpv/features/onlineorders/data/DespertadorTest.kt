package com.jaac.avoqado_tpv.features.onlineorders.data

import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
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
import org.robolectric.util.ReflectionHelpers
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

    /** El reloj de la terminal. */
    private var reloj = 1_800_000_000_000L
    private fun despertador() = Despertador(app) { reloj }

    /** Pasan los 30 s de una vuelta del vigía. Si alguien movió el reloj de la terminal, salta el reloj; el tiempo encendida, no. */
    private fun pasaUnaVuelta(movida: Long = 0) {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        reloj += 30_000 + movida
    }

    /** Finge la versión de Android que lee [Despertador]: con la de verdad, Robolectric baja cientos de MB por cada una. */
    private fun enAndroid(sdk: Int, prueba: () -> Unit) {
        val real = Build.VERSION.SDK_INT
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
        try {
            prueba()
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", real)
        }
    }

    /** La única puesta es de reloj y suena dentro de [faltan]. */
    private fun quedoLaDeReloj(faltan: Long) {
        val alarma = alarmas.single()
        assertThat(alarma.alarmClockInfo?.triggerTime).isEqualTo(reloj + faltan)
        assertThat(alarma.type).isEqualTo(AlarmManager.RTC_WAKEUP)
    }

    /** La única puesta cuenta tiempo, con esa [ventana] (exacta o no), y suena dentro de [faltan]. */
    private fun quedoLaQueCuentaTiempo(faltan: Long, ventana: Long) {
        val alarma = alarmas.single()
        assertThat(alarma.alarmClockInfo).isNull()
        assertThat(alarma.windowLengthMs).isEqualTo(ventana)
        assertThat(alarma.triggerAtMs).isEqualTo(SystemClock.elapsedRealtime() + faltan)
        assertThat(alarma.type).isEqualTo(AlarmManager.ELAPSED_REALTIME_WAKEUP)
        assertThat(alarma.isAllowWhileIdle).isTrue()
    }

    private fun quedoLaExacta(faltan: Long) = quedoLaQueCuentaTiempo(faltan, ShadowAlarmManager.WINDOW_EXACT)

    @Test
    fun `cambia la hora y queda una sola alarma, la nueva`() {
        despertador().poner(2_700_000)
        // Otro objeto: la app se cerró y se volvió a abrir, y la alarma de antes sigue en el sistema.
        despertador().poner(840_000)

        quedoLaDeReloj(840_000)
        val alSonar = shadowOf(alarmas.single().operation)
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
    fun `Android 9 lleva la de reloj`() = enAndroid(28) {
        despertador().poner(840_000)
        quedoLaDeReloj(840_000)
    }

    @Test
    fun `Android 10 lleva la exacta, que al sonar trae red aunque la pantalla esté bloqueada`() = enAndroid(29) {
        despertador().poner(840_000)
        quedoLaExacta(840_000)
    }

    @Test
    fun `Android 11 lleva la exacta, como Android 10`() = enAndroid(30) {
        despertador().poner(840_000)
        quedoLaExacta(840_000)
    }

    @Test
    @Config(sdk = [34])
    fun `Android 12 o más lleva la de reloj, y sin permiso de alarma exacta la inexacta, sin tronar`() {
        for (sdk in listOf(31, 34)) enAndroid(sdk) {
            ShadowAlarmManager.setCanScheduleExactAlarms(false)
            val sinPermiso = despertador()
            sinPermiso.poner(840_000)
            quedoLaQueCuentaTiempo(840_000, ShadowAlarmManager.WINDOW_HEURISTIC)
            // Ésta tampoco se vuelve a poner para la misma hora.
            val inexacta = alarmas.single()
            pasaUnaVuelta()
            sinPermiso.poner(810_000)
            assertThat(alarmas.single()).isSameInstanceAs(inexacta)

            ShadowAlarmManager.setCanScheduleExactAlarms(true)
            despertador().poner(840_000)
            quedoLaDeReloj(840_000)
        }
    }

    @Test
    fun `la misma hora no se vuelve a poner, y con más de 5 s de diferencia sí`() {
        for ((sdk, quedo) in listOf(28 to ::quedoLaDeReloj, 29 to ::quedoLaExacta)) enAndroid(sdk) {
            val despertador = despertador()
            despertador.poner(840_000)
            val puesta = alarmas.single()

            // La siguiente vuelta pide la misma hora, con la diferencia de lo que tardó la respuesta.
            pasaUnaVuelta()
            for (diferencia in listOf(0L, 40L, -40L, 5_000L, -5_000L)) {
                despertador.poner(810_000 + diferencia)
                assertWithMessage("Android $sdk, $diferencia ms").that(alarmas.single()).isSameInstanceAs(puesta)
            }

            despertador.poner(815_001)
            quedo(815_001)
            // Contra la última que puso, no contra la primera.
            despertador.poner(810_000)
            quedo(810_000)
        }
    }

    @Test
    fun `si alguien mueve el reloj de la terminal, la siguiente vuelta la corrige`() {
        for (movida in listOf(3_600_000L, -3_600_000L)) {
            val despertador = despertador()
            despertador.poner(840_000)

            pasaUnaVuelta(movida)
            despertador.poner(810_000)

            quedoLaDeReloj(810_000)
        }
    }

    @Test
    fun `al quitarla se olvida, y pedirla para la misma hora la vuelve a poner`() {
        for ((sdk, quedo) in listOf(28 to ::quedoLaDeReloj, 29 to ::quedoLaExacta)) enAndroid(sdk) {
            val despertador = despertador()
            despertador.poner(840_000)
            despertador.poner(null)
            assertThat(alarmas).isEmpty()

            despertador.poner(840_000)

            quedo(840_000)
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
