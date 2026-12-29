package com.avoqado.cobropropio.libreta

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.avoqado.cobropropio.dominio.Operacion

/**
 * «Ya no hay nada que hacerle» (Codex r1 #6): la lista CERRADA de valores terminales conocidos. Lo que no cae aquí (también un
 * valor desconocido en `estado`, `reverso` o `reporte`) es trabajo abierto. Un valor nuevo de esos enums se agrega aquí.
 */
private const val CERRADA = """estado IN ('APROBADO', 'RECHAZADO', 'NO_SALIO', 'NO_SE', 'NO_SE_COBRO', 'CANCELADA')
    AND reverso IN ('NINGUNO', 'CONFIRMADO', 'RECHAZADO', 'NO_CONCLUYENTE')
    AND NOT (reverso = 'NO_CONCLUYENTE' AND pudoEntrar = 1 AND reporte = 'NO_APLICA')
    AND reporte IN ('NO_APLICA', 'PENDIENTE', 'ENTREGADO', 'CONCILIAR', 'FINAL_SIN_ENTREGAR')"""

/**
 * Sólo lo usa [Libreta], siempre dentro de sus transacciones. v4: es público porque la app lo pone en SU base (`Libreta.sobre`,
 * sus tablas de [IntentoEntity] y [ContadorEntity]); aun así, toda fila cambia por la libreta. Task 7: la única lectura de la app
 * es [candidatosAlRegistro] (el registrador `/fast`), y cada folio se vuelve a leer validado con `Libreta.buscar`.
 */
