package com.jaac.avoqado_tpv.core.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.jaac.avoqado_tpv.core.data.local.entity.LocalShiftSessionEntity

@Dao
interface LocalShiftSessionDao {
    /** Observación remota: cierra admisión, sin inventar gesto CLOSE/conteo ni tocar captura. */
    @Query("""UPDATE local_shift_sessions SET local_status = 'CLOSED', open_slot = NULL,
        close_status = 'REVIEW', last_error = :reason, updated_at = :now
        WHERE venue_id = :venueId AND local_session_id = :id AND server_shift_id = :remoteId
        AND local_status = 'OPEN' AND opening_status = 'CONFIRMED' AND close_operation_id IS NULL""")
    suspend fun observarCierreRemoto(venueId: String, id: String, remoteId: String, reason: String, now: Long): Int

    @Query("SELECT * FROM local_shift_sessions WHERE venue_id = :venueId AND server_shift_id = :serverId ORDER BY created_at DESC, local_session_id DESC LIMIT 1")
    suspend fun porServidor(venueId: String, serverId: String): LocalShiftSessionEntity?
    /** Permisos 4d-3: sólo llena un fondo que faltaba (nunca reemplaza uno guardado). */
    @Query("UPDATE local_shift_sessions SET starting_cash = :cash, updated_at = :now WHERE venue_id = :venueId AND local_session_id = :id AND starting_cash IS NULL")
    suspend fun rellenarFondo(venueId: String, id: String, cash: String, now: Long): Int
    @Query("UPDATE local_shift_sessions SET last_error = :message, updated_at = :now WHERE venue_id = :venueId AND local_session_id = :id")
    suspend fun anotarError(venueId: String, id: String, message: String, now: Long): Int

    @Query("""SELECT * FROM local_shift_sessions WHERE venue_id = :venueId
        AND (opening_status IN ('PENDING','SYNCING') OR close_status IN ('PENDING','SYNCING'))
        ORDER BY created_at, local_session_id LIMIT 20""")
    suspend fun porReproducir(venueId: String): List<LocalShiftSessionEntity>

    @Query("""SELECT COUNT(*) FROM local_shift_sessions a WHERE a.venue_id = :venueId
        AND (a.created_at < :createdAt OR (a.created_at = :createdAt AND a.local_session_id < :id))
        AND a.opening_status != 'REVIEW' AND a.close_status NOT IN ('CONFIRMED','REVIEW')
        AND NOT (a.opening_disposition = 'ADOPTED' AND a.adoption_accepted_at IS NOT NULL
            AND a.server_shift_id IS NOT NULL AND a.cash_drawer_session_id IS NOT NULL AND EXISTS (
                SELECT 1 FROM local_shift_sessions b WHERE b.venue_id = a.venue_id AND b.opening_kind = 'REMOTE'
                AND b.created_at = a.adoption_accepted_at AND b.server_shift_id = a.server_shift_id
                AND b.cash_drawer_session_id = a.cash_drawer_session_id))""")
    suspend fun anterioresSinResolver(venueId: String, createdAt: Long, id: String): Int

    @Query("""UPDATE local_shift_sessions SET claim_token = :token, claimed_at = :now, lease_until = :until,
        opening_status = CASE WHEN :opening THEN 'SYNCING' ELSE opening_status END,
        close_status = CASE WHEN :opening THEN close_status ELSE 'SYNCING' END, updated_at = :now
        WHERE venue_id = :venueId AND local_session_id = :id AND (claim_token IS NULL OR lease_until <= :now)
        AND ((:opening AND opening_status IN ('PENDING','SYNCING')) OR
            (NOT :opening AND opening_status = 'CONFIRMED' AND local_status = 'CLOSED' AND close_status IN ('PENDING','SYNCING')))""")
    suspend fun reclamar(venueId: String, id: String, token: String, now: Long, until: Long, opening: Boolean): Int

    /** hz:ce2d6088:D3 · Las rechazadas posteriores a ésta están al final: ninguna otra avanzó después. */
    @Query("SELECT COALESCE(MAX(created_at), -1) FROM local_shift_sessions WHERE venue_id = :venueId AND opening_status != 'REVIEW'")
    suspend fun ultimaSinRechazar(venueId: String): Long

    /**
     * hz:ce2d6088:D3 · Vuelve a formar las aperturas que el SERVIDOR rechazó, sólo las del final ([ultimaSinRechazar]): si una posterior ya
     * avanzó, el SERVIDOR ligaría la rechazada a ésa y su efectivo caería en otro corte.
     */
    @Query("""UPDATE local_shift_sessions SET opening_status = 'PENDING', last_error = NULL, updated_at = :now
        WHERE venue_id = :venueId AND opening_status = 'REVIEW' AND opening_kind = 'LOCAL' AND created_at > :despuesDe""")
    suspend fun reenviarAperturasRechazadas(venueId: String, despuesDe: Long, now: Long): Int

