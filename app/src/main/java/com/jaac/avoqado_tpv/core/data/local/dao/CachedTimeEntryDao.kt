package com.jaac.avoqado_tpv.core.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.jaac.avoqado_tpv.core.data.local.entities.CachedTimeEntryEntity
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntry
import kotlinx.coroutines.CancellationException
import timber.log.Timber
import java.io.IOException

/** El checador guardado: una fila por negocio y persona (ver [CachedTimeEntryEntity]). */
@Dao
interface CachedTimeEntryDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun guardar(e: CachedTimeEntryEntity)

    @Query("SELECT * FROM cached_time_entry WHERE venue_id = :venueId AND staff_id = :staffId")
    suspend fun leer(venueId: String, staffId: String): CachedTimeEntryEntity?

    @Query("DELETE FROM cached_time_entry WHERE venue_id = :venueId AND staff_id = :staffId")
    suspend fun borrar(venueId: String, staffId: String)
}

/**
 * Lo que contestó el SERVIDOR (null = sin entrada abierta), para que Inicio y el aviso de pedidos pagados lo usen si se quedan sin red.
 * Lo escriben ellos dos, al leer, y el checador, al registrar: si no, tras una salida buena Inicio volvía a decir «TRABAJANDO». Un fallo
 * del guardado nunca tumba lo demás.
 */
suspend fun CachedTimeEntryDao.recordar(venueId: String, staffId: String, entry: TimeEntry?) {
    try {
        if (entry == null) return borrar(venueId, staffId)
        guardar(
            CachedTimeEntryEntity(
                venueId = venueId,
                staffId = staffId,
                entryId = entry.id,
                status = entry.status.name,
                clockInTime = entry.clockInTime.toString(),
                cachedAt = System.currentTimeMillis(),
            )
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [Attendance] No se pudo guardar la entrada para sin red")
    }
}

/**
 * No se supo si tiene entrada: vale la última que confirmó este aparato. Sin respuesta del SERVIDOR, o un 500 suyo; un 4xx sí es una
 * respuesta. Lo usan Inicio y el aviso de pedidos pagados, para que digan lo mismo.
 */
val Throwable?.dejaSinSaberLaAsistencia: Boolean
    get() = this is IOException || (this as? ApiException)?.servidorNoContesto == true || (this as? ApiException.HttpError)?.code == 500
