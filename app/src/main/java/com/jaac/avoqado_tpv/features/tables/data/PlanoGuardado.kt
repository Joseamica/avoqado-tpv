package com.jaac.avoqado_tpv.features.tables.data

import android.content.Context
import android.util.AtomicFile
import androidx.core.util.readText
import androidx.core.util.writeText
import com.google.gson.Gson
import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.FloorElement
import com.jaac.avoqado_tpv.features.tables.domain.model.TableTimeColors
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * hz:9a3fa1e1:D4: el último plano de Mesas que vio esta terminal. Vivía sólo en la pantalla: sin internet, el mesero salía al Inicio y al
 * volver no había ninguna mesa; lo mismo si la app se cerraba. Va en un archivo y no en la base: regresar a una versión con la base más
 * vieja la borra entera, con las ventas que no han subido.
 */
@Singleton
class PlanoGuardado @Inject constructor(@ApplicationContext private val context: Context) {

    /** [mesasPorMesero] = «Sólo el propietario puede modificar sus mesas» ([TablesRepository.TableOwnership.enforced]). */
    data class Plano(
        val venueId: String,
        val mesas: List<DiningTable>,
        val decoracion: List<FloorElement>,
        val mesasPorMesero: Boolean,
        val colores: TableTimeColors?,
        /** La app que lo guardó. La siguiente pudo cambiar lo que trae una mesa, y lo que al archivo le falte Gson lo deja en `null`. */
        val version: Int = BuildConfig.VERSION_CODE,
    )

    private val gson = Gson()
    private val turno = Mutex()
    private var ultimo: Plano? = null
    private val archivo get() = AtomicFile(File(context.filesDir, "plano_de_mesas.json"))

    suspend fun guardar(plano: Plano) {
        turno.withLock {
            if (plano == ultimo) return
            ultimo = plano
            withContext(Dispatchers.IO) {
                runCatching { archivo.writeText(gson.toJson(plano)) }.onFailure { Timber.w(it, "⚠️ [Tables] No se pudo guardar el plano") }
            }
        }
    }

    /** `null` = no hay, es de otro negocio, lo guardó otra versión de la app o no se puede leer. */
    suspend fun leer(venueId: String): Plano? = turno.withLock {
        if (ultimo == null) {
            ultimo = withContext(Dispatchers.IO) { runCatching { gson.fromJson(archivo.readText(), Plano::class.java) }.getOrNull() }
        }
        ultimo?.takeIf { it.venueId == venueId && it.version == BuildConfig.VERSION_CODE }
    }
}
