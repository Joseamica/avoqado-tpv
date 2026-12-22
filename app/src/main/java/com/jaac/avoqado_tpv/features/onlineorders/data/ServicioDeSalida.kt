package com.jaac.avoqado_tpv.features.onlineorders.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import com.jaac.avoqado_tpv.features.onlineorders.presentation.TextosPorPagar
import timber.log.Timber

/**
 * hz:a5bfc2b4:D1: el rato que la terminal dedica a sacar las comandas de una salida. Lo arranca [ReceptorDelDespertador] al sonar la alarma
 * y se quita solo: [SALIDA_MS] después de la última vez que la pregunta no tuvo respuesta o que aquí había un papel por volver a intentar,
 * y nunca más de [TOPE_MS].
 *
 * Es de primer plano porque así Android le deja la red a la app aunque la terminal siga en reposo. Medido en la PAX (Android 12), dormida y
 * con bloqueo de pantalla: la red que presta la alarma dura unos 10 s, y de 6 comandas sólo alcanzaron a confirmarse 3.
 */
class ServicioDeSalida : Service() {

    private val vigia by lazy { vigiaDe(this) }
    private val reloj = Handler(Looper.getMainLooper())
    private var candados = emptyList<PowerManager.WakeLock>()
    private var arranque = 0
    private var fin = 0L
    private var tope = 0L

    /** Cada [INSISTE_MS]: si la última pregunta no tuvo respuesta, otra (el vigía solo esperaría 30 s), y ve si ya toca quitarse. */
    private val insistir = object : Runnable {
        override fun run() {
            val ahora = SystemClock.elapsedRealtime()
            val sinRespuesta = vigia.estado.value.sinConexion
            if (sinRespuesta) {
                Timber.i("⏰ [Folios] Sin respuesta en la hora de la salida: se vuelve a preguntar")
                vigia.sondearYa()
            }
            // Con la app cerrada no: este servicio deja vivo el proceso, pero el vigía se fue con la pantalla y ya nadie pregunta ni imprime.
            if (vigia.corriendo && (sinRespuesta || vigia.hayPapelPendiente)) fin = minOf(ahora + SALIDA_MS, tope)
            // Con su número: si otra salida acaba de pedir arrancar, este final ya no lo quita (hacerlo ahí cerraría la app).
            if (ahora < fin) reloj.postDelayed(this, INSISTE_MS) else stopSelf(arranque)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Lo primero, porque trae la red y Android cierra la app si tarda. Y en cada arranque, para que Android 14 vuelva a contar sus 3
        // minutos. Si no se deja, se pregunta igual.
        try {
            startForeground(AVISO, avisoDeLaSalida(this))
        } catch (e: Exception) {
            Timber.w(e, "⏰ [Folios] El servicio de la salida no se pudo poner en primer plano")
        }
        // Otra salida mientras dura: empieza de nuevo, con un solo bucle.
        reloj.removeCallbacksAndMessages(null)
        arranque = startId
        val ahora = SystemClock.elapsedRealtime()
        fin = ahora + SALIDA_MS
        tope = ahora + TOPE_MS
        reloj.postDelayed(insistir, INSISTE_MS)
        // Una vez por arranque, con el tope de plazo: tomarlos en cada vuelta volvería a prender la pantalla que alguien apagó con el botón.
        val anteriores = candados
        candados = mantenerDespierta(this, TOPE_MS)
        anteriores.forEach(::soltar) // hasta que ya están los nuevos: al revés, la pantalla parpadea
        vigia.sondearYa()
        return START_NOT_STICKY
    }

    /** Android 14 le pone fin a los 3 minutos, y cierra la app si no se quita. Sin número: puede llegar con el de un arranque anterior. */
    override fun onTimeout(startId: Int) = stopSelf()

    override fun onDestroy() {
        reloj.removeCallbacksAndMessages(null)
        candados.forEach(::soltar)
        super.onDestroy()
    }

    private fun soltar(candado: PowerManager.WakeLock) {
        if (candado.isHeld) candado.release()
    }

    private companion object {
        const val INSISTE_MS = 5_000L
        const val TOPE_MS = 30 * 60_000L
        const val AVISO = 1
    }
}

private const val CANAL = "salida"

/** Android lo exige mientras el servicio corre. Lo arman los dos: el receptor, para saber que se puede, y el servicio, para enseñarlo. */
internal fun avisoDeLaSalida(contexto: Context): Notification {
    val canal = NotificationChannel(CANAL, TextosPorPagar.TITULO_AVISO_DE_SALIDA, NotificationManager.IMPORTANCE_LOW)
    canal.setSound(null, null)
    contexto.getSystemService(NotificationManager::class.java).createNotificationChannel(canal)
    return Notification.Builder(contexto, CANAL)
        .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
        .setContentTitle(TextosPorPagar.TITULO_AVISO_DE_SALIDA)
        .setContentText(TextosPorPagar.AVISO_DE_SALIDA)
        .setContentIntent(abreLaApp(contexto))
        .build()
}
