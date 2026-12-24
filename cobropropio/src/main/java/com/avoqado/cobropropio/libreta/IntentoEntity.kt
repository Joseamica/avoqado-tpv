package com.avoqado.cobropropio.libreta

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.CierreDelLector
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.Medio
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen

/**
 * La conciliación del gerente NO es de la fase 2 (parada 2): la evidencia tardía y la del parcial sólo se guardan y nunca
 * promueven el estado. Por eso no hay `APROBADO_PARCIAL`.
 */
public enum class EstadoDelIntento { ANOTADO, ENVIADO, APROBADO, RECHAZADO, NO_SALIO, NO_SE, NO_SE_COBRO, CANCELADA }

/** DP2: `PENDIENTE` = la venta ya salió y todavía no se sabe si hará falta un reverso. Es trabajo abierto: no va en `CERRADA`. */
public enum class EstadoDelReverso { NINGUNO, COMPROMETIDO, RECLAMADO, CONFIRMADO, RECHAZADO, NO_CONCLUYENTE, PENDIENTE }

/** El registro `/fast` de un aprobado del motor (DP1): NULL en las filas heredadas; sólo un aprobado nuevo nace `PENDIENTE`. */
public enum class EstadoDelRegistro { PENDIENTE, REGISTRADO }

/** La evidencia que el SERVIDOR tiene de un folio (§2). Sólo positiva: no hay «el servidor dice que no». */
public enum class EvidenciaDelServidor { APROBADO }

public enum class EstadoDelReporte { NO_APLICA, PENDIENTE, ENTREGADO, CONCILIAR, FINAL_SIN_ENTREGAR }

public enum class ResultadoParaReportar { CONFIRMADO, RECHAZADO, PUDO_ENTRAR }

/** `SERVIDOR` ya no tiene escritor (bloque S); se queda porque es un valor guardado: una fila vieja debe seguir leyéndose. */
public enum class OrigenDeLaAprobacion { BANCO, SERVIDOR }

/** Lo que el SERVIDOR dice del reverso en su acuse (la Tarea 6 traduce su respuesta a esto). */
public enum class EstadoDelReversoEnServidor { REVERSING, REVERSED, REVERSE_FAILED, REVERSE_UNCONFIRMED, CONTRADICTION }

/**
 * Una fila por intento (venta o cancelación). 🔴 Nunca PAN, banda, tags EMV, token ni llaves: sólo campos con forma
 * verificada (la libreta los revisa en cada escritura) y huellas. `vinculado` = `origen == VINCULADO_AL_POS`, congelado al
 * anotar. Los `…Ms` son del reloj monotónico y sólo se comparan dentro del mismo `procesoId`.
 */
