package com.jaac.avoqado_tpv.features.onlineorders.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import com.jaac.avoqado_tpv.features.onlineorders.presentation.TextosPorPagar
import timber.log.Timber

/**
 * hz:a5bfc2b4:D1: los dos minutos ([SALIDA_MS]) que la terminal dedica a sacar las comandas de una salida. Lo arranca
 * [ReceptorDelDespertador] al sonar la alarma y se quita solo.
 *
 * Es de primer plano porque así Android le deja la red a la app aunque la terminal siga en reposo. Medido en la PAX (Android 12), dormida y
 * con bloqueo de pantalla: la red que presta la alarma dura unos 10 s, y de 6 comandas sólo alcanzaron a confirmarse 3.
 */
class ServicioDeSalida : Service() {

    private val vigia by lazy { vigiaDe(this) }
    private val reloj = Handler(Looper.getMainLooper())
    private var candado: PowerManager.WakeLock? = null

    /** Si la última pregunta no tuvo respuesta, otra cada [INSISTE_MS]: el vigía solo esperaría 30 s. */
    private val insistir = object : Runnable {
        override fun run() {
            if (vigia.estado.value.sinConexion) {
                Timber.i("⏰ [Folios] Sin respuesta en la hora de la salida: se vuelve a preguntar")
                vigia.sondearYa()
            }
            reloj.postDelayed(this, INSISTE_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Lo primero, y en cada arranque: es lo que trae la red, y Android cierra la app si tarda. Si no se deja, se pregunta igual.
        try {
            startForeground(AVISO, aviso())
        } catch (e: Exception) {
            Timber.w(e, "⏰ [Folios] El servicio de la salida no se pudo poner en primer plano")
        }
        // Otra salida mientras dura: empiezan otros dos minutos, con un solo bucle y un solo candado.
        reloj.removeCallbacksAndMessages(null)
        // Con su número: si otra salida acaba de pedir arrancar, este final ya no lo quita (hacerlo ahí cerraría la app).
        reloj.postDelayed({ stopSelf(startId) }, SALIDA_MS)
        reloj.postDelayed(insistir, INSISTE_MS)
        val anterior = candado
        candado = mantenerDespierta(this)
        soltar(anterior) // hasta que ya está el nuevo: al revés, la pantalla parpadea
        vigia.sondearYa()
        return START_NOT_STICKY
    }

    /** Android 14 le pone fin a los 3 minutos, y cierra la app si no se quita. Sin número: puede llegar con el de un arranque anterior. */
    override fun onTimeout(startId: Int) = stopSelf()

    override fun onDestroy() {
        reloj.removeCallbacksAndMessages(null)
        soltar(candado)
        super.onDestroy()
    }

    private fun soltar(candado: PowerManager.WakeLock?) {
        if (candado?.isHeld == true) candado.release()
    }

    /** Android lo exige mientras el servicio corre. */
    private fun aviso(): Notification {
        val canal = NotificationChannel(CANAL, TextosPorPagar.TITULO_IMPRIMIENDO_SALIDA, NotificationManager.IMPORTANCE_LOW)
        canal.setSound(null, null)
        getSystemService(NotificationManager::class.java).createNotificationChannel(canal)
        return Notification.Builder(this, CANAL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(TextosPorPagar.TITULO_IMPRIMIENDO_SALIDA)
            .setContentText(TextosPorPagar.IMPRIMIENDO_SALIDA)
            .setContentIntent(abreLaApp(this))
            .build()
    }

    private companion object {
        const val INSISTE_MS = 5_000L
        const val AVISO = 1
        const val CANAL = "salida"
    }
}
