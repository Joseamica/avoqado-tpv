package com.jaac.avoqado_tpv.features.cobropropio

import androidx.room.Dao
import com.avoqado.cobropropio.libreta.LibretaDao

/**
 * La libreta del motor dentro de la base de la APP (`AvoqadoDatabase.libretaDao`, v48). Es un sub-DAO a propósito: si la base
 * regresara `LibretaDao` directo, el KSP de `:app` generaría un segundo `com.avoqado.cobropropio.libreta.LibretaDao_Impl` que
 * choca con el de `:cobropropio`. No agrega nada: las filas de `intentos` sólo las escribe el motor (`Libreta.sobre`).
 */
@Dao
interface LibretaDaoDeLaApp : LibretaDao
