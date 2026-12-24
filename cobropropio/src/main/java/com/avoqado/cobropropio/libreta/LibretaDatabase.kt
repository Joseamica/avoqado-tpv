package com.avoqado.cobropropio.libreta

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File

/**
 * La libreta del cobro propio: base APARTE (dinero), como `AuthAttemptDatabase` en la app. Esquema exportado a
 * `cobropropio/schemas/`; todo cambio de forma llega con una migración explícita, nunca destructiva.
 * Journal `TRUNCATE` y `synchronous=FULL`: lo que regresa de una transacción ya está en el disco (r3 R3-05).
 */
@Database(entities = [IntentoEntity::class, ContadorEntity::class], version = 5, exportSchema = true)
internal abstract class LibretaDatabase : RoomDatabase() {

    abstract fun dao(): LibretaDao

    internal companion object {
        /**
         * v1 → v2 (DP1): las 13 columnas del folio, un `ALTER` por columna. Sólo agrega; ninguna fila cambia. Las dos NOT NULL
         * nacen con su valor por omisión. La v1 vive en la PAX del laboratorio (`cobro_propio.db`). Arreglo r4: más la del recibo
         * del registro, aquí mismo: la v2 nació en esta rama y nunca salió a un aparato.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (columna in listOf(
                    "`shiftMembership` TEXT", "`localShiftSessionId` TEXT", "`cashDrawerSessionId` TEXT", "`serverShiftId` TEXT",
                    "`contextoJson` TEXT", "`creadoEnParedMs` INTEGER", "`registro` TEXT", "`registroIntentos` INTEGER NOT NULL DEFAULT 0",
                    "`registroArriendoHastaMs` INTEGER", "`reversoSalio` INTEGER NOT NULL DEFAULT 0", "`lectorCierre` TEXT",
                    "`servidorEvidencia` TEXT", "`servidorPagoId` TEXT", "`registroRecibo` TEXT",
                )) db.execSQL("ALTER TABLE `intentos` ADD COLUMN $columna")
            }
        }

        /** v2 → v3 (bloque 2, chip con NIP): por dónde entró la tarjeta y cómo cerró el chip. Sólo agrega; las filas de antes, en NULL. */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `intentos` ADD COLUMN `entrada` TEXT")
                db.execSQL("ALTER TABLE `intentos` ADD COLUMN `cierreDelChip` TEXT")
            }
        }

        /** v3 → v4 (bloque 3): el plazo a meses de la venta. Sólo agrega; las filas de antes, en NULL (de contado). */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `intentos` ADD COLUMN `meses` INTEGER")
            }
        }

        /** v4 → v5 (hito 3): si la tarjeta fue débito o crédito. Sólo agrega; las filas de antes, en NULL (no lo dicen). */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `intentos` ADD COLUMN `tipoDeTarjeta` TEXT")
            }
        }

        /** El archivo va donde diga el llamador; [Libreta.abrir] lo pone en `noBackupFilesDir`. Trae sus migraciones. */
        @JvmSynthetic fun constructor(context: Context, archivo: File): Builder<LibretaDatabase> =
            Room.databaseBuilder(context.applicationContext, LibretaDatabase::class.java, archivo.absolutePath)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .setJournalMode(JournalMode.TRUNCATE)
                .addCallback(object : Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        // Explícitos: no se deja al default del aparato (ni al de Robolectric). Un cursor que no se
                        // recorre no ejecuta nada: por eso el moveToFirst.
                        for (pragma in listOf("PRAGMA journal_mode=TRUNCATE", "PRAGMA synchronous=FULL")) {
                            db.query(pragma).use { it.moveToFirst() }
                        }
                    }
                })
    }
}