    @Query("""UPDATE local_shift_sessions SET opening_status = CASE WHEN opening_status = 'SYNCING' THEN :status ELSE opening_status END,
        close_status = CASE WHEN close_status = 'SYNCING' THEN :status ELSE close_status END,
        claim_token = NULL, claimed_at = NULL, lease_until = NULL, last_error = :error, updated_at = :now
        WHERE venue_id = :venueId AND local_session_id = :id AND claim_token = :token""")
    suspend fun liberar(venueId: String, id: String, token: String, status: String, error: String?, now: Long): Int

    @Query("""UPDATE local_shift_sessions SET close_wire_request_json = :wire WHERE venue_id = :venueId
        AND local_session_id = :id AND claim_token = :token AND local_status = 'CLOSED' AND close_status = 'SYNCING'
        AND close_request_json = :original AND (close_wire_request_json IS NULL OR close_wire_request_json = :wire)""")
    suspend fun fijarCierreDeEnvio(venueId: String, id: String, token: String, original: String, wire: String): Int

    @Query("""UPDATE local_shift_sessions SET close_status = :status, close_evidence_json = :evidence,
        updated_at = :now WHERE venue_id = :venueId AND local_session_id = :id AND claim_token = :token
        AND close_operation_id = :operationId AND close_status = 'SYNCING'""")
    suspend fun confirmarCierre(venueId: String, id: String, token: String, operationId: String, status: String, evidence: String, now: Long): Int
    @Insert suspend fun insertar(row: LocalShiftSessionEntity)

    @Query("SELECT * FROM local_shift_sessions WHERE venue_id = :venueId AND local_session_id = :id LIMIT 1")
    suspend fun leer(venueId: String, id: String): LocalShiftSessionEntity?

    @Query("SELECT * FROM local_shift_sessions WHERE venue_id = :venueId AND local_status = 'OPEN' ORDER BY created_at, local_session_id LIMIT 1")
    suspend fun abierta(venueId: String): LocalShiftSessionEntity?

    /** Task 16 (DP3, C16): bloqueante a propósito: corre DENTRO de la transacción de `anotar` de la libreta del motor. */
    @Query("SELECT COUNT(*) FROM local_shift_sessions WHERE venue_id = :venueId AND local_session_id = :id AND local_status = 'OPEN'")
    fun sesionAbierta(venueId: String, id: String): Int

    @Query("SELECT * FROM local_shift_sessions WHERE venue_id = :venueId ORDER BY created_at DESC, local_session_id DESC LIMIT 1")
    suspend fun ultima(venueId: String): LocalShiftSessionEntity?

    @Query("SELECT COUNT(*) FROM local_shift_sessions WHERE venue_id = :venueId")
    suspend fun contar(venueId: String): Int

    /**
     * D4 (encargo dd4185): cajas que BAJAR DE VERSIÓN borraría sin que el servidor las tenga, de TODAS las sucursales (la
     * base se borra entera): apertura o cierre por subir o en revisión. El REVIEW de un cierre sólo OBSERVADO en el
     * servidor (sin gesto de este aparato, `close_operation_id` nulo; D65) no cuenta: el servidor ya tiene ese cierre.
     */
    @Query("""SELECT COUNT(*) FROM local_shift_sessions
        WHERE opening_status IN ('PENDING','SYNCING','REVIEW') OR close_status IN ('PENDING','SYNCING')
        OR (close_status = 'REVIEW' AND close_operation_id IS NOT NULL)""")
    suspend fun contarQueBajarDeVersionBorraria(): Int

    /** hz:ece191fe:D2: cuántas trae [porReproducir], sin su tope; null = de cualquier sucursal. */
    @Query("""SELECT COUNT(*) FROM local_shift_sessions WHERE (:venueId IS NULL OR venue_id = :venueId)
        AND (opening_status IN ('PENDING','SYNCING') OR close_status IN ('PENDING','SYNCING'))""")
    suspend fun contarPorReproducir(venueId: String?): Int

    /**
     * hz:ece191fe:D2: cajas en revisión que sólo existen aquí: su apertura o su corte no lo aceptó el SERVIDOR; null = de cualquier sucursal. No cuenta
     * la que chocó con otro cierre (`close_evidence_json`: el SERVIDOR ya tiene ese conteo) ni la que sólo se vio cerrada desde otro aparato.
     */
    @Query("""SELECT COUNT(*) FROM local_shift_sessions WHERE (:venueId IS NULL OR venue_id = :venueId)
        AND (opening_status = 'REVIEW' OR (close_status = 'REVIEW' AND close_operation_id IS NOT NULL AND close_evidence_json IS NULL))""")
    suspend fun contarSinRevisar(venueId: String?): Int

