package com.jaac.avoqado_tpv.features.cobropropio

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** Quién usa el lector de tarjetas de la PAX en este proceso: el SDK de Blumon de siempre o el motor propio. */
enum class DuenoDelLector { SDK, MOTOR }

/**
 * Dirección B (v4, Task 7 punto 6): el dueño del lector se decide UNA vez por proceso, con la marca que dejó el proceso
 * anterior, porque la caché del `/config` nace vacía. La marca la escribe [MotorDelProceso] (`armarYAnotar`), para el SIGUIENTE
 * arranque: `MOTOR` sólo si el motor ya se armó en este. El borrado de fábrica la regresa a `SDK`.
 */
@Singleton
class LectorDelProceso @Inject constructor(@ApplicationContext private val context: Context) {

    private val marca get() = context.getSharedPreferences(ARCHIVO, Context.MODE_PRIVATE)

    /** `MOTOR` sólo con esa marca; sin marca, vacía, ilegible o con un error, `SDK`. No cambia en todo el proceso. */
    val dueno: DuenoDelLector by lazy {
        val leida = runCatching { marca.getString(LLAVE, null) }.getOrNull()
        (if (leida == DuenoDelLector.MOTOR.name) DuenoDelLector.MOTOR else DuenoDelLector.SDK)
            .also { Timber.i("🔐 [Lector] dueño del proceso: %s", it) }
    }

    /**
     * La marca del SIGUIENTE arranque. Lee [dueno] antes, así esta escritura nunca cambia el dueño de este proceso. Con
     * `commit()`, nunca `apply()`: regresa si quedó en disco (un `false` ya cambió la memoria de las preferencias).
     */
    fun anotarParaElSiguiente(d: DuenoDelLector): Boolean {
        dueno
        return marca.edit().putString(LLAVE, d.name).commit()
    }

    private companion object {
        const val ARCHIVO = "lector_del_proceso"
        const val LLAVE = "dueno"
    }
}
