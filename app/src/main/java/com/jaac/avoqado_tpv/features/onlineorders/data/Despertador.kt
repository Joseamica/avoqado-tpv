package com.jaac.avoqado_tpv.features.onlineorders.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * hz:a5bfc2b4:D1: la alarma que despierta a esta terminal para la próxima salida. Con la pantalla apagada el sistema duerme al
 * [VigiaDeFolios] (pregunta cada varios minutos) y el papel saldría tarde. Aquí sólo se pone, se cambia y se quita UNA; a qué hora, lo
 * decide el vigía.
 */
@Singleton
class Despertador @Inject constructor(@ApplicationContext private val context: Context) {

    /** Suena dentro de [faltanMs], en lugar de la que hubiera; null la quita. Cuenta tiempo, no la hora: mover el reloj no la afecta. */
    fun poner(faltanMs: Long?) {
        val alarmas = context.getSystemService(AlarmManager::class.java)
        // Siempre el mismo PendingIntent: poner otra reemplaza a la que había, aunque la haya dejado un proceso anterior.
        val alSonar = PendingIntent.getBroadcast(
            context, 0, Intent(context, ReceptorDelDespertador::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        if (faltanMs == null) {
            alarmas.cancel(alSonar)
            return
        }
        val cuando = SystemClock.elapsedRealtime() + faltanMs
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmas.canScheduleExactAlarms()) {
            alarmas.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, cuando, alSonar)
        } else {
            // Sin permiso de alarma exacta también despierta, pero el sistema la puede atrasar.
            alarmas.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, cuando, alSonar)
        }
    }
}

/**
 * Sonó la alarma del [Despertador]: el vigía pregunta ya y la terminal se queda despierta [DESPIERTA_MS], por si hay que volver a
 * preguntar. La primera pregunta es la que cuenta: desde Android 10, dormida y con bloqueo de pantalla, la terminal sólo recibe red unos
 * 10 s al sonar; por eso suena [VigiaDeFolios.MARGEN_MS] después de la hora, con el pedido ya suelto. Con la app cerrada del todo Android
 * revive el proceso sólo para avisar aquí, sin vigía que saque el papel: no se prende nada y sale cuando alguien abra la app, como hoy.
 */
class ReceptorDelDespertador : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entrada {
        fun vigia(): VigiaDeFolios
    }

    override fun onReceive(context: Context, intent: Intent) {
        try {
            val vigia = EntryPointAccessors.fromApplication(context.applicationContext, Entrada::class.java).vigia()
            Timber.i("⏰ [Folios] Es la hora de una salida (app abierta: %s)", vigia.corriendo)
            if (!vigia.corriendo) return
            // Primero pregunta: si la pantalla no se deja prender, el papel sale igual.
            vigia.sondearYa()
            mantenerDespierta(context.getSystemService(PowerManager::class.java))
        } catch (e: Exception) {
            Timber.w(e, "⏰ [Folios] La terminal no se pudo despertar para la salida")
        }
    }

    /**
     * Con la pantalla prendida, que es lo que despierta también al WiFi (desde Android 10, con bloqueo de pantalla, sólo cuando alguien
     * la desbloquea); si no se puede, al menos la CPU. Se suelta sola.
     */
    @Suppress("DEPRECATION") // La alternativa (FLAG_KEEP_SCREEN_ON) la pide una pantalla de la app ya a la vista, y aquí está apagada.
    private fun mantenerDespierta(energia: PowerManager) {
        fun tomar(tipo: Int) = energia.newWakeLock(tipo, "avoqado:salida").acquire(DESPIERTA_MS)
        try {
            tomar(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP)
        } catch (e: Exception) {
            Timber.w(e, "⏰ [Folios] No se pudo prender la pantalla")
            tomar(PowerManager.PARTIAL_WAKE_LOCK)
        }
    }

    private companion object {
        const val DESPIERTA_MS = 2 * 60_000L
    }
}
