package com.jaac.avoqado_tpv.features.onlineorders.data

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.MainActivity
import com.jaac.avoqado_tpv.features.onlineorders.domain.EstadoDeFolios
import dagger.hilt.internal.GeneratedComponent
import dagger.hilt.internal.GeneratedComponentManager
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowContextWrapper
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

    /** Le da el vigía al receptor y al servicio, como la app con Hilt. */
    class AppConVigia : Application(), GeneratedComponentManager<Any> {
        /** Lo que el vigía sabe de su última pregunta. */
        val sabe = MutableStateFlow(EstadoDeFolios())
        val elVigia = mockk<VigiaDeFolios>(relaxed = true) {
            every { estado } returns sabe
            every { corriendo } returns true
        }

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

    /** La única puesta es de reloj, suena dentro de [faltan] y tocarla en la barra del sistema abre la app. */
    private fun quedoLaDeReloj(faltan: Long) {
        val alarma = alarmas.single()
        assertThat(alarma.alarmClockInfo?.triggerTime).isEqualTo(reloj + faltan)
        assertThat(alarma.type).isEqualTo(AlarmManager.RTC_WAKEUP)
        abreLaAppComoSuIcono(alarma.alarmClockInfo?.showIntent)
    }

    /** Igual que su ícono: es lo que `MainActivity` reconoce para no quedarse apilada dos veces. */
    private fun abreLaAppComoSuIcono(alTocar: PendingIntent?) {
        assertThat(alTocar).isNotNull()
        assertThat(shadowOf(alTocar).isActivity).isTrue()
        assertThat(shadowOf(alTocar).isImmutable).isTrue()
        val abre = shadowOf(alTocar).savedIntent
        assertThat(abre.component).isEqualTo(ComponentName(app, MainActivity::class.java))
        assertThat(abre.action).isEqualTo(Intent.ACTION_MAIN)
        assertThat(abre.categories).containsExactly(Intent.CATEGORY_LAUNCHER)
        assertThat(abre.flags).isEqualTo(Intent.FLAG_ACTIVITY_NEW_TASK)
        assertThat(abre.`package`).isNull()
    }

    /** La única puesta es la inexacta y suena dentro de [faltan]. */
    private fun quedoLaInexacta(faltan: Long) {
        val alarma = alarmas.single()
        assertThat(alarma.alarmClockInfo).isNull()
        assertThat(alarma.windowLengthMs).isEqualTo(ShadowAlarmManager.WINDOW_HEURISTIC)
        assertThat(alarma.triggerAtMs).isEqualTo(SystemClock.elapsedRealtime() + faltan)
        assertThat(alarma.type).isEqualTo(AlarmManager.ELAPSED_REALTIME_WAKEUP)
        assertThat(alarma.isAllowWhileIdle).isTrue()
    }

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
    @Config(sdk = [34])
    fun `es de reloj de Android 8_1 a 14`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        for (sdk in 27..34) enAndroid(sdk) {
            despertador().poner(840_000L + sdk)
            quedoLaDeReloj(840_000L + sdk)
        }
    }

    @Test
    @Config(sdk = [34])
    fun `sin permiso de alarma exacta, que se pide desde Android 12, es la inexacta y no truena`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        for (sdk in 31..34) enAndroid(sdk) {
            val despertador = despertador()
            despertador.poner(840_000)
            quedoLaInexacta(840_000)
            // Ésta tampoco se vuelve a poner para la misma hora.
            val puesta = alarmas.single()
            pasaUnaVuelta()
            despertador.poner(810_000)
            assertThat(alarmas.single()).isSameInstanceAs(puesta)
        }
    }

    @Test
    fun `la misma hora no se vuelve a poner, y con más de 5 s de diferencia sí`() {
        val despertador = despertador()
        despertador.poner(840_000)
        val puesta = alarmas.single()

        // La siguiente vuelta pide la misma hora, con la diferencia de lo que tardó la respuesta.
        pasaUnaVuelta()
        for (diferencia in listOf(0L, 40L, -40L, 5_000L, -5_000L)) {
            despertador.poner(810_000 + diferencia)
            assertWithMessage("$diferencia ms").that(alarmas.single()).isSameInstanceAs(puesta)
        }

        despertador.poner(815_001)
        quedoLaDeReloj(815_001)
        // Contra la última que puso, no contra la primera.
        despertador.poner(810_000)
        quedoLaDeReloj(810_000)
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
        val despertador = despertador()
        despertador.poner(840_000)
        despertador.poner(null)
        assertThat(alarmas).isEmpty()

        despertador.poner(840_000)

        quedoLaDeReloj(840_000)
    }

    /** El de Robolectric, que además apunta qué candados le piden y cuáles dio, y puede negarlos. */
    @Implements(PowerManager::class)
    class EnergiaQueApunta : ShadowPowerManager() {
        val pedidos = mutableListOf<Int>()
        val tomados = mutableListOf<PowerManager.WakeLock>()
        var niega: (Int) -> Boolean = { false }

        @Implementation
        override fun newWakeLock(flags: Int, tag: String): PowerManager.WakeLock {
            pedidos += flags
            if (niega(flags)) throw SecurityException("no se deja")
            return super.newWakeLock(flags, tag).also { tomados += it }
        }
    }

    private val energia = Shadow.extract<EnergiaQueApunta>(app.getSystemService(PowerManager::class.java))
    private val pantalla = PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP
    private val cpu = PowerManager.PARTIAL_WAKE_LOCK

    /** Lo que el receptor le pidió arrancar a Android, y lo que Android contesta: null o tronar es que no lo dejó. */
    private val arranques = mutableListOf<Intent>()
    private var contesta: () -> ComponentName? = { ComponentName(app, ServicioDeSalida::class.java) }

    private fun suena(conLaAppAbierta: Boolean = true) {
        every { app.elVigia.corriendo } returns conLaAppAbierta
        val terminal = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName? {
                arranques += service
                return contesta()
            }
        }
        ReceptorDelDespertador().onReceive(terminal, Intent())
    }

    /** Pasa el tiempo y corre lo que estaba programado para ese rato. */
    private fun pasan(segundos: Double) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis((segundos * 1000).toLong()))

    private fun preguntas(cuantas: Int) = verify(exactly = cuantas) { app.elVigia.sondearYa() }

    /** Lo que se queda despierta en cada salida, en segundos. */
    private val suTiempo = SALIDA_MS / 1_000.0

    @Test
    fun `su tiempo alcanza para la comanda que apartó otra terminal sin papel, y no llega al fin que pone Android 14`() {
        // El SERVIDOR la esconde lo que dura el apartado y manda la siguiente vuelta a los 30 s (`pollSeconds`); luego hay que imprimirla.
        val vuelta = 30_000L
        val imprimirla = 30_000L
        assertThat(SALIDA_MS).isAtLeast(VigiaDeFolios.RECLAMO_DEL_SERVIDOR_MS + vuelta + imprimirla)
        assertThat(SALIDA_MS).isLessThan(3 * 60_000L)
    }

    /** El respaldo del receptor: los dos últimos candados, la pantalla y la CPU. */
    private fun seQuedaDespiertaSuTiempoNoMas() {
        val candados = energia.tomados.takeLast(2)
        pasan(suTiempo - 1)
        assertThat(candados.map { it.isHeld }).containsExactly(true, true)
        pasan(2.0)
        assertThat(candados.map { it.isHeld }).containsExactly(false, false)
    }

    @Test
    fun `al sonar arranca el servicio, con la CPU despierta mientras llega`() {
        contesta = {
            assertThat(energia.pedidos).containsExactly(cpu)
            assertThat(energia.tomados.single().isHeld).isTrue()
            ComponentName(app, ServicioDeSalida::class.java)
        }

        suena()

        assertThat(arranques.single().component).isEqualTo(ComponentName(app, ServicioDeSalida::class.java))
        // Preguntar y quedarse despierta le toca al servicio, ya en primer plano.
        preguntas(0)
        assertThat(energia.pedidos).containsExactly(cpu)
        pasan(11.0)
        assertThat(energia.tomados.single().isHeld).isFalse()
    }

    @Test
    fun `si Android no deja arrancar el servicio, pregunta y prende la pantalla su tiempo`() {
        for (niega in listOf<() -> ComponentName?>({ throw IllegalStateException("desde el fondo no") }, { null })) {
            contesta = niega
            energia.pedidos.clear()
            energia.tomados.clear()
            clearMocks(app.elVigia, answers = false)

            suena()

            preguntas(1)
            assertThat(energia.pedidos).containsExactly(cpu, pantalla, cpu).inOrder()
            seQuedaDespiertaSuTiempoNoMas()
        }
    }

    @Test
    fun `si el aviso no se puede armar no arranca el servicio, pregunta y prende la pantalla su tiempo`() {
        // Arrancado sin aviso, nunca llamaría a startForeground y Android cerraría la app.
        shadowOf(app).removeSystemService(Context.NOTIFICATION_SERVICE)

        suena()

        assertThat(arranques).isEmpty()
        preguntas(1)
        assertThat(energia.pedidos).containsExactly(cpu, pantalla, cpu).inOrder()
        seQuedaDespiertaSuTiempoNoMas()
    }

    @Test
    fun `con la app cerrada no arranca nada, no prende la pantalla ni pregunta`() {
        suena(conLaAppAbierta = false)

        assertThat(arranques).isEmpty()
        preguntas(0)
        assertThat(energia.pedidos).isEmpty()
    }

    private val controlDelServicio by lazy { Robolectric.buildService(ServicioDeSalida::class.java).create() }
    private val servicio get() = controlDelServicio.get()

    private fun arranca(vez: Int = 1): Int = servicio.onStartCommand(Intent(), 0, vez)

    private fun sinRespuesta(si: Boolean) {
        app.sabe.value = EstadoDeFolios(sinConexion = si)
    }

    /** Si aquí falló un papel y espera su siguiente intento. */
    private fun papelPendiente(si: Boolean) = every { app.elVigia.hayPapelPendiente } returns si

    private fun sigueConLaPantallaYLaCpu() {
        assertThat(shadowOf(servicio).isStoppedBySelf).isFalse()
        assertThat(energia.tomados.takeLast(2).map { it.isHeld }).containsExactly(true, true)
    }

    /** Dura [segundos] más, ni uno menos, con los candados que tomó al arrancar; al quitarse los suelta. */
    private fun seQuitaEn(segundos: Double, vez: Int = 1) {
        pasan(segundos - 1)
        sigueConLaPantallaYLaCpu()
        pasan(1.0)
        assertThat(shadowOf(servicio).isStoppedBySelf).isTrue()
        assertThat(shadowOf(servicio).stopSelfId).isEqualTo(vez)
        // Una sola vez por arranque: volver a tomar el de la pantalla la prendería después de que alguien la apagó con el botón.
        assertThat(energia.tomados.map { shadowOf(it).timesHeld }).isEqualTo(List(2 * vez) { 1 })
        controlDelServicio.destroy()
        assertThat(energia.tomados.none { it.isHeld }).isTrue()
    }

    @Test
    fun `entra en primer plano, se queda despierta y entonces pregunta, una vez`() {
        val orden = mutableListOf<String>()
        fun anota(que: String) {
            orden += if (shadowOf(servicio).lastForegroundNotification == null) "$que sin primer plano" else que
        }
        energia.niega = { anota(if (it == pantalla) "pantalla" else "CPU"); false }
        every { app.elVigia.sondearYa() } answers { anota("pregunta") }

        assertThat(arranca()).isEqualTo(Service.START_NOT_STICKY)

        assertThat(orden).containsExactly("pantalla", "CPU", "pregunta").inOrder()
        assertThat(energia.pedidos).containsExactly(pantalla, cpu).inOrder()
    }

    /** Un Android que recibe el `startForeground` del servicio y lo niega. */
    @Implements(Service::class)
    class PrimerPlanoNegado : ShadowContextWrapper() {
        var negados = 0

        @Implementation
        fun startForeground(id: Int, aviso: Notification) {
            negados++
            throw IllegalStateException("desde el fondo no")
        }
    }

    private fun niegaElPrimerPlano() = assertThat(Shadow.extract<PrimerPlanoNegado>(servicio).negados).isEqualTo(1)

    @Test
    @Config(shadows = [PrimerPlanoNegado::class])
    fun `si no se puede poner en primer plano pregunta y se queda despierta igual`() {
        arranca()

        niegaElPrimerPlano()
        preguntas(1)
        assertThat(energia.tomados.map { it.isHeld }).containsExactly(true, true)
    }

    @Test
    @Config(shadows = [PrimerPlanoNegado::class])
    fun `si no se deja nada, el receptor y el servicio preguntan igual y no truenan`() {
        energia.niega = { true }

        suena()
        preguntas(1)

        arranca()
        niegaElPrimerPlano()
        preguntas(2)
    }

    @Test
    fun `si un candado no se deja, toma el otro`() {
        for ((vez, negado) in listOf(pantalla, cpu).withIndex()) {
            energia.niega = { it == negado }

            arranca(vez + 1)

            preguntas(vez + 1)
            assertThat(energia.tomados).hasSize(vez + 1)
            assertThat(energia.tomados.last().isHeld).isTrue()
        }
    }

    @Test
    fun `sin respuesta vuelve a preguntar a los 5 s, y con respuesta ya no`() {
        sinRespuesta(true)
        arranca()

        pasan(4.9)
        preguntas(1)
        pasan(0.2)
        preguntas(2)
        pasan(5.0)
        preguntas(3)

        sinRespuesta(false)
        pasan(30.0)
        preguntas(3)

        // Se volvió a caer a media impresión.
        sinRespuesta(true)
        pasan(5.0)
        preguntas(4)
    }

    @Test
    fun `con respuesta y sin papeles pendientes se quita al cumplir su tiempo`() {
        arranca()

        seQuitaEn(suTiempo)
    }

    @Test
    fun `sin respuesta sigue vivo, y cuando vuelve su tiempo empieza de nuevo`() {
        sinRespuesta(true)
        arranca()
        pasan(suTiempo + 1)
        sigueConLaPantallaYLaCpu()

        pasan(599 - suTiempo) // vuelve en el minuto 10
        sinRespuesta(false)

        seQuitaEn(suTiempo)
    }

    @Test
    fun `si la respuesta vuelve casi al final, las comandas tienen su tiempo completo`() {
        sinRespuesta(true)
        arranca()
        pasan(suTiempo - 5)
        sinRespuesta(false)

        seQuitaEn(suTiempo)
    }

    @Test
    fun `si la respuesta no vuelve nunca se rinde a la media hora`() {
        sinRespuesta(true)
        arranca()

        seQuitaEn(1_800.0)
    }

    @Test
    fun `si falla un papel sigue vivo, y cuando ya no descansa ninguno su tiempo empieza de nuevo`() {
        arranca()
        pasan(3.0)
        papelPendiente(true)
        pasan(suTiempo - 2)
        // Con la pantalla prendida: ahí dice que no salió.
        sigueConLaPantallaYLaCpu()

        pasan(179 - suTiempo) // a los 3 minutos
        papelPendiente(false)

        seQuitaEn(suTiempo)
        // Al papel lo vuelve a intentar el vigía en su vuelta: preguntar cada 5 s no lo adelanta.
        preguntas(1)
    }

    @Test
    fun `si el papel no se arregla nunca se rinde a la media hora`() {
        papelPendiente(true)
        arranca()

        seQuitaEn(1_800.0)
        preguntas(1)
    }

    @Test
    fun `si cierran la app ya nadie pregunta ni imprime, y se quita al cumplir su tiempo`() {
        sinRespuesta(true)
        papelPendiente(true)
        arranca()
        // El vigía se va con la pantalla, y lo último que supo se queda.
        every { app.elVigia.corriendo } returns false

        seQuitaEn(suTiempo)
    }

    @Test
    fun `al quitarse suelta los candados y deja de preguntar`() {
        sinRespuesta(true)
        arranca()

        controlDelServicio.destroy()

        assertThat(energia.tomados.map { it.isHeld }).containsExactly(false, false)
        pasan(30.0)
        preguntas(1)
    }

    @Test
    fun `otra salida mientras dura no lo duplica`() {
        arranca(vez = 1)
        val primeros = energia.tomados.toList()
        val primerAviso = shadowOf(servicio).lastForegroundNotification
        pasan(110.0)
        clearMocks(app.elVigia, answers = false)
        sinRespuesta(true)
        // Los de la primera se sueltan cuando ya están tomados los otros: al revés, la pantalla parpadea.
        energia.niega = { assertThat(primeros.map { it.isHeld }).containsExactly(true, true); false }

        arranca(vez = 2)

        // Otra vez en primer plano: así Android 14 vuelve a contar sus 3 minutos, y si la primera vez no se dejó, sin esto cerraría la app.
        assertThat(primerAviso).isNotNull()
        assertThat(shadowOf(servicio).lastForegroundNotification).isNotSameInstanceAs(primerAviso)
        assertThat(primeros.map { it.isHeld }).containsExactly(false, false)
        // Pregunta al empezar y sigue UN solo bucle: a los 5 y a los 10 s.
        pasan(10.5)
        preguntas(3)
    }

    @Test
    fun `otra salida mientras dura tiene su tiempo completo`() {
        arranca(vez = 1)
        pasan(110.0)

        arranca(vez = 2)

        seQuitaEn(suTiempo, vez = 2)
    }

    @Test
    fun `otra salida a la mitad empieza de nuevo, también la media hora`() {
        sinRespuesta(true)
        arranca(vez = 1)
        pasan(1_200.0)

        arranca(vez = 2)

        seQuitaEn(1_800.0, vez = 2)
    }

    @Test
    fun `si Android le pone fin antes, se quita aunque hable de un arranque anterior`() {
        arranca(vez = 1)
        arranca(vez = 2)

        servicio.onTimeout(1)

        assertThat(shadowOf(servicio).isStoppedBySelf).isTrue()
        // Sin número: con el 1, Android no lo quitaría.
        assertThat(shadowOf(servicio).stopSelfId).isEqualTo(0)
    }

    @Test
    fun `el aviso dice qué hace, no suena ni vibra, y tocarlo abre la app`() {
        arranca()

        val aviso = shadowOf(servicio).lastForegroundNotification
        assertThat(aviso.extras.getCharSequence(Notification.EXTRA_TITLE)).isEqualTo("Pedidos de la salida")
        assertThat(aviso.extras.getCharSequence(Notification.EXTRA_TEXT)).isEqualTo("Al pendiente de sus comandas.")
        assertThat(aviso.smallIcon).isNotNull()
        abreLaAppComoSuIcono(aviso.contentIntent)
        val canal = app.getSystemService(NotificationManager::class.java).getNotificationChannel(aviso.channelId)
        assertThat(canal.importance).isEqualTo(NotificationManager.IMPORTANCE_LOW)
        assertThat(canal.sound).isNull()
        assertThat(canal.shouldVibrate()).isFalse()
    }

    @Test
    fun `el manifiesto trae el receptor y el servicio, cerrados a otras apps, y los permisos para despertar`() {
        val manifiesto = File("src/main/AndroidManifest.xml").readText()

        for (permiso in listOf("WAKE_LOCK", "SCHEDULE_EXACT_ALARM", "USE_EXACT_ALARM", "TURN_SCREEN_ON", "FOREGROUND_SERVICE")) {
            assertThat(manifiesto).contains("""<uses-permission android:name="android.permission.$permiso"""")
        }
        fun cerrado(etiqueta: String, clase: Class<*>): String {
            val nombre = Regex.escape(clase.name.removePrefix("com.jaac.avoqado_tpv"))
            return """<$etiqueta\s+android:name="$nombre"\s+android:exported="false""""
        }
        assertThat(manifiesto).containsMatch(cerrado("receiver", ReceptorDelDespertador::class.java))
        assertThat(manifiesto).containsMatch(cerrado("service", ServicioDeSalida::class.java) + """\s+android:foregroundServiceType="shortService"""")
    }
}