    @Query("SELECT * FROM local_shift_sessions WHERE venue_id = :venueId ORDER BY created_at, local_session_id LIMIT 20 OFFSET :offset")
    suspend fun pagina(venueId: String, offset: Int): List<LocalShiftSessionEntity>

    @Query("""UPDATE local_shift_sessions SET local_status = 'CLOSED', open_slot = NULL, close_status = :status,
        close_operation_id = :operationId, close_request_json = :requestJson, closed_at_local = :closedAt,
        counted_cash = :countedCash, cash_reconciliation_action = :action, closed_by_staff_id = :staffId, updated_at = :now
        WHERE venue_id = :venueId AND local_session_id = :id AND local_status = 'OPEN' AND close_operation_id IS NULL""")
    suspend fun cerrar(venueId: String, id: String, operationId: String, requestJson: String, closedAt: String,
        countedCash: String?, action: String?, staffId: String, now: Long, status: String): Int

    /** La reserva/cierre y el POST usan la misma pertenencia probada; no es SQL_APARTA_EL_APARATO. */
    @Query("SELECT COUNT(*) FROM (" + com.jaac.avoqado_tpv.features.shift.domain.SQL_SHIFT_OBLIGATIONS + ") WHERE owner IN ('ATTEMPT','MOTOR')")
    suspend fun intentosSinRepresentar(venueId: String, sessionId: String, recognizedPaymentId: Long? = null): Int

    /**
     * 9e #4c: de [intentosSinRepresentar], las ventas que el banco ya aprobó y que sólo falta registrar en Avoqado. Se registran
     * solas: el predicado es EXACTAMENTE el de la recuperación de aprobados
     * ([com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptDao.getApprovalRecoveryCandidates], sin su reloj ni su
     * turno). Lo que esa recuperación nunca toma sigue con el texto de siempre, que manda a soporte. 9e r4 (Codex #4): son las
     * candidatas; cuáles se registran solas lo dice el contexto guardado
     * ([com.jaac.avoqado_tpv.features.shift.domain.aprobadasQueSeRegistranSolas]). A1: el tope va en el SQL; sólo eligen el texto
     * del cierre bloqueado, así que con más de 50 el texto se calcula sobre las primeras 50.
     */
    @Query("SELECT a.* FROM payment_attempts a WHERE a.venue_id = :venueId AND a.kind = 'SALE'" +
        " AND a.state IN ('HOST_RESPONDIO','AUTORIZADO','REGISTRO_FALLIDO') AND (a.host_approved = 1 OR a.state = 'AUTORIZADO')" +
        " AND (a.verify_attempts < 5 OR a.processor = 'BLUMON') AND a.attempt_id IN (SELECT o.ownerId FROM (" +
        com.jaac.avoqado_tpv.features.shift.domain.SQL_SHIFT_OBLIGATIONS + ") o WHERE o.owner = 'ATTEMPT') LIMIT 50")
    suspend fun aprobadasSinRegistrar(venueId: String, sessionId: String, recognizedPaymentId: Long? = null):
        List<com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity>

    /**
     * Task 11 (DP4): de los folios del motor que obligan a este cierre, los aprobados que sólo falta registrar en `/fast`: los
     * candidatos de `LibretaDao.candidatosAlRegistro` (Task 16, rutas A1: también los que el SERVIDOR ya dio por pagados), sin su
     * arriendo. Sólo eligen el texto del cierre bloqueado; cuáles se registran solos lo decide quien llama con
     * `LedgerApprovalRecovery.seRegistraSolaDelMotor` (rutas A5: la MISMA validez del registrador). Tope de 50, como
     * [aprobadasSinRegistrar].
     */
    @Query("SELECT i.* FROM intentos i WHERE i.venueId = :venueId AND i.operacion = 'VENTA'" +
        " AND (i.estado = 'APROBADO' OR i.servidorEvidencia = 'APROBADO') AND i.registro = 'PENDIENTE'" +
        " AND i.attemptId IN (SELECT o.ownerId FROM (" +
        com.jaac.avoqado_tpv.features.shift.domain.SQL_SHIFT_OBLIGATIONS + ") o WHERE o.owner = 'MOTOR') LIMIT 50")
    suspend fun aprobadasDelMotorSinRegistrar(venueId: String, sessionId: String, recognizedPaymentId: Long? = null):
        List<com.avoqado.cobropropio.libreta.IntentoEntity>