@Dao
public interface LibretaDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    public fun insertar(i: IntentoEntity): Long

    @Update
    public fun actualizar(i: IntentoEntity): Int

    @Query("SELECT * FROM intentos WHERE attemptId = :id")
    public fun buscar(id: String): IntentoEntity?

    @Query("SELECT * FROM intentos WHERE operacion = 'CANCELACION' AND operacionOriginal = :original")
    public fun cancelacionesDe(original: String): List<IntentoEntity>

    /** Hito 3 (D-8): el folio de la venta con la que se registró [pago] en el SERVIDOR. Sólo el folio, como [candidatosAlRegistro]. */
    @Query("SELECT attemptId FROM intentos WHERE operacion = 'VENTA' AND servidorPagoId = :pago LIMIT 1")
    public fun ventaDelPago(pago: String): String?

    /** Ronda 2 · S: ¿alguna OTRA fila (venta o cancelación, de cualquier venta) ya trae esa lectura? */
    @Query("SELECT EXISTS(SELECT 1 FROM intentos WHERE huellaLectura = :huella AND attemptId != :salvo)")
    public fun existeLectura(huella: String, salvo: String): Boolean

    /** Sólo los `rowid`: cada fila se lee después, aparte, por `Libreta.legible` (I3). */
    @Query("SELECT rowid FROM intentos WHERE reporte = 'PENDIENTE' ORDER BY rowid")
    public fun rowidsPendientesDeReporte(): List<Long>

    /**
     * De otro proceso, o de éste sin intento vivo (r1 R1-5 c), que no esté [CERRADA]. Con valores conocidos es el mismo filtro
     * de antes; un valor desconocido entra, y `Libreta.legible` lo salta (I3).
     */
    @Query("SELECT rowid FROM intentos WHERE (procesoId != :proceso OR attemptId NOT IN (:vivos)) AND NOT ($CERRADA) ORDER BY rowid")
    public fun rowidsPorRecuperar(proceso: String, vivos: List<String>): List<Long>

    /** Para `Libreta.salud()`: los avisos `PENDIENTE` y todo lo que no está [CERRADA] (también un valor desconocido). */
    @Query("SELECT rowid FROM intentos WHERE reporte = 'PENDIENTE' OR NOT ($CERRADA) ORDER BY rowid")
    public fun rowidsConTrabajoAbierto(): List<Long>

    @Query("SELECT * FROM intentos WHERE rowid = :rowid")
    public fun porRowid(rowid: Long): IntentoEntity?

    /**
     * Task 7 (§8.2, corrección #6): los aprobados del motor de ESA sucursal que todavía no se registran en `/fast`, sin arriendo
     * vigente (reloj de PARED), los más viejos primero y de 25 en 25. Sin `COALESCE`: un aprobado heredado (`registro` NULL)
     * nunca es candidato, así que no ocupa el lote. Revisión final A3: sólo los folios; quien llama lee cada uno validado con
     * `Libreta.buscar`, así una fila ilegible no tumba el lote. hz:6e9bf65f:D8: también el aprobado que el SERVIDOR registró por su
     * cuenta y todavía no trae el recibo del registro de la terminal (`Libreta.faltaSuRegistro`).
     */
    @Query(
        """SELECT attemptId FROM intentos WHERE venueId = :venueId AND operacion = 'VENTA'
        AND ((registro = 'PENDIENTE' AND (estado = 'APROBADO' OR servidorEvidencia = 'APROBADO'))
            OR (registro = 'REGISTRADO' AND estado = 'APROBADO' AND servidorEvidencia = 'APROBADO' AND registroRecibo IS NULL))
        AND (registroArriendoHastaMs IS NULL OR registroArriendoHastaMs < :ahoraParedMs)
        ORDER BY creadoEnMs LIMIT 25""",
    )
    public fun candidatosAlRegistro(venueId: String, ahoraParedMs: Long): List<String>

    /**
     * Revisión final A1: cuántos folios, de TODAS las sucursales, todavía obligan ([SQL_MOTOR_OBLIGA]) o tienen un aviso del reverso
     * por entregar o por conciliar. Lo lee el freno de bajar de versión, que borra la base (a propósito también con `CONCILIAR`).
     * Arreglo r2 (B.2): también toda venta todavía `ENVIADO`, aunque su reverso ya haya salido y su aviso aún no esté encolado.
     */
    @Query("SELECT COUNT(*) FROM intentos WHERE $SQL_MOTOR_OBLIGA OR (operacion = 'VENTA' AND estado = 'ENVIADO') OR reporte IN ('PENDIENTE', 'CONCILIAR')")
    public fun contarSinTerminar(): Int

    /**
     * Segunda revisión I-2: lo que borrar la base o reasignar la terminal dejaría sin quien lo registre o lo avise: los que obligan
     * y los avisos por entregar. Sin `CONCILIAR` (no tiene salida en el aparato y frenaría para siempre). Sólo FACTORY_RESET y
     * REMOTE_ACTIVATE lo miran; reiniciar o actualizar no borra la libreta. Arreglo r2 (B.2): también toda venta todavía `ENVIADO`,
     * aunque su reverso ya haya salido y su aviso aún no esté encolado (reasignar lo dejaría sin la identidad de su sucursal).
     * Con [venueId], sólo los de esa sucursal, y con [operacion], sólo las ventas o sólo las devoluciones (hz:ece191fe:D2: mover la terminal); null = todo.
     */
    @Query(
        "SELECT COUNT(*) FROM intentos WHERE (:venueId IS NULL OR venueId = :venueId) AND (:operacion IS NULL OR operacion = :operacion) " +
            "AND ($SQL_MOTOR_OBLIGA OR (operacion = 'VENTA' AND estado = 'ENVIADO') OR reporte = 'PENDIENTE')",
    )
    public fun contarSinRegistrador(venueId: String? = null, operacion: Operacion? = null): Int

    /** hz:ece191fe:D2: los de [candidatosAlRegistro] que el SERVIDOR ya registró y sólo esperan su recibo; null = de todas las sucursales. */
    @Query(
        """SELECT COUNT(*) FROM intentos WHERE (:venueId IS NULL OR venueId = :venueId) AND operacion = 'VENTA'
        AND registro = 'REGISTRADO' AND estado = 'APROBADO' AND servidorEvidencia = 'APROBADO' AND registroRecibo IS NULL""",
    )
    public fun contarSinRecibo(venueId: String?): Int

    @Query("SELECT * FROM contadores WHERE ksnBaseHex = :base")
    public fun contador(base: String): ContadorEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    public fun guardarContador(c: ContadorEntity)
}
