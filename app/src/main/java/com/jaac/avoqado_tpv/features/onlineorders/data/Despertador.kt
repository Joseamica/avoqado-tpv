package com.jaac.avoqado_tpv.features.onlineorders.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import com.jaac.avoqado_tpv.MainActivity
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * hz:a5bfc2b4:D1: la alarma que despierta a esta terminal para la próxima salida. Con la pantalla apagada el sistema duerme al
 * [VigiaDeFolios] (pregunta cada varios minutos) y el papel saldría tarde. Aquí sólo se pone, se cambia y se quita UNA; a qué hora, lo
 * decide el vigía.
 *
 * Es de reloj, como la de un despertador: medido en la N86 (Android 9), su ahorro de batería recorre a la siguiente marca de 5 minutos la
 * alarma exacta de una app que la pone seguido (pedida para las 13:46:45, sonó a las 13:50:00), y la de reloj no la mueve. A cambio,
 * arriba se ve un relojito mientras haya un pedido esperando su salida.
 */
@Singleton
class Despertador internal constructor(private val context: Context, private val reloj: () -> Long) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(context, System::currentTimeMillis)

    /** Para qué hora del reloj de la terminal la puso este objeto; null si no hay ninguna suya. */
    private var puestaPara: Long? = null

    /**
     * Suena dentro de [faltanMs], en lugar de la que hubiera; null la quita. La de reloj queda para una hora del reloj de la terminal: si
     * alguien lo mueve, la siguiente vuelta del vigía la corrige, porque la hora nueva ya no coincide con [puestaPara].
     */
    fun poner(faltanMs: Long?) {
        val alarmas = context.getSystemService(AlarmManager::class.java)
        // Siempre el mismo PendingIntent: poner otra reemplaza a la que había, aunque la haya dejado un proceso anterior.
        val alSonar = PendingIntent.getBroadcast(
            context, 0, Intent(context, ReceptorDelDespertador::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        if (faltanMs == null) {
            puestaPara = null
            alarmas.cancel(alSonar)
            return
        }
        val hora = reloj() + faltanMs
        // El vigía la pide cada 30 s con unos milisegundos de diferencia, y cada cambio de una alarma de reloj se avisa a todo el sistema.
        if (puestaPara?.let { abs(hora - it) <= MISMA_HORA_MS } == true) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmas.canScheduleExactAlarms()) {
            // Sin permiso de alarma exacta la de reloj truena. Ésta también despierta, pero el sistema la puede atrasar.
            alarmas.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + faltanMs, alSonar)
        } else {
            // Con a dónde ir: sin eso, tocar la fecha en la barra del sistema de Android 8.1 la tumba.
            alarmas.setAlarmClock(AlarmManager.AlarmClockInfo(hora, abreLaApp(context)), alSonar)
        }
        puestaPara = hora
    }

    private companion object {
        const val MISMA_HORA_MS = 5_000L
    }
}

/**
 * Sonó la alarma del [Despertador]: arranca [ServicioDeSalida], que es quien pregunta y prende la pantalla. Si Android no lo deja
 * arrancar, se hace aquí sin él y sólo [SALIDA_MS]: con bloqueo de pantalla la red dura unos 10 s y las últimas comandas pueden esperar a
 * que alguien la desbloquee. Con la app cerrada del todo Android revive el proceso sólo para avisar aquí, sin vigía que saque el papel: no se
 * arranca ni se prende nada, y sale cuando alguien abra la app, como hoy.
 */
class ReceptorDelDespertador : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Entrada {
        fun vigia(): VigiaDeFolios
    }

    override fun onReceive(context: Context, intent: Intent) {
        try {
            val vigia = vigiaDe(context)
            Timber.i("⏰ [Folios] Es la hora de una salida (app abierta: %s)", vigia.corriendo)
            if (!vigia.corriendo || arrancaElServicio(context)) return
            // Primero pregunta: si la pantalla no se deja prender, el papel sale igual.
            vigia.sondearYa()
            mantenerDespierta(context, SALIDA_MS)
        } catch (e: Exception) {
            Timber.w(e, "⏰ [Folios] La terminal no se pudo despertar para la salida")
        }
    }

    /** false = no se dejó. Desde Android 12 pasa si la alarma fue la inexacta y la app no está a la vista. */
    private fun arrancaElServicio(context: Context): Boolean = try {
        // La terminal se puede dormir entre que esto termina y que el servicio arranca.
        context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, CANDADO).acquire(LO_QUE_TARDA_MS)
        // Antes de arrancarlo: un servicio que no puede armar su aviso no llega a primer plano, y Android cierra la app.
        avisoDeLaSalida(context)
        checkNotNull(context.startForegroundService(Intent(context, ServicioDeSalida::class.java))) // null: lo negó sin tronar
        true
    } catch (e: Exception) {
        Timber.w(e, "⏰ [Folios] No se pudo arrancar el servicio de la salida")
        false
    }

    private companion object {
        const val LO_QUE_TARDA_MS = 10_000L
    }
}

/**
 * Cuánto se queda despierta la terminal en cada salida: lo que tardan en llegar los pedidos y salir sus comandas, con respuesta. Alcanza
 * para la que apartó otra terminal sin papel: el SERVIDOR la esconde 90 s ([VigiaDeFolios.RECLAMO_DEL_SERVIDOR_MS]), ésta la ve en su
 * siguiente vuelta, a los 30 s o menos (los manda el SERVIDOR en `pollSeconds` mientras haya pedidos por entregar), y quedan 45 para
 * imprimirla. No llega a 3 minutos: ahí Android 14 le pone fin al servicio.
 */
internal const val SALIDA_MS = 165_000L

private const val CANDADO = "avoqado:salida"

internal fun vigiaDe(contexto: Context): VigiaDeFolios =
    EntryPointAccessors.fromApplication(contexto.applicationContext, ReceptorDelDespertador.Entrada::class.java).vigia()

/**
 * Prende la pantalla y deja despierta la CPU, [ms] cada una; el candado que no se deja no viene en la lista. Los dos: si alguien apaga la
 * pantalla con el botón, el de ella ya no detiene a la CPU y las comandas que faltan se quedan a medias.
 */
@Suppress("DEPRECATION") // La alternativa (FLAG_KEEP_SCREEN_ON) la pide una pantalla de la app ya a la vista, y aquí está apagada.
internal fun mantenerDespierta(contexto: Context, ms: Long): List<PowerManager.WakeLock> =
    listOf(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, PowerManager.PARTIAL_WAKE_LOCK).mapNotNull { tipo ->
        try {
            contexto.getSystemService(PowerManager::class.java).newWakeLock(tipo, CANDADO).apply { acquire(ms) }
        } catch (e: Exception) {
            Timber.w(e, "⏰ [Folios] No se pudo mantener despierta la terminal (candado %d)", tipo)
            null
        }
    }

/** Abre la app igual que su ícono: si ya estaba abierta, `MainActivity` regresa a la que hay en vez de apilar otra. */
internal fun abreLaApp(contexto: Context): PendingIntent = PendingIntent.getActivity(
    contexto, 0, Intent.makeMainActivity(ComponentName(contexto, MainActivity::class.java)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    PendingIntent.FLAG_IMMUTABLE,
)