    /** hz:ee73fffa:D1 · Las ventas que ESTE cierre espera (las mismas que cuenta [contarObligaciones]) ya no esperan su cita. */
    @Query("UPDATE pending_payments SET proximo_intento_en = 0 WHERE sync_status = 'PENDING' AND proximo_intento_en != 0" +
        " AND venue_id = :venueId AND CAST(id AS TEXT) IN (SELECT o.ownerId FROM (" +
        com.jaac.avoqado_tpv.features.shift.domain.SQL_SHIFT_OBLIGATIONS + ") o WHERE o.owner = 'PAYMENT')")
    suspend fun adelantarCitasDelCierre(venueId: String, sessionId: String, recognizedPaymentId: Long? = null): Int

    @Query("SELECT COUNT(*) FROM (" + com.jaac.avoqado_tpv.features.shift.domain.SQL_SHIFT_OBLIGATIONS + ") WHERE owner = 'REMOTE'")
    suspend fun ejecucionesRemotas(venueId: String, sessionId: String, recognizedPaymentId: Long? = null): Int

    /** D3: por lo que se pregunta antes de rechazar un cierre. Las MISMAS filas que cuentan [intentosSinRepresentar] y [ejecucionesRemotas]. */
    @Query("SELECT * FROM (" + com.jaac.avoqado_tpv.features.shift.domain.SQL_SHIFT_OBLIGATIONS + ") WHERE owner IN ('ATTEMPT','REMOTE','MOTOR') ORDER BY createdAt, owner, ownerId LIMIT 20")
    suspend fun ejecucionesPorResolver(venueId: String, sessionId: String, recognizedPaymentId: Long? = null): List<com.jaac.avoqado_tpv.features.shift.domain.LocalShiftObligation>

    @Query("SELECT COUNT(*) FROM (" + com.jaac.avoqado_tpv.features.shift.domain.SQL_SHIFT_OBLIGATIONS + ")")
    suspend fun contarObligaciones(venueId: String, sessionId: String, recognizedPaymentId: Long? = null): Int

    @Query(com.jaac.avoqado_tpv.features.shift.domain.SQL_SHIFT_OBLIGATIONS + " ORDER BY createdAt, owner, ownerId LIMIT 20 OFFSET :offset")
    suspend fun paginaObligaciones(venueId: String, sessionId: String, offset: Int, recognizedPaymentId: Long? = null): List<com.jaac.avoqado_tpv.features.shift.domain.LocalShiftObligation>

    @Query("SELECT COUNT(*) FROM (" + com.jaac.avoqado_tpv.features.shift.domain.SQL_SHIFT_OBLIGATIONS + ") WHERE owner = :owner AND ownerId = :ownerId")
    suspend fun perteneceAlCierre(venueId: String, sessionId: String, owner: String, ownerId: String, recognizedPaymentId: Long? = null): Int

    @Query("""UPDATE local_shift_sessions SET server_shift_id = :serverShiftId, cash_drawer_session_id = :drawerId,
        opening_status = 'CONFIRMED', opening_disposition = :disposition, remote_starting_cash = :actualCash,
        opening_evidence_json = :evidenceJson, adoption_notice = :notice,
        close_status = CASE WHEN :disposition = 'ADOPTED' AND close_operation_id IS NOT NULL THEN 'REVIEW' ELSE close_status END,
        updated_at = :now WHERE venue_id = :venueId AND local_session_id = :id AND opening_kind = 'LOCAL'
        AND opening_status IN ('PENDING','SYNCING') AND opening_operation_id = :id
        AND (server_shift_id IS NULL OR server_shift_id = :serverShiftId)
        AND (cash_drawer_session_id IS NULL OR cash_drawer_session_id = :drawerId) AND claim_token IS :expectedClaimToken""")
    suspend fun confirmarApertura(venueId: String, id: String, serverShiftId: String, drawerId: String, disposition: String,
        actualCash: String, evidenceJson: String, notice: String?, now: Long, expectedClaimToken: String?): Int

    @Query("""UPDATE local_shift_sessions SET local_status = 'CLOSED', open_slot = NULL, adoption_accepted_at = :now,
        updated_at = :now WHERE venue_id = :venueId AND local_session_id = :id AND opening_disposition = 'ADOPTED'
        AND opening_status = 'CONFIRMED' AND server_shift_id = :serverShiftId AND cash_drawer_session_id = :drawerId
        AND adoption_accepted_at IS NULL""")
    suspend fun aceptarAdopcion(venueId: String, id: String, serverShiftId: String, drawerId: String, now: Long): Int
}