// Ola final · 3: `huellaLectura` lleva índice porque `LibretaDao.existeLectura` la busca en cada cancelación.
@Entity(tableName = "intentos", indices = [Index("operacionOriginal"), Index("reporte"), Index("huellaLectura")])
public data class IntentoEntity(
    @PrimaryKey val attemptId: String,
    val operacion: Operacion,
    val venueId: String,
    val importeCentavos: Long,
    val vinculado: Boolean,
    // El ámbito congelado (Identidad.ambito()) y la versión del SDK.
    val posId: String,
    val serieBlumon: String,
    val ambiente: Ambiente,
    val versionSdk: String,
    val origen: Origen,
    val estado: EstadoDelIntento = EstadoDelIntento.ANOTADO,
    val motivoNoSalio: MotivoNoSalio? = null,
    val reverso: EstadoDelReverso = EstadoDelReverso.NINGUNO,
    /** Sólo sube: un reverso que «pudo entrar» nunca se olvida entre vueltas. */
    val pudoEntrar: Boolean = false,
    val ultimoCodigoReverso: String? = null,
    val reporte: EstadoDelReporte = EstadoDelReporte.NO_APLICA,
    val resultadoParaReportar: ResultadoParaReportar? = null,
    val codigoParaReportar: String? = null,
    val horaObservadaIso: String? = null,
    val estadoEnServidor: EstadoDelReversoEnServidor? = null,
    val origenDeLaAprobacion: OrigenDeLaAprobacion? = null,
    // ponytail: sin escritor desde el bloque S; se quita el día que una migración rehaga la tabla
    val vinculoAcreditadoPorPermiso: Boolean = false,
    /** Hora de pared del último reclamo del reverso: la hora observada del aviso `PUDO_ENTRAR` tras un apagón. */
    val reclamadoEnIso: String? = null,
    /** El aprobado parcial (ISO 10) recibido ANTES del arbitraje: su folio. Se reversa igual. */
    val parcialOperacion: Long? = null,
    /**
     * El importe de un aprobado parcial, cotejado (`0 < parcial < importe`, sin datos de la tarjeta). A tiempo, junto a
     * `parcialOperacion`; tardío, junto a `evidenciaTardiaOperacion` (r2 R2-3).
     */
    val parcialImporteCentavos: Long? = null,
    /** La aprobación recibida ANTES del arbitraje. */
    val operationNumber: Long? = null,
    val autorizacion: String? = null,
    /** La aprobación recibida DESPUÉS del arbitraje: sólo se guarda (la fase 3 la muestra para conciliar). */
    val evidenciaTardiaOperacion: Long? = null,
    val evidenciaTardiaAutorizacion: String? = null,
    // ponytail: sin escritor desde el bloque S; se quita el día que una migración rehaga la tabla
    val paymentId: String? = null,
    /** En una cancelación, el `attemptId` de la venta original. */
    val operacionOriginal: String? = null,
    val codigo: String? = null,
    val leyenda: String? = null,
    val marca: Marca? = null,
    val medio: Medio? = null,
    val bin: String? = null,
    val ultimos4: String? = null,
    val paisEmisor: String? = null,
    val huellaTarjeta: String? = null,
    val huellaLectura: String? = null,
    val ksnBase: String? = null,
    val contadorUsado: Long? = null,
    val enviadoEnMs: Long? = null,
    val cortarAntesDeSalir: Boolean = false,
    /** Lo pone la libreta: el proceso de Android que escribió la fila. */
    val procesoId: String = "",
    val creadoEnMs: Long = 0,
    val actualizadoEnMs: Long = 0,
    // DP1 (libreta v2, Room 48): las columnas del folio. Nulas o con su valor por omisión: una fila heredada sube sin ellas.
    /** La Caja del folio, congelada al anotar (DP3). */
    val shiftMembership: String? = null,
    val localShiftSessionId: String? = null,
    val cashDrawerSessionId: String? = null,
    val serverShiftId: String? = null,
    /** El contexto de registro (lo que lee `restoreContext`), sin datos de tarjeta. */
    val contextoJson: String? = null,
    /** Hora de PARED al anotar: el `createdAt` de la Caja es de pared y [creadoEnMs] es monotónico. */
    val creadoEnParedMs: Long? = null,
    val registro: EstadoDelRegistro? = null,
    @ColumnInfo(defaultValue = "0") val registroIntentos: Int = 0,
    val registroArriendoHastaMs: Long? = null,
    /** El cuerpo de un reverso salió completo al banco. Sólo lo escribe `cerrarVuelta`. */
    @ColumnInfo(defaultValue = "0") val reversoSalio: Boolean = false,
    val lectorCierre: CierreDelLector? = null,
    val servidorEvidencia: EvidenciaDelServidor? = null,
    val servidorPagoId: String? = null,
    /**
     * Arreglo r4: el recibo del registro `/fast`, en la misma escritura que `REGISTRADO`. Texto opaco para el módulo (lo escribe y lo
     * lee la app). 🔴 Lleva la llave de acceso del recibo: nunca se loguea y [toString] no lo muestra.
     */
    val registroRecibo: String? = null,
    // Bloque 2, chip con NIP (libreta v3, Room 50). Nulas en toda fila de antes.
    /** Por dónde entró la tarjeta. La congela el CAS de envío: es un hecho de ESA lectura. */
    val entrada: Entrada? = null,
    /** Cómo cerró el chip: el texto de `EvidenciaDelChip.aTexto()`, sólo hechos, sin datos de la tarjeta ni del banco. */
    val cierreDelChip: String? = null,
    // Bloque 3 (libreta v4, Room 51). Nula en toda fila de antes.
    /** El plazo a meses sin intereses de la venta, congelado al anotar; `null` = de contado. */
    val meses: Int? = null,
    // Hito 3 (libreta v5, Room 52). Nula en toda fila de antes.
    /** Débito o crédito como lo dijo Blumon al aprobar (`DEBITO`, `CREDITO`), escrito junto con [autorizacion]; `null` = no lo dijo. */
    val tipoDeTarjeta: String? = null,
) {
    /** El mismo formato que `Identidad.ambito()`. */
    public fun ambito(): String = "$posId|$serieBlumon|$ambiente"

    /**
     * Arreglo r4: como el de una data class, con [registroRecibo] tapado (lleva la llave de acceso del recibo). Arreglo r5: también lo
     * que sale de la tarjeta ([TAPADOS]).
     */
    override fun toString(): String = IntentoEntity::class.java.declaredFields
        .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        .joinToString(prefix = "IntentoEntity(", postfix = ")") { c ->
            c.isAccessible = true
            val valor = c.get(this)
            "${c.name}=${if (c.name in TAPADOS && valor != null) "***" else valor}"
        }

    private companion object {
        /** Lo que [toString] nunca muestra: el recibo (su llave de acceso) y lo que sale de la tarjeta. */
        val TAPADOS = setOf("registroRecibo", "bin", "ultimos4", "ksnBase", "huellaTarjeta", "huellaLectura", "paisEmisor")
    }
}
