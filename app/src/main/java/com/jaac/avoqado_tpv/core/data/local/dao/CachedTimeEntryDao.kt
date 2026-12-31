package com.jaac.avoqado_tpv.core.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.jaac.avoqado_tpv.core.data.local.entities.CachedTimeEntryEntity
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import java.io.IOException

/** El checador guardado: una fila por negocio y persona (ver [CachedTimeEntryEntity]). Sólo la escribe `ColaDeChecadas`. */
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
 * No se supo si tiene entrada: vale la última que confirmó este aparato. Sin respuesta del SERVIDOR, o un 500 suyo; un 4xx sí es una
 * respuesta. Lo decide `ColaDeChecadas.asistencia`, para que Inicio y el aviso de pedidos pagados digan lo mismo.
 */
val Throwable?.dejaSinSaberLaAsistencia: Boolean
    get() = this is IOException || (this as? ApiException)?.servidorNoContesto == true || (this as? ApiException.HttpError)?.code == 500
