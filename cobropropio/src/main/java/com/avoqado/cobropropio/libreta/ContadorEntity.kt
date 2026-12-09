package com.avoqado.cobropropio.libreta

import androidx.room.Entity
import androidx.room.PrimaryKey

/** El contador DUKPT por base canónica: `siguiente` es el próximo que se puede usar. Nunca baja. v4: público (`Libreta.sobre`). */
@Entity(tableName = "contadores")
public data class ContadorEntity(
    @PrimaryKey val ksnBaseHex: String,
    val siguiente: Long,
)
