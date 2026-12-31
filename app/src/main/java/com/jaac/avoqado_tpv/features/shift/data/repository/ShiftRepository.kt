package com.jaac.avoqado_tpv.features.shift.data.repository

import com.jaac.avoqado_tpv.features.shift.domain.AutorizacionDeCierre
import com.jaac.avoqado_tpv.features.shift.data.dto.AutorizacionDelCierreBody
import androidx.room.withTransaction
import com.jaac.avoqado_tpv.features.payment.domain.model.withShiftBelonging
import com.jaac.avoqado_tpv.features.payment.data.ledger.checkHandoff
import com.jaac.avoqado_tpv.core.data.local.entity.LocalShiftSessionEntity
import com.jaac.avoqado_tpv.core.util.CuidV1
import com.jaac.avoqado_tpv.features.shift.data.dto.LocalCloseShiftRequest
import com.jaac.avoqado_tpv.features.shift.domain.ShiftBelonging
import com.jaac.avoqado_tpv.features.shift.domain.LocalShiftObligation
import com.jaac.avoqado_tpv.features.shift.domain.aprobadasQueSeRegistranSolas
import com.jaac.avoqado_tpv.features.shift.domain.LocalShiftSummary
import kotlinx.coroutines.ensureActive
import com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.domain.models.Result
import com.jaac.avoqado_tpv.features.shift.data.dto.CloseShiftRequest
import com.jaac.avoqado_tpv.features.shift.data.dto.OpenShiftRequest
import com.jaac.avoqado_tpv.features.shift.data.dto.comoIdentidad
import com.jaac.avoqado_tpv.features.shift.data.dto.toDomain
import com.jaac.avoqado_tpv.features.shift.domain.CashReconciliationAction
import com.jaac.avoqado_tpv.features.shift.domain.Shift
import com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus
import timber.log.Timber
import java.math.BigDecimal
import java.math.RoundingMode
import javax.inject.Inject
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Singleton

/** hz:f0b1dac7:D1: la caja se abrió sin red y el SERVIDOR todavía no la confirma. */
const val CAJA_SE_ESTA_ABRIENDO = "La caja todavía se está abriendo en el servidor. Intenta en unos segundos."

/** hz:ce2d6088:D3 · Lo que dice «Registros de esta caja» de una apertura que rechazó el SERVIDOR ([ShiftRepository.avisoDeLaApertura]). */
internal const val TEXTO_CAJA_SE_PUEDE_REENVIAR =
    "El servidor no aceptó la apertura de esta caja. Toca «Actualizar / enviar» para volver a mandarla."
internal const val TEXTO_CAJA_REENVIADA =
    "Esta caja se vuelve a mandar en cuanto haya internet. Si el servidor la acepta, sus cobros en efectivo se registran solos."
/** El motivo guardado cuando ni quien la abrió ni quien está adentro pueden abrir caja: espera a alguien que pueda, no a la conexión. */
internal const val APERTURA_SIN_PERMISO = "Apertura HTTP 403"
internal const val TEXTO_CAJA_ESPERA_A_QUIEN_PUEDA = "Se manda sola en cuanto un cajero o gerente entre con su usuario en esta terminal."
internal const val TEXTO_CAJA_ACEPTADA = "El servidor ya aceptó esta caja. Sus cobros en efectivo se registran solos."
internal const val TEXTO_CAJA_YA_NO_SE_REENVIA =
    "Después de esta caja ya se abrió otra en esta terminal, así que no se puede volver a mandar desde aquí. Lo cobrado sigue guardado: escribe a soporte de Avoqado."

/**
 * Shift Repository
 *
 * Handles shift management operations (Toast/Square POS pattern).
 * Provides automatic calculation of sales, payments, and inventory.
 *
 * **Responsibilities:**
 * - Open new shifts with starting cash
 * - Close shifts with automatic calculations
 * - Get current active shift
 * - Handle network errors gracefully
 *
 * **Backend Automatic Calculations:**
 * - Payment breakdown (cash, card, voucher, other)
 * - Products sold count
 * - Inventory consumed (FIFO batches)
 * - Total sales, tips, orders
 *
 * **Usage:**
 * ```kotlin
 * // Open shift
 * val result = shiftRepository.openShift(venueId, staffId, startingCash)
 * when (result) {
 *     is Result.Success -> {
 *         val shift = result.data
 *         Timber.i("Shift opened: ${shift.id}")
 *     }
 *     is Result.Error -> {
 *         Timber.e("Failed to open shift: ${result.exception.message}")
 *     }
 * }
 *
 * // Close shift
 * val result = shiftRepository.closeShift(venueId, shiftId)
 * when (result) {
 *     is Result.Success -> {
 *         val shift = result.data
 *         Timber.i("Shift closed. Sales: ${shift.totalSales}")
 *     }
 *     is Result.Error -> {
 *         Timber.e("Failed to close shift: ${result.exception.message}")
 *     }
 * }
 * ```
 */
@Singleton
class ShiftRepository(
    private val apiService: ApiService,
    private val database: com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase,
    private val secureStorage: com.jaac.avoqado_tpv.core.data.local.SecureStorage,
    private val cachedShiftDao: com.jaac.avoqado_tpv.core.data.local.dao.CachedShiftDao,
    /** 💸 La cola de reembolsos: BARRERA del cierre por debajo de TODAS las pantallas (auditoría de Codex F8). */
    private val refundQueueRepository: com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository,
    private val appContext: android.content.Context,
    /** 🔒 D3: [ConsultaDelCierreDeCaja.preguntar]. Sin cablear no se le pregunta nada a nadie, como antes. */
    private val consultarAntesDeCerrar: suspend (venueId: String, pendientes: List<LocalShiftObligation>) -> Boolean = { _, _ -> false },
) {
    /**
     * D3: Hilt cablea la consulta. Constructor SECUNDARIO a propósito (mismo patrón que `RemotePaymentInbox`): un default en el
     * constructor `@Inject` genera una sobrecarga sintética que Dagger rechaza. `Lazy` porque `SocketManager` ya llega a este
     * repositorio por la bandeja, y la consulta sólo hace falta si hay algo que preguntar.
     */
    @Inject constructor(
        apiService: ApiService,
        database: com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase,
        secureStorage: com.jaac.avoqado_tpv.core.data.local.SecureStorage,
        cachedShiftDao: com.jaac.avoqado_tpv.core.data.local.dao.CachedShiftDao,
        refundQueueRepository: com.jaac.avoqado_tpv.features.payment.domain.repository.RefundQueueRepository,
        @dagger.hilt.android.qualifiers.ApplicationContext appContext: android.content.Context,
        consulta: dagger.Lazy<ConsultaDelCierreDeCaja>,
    ) : this(apiService, database, secureStorage, cachedShiftDao, refundQueueRepository, appContext,
        { venueId, pendientes -> consulta.get().preguntar(venueId, pendientes) })

    private val _shiftChanges = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /**
     * Avisa cada vez que ESTE aparato abre o cierra el turno con éxito, sin importar desde qué
     * pantalla (QA Nexgo N86, 7-sep-2026): cada pantalla tiene su propio `ShiftViewModel` —el de
     * Inicio vive en el back-stack de Home— y el de «Turnos de caja» abría la caja sin que Inicio
     * se enterara: seguía en «Sin turno de caja» y bloqueaba Cobrar hasta reiniciar la app. Los
     * ViewModels lo escuchan y recargan; es un pulso sin dato porque la verdad la tiene el servidor.
     */
    val shiftChanges: kotlinx.coroutines.flow.SharedFlow<Unit> = _shiftChanges.asSharedFlow()

    private val _cobrosSubidos = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** hz:ce2d6088:D3 · Subieron cobros guardados: los totales que el servidor dio antes ya no son los de hoy. Aparte de [shiftChanges]: la caja no cambió. */
    val cobrosSubidos: kotlinx.coroutines.flow.SharedFlow<Unit> = _cobrosSubidos.asSharedFlow()
    fun avisarCobrosSubidos() { _cobrosSubidos.tryEmit(Unit) }

    /**
     * Check if Shift System is enabled
     * Used by UI and Logic to bypass shift requirements
     */
    fun isShiftSystemEnabled(): Boolean = secureStorage.isShiftSystemEnabled()

    /**
     * Open a new shift
     *
     * Creates a new work shift with starting cash amount.
     * Backend sets status = OPEN and begins tracking payments/orders.
     *
     * @param venueId Venue identifier for tenant isolation
     * @param staffId Staff member opening the shift
     * @param startingCash Initial cash amount in drawer
     * @param stationId Optional POS station identifier
     * @return Result with created shift or error
     */
    suspend fun openShift(
        venueId: String,
        staffId: String,
        startingCash: Double,
        stationId: String? = null
    ): Result<Shift> {
        val cash = BigDecimal.valueOf(startingCash)
        val saved = resultadoLocal {
            val authority = autoridadLocal(venueId, "tpv-shifts:create")
            database.withTransaction {
                verificarAutoridad(authority, "tpv-shifts:create")
                val previous = database.localShiftSessionDao().abierta(venueId)
                val row = guardarAperturaLocal(venueId, staffId, cash, stationId).getOrThrow()
                verificarAutoridad(authority, "tpv-shifts:create")
                row to (previous == null)
            }
        }
        if (saved is Result.Error) return saved
        val (row, nuevaIntencion) = saved.getOrThrow()
        despertarReplay(venueId, row.localSessionId, nuevaIntencion)
        _shiftChanges.tryEmit(Unit)
        return Result.Success(proyectar(row))
    }

    /**
     * D24 (N86 de Testarudo, 22-nov): abrir la caja con el PIN de un cajero, gerente o del dueño cuando el puesto de quien está
     * dentro no puede (Cocina). SÓLO en línea: el PIN lo valida el servidor y su token es de un solo uso, así que no se guarda una
     * apertura local que después no se podría reenviar sin el permiso. El servidor abre la caja del negocio o, si ya había una,
     * devuelve ésa (ADOPTED, sin aplicar el fondo tecleado); este aparato la guarda como caja del negocio, igual que cuando se
     * pasa solo a ella.
     * - Barrera (Codex r1 #3): con una apertura o un cierre de este aparato todavía por enviar no se abre: el cierre pendiente va
     *   primero, como en la cola de siempre.
     * - Límite (Codex r2 #1, regla de parada): cada intento lleva su propia llave. Si la respuesta se perdió y, antes del
     *   reintento, otro aparato cerró la caja que sí se abrió, el reintento abre otra con el mismo fondo. Repetir la llave no
     *   bastaba (el servidor compara también la hora de apertura y contesta 409); queda escrito en la promesa.
     */
    suspend fun abrirCajaConPin(venueId: String, staffId: String, startingCash: BigDecimal, overrideToken: String): Result<Shift> {
        val saved = resultadoLocal {
            val cash = canonicalCashCount(startingCash) ?: error("El fondo no es válido.")
            val authority = autoridadLocal(venueId, *VER_CAJA_DEL_NEGOCIO)
            check(authority.staffId == staffId && authority.shiftsEnabled == true) { "Verifica la sesión y la configuración de Caja." }
            // Codex r2 #5: enviar ese cierre pide permiso de cerrar; esperar con la sesión de Cocina no lo destraba.
            val porEnviar = database.localShiftSessionDao().porReproducir(venueId)
            check(porEnviar.isEmpty()) {
                // hz:ce2d6088:D2: la que el SERVIDOR rechazó no se envía sola. Con el PIN no se puede: `registrarCaja` no toma otra encima.
                // Con una basta, aunque haya otras por enviar o ya no sea la última (Codex r3 #2): ésa es la que no se destraba.
                if (porEnviar.any { it.openingStatus == "REVIEW" })
                    "El servidor no aceptó una caja de esta terminal y por eso el PIN no alcanza. Pide a un cajero o gerente que entre con su usuario y abra la caja."
                else "Hay una apertura o un cierre de caja de este aparato que todavía no se envía. Pide a un cajero o gerente que entre para enviarlo y luego abre la caja."
            }
            val llave = CuidV1.next()
            val request = OpenShiftRequest(venueId, staffId, cash.toDouble(), null, operationId = llave, localId = llave,
                openedAt = java.time.Instant.now().toString(), isOfflineReplay = false)
            val response = try {
                apiService.openShiftConPin(venueId, request, overrideToken)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
              catch (error: java.io.IOException) { throw ApiException.NetworkError(error) }
            val body = response.body()?.data?.takeIf { response.isSuccessful && response.body()?.success == true }
                ?: throw ApiException.HttpError(response.code(), "Apertura con PIN HTTP ${response.code()}",
                    if (response.code() == 403) "El PIN ya no sirve. Toca «Abrir nueva caja» y que lo vuelvan a poner." else null)
            check(body.venueId == venueId) { "No se recibió una caja de esta sucursal." }
            check(body.status == "OPEN") { "La caja que se abrió ya se cerró en otro aparato. Vuelve a abrir Caja." }
            val row = registrarCaja(venueId, body.comoIdentidad(), localGson.toJson(body)).getOrThrow()
            check(row.localStatus == "OPEN" && row.serverShiftId == body.id) {
                "La caja se abrió en el servidor, pero este aparato tiene otra caja guardada. Vuelve a abrir Caja."
            }
            row
        }
        if (saved is Result.Error) return saved
        _shiftChanges.tryEmit(Unit)
        return Result.Success(proyectar(saved.getOrThrow()))
    }

    /**
     * Close an existing shift
     *
     * Closes the open shift with automatic calculation of all metrics.
     * Backend calculates:
     * - Payment breakdown (cash, card, voucher, other)
     * - Products sold count
     * - Inventory consumed (FIFO batches)
     * - Total sales, tips, orders, duration
     *
     * @param venueId Venue identifier for tenant isolation
     * @param shiftId Shift identifier to close
     * @param action Explicit additive reconciliation action; null preserves the legacy request
     * @param countedCash Physical cash total for COUNTED, represented and validated as BigDecimal
     * @return Result with updated shift (including calculations) or error
     */
    suspend fun closeShift(
        venueId: String,
        shiftId: String,
        action: CashReconciliationAction? = null,
        countedCash: BigDecimal? = null,
        /** Permisos 4d-3: el PIN del gerente para ESTA caja, si la sesión no tiene «Cerrar caja». */
        autorizacion: AutorizacionDeCierre? = null,
    ): Result<Shift> {
        val saved = resultadoLocal {
            val authority = autoridadDelCierre(venueId, autorizacion)
            // Con la autoridad ya capturada: si la sesión cambia mientras se pregunta, la transacción no guarda el conteo a nombre de otro.
            val sinRespuesta = preguntarAntesDeCerrar(venueId, shiftId)
            database.withTransaction {
                verificarAutoridadDelCierre(authority, autorizacion)
                val local = cajaDelCierre(venueId, shiftId) ?: importarCacheParaCierre(venueId, shiftId)
                val nuevaIntencion = local.closeOperationId == null
                val guardado = guardarCierreLocal(venueId, local.localSessionId, action, countedCash, sinRespuesta, autorizacion).getOrThrow()
                // hz:ee73fffa:D1: el cierre espera a sus ventas; la pasada que pide abajo las manda ya, aunque su cita sea después.
                if (nuevaIntencion) database.localShiftSessionDao().adelantarCitasDelCierre(venueId, local.localSessionId)
                guardado to nuevaIntencion
            }
        }
        if (saved is Result.Error) return saved
        val (row, nuevaIntencion) = saved.getOrThrow()
        despertarReplay(venueId, row.localSessionId, nuevaIntencion)
        _shiftChanges.tryEmit(Unit)
        return Result.Success(proyectar(row))
    }

    private suspend fun cajaDelCierre(venueId: String, shiftId: String): LocalShiftSessionEntity? {
        val dao = database.localShiftSessionDao()
        return dao.leer(venueId, shiftId)
            ?: dao.abierta(venueId)?.takeIf { it.serverShiftId == shiftId }
            ?: dao.porServidor(venueId, shiftId)
    }

    /**
     * 🔒 D3 («ninguna duda de cobro sin salida», QA 2-nov): antes de rechazar el cierre por una operación de tarjeta o remota sin
     * resolver, se le pregunta a Avoqado ([ConsultaDelCierreDeCaja]). Va FUERA de la transacción de Caja, porque en ella no hay red: la
     * transacción vuelve a contar y es la que decide, y qué cuenta como obligación no cambia. Sin nada de eso pendiente no se
     * pregunta nada. Caja sin red sigue igual: no cierra y lo dice.
     *
     * @return true si Avoqado no contestó. Nunca lanza, salvo que cancelen a quien llama: un fallo aquí sólo deja decidir a la
     * transacción (también la cancelación de un alcance ajeno: Room contesta así con la base cerrada).
     */
    private suspend fun preguntarAntesDeCerrar(venueId: String, shiftId: String): Boolean = try {
        val caja = cajaDelCierre(venueId, shiftId)
        val pendientes = if (caja != null && caja.localStatus != "OPEN") emptyList()
            else database.localShiftSessionDao().ejecucionesPorResolver(venueId, caja?.localSessionId ?: shiftId)
        pendientes.isNotEmpty() && consultarAntesDeCerrar(venueId, pendientes)
    } catch (error: Exception) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        Timber.w(error, "No se pudo preguntar antes de cerrar la caja; decide la transacción")
        false
    }

    private suspend fun importarCacheParaCierre(venueId: String, shiftId: String): LocalShiftSessionEntity {
        val cached = cachedShiftDao.getCachedShift(venueId)
        check(cached != null && cached.venueId == venueId && cached.id == shiftId && cached.isOpen()) {
            "No se encontró evidencia de la caja original abierta en este aparato. Consulta Caja al recuperar conexión."
        }
        java.time.Instant.parse(cached.startTime)
        val dao = database.localShiftSessionDao()
        check(dao.abierta(venueId) == null) { "Hay otra caja local abierta; no se sustituirá por una foto anterior." }
        val now = maxOf(System.currentTimeMillis(), (dao.ultima(venueId)?.createdAt ?: 0L) + 1)
        val row = LocalShiftSessionEntity(localSessionId = CuidV1.next(), venueId = venueId, openingKind = "REMOTE",
            serverShiftId = cached.id, openingStatus = "CONFIRMED", originalOpenedAt = cached.startTime,
            startingCash = null, openedByStaffId = cached.staffId, localStatus = "OPEN",
            openingEvidenceJson = localGson.toJson(cached), createdAt = now, updatedAt = now)
        dao.insertar(row)
        return row
    }

    private suspend fun despertarReplay(venueId: String, sessionId: String, nuevaIntencion: Boolean) {
        try {
            // KEEP puede perder un gesto que llegó después de la fase OPEN de un worker vivo.
            // La novedad de la llave se decidió dentro de la misma Tx; duplicados sólo solicitan retry.
            if (nuevaIntencion) com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.continuarDespuesDeEstaPasada(appContext)
            else com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.runNow(appContext)
        }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: Exception) {
            runCatching { database.localShiftSessionDao().anotarError(venueId, sessionId,
                "La caja está guardada; no se pudo agendar ahora. Se recuperará al arrancar, reconectar o por la sincronización periódica.", System.currentTimeMillis()) }
                .onFailure { Timber.w(it, "No se pudo añadir el diagnóstico al gesto ya guardado.") }
            Timber.w(error, "El gesto local de Caja sigue durable tras fallar el agendamiento.")
        }
    }

    /** hz:ee73fffa:D1 · Una persona tocó «Reintentar»: ninguna venta espera su cita. 0 si la base no pudo: cada venta sube a su hora. */
    suspend fun adelantarCitasDePagos(): Int = try {
        database.pendingPaymentDao().adelantarCitas()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.w(error, "No se pudieron adelantar las citas de los pagos pendientes")
        0
    }

    /** COUNT y página comparten una foto; nunca se decide cerrar con una lista recortada. */
    suspend fun pagosQueBloqueanCierre(venueId: String, offset: Int): PaginaPagosDelCierre = database.withTransaction {
        val dao = database.pendingPaymentDao()
        val total = dao.contarBloqueanCierre(venueId)
        val ultima = ((total - 1).coerceAtLeast(0) / 20) * 20
        val inicio = ((offset.coerceAtLeast(0) / 20) * 20).coerceAtMost(ultima)
        PaginaPagosDelCierre(total, dao.bloqueanCierre(venueId, inicio), inicio)
    }

    /** Una salida o relevo DURANTE el UPDATE aborta la transacción; no basta con esconder su respuesta. */
    suspend fun reconocerPago(
        id: Long,
        venueId: String,
        staffId: String,
        sessionToken: String?,
        sigueEnElCierre: () -> Boolean,
    ): Int {
        fun vigente() = staffId.isNotBlank() && secureStorage.getVenueId() == venueId &&
            secureStorage.getStaffId() == staffId && secureStorage.getToken() == sessionToken && sigueEnElCierre()
        return database.withTransaction {
            check(vigente()) { "La sesión cambió. Vuelve a abrir Caja para revisar la venta." }
            val filas = database.pendingPaymentDao().reconocer(id, venueId, staffId, System.currentTimeMillis())
            check(vigente()) { "La sesión cambió. Vuelve a abrir Caja para revisar la venta." }
            filas
        }
    }

    /** T3 conectará esta variante; sólo efectivo que C7 ya deja reconocer, nunca una ejecución incierta. */
    suspend fun reconocerPagoEnCierreLocal(
        sessionId: String, idCash: Long, venueId: String, staffId: String, sessionToken: String?,
        sigueEnElCierre: () -> Boolean,
    ): Int = database.withTransaction {
        fun vigente() = staffId.isNotBlank() && secureStorage.getVenueId() == venueId &&
            secureStorage.getStaffId() == staffId && secureStorage.getToken() == sessionToken && sigueEnElCierre()
        check(vigente()) { "La sesión cambió. Vuelve a abrir Caja para revisar la venta." }
        val shifts = database.localShiftSessionDao()
        val originalSession = shifts.leer(venueId, sessionId) ?: error("No se encontró la caja original.")
        val payments = database.pendingPaymentDao()
        val original = payments.leerParaReconocer(idCash, venueId) ?: return@withTransaction 0
        val cash = original.referenceNumber.startsWith("CASH-", ignoreCase = true) ||
            original.authorizationNumber?.startsWith("EFECTIVO", ignoreCase = true) == true
        if (!cash || shifts.perteneceAlCierre(venueId, sessionId, "PAYMENT", idCash.toString()) != 1) return@withTransaction 0
        val changed = payments.reconocer(idCash, venueId, staffId, System.currentTimeMillis())
        check(vigente() && shifts.leer(venueId, sessionId) == originalSession) {
            "La sesión cambió. Vuelve a abrir Caja para revisar la venta."
        }
        if (changed == 1) {
            // Sólo se exceptúa NUESTRO acuse recién escrito; el resto del predicado sigue siendo el común.
            check(shifts.perteneceAlCierre(venueId, sessionId, "PAYMENT", idCash.toString(), idCash) == 1) {
                "La venta dejó de pertenecer a este cierre."
            }
            val saved = payments.leerParaReconocer(idCash, venueId) ?: error("No se pudo releer la venta revisada.")
            check(saved.shiftMembership == original.shiftMembership && saved.localShiftSessionId == original.localShiftSessionId &&
                saved.cashDrawerSessionId == original.cashDrawerSessionId && saved.idempotencyKey == original.idempotencyKey) {
                "La pertenencia de la venta cambió durante su revisión."
            }
        }
        changed
    }

    /**
     * hz:876d904b:D2 · «Ya lo vi» de un reembolso que el SERVIDOR rechazó para siempre, desde «Registros de esta caja». Es la
     * misma salida que la caja vieja (`CloseBlockedByRefunds`): sin ella el cierre se quedaba «pendiente» para siempre.
     * Mismo predicado del cierre que el conteo y la página (sólo una obligación de ESTE cierre). Como el efectivo, la sesión se
     * vuelve a comprobar DESPUÉS de escribir: si cambió a media transacción (cambio de usuario, «Volver»), se deshace (Codex r1 #3).
     * El aviso del aparato se publica cuando la transacción ya se confirmó, nunca antes (Codex r1 #4).
     */
    suspend fun reconocerReembolsoEnCierreLocal(
        sessionId: String, idempotencyKey: String, venueId: String, staffId: String, sessionToken: String?,
        sigueEnElCierre: () -> Boolean,
    ): Int {
        fun vigente() = staffId.isNotBlank() && secureStorage.getVenueId() == venueId && secureStorage.getStaffId() == staffId &&
            secureStorage.getToken() == sessionToken && sigueEnElCierre()
        val changed = database.withTransaction {
            check(vigente()) { "La sesión cambió. Vuelve a abrir Caja para revisar el reembolso." }
            if (database.localShiftSessionDao().perteneceAlCierre(venueId, sessionId, "REFUND", idempotencyKey) != 1) return@withTransaction 0
            database.pendingRefundDao().reconocerRechazado(idempotencyKey, venueId, staffId, System.currentTimeMillis()).also {
                check(vigente()) { "La sesión cambió. Vuelve a abrir Caja para revisar el reembolso." }
            }
        }
        if (changed > 0) refundQueueRepository.refrescarConteos()
        return changed
    }

    private fun canonicalCashCount(value: BigDecimal): String? {
        if (value.signum() < 0 || value > MAX_CASH_COUNT) return null
        return try {
            value.setScale(2, RoundingMode.UNNECESSARY).toPlainString()
        } catch (_: ArithmeticException) {
            null
        }
    }

    private suspend fun findRecentlyClosedShift(venueId: String, shiftId: String): Shift? {
        return try {
            val response = apiService.getShiftHistory(venueId, pageSize = CLOSE_RECOVERY_LIMIT, pageNumber = 1)
            if (!response.isSuccessful) return null

            response.body()?.data
                ?.asSequence()
                ?.map { it.toDomain() }
                ?.firstOrNull { it.id == shiftId && it.status == ShiftStatus.CLOSED }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            Timber.w(error, "⚠️ Bounded shift close recovery read failed")
            null
        }
    }

    /**
     * Get shift history for venue
     *
     * Returns list of closed shifts ordered by most recent first.
     * Used to display shift history on Turnos screen (Square/Toast pattern).
     *
     * **NOTE**: Backend returns all shifts (OPEN + CLOSED), so we filter for CLOSED on Android side.
     *
     * 🔴 **PAGINA (5-sep-2026).** Antes pedía `pageSize = limit` en UNA sola llamada y leía sólo
     * `body.data`. El servidor **recorta** el `pageSize` a 50 (`TOPE_DE_TURNOS_POR_PAGINA` en
     * `shift.tpv.service.ts`) y lo dice en `meta`, que nadie leía: los reportes pedían 200 turnos,
     * recibían 50, y **comparaban periodos con una tercera parte de los datos sin avisar de nada**.
     * Un número más chico que el real se lee como una caída de ventas, no como un error.
     *
     * Ahora pide de 50 en 50 y sigue mientras el servidor diga que quedan páginas Y siga haciendo
     * falta. Tres frenos, y los tres son necesarios:
     *   • [limit] — lo que el llamador pidió.
     *   • [desde] — cuando el turno más viejo recibido ya es anterior al periodo, seguir es gastar
     *     red por turnos que se van a descartar en el filtro de arriba.
     *   • [TOPE_DE_PAGINAS] — tope duro. Un `meta` mentiroso (o un servidor que siempre diga que
     *     hay más) no puede volverse un bucle infinito contra la API en una terminal de 1 GB.
     *
     * Si `meta` viene nulo (servidor viejo) se queda en UNA página: el comportamiento de hoy.
     *
     * @param venueId Venue identifier for tenant isolation
     * @param limit Maximum number of shifts to return (default: 10)
     * @param desde Instante mínimo de interés. Los turnos se piden del más nuevo al más viejo, así
     *   que en cuanto llega uno anterior a esta marca, ya no hacen falta más páginas. `null` =
     *   sin corte por fecha.
     * @param porPagina Cuántos pedir de una vez; se siguen pidiendo páginas hasta [desde] o [limit].
     * @return Result with list of closed shifts or error
     */
    suspend fun getShiftHistory(
        venueId: String,
        limit: Int = 10,
        desde: java.time.Instant? = null,
        porPagina: Int = PAGE_SIZE_TURNOS
    ): Result<List<Shift>> {
        return try {
            Timber.d("📋 Fetching shift history for venue: $venueId (limit: $limit, desde: $desde)")

            val cerrados = mutableListOf<Shift>()
            var pagina = 1
            var recibidos = 0
            var paginasPedidas = 0

            // 🔴 Nunca MÁS de lo que el servidor va a dar (50) ni MÁS de lo que se pidió. Ese
            // segundo tope importa: la pantalla de Turnos pide 10, y subirla a 50 por página le
            // quintuplicaría el payload a una terminal de 1 GB para enseñar los mismos 10 renglones.
            val tamanoDePagina = minOf(PAGE_SIZE_TURNOS, porPagina, limit.coerceAtLeast(1))

            while (true) {
                // Backend returns paginated response: {success, data: [...], meta: {...}}
                val response = apiService.getShiftHistory(
                    venueId,
                    pageSize = tamanoDePagina,
                    pageNumber = pagina
                )
                paginasPedidas++

                if (!response.isSuccessful || response.body() == null) {
                    Timber.w("⚠️ Failed to fetch shift history: HTTP ${response.code()} (página $pagina)")
                    // 🔴 Un fallo a media paginación es un ERROR, no «lo que alcancé a traer».
                    // Devolver la lista parcial como éxito produciría exactamente el defecto que este
                    // arreglo mata: totales más chicos que la realidad, presentados como buenos.
                    return Result.Error(ApiException.HttpError(response.code(), response.message()))
                }

                val body = response.body()!!
                val enEstaPagina = body.data.map { it.toDomain() }
                recibidos += enEstaPagina.size
                cerrados += enEstaPagina.filter {
                    it.status == com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus.CLOSED
                }

                val hayMas = body.meta?.hayOtraPagina() == true
                // El último y no cualquiera: una caja abierta ayer sin red y subida hoy sale entre los de hoy, y detrás de ella faltan más.
                val alcanzaElCorte = desde != null && enEstaPagina.lastOrNull()?.let { esAnteriorA(it, desde) } == true
                val faltan = cerrados.size < limit

                if (!hayMas || !faltan || alcanzaElCorte || enEstaPagina.isEmpty()) {
                    Timber.d(
                        "✅ Fetched ${cerrados.size} closed shifts (out of $recibidos total) " +
                            "en $paginasPedidas página(s) | hayMas=$hayMas | corteFecha=$alcanzaElCorte"
                    )
                    break
                }

                if (paginasPedidas >= TOPE_DE_PAGINAS) {
                    // Se dice en voz alta: el resultado está truncado y quien lo lea tiene que saberlo.
                    Timber.w(
                        "⚠️ Tope de $TOPE_DE_PAGINAS páginas alcanzado con el servidor diciendo que hay más " +
                            "— la historia de turnos va TRUNCADA en ${cerrados.size} turnos"
                    )
                    break
                }

                pagina++
            }

            // Si entre dos páginas se abre un turno, la lista se recorre y uno vuelve a salir: repetido, la lista de cortes cierra la app.
            Result.Success(cerrados.distinctBy { it.id }.take(limit))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "❌ Network error fetching shift history")
            Result.Error(ApiException.NetworkError(e))
        }
    }

    /** `startTime` es ISO-8601; un turno con fecha ilegible NO corta la paginación (se ignora). */
    private fun esAnteriorA(shift: Shift, marca: java.time.Instant): Boolean =
        runCatching { java.time.Instant.parse(shift.startTime).isBefore(marca) }.getOrDefault(false)

    /**
     * Get current active shift for venue
     *
     * Returns the currently open shift, or null if no shift is active.
     * Used to display shift status banner on main screen.
     *
     * @param venueId Venue identifier for tenant isolation
     * @param topeMs Cuánto se espera cada pregunta al servidor; null = el tiempo límite normal de la red. Al vencer es como no tener
     *   red y cada paso resuelve con lo que ya sabía: un 403 recibido se queda (hz:ce2d6088:D1).
     * @return Result with current shift (or null if no shift open) or error
     */
    suspend fun getCurrentShift(venueId: String, topeMs: Long? = null): Result<Shift?> {
        val local = proyeccionLocalDeCaja(venueId)
        if (local != null && (local.openingStatus != "CONFIRMED" ||
                (local.localStatus != "OPEN" && local.closeStatus != "CONFIRMED"))) {
            // D65: un cierre que sólo se OBSERVÓ (lo hizo otro aparato) no deja gesto de este aparato pendiente: se vuelve a
            // preguntar, para ver la caja que el negocio abrió después. Lo demás conserva su proyección sin tocar la red.
            if (!esCierreRemotoObservado(local)) return Result.Success(proyectar(local))
            return cajaDelNegocioTrasCierreRemoto(venueId, local, topeMs)
        }
        return try {
            Timber.d("🔍 Fetching current shift for venue: $venueId")

            val response = conTope(topeMs) { apiService.getCurrentShift(venueId) }
            // D24: sin `shifts:read` (Cocina) el servidor no enseña la caja con cifras; la terminal igual se pasa a la abierta.
            if (response.code() == 403) cajaDelNegocioSinVerTurnos(venueId, local, topeMs)?.let { return it }

            if (response.isSuccessful) {
                // Extract shift from wrapper response
                val shiftDto = response.body()?.shift
                check(shiftDto == null || shiftDto.venueId == venueId) { "La caja recibida pertenece a otra sucursal." }
                if (shiftDto != null && shiftDto.status in listOf("CLOSING", "CLOSED")) {
                    // La respuesta corresponde a la identidad leída ANTES de HTTP, nunca a B que apareció después.
                    if (local != null && local.serverShiftId == shiftDto.id) observarCierreRemoto(local, shiftDto.status)
                    runCatching { cachedShiftDao.cacheShift(com.jaac.avoqado_tpv.core.data.local.entities.CachedShiftEntity.fromDomain(shiftDto.toDomain(), venueId)) }
                        .onFailure { Timber.w(it, "La observación de cierre sigue durable aunque no se cacheen los totales.") }
                    val current = proyeccionLocalDeCaja(venueId)
                    return Result.Success(current?.let(::proyectar) ?: shiftDto.toDomain())
                }
                var sinConfirmar = false
                if (local?.localStatus == "OPEN" && local.openingStatus == "CONFIRMED" &&
                    local.closeOperationId == null && local.serverShiftId != null && shiftDto?.id != local.serverShiftId) {
                    val authority = autoridadLocal(venueId, "shifts:read")
                    val stateResponse = try {
                        conTope(topeMs) { apiService.getKnownShiftState(venueId, local.serverShiftId) }.also(::siContesto)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                      catch (error: Exception) {
                        Timber.w(error, "No se pudo confirmar el estado de la caja identificada; se conserva la captura local.")
                        sinConfirmar = true
                        null
                    }
                    verificarAutoridad(authority, "shifts:read")
                    val known = stateResponse?.takeIf { it.isSuccessful }?.body()
                    if (known?.id == local.serverShiftId && known.venueId == venueId && known.status in listOf("CLOSING", "CLOSED"))
                        observarCierreRemoto(local, requireNotNull(known.status), authority)
                }
                if (shiftDto == null && local?.localStatus == "OPEN") {
                    // Ausencia de current no demuestra un cierre de nuestra sesión identificada.
                    return Result.Success(proyeccionLocalDeCaja(venueId)?.let(::proyectar)?.copy(sinConfirmar = sinConfirmar))
                }
                if (shiftDto != null && shiftDto.status == "OPEN") {
                    val saved = registrarCajaRemotaConocida(venueId, shiftDto)
                    if (saved is Result.Error) return saved
                    val original = saved.getOrThrow()
                    // La foto remota vieja no deshace un cierre local de ESA caja.
                    if (original.localStatus != "OPEN" || original.serverShiftId != shiftDto.id)
                        return Result.Success(proyectar(original).copy(sinConfirmar = sinConfirmar))
                }
                val shift = shiftDto?.toDomain()?.copy(localShiftSessionId = database.localShiftSessionDao().abierta(venueId)?.localSessionId)

                if (shift != null) {
                    Timber.d("✅ Found active shift: ${shift.id}, Staff: ${shift.staffName}")
                    // Cache the open shift so the payment shift check (and WelcomeScreen) can fall
                    // back to it when the backend is unreachable. runCatching so a cache write can
                    // never break the live fetch path.
                    runCatching {
                        cachedShiftDao.cacheShift(
                            com.jaac.avoqado_tpv.core.data.local.entities.CachedShiftEntity.fromDomain(shift, venueId)
                        )
                    }.onFailure { Timber.w(it, "⚠️ Failed to cache shift") }
                } else {
                    Timber.d("ℹ️ No active shift found")
                    // Backend authoritatively reports no open shift — drop any stale cache so the
                    // offline fallback can't later resurrect a shift that was already closed.
                    runCatching { cachedShiftDao.clearCache(venueId) }
                        .onFailure { Timber.w(it, "⚠️ Failed to clear stale shift cache") }
                }

                Result.Success(shift)
            } else {
                Timber.w("⚠️ Failed to get current shift: HTTP ${response.code()}")
                Result.Error(ApiException.HttpError(response.code(), response.message()))
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
          catch (e: Exception) {
            Timber.e(e, "❌ Network error fetching current shift")
            Result.Error(ApiException.NetworkError(e))
        }
    }

    /**
     * D65 (13-nov, PAX): la caja de esta terminal se cerró en OTRO aparato y el negocio abrió otra. Antes, la marca «en revisión»
     * de ese cierre observado tapaba la caja nueva y la terminal rechazaba ventas («Abre la caja antes de iniciar otra venta»)
     * hasta que alguien hacía «Abrir nueva caja» → «Usar la caja vinculada». El turno es del negocio: la terminal usa sola la
     * caja abierta que contesta el servidor, como hacía ese paso manual (sin crear otra caja ni tocar la cerrada).
     * Sin red, o si el servidor no tiene otra caja abierta, se sigue viendo la cerrada, igual que antes.
     */
    private suspend fun cajaDelNegocioTrasCierreRemoto(venueId: String, local: LocalShiftSessionEntity, topeMs: Long?): Result<Shift?> {
        val caja = try {
            conTope(topeMs) { preguntarCajaDelNegocio(venueId, conocida = null) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
          catch (error: Exception) {
            Timber.w(error, "D65: no se pudo preguntar por la caja del negocio; se conserva la caja cerrada.")
            return Result.Success(proyectar(local).copy(sinConfirmar = true))
        }
        val remote = caja?.abierta
        if (remote == null || remote.venueId != venueId || remote.status != "OPEN" || remote.id == local.serverShiftId)
            return Result.Success(proyectar(local))
        val saved = registrarCaja(venueId, remote, caja.evidencia)
        if (saved is Result.Error) return Result.Success(proyectar(local))
        val row = saved.getOrThrow()
        if (row.localStatus != "OPEN" || row.serverShiftId != remote.id) return Result.Success(proyectar(row))
        // D24: sin cifras (Cocina) se enseña la caja de este aparato; no se guardan en caché totales que no llegaron.
        val shift = caja.completa?.toDomain()?.copy(localShiftSessionId = row.localSessionId) ?: return Result.Success(proyectar(row))
        runCatching { cachedShiftDao.cacheShift(com.jaac.avoqado_tpv.core.data.local.entities.CachedShiftEntity.fromDomain(shift, venueId)) }
            .onFailure { Timber.w(it, "⚠️ Failed to cache shift") }
        return Result.Success(shift)
    }

    /**
     * D65: el único escritor es [observarCierreRemoto]: CLOSED + REVIEW sin gesto de cierre de este aparato.
     * D24 (N86 de Testarudo, 22-nov): también una caja «vinculada» (`ADOPTED`) sin aceptar. Antes se excluía y la terminal se
     * quedaba para siempre en «Caja cerrada o cerrándose en otro aparato» con la caja de ayer, aunque el negocio tuviera otra
     * abierta. Una vinculada que ESTE aparato cerró trae su `closeOperationId` y sigue fuera, como cualquier cierre propio.
     */
    private fun esCierreRemotoObservado(row: LocalShiftSessionEntity) =
        row.localStatus == "CLOSED" && row.closeOperationId == null && row.closeStatus == "REVIEW" &&
            row.openingStatus == "CONFIRMED" && row.serverShiftId != null

    /** D24: lo que el servidor dijo de la caja del negocio. [completa] (con cifras) sólo si vino de GET /shift. */
    private inner class CajaDelNegocio(
        val abierta: com.jaac.avoqado_tpv.features.shift.data.dto.ShiftIdentityDto?,
        val conocida: com.jaac.avoqado_tpv.features.shift.data.dto.KnownShiftState?,
        val completa: com.jaac.avoqado_tpv.features.shift.data.dto.ShiftDto?,
    ) {
        val evidencia: String get() = localGson.toJson(completa ?: abierta)
    }

    /** hz:6e9bf65f:D1: un 502-504 o 520-527 lo contesta el borde, no Avoqado: es lo mismo que no tener respuesta. */
    private fun siContesto(respuesta: retrofit2.Response<*>) {
        if (ApiException.HttpError(respuesta.code(), "").servidorNoContesto) throw java.io.IOException("HTTP ${respuesta.code()}")
    }

    /** Sólo corta la pregunta a la red, nunca una escritura de Room; vencido el tope, cada quien lo trata como la falla de red que ya sabía tratar. */
    private suspend fun <T> conTope(topeMs: Long?, pregunta: suspend () -> T): T =
        if (topeMs == null) pregunta()
        else (kotlinx.coroutines.withTimeoutOrNull(topeMs) { listOf(pregunta()) } ?: throw java.io.IOException("Sin respuesta en $topeMs ms")).single()

    private fun cajaApagada() = secureStorage.contains("enable_shifts") && !secureStorage.getBoolean("enable_shifts", true)

    /** D24: la ruta sin cifras (permiso de cobrar). null = no se supo (sin red, 403, o un SERVIDOR sin la ruta: 404). */
    private suspend fun cajaSinCifras(venueId: String, conocida: String?, exigeRespuesta: Boolean = false): CajaDelNegocio? =
        apiService.getShiftIdentity(venueId, conocida).also { if (exigeRespuesta) siContesto(it) }.takeIf { it.isSuccessful }?.body()?.let { CajaDelNegocio(it.shift, it.known, null) }

    /**
     * D65/D24: cuál caja del negocio está abierta y, con [conocida], cómo está esa. Primero lo de siempre (GET /shift y el estado
     * de la conocida, con `shifts:read`); si el servidor contesta 403, la ruta sin cifras. null = no se supo.
     */
    private suspend fun preguntarCajaDelNegocio(venueId: String, conocida: String?): CajaDelNegocio? {
        val actual = apiService.getCurrentShift(venueId).also(::siContesto)
        // D24: con Caja apagada no se pregunta por la caja sin cifras (Codex r1 #9 y r2 #6: también tras un cierre observado).
        if (actual.code() == 403) return if (cajaApagada()) null else cajaSinCifras(venueId, conocida, exigeRespuesta = true)
        if (!actual.isSuccessful) return null
        val completa = actual.body()?.shift
        val estado = if (conocida != null && completa?.status == "OPEN" && completa.id != conocida)
            apiService.getKnownShiftState(venueId, conocida).takeIf { it.isSuccessful }?.body() else null
        return CajaDelNegocio(completa?.comoIdentidad(), estado, completa)
    }

    /**
     * D65: con la caja [vieja] abierta aquí, sólo se cambia de caja si el servidor tiene OTRA abierta Y dice que la de aquí está
     * CERRADA. Un «cerrándose» (CLOSING) no se observa: ese cierre puede deshacerse y la caja volver a OPEN (Codex r2 #2).
     */
    private suspend fun pasarSiLaViejaCerro(venueId: String, local: LocalShiftSessionEntity, vieja: String, caja: CajaDelNegocio): Boolean {
        val remote = caja.abierta
        if (remote == null || remote.venueId != venueId || remote.status != "OPEN" || remote.id == vieja) return false
        val known = caja.conocida
        // La autoridad se captura DESPUÉS de las preguntas: si alguna renovó el token (401 → sesión renovada), no se descarta una
        // respuesta buena ni el cobro queda en la caja vieja (Codex r3 #2). Las escrituras la vuelven a revisar en su
        // transacción; otra sucursal o una sesión sin permiso de cobrar ni de ver turnos siguen sin escribir nada.
        val authority = autoridadParaVerLaCaja(venueId)
        if (known?.id != vieja || known.venueId != venueId || known.status != "CLOSED") return false
        observarCierreRemoto(local, "CLOSED", authority)
        registrarCaja(venueId, remote, caja.evidencia)
        return true
    }

    /**
     * D24 (N86 de Testarudo, 22-nov): GET /shift dijo 403 porque quien está dentro no tiene `shifts:read` (Cocina). La ruta sin
     * cifras dice cuál caja está abierta y la terminal se pasa a ella igual que con el permiso: si la de aquí está abierta, sólo
     * cuando el servidor la da por CERRADA; si no hay una abierta aquí, usa la del negocio. null = no se supo (el 403 de siempre).
     */
    private suspend fun cajaDelNegocioSinVerTurnos(venueId: String, local: LocalShiftSessionEntity?, topeMs: Long?): Result<Shift?>? = try {
        val abiertaAqui = local?.takeIf { it.localStatus == "OPEN" }
        val vieja = abiertaAqui?.serverShiftId
        when {
            // Codex r1 #9: con Caja apagada no se guarda ninguna caja.
            cajaApagada() -> null
            abiertaAqui != null && vieja == null -> null
            else -> conTope(topeMs) { cajaSinCifras(venueId, vieja) }?.let { usarCajaSinCifras(venueId, abiertaAqui, vieja, it) }
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
      catch (error: Exception) {
        Timber.w(error, "D24: no se pudo usar la caja del negocio sin `shifts:read`; se conserva la caja de este aparato.")
        null
    }

    private suspend fun usarCajaSinCifras(
        venueId: String, abiertaAqui: LocalShiftSessionEntity?, vieja: String?, caja: CajaDelNegocio,
    ): Result<Shift?>? {
        val remote = caja.abierta?.takeIf { it.venueId == venueId }
        if (abiertaAqui != null && vieja != null) {
            // Codex r1 #1: la de aquí sigue siendo la abierta del negocio. Se confirma (sin cifras) y el cobro sigue. Codex r2 #2:
            // el servidor lee la abierta y la conocida por separado; si en medio se cerró, la conocida lo dice y no se confirma.
            val conocida = caja.conocida
            if (remote?.id == vieja && remote.status == "OPEN" && conocida?.id == vieja && conocida.status == "OPEN") {
                // Codex código r3 #3: la misma caja por la ruta sin cifras también rellena el fondo que faltaba (sólo si lo ve).
                if (abiertaAqui.startingCash == null && remote.startingCash != null) registrarCaja(venueId, remote, caja.evidencia)
                return Result.Success(proyectar(sinFondoSiNoVe(database.localShiftSessionDao().leer(venueId, abiertaAqui.localSessionId) ?: abiertaAqui)))
            }
            if (pasarSiLaViejaCerro(venueId, abiertaAqui, vieja, caja))
                return database.localShiftSessionDao().abierta(venueId)?.takeIf { it.serverShiftId == remote?.id }?.let { Result.Success(proyectar(it)) }
            // Codex r1 #2: la de aquí se cerró y el negocio no tiene otra: se ve cerrada, con «Abrir nueva caja».
            val known = caja.conocida
            if (caja.abierta == null && known?.id == vieja && known.venueId == venueId && known.status == "CLOSED") {
                observarCierreRemoto(abiertaAqui, "CLOSED", autoridadParaVerLaCaja(venueId))
                return Result.Success(proyeccionLocalDeCaja(venueId)?.let(::proyectar))
            }
            return null
        }
        // Codex r1 #2: el servidor dice que el negocio no tiene caja abierta: «Abrir caja» (con PIN si hace falta).
        if (caja.abierta == null) {
            runCatching { cachedShiftDao.clearCache(venueId) }.onFailure { Timber.w(it, "⚠️ Failed to clear stale shift cache") }
            return Result.Success(null)
        }
        if (remote == null || remote.status != "OPEN") return null
        val row = registrarCaja(venueId, remote, caja.evidencia).getOrNull() ?: return null
        return if (row.localStatus == "OPEN" && row.serverShiftId == remote.id) Result.Success(proyectar(row)) else null
    }

    /**
     * D65: antes de reclamar un cobro de la tablet se confirma una vez con el servidor, con tope, cuál es la caja del negocio.
     * - Sin caja abierta aquí: la consulta de siempre ([getCurrentShift]), que ya sabe usar la caja nueva tras un cierre observado.
     * - Con caja abierta aquí (Codex r1 #1: el cobro quedaba ligado a ella aunque el servidor ya la hubiera cerrado): sólo se
     *   cambia de caja si el servidor tiene OTRA abierta Y dice que la de aquí está CERRADA. Un «cerrándose» (CLOSING) no se
     *   observa desde aquí: ese cierre puede deshacerse y la caja volver a OPEN (Codex r2 #2).
     * Quien llama no la usa con la terminal ocupada (Codex r2 #1). Sin red o sin respuesta a tiempo no cambia nada.
     */
    suspend fun consultarCajaDelNegocio(venueId: String, topeMs: Long = 5_000L) {
        try {
            if (secureStorage.contains("enable_shifts") && !secureStorage.getBoolean("enable_shifts", true)) return
            val local = database.localShiftSessionDao().abierta(venueId)
            if (local == null) {
                kotlinx.coroutines.withTimeoutOrNull(topeMs) { getCurrentShift(venueId) }
                return
            }
            val vieja = local.serverShiftId
            if (local.openingStatus != "CONFIRMED" || local.closeOperationId != null || vieja == null) return
            kotlinx.coroutines.withTimeoutOrNull(topeMs) {
                // D24: si GET /shift da 403 (Cocina), la ruta sin cifras contesta las dos preguntas a la vez.
                val caja = preguntarCajaDelNegocio(venueId, conocida = vieja) ?: return@withTimeoutOrNull
                pasarSiLaViejaCerro(venueId, local, vieja, caja)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
          catch (error: Exception) { Timber.w(error, "D65: no se pudo consultar la caja del negocio antes de admitir el cobro.") }
    }

    private suspend fun observarCierreRemoto(original: LocalShiftSessionEntity, status: String,
        authority: LocalShiftAuthority = autoridadParaVerLaCaja(original.venueId)) {
        // D24: en llano y sin el estado crudo («(CLOSED)») que veía el cajero.
        val texto = if (status == "CLOSING") "Esta caja se está cerrando en otro aparato. Este aparato no capturó su conteo."
            else "Esta caja se cerró en otro aparato. Este aparato no capturó su conteo."
        val changed = database.withTransaction {
            verificarParaVerLaCaja(authority)
            val n = database.localShiftSessionDao().observarCierreRemoto(original.venueId, original.localSessionId,
                requireNotNull(original.serverShiftId), texto, System.currentTimeMillis())
            verificarParaVerLaCaja(authority)
            n
        }
        if (changed == 1) _shiftChanges.tryEmit(Unit)
    }

    /**
     * Last known OPEN shift from the local cache, or null. Reads cache only — never hits network.
     *
     * Offline fallback for the payment shift check: when [getCurrentShift] fails with a
     * NetworkError and the venue has opted into offline card payments
     * (requireAvoqadoServerForCardPayment=false), the payment flow uses this so a shifts-enabled
     * venue can still charge while the backend is unreachable. Returns null when there's no cache
     * or the cached shift is not OPEN. The cache is kept fresh by [getCurrentShift] on every
     * successful fetch (open shift cached, no-shift clears it).
     */
    suspend fun getCachedOpenShift(venueId: String): Shift? {
        proyeccionLocalDeCaja(venueId)?.let { local ->
            if (local.localStatus == "OPEN") return proyectar(local)
            if (local.openingStatus != "CONFIRMED" || local.closeStatus != "CONFIRMED") return null
        }
        val cached = cachedShiftDao.getCachedShift(venueId)
        return if (cached != null && cached.isOpen()) {
            Timber.d("📦 Using cached OPEN shift ${cached.id} (cached ${cached.minutesSinceCached()} min ago)")
            cached.toDomainPartial()
        } else {
            null
        }
    }

    /** T1 sólo guarda. T2 conecta los callers a este núcleo y a UN coordinador, antes de instalar B2. */
    suspend fun guardarAperturaLocal(
        venueId: String, staffId: String, startingCash: BigDecimal, stationId: String? = null,
    ): Result<LocalShiftSessionEntity> = resultadoLocal {
        val cash = canonicalCashCount(startingCash) ?: error("El fondo no es válido.")
        val authority = autoridadLocal(venueId, "tpv-shifts:create")
        check(authority.staffId == staffId && authority.shiftsEnabled == true) { "Verifica la sesión y la configuración de Caja." }
        database.withTransaction {
            verificarAutoridad(authority, "tpv-shifts:create")
            val dao = database.localShiftSessionDao()
            val existing = dao.abierta(venueId)
            if (existing != null) {
                verificarAutoridad(authority, "tpv-shifts:create")
                return@withTransaction existing
            }
            val id = CuidV1.next()
            val now = System.currentTimeMillis()
            // hz:ce2d6088:D3: una rechazada va antes que ésta; cuando ésta avance ya no se podrá mandar. Si la rechaza otra vez, no la detiene.
            dao.reenviarAperturasRechazadas(venueId, dao.ultimaSinRechazar(venueId), now)
            val createdAt = maxOf(now, (dao.ultima(venueId)?.createdAt ?: 0L) + 1)
            val openedAt = java.time.Instant.ofEpochMilli(now).toString()
            val row = LocalShiftSessionEntity(
                localSessionId = id, venueId = venueId, openingKind = "LOCAL", openingOperationId = id,
                openingRequestJson = localGson.toJson(OpenShiftRequest(venueId, staffId, cash.toDouble(), stationId,
                    operationId = id, localId = id, openedAt = openedAt, isOfflineReplay = true,
                    firmaDeAutor = secureStorage.getFirmaDeAutor()?.takeIf(String::isNotBlank))),
                openingStatus = "PENDING", originalOpenedAt = openedAt, startingCash = cash,
                openedByStaffId = staffId, localStatus = "OPEN", createdAt = createdAt, updatedAt = now,
            )
            dao.insertar(row)
            verificarAutoridad(authority, "tpv-shifts:create")
            row
        }
    }

    /**
     * hz:ce2d6088:D3 · Una persona pide volver a mandar una caja cuya apertura rechazó el SERVIDOR. Sólo toca Room: no espera a la red.
     * `true` si quedó formada otra vez; qué decir en la pantalla lo contesta [avisoDeLaApertura].
     */
    suspend fun reenviarCajaRechazada(venueId: String, localSessionId: String): Boolean {
        val dao = database.localShiftSessionDao()
        val reenviada = database.withTransaction {
            val row = dao.leer(venueId, localSessionId)?.takeIf { it.openingStatus == "REVIEW" } ?: return@withTransaction false
            val ultima = dao.ultimaSinRechazar(venueId)
            row.createdAt > ultima && dao.reenviarAperturasRechazadas(venueId, ultima, System.currentTimeMillis()) > 0
        }
        if (reenviada) {
            despertarReplay(venueId, localSessionId, nuevaIntencion = true)
            _shiftChanges.tryEmit(Unit)
        }
        return reenviada
    }

    /**
     * hz:ce2d6088:D3 · Lo que «Registros de esta caja» dice de la apertura, leído de la fila y no de lo que pasó al tocar: con la ventana abierta el
     * SERVIDOR la puede volver a rechazar (Codex código r1 #2). [reenviada]: desde esta ventana se volvió a mandar.
     */
    suspend fun avisoDeLaApertura(venueId: String, localSessionId: String, reenviada: Boolean): String? {
        val dao = database.localShiftSessionDao()
        val row = dao.leer(venueId, localSessionId) ?: return null
        return when {
            row.openingStatus == "REVIEW" -> if (row.createdAt > dao.ultimaSinRechazar(venueId)) TEXTO_CAJA_SE_PUEDE_REENVIAR else TEXTO_CAJA_YA_NO_SE_REENVIA
            !reenviada -> null
            row.openingDisposition == "ADOPTED" -> row.adoptionNotice // «Ya había una caja abierta con fondo…»: la ligó a la de otro aparato
            row.openingStatus == "CONFIRMED" -> TEXTO_CAJA_ACEPTADA
            row.lastError?.startsWith(APERTURA_SIN_PERMISO) == true -> TEXTO_CAJA_ESPERA_A_QUIEN_PUEDA
            else -> TEXTO_CAJA_REENVIADA
        }
    }

    suspend fun guardarCierreLocal(
        venueId: String, localSessionId: String, action: CashReconciliationAction? = null, countedCash: BigDecimal? = null,
        /** D3: [preguntarAntesDeCerrar] no obtuvo respuesta de Avoqado; sólo cambia lo que dice el mensaje. */
        sinRespuesta: Boolean = false,
        /** Permisos 4d-3: el PIN del gerente para ESTA caja (sin él, la sesión necesita «Cerrar caja»). */
        autorizacion: AutorizacionDeCierre? = null,
    ): Result<LocalShiftSessionEntity> = resultadoLocal {
        val count = conteoLocal(action, countedCash)
        val authority = autoridadDelCierre(venueId, autorizacion)
        try { database.withTransaction {
            verificarAutoridadDelCierre(authority, autorizacion)
            val dao = database.localShiftSessionDao()
            val original = dao.leer(venueId, localSessionId) ?: error("No se encontró la caja guardada en este aparato.")
            if (original.closeOperationId != null) {
                verificarAutoridadDelCierre(authority, autorizacion)
                return@withTransaction original
            }
            check(original.localStatus == "OPEN") { "La caja ya está cerrada en este aparato." }
            // Codex plan r4 #4 (antes r3 H4): el PIN se pidió para UNA caja del servidor; si la de este aparato ya es otra, no se guarda.
            if (autorizacion != null) check(original.serverShiftId == autorizacion.shiftId) { "La caja cambió. Vuelve a abrir Caja." }
            // PENDING/SYNCING de la cola ya representa el dinero. Una ejecución todavía capaz de autorizar no.
            val intentos = dao.intentosSinRepresentar(venueId, localSessionId)
            val remotas = dao.ejecucionesRemotas(venueId, localSessionId)
            if (intentos != 0 || remotas != 0) throw CierreBloqueado(intentos, remotas)
            // Con PIN, el cierre usa el `operationId` con que se pidió (la autorización está atada a él).
            val id = autorizacion?.operationId ?: CuidV1.next()
            val now = System.currentTimeMillis()
            val closedAt = java.time.Instant.ofEpochMilli(now).toString()
            val request = LocalCloseShiftRequest(venueId, id, closedAt, authority.staffId, original.openingOperationId, action, count,
                autorizacionDelCierre = autorizacion?.let { AutorizacionDelCierreBody(it.token) })
            check(dao.cerrar(venueId, localSessionId, id, localGson.toJson(request), closedAt, count, action?.name,
                authority.staffId, now, if (original.openingDisposition == "ADOPTED") "REVIEW" else "PENDING") == 1) {
                "La caja cambió. Vuelve a abrir Caja."
            }
            val saved = dao.leer(venueId, localSessionId) ?: error("No se pudo releer el cierre guardado.")
            verificarAutoridadDelCierre(authority, autorizacion)
            saved
        } } catch (bloqueado: CierreBloqueado) {
            // 9e #4c: las aprobadas sin registrar siguen bloqueando, pero con su propio texto (no están en duda). 9e r5a (AJENO de
            // Codex r5): bloquea el COUNT de arriba; las candidatas y su JSON sólo se leen aquí, fuera de la transacción, con
            // conexión y sólo para elegir el texto (sin conexión el texto es el mismo con o sin ellas).
            // Task 11 (DP4): los aprobados del motor sin registrar cuentan igual, con el mismo texto. Task 16 (rutas A4/A5): los que
            // el registrador ya no puede registrar solo (contexto inválido o atorados) dicen que se avise al gerente o a soporte.
            val delMotor = if (sinRespuesta || bloqueado.intentos == 0) emptyList()
                else database.localShiftSessionDao().aprobadasDelMotorSinRegistrar(venueId, localSessionId)
            // r7: la compuerta del registro exige apertura CONFIRMED y la pasada sólo reintenta PENDING/SYNCING: con la apertura en REVIEW
            // (o ilegible) ningún folio del motor de esta caja se registra solo, aunque su fila lo parezca.
            val aperturaViva = delMotor.isEmpty() ||
                database.localShiftSessionDao().leer(venueId, localSessionId)?.openingStatus in listOf("CONFIRMED", "PENDING", "SYNCING")
            val seRegistraSola = { f: com.avoqado.cobropropio.libreta.IntentoEntity ->
                aperturaViva && com.jaac.avoqado_tpv.features.payment.data.ledger.LedgerApprovalRecovery.seRegistraSolaDelMotor(f) }
            val aprobadas = if (sinRespuesta || bloqueado.intentos == 0) 0
                else (database.localShiftSessionDao().aprobadasQueSeRegistranSolas(venueId, localSessionId) +
                    delMotor.count(seRegistraSola))
                    .coerceAtMost(bloqueado.intentos)
            val atoradas = delMotor.count { !seRegistraSola(it) }
                .coerceAtMost(bloqueado.intentos - aprobadas)
            error(com.jaac.avoqado_tpv.features.shift.domain.textoDelCierreBloqueado(
                bloqueado.intentos - aprobadas - atoradas, bloqueado.remotas, sinRespuesta, aprobadas, atoradas))
        }
    }

    /** El cierre no se guarda: lo que lo bloqueó, para elegir el texto fuera de la transacción. */
    private class CierreBloqueado(val intentos: Int, val remotas: Int) : Exception()

    /**
     * hz:f0b1dac7:D1 (Codex r4 #3, r5 #3): el cierre en $0.00 de Mesas va EN VIVO (sin la cola). Sale con la caja abierta aquí Y ya
     * confirmada por el SERVIDOR, y lleva su `cashDrawerSessionId` si lo conoce: si el SERVIDOR ya la cerró, la venta queda aparte. Una caja
     * abierta en otro aparato puede llegar sin él (Codex r7 #1): sale igual y el SERVIDOR la pone en su caja abierta, como antes.
     * Éxito = la caja (`null` sin sistema de turnos o sin el dato); falla = el motivo para la cajera.
     */
    suspend fun cajaParaCerrarEnVivo(venueId: String): kotlin.Result<String?> = try {
        database.withTransaction {
            val authority = autoridadLocal(venueId, "payments:create")
            val abierta = database.localShiftSessionDao().abierta(venueId)
            when {
                authority.shiftsEnabled == false -> kotlin.Result.success(null)
                authority.shiftsEnabled == null -> kotlin.Result.failure(IllegalStateException("No se pudo leer la configuración de Caja."))
                abierta == null -> kotlin.Result.failure(IllegalStateException("Abre la caja antes de iniciar otra venta."))
                abierta.openingStatus != "CONFIRMED" || abierta.serverShiftId.isNullOrBlank() ->
                    kotlin.Result.failure(IllegalStateException(CAJA_SE_ESTA_ABRIENDO))
                else -> kotlin.Result.success(abierta.cashDrawerSessionId?.takeIf { it.isNotBlank() })
            }
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        kotlin.Result.failure(IllegalStateException(e.message?.takeIf { it.isNotBlank() } ?: "No se pudo revisar la caja."))
    }

    /** Base transaccional para T0; NO sustituye las guardas del SDK ni admite sus callbacks ya aceptados. */
    suspend fun <T> guardarNuevaObligacionDeCaja(
        venueId: String, isRefund: Boolean = false, terminalRequestId: String? = null, guardar: suspend (ShiftBelonging) -> T,
    ): T {
        val permission = if (isRefund) "payments:refund" else "payments:create"
        val authority = autoridadLocal(venueId, permission)
        return database.withTransaction {
            verificarAutoridad(authority, permission)
            val inbox = terminalRequestId?.let { database.remotePaymentRequestDao().getById(it) }
            check(inbox == null || inbox.venueId == venueId) { "La solicitud pertenece a otra sucursal." }
            val captured = inbox?.takeIf { it.status == "PROCESSING" }?.let {
                ShiftBelonging.fromStored(it.shiftMembership, it.localShiftSessionId, null, it.cashDrawerSessionId)
            }?.takeIf { it.kind != "UNKNOWN" }
            if (captured == null) check(authority.shiftsEnabled != null) { "No se pudo leer la configuración de Caja." }
            val open = database.localShiftSessionDao().abierta(venueId)
            val belonging = captured ?: when {
                authority.shiftsEnabled == false -> ShiftBelonging("NO_SHIFT_SYSTEM")
                open != null -> ShiftBelonging("MANAGED", open.localSessionId, open.serverShiftId, open.cashDrawerSessionId)
                isRefund -> ShiftBelonging("UNKNOWN") // La devolución nunca hereda la caja de su pago original.
                else -> error("Abre la caja antes de iniciar otra venta.")
            }
            val restored = if (belonging.kind == "MANAGED") {
                val session = database.localShiftSessionDao().leer(venueId, requireNotNull(belonging.localSessionId))
                    ?: error("No se encontró la caja original de la operación.")
                check(session.localStatus == "OPEN") { "La caja original ya está cerrada. No se inició otra operación." }
                belonging.copy(serverShiftId = session.serverShiftId, cashDrawerSessionId = session.cashDrawerSessionId)
            } else belonging
            val saved = guardar(restored)
            verificarAutoridad(authority, permission)
            saved
        }
    }

    /** Lookup acotado, sólo lectura: un dueño existente nunca se readmite como otro cobro. */
    suspend fun pagoTieneDueno(venueId: String, key: String?, reference: String): Boolean = database.withTransaction {
        database.pendingPaymentDao().tieneDueno(venueId, key, reference) ||
            (key?.let { database.paymentAttemptDao().getById(it) }?.venueId == venueId)
    }

    /**
     * 🔴 a1ff27: la fila guardada de ESTA venta ya no se sube sola (la cola la dejó FAILED o la marcó para revisión): el
     * dinero está en el cajón y el servidor no lo tiene, así que alguien debe revisarla.
     */
    suspend fun pagoGuardadoNecesitaRevision(venueId: String, reference: String): Boolean {
        val row = database.pendingPaymentDao().findByReference(reference, venueId) ?: return false
        return row.syncStatus == com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity.SYNC_STATUS_FAILED || row.requiereRevision
    }

    /** Compara el contrato original sin tocar el dueño ni tomar referencias de la sesión actual. */
    suspend fun contratoDelPagoGuardadoCoincide(context: com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext,
        reference: String): Boolean = database.withTransaction {
        val row = database.pendingPaymentDao().findByReference(reference, context.venueId) ?: return@withTransaction false
        val orderId = when (context) {
            is com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext.FastPayment -> null
            is com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext.OrderPayment -> context.orderId
            is com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext.AngelPayPayment -> context.orderId
            is com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext.RefundPayment -> return@withTransaction false
        }
        val processor = if (context is com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext.AngelPayPayment) "ANGELPAY" else "BLUMON"
        runCatching {
            !context.idempotencyKey.isNullOrBlank() && row.idempotencyKey == context.idempotencyKey &&
                row.amount.toBigDecimal().compareTo(context.amount) == 0 && row.tip.toBigDecimal().compareTo(context.tip) == 0 &&
                row.orderId == orderId && row.paymentProcessor == processor && row.terminalPaymentRequestId == context.terminalPaymentRequestId &&
                (context.shiftMembership == "UNKNOWN" || (context.shiftMembership == row.shiftMembership &&
                    context.localShiftSessionId == row.localShiftSessionId && context.cashDrawerSessionId == row.cashDrawerSessionId))
        }.getOrDefault(false)
    }

    /** Callback/recuperación: restaura el dueño ya aceptado, sin exigir OPEN ni consultar el modo actual. */
    suspend fun restaurarContextoDelIntento(context: com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext):
        com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext {
        val key = context.idempotencyKey ?: return context
        val row = database.paymentAttemptDao().getById(key) ?: return context
        check(row.venueId == context.venueId) { "La operación pertenece a otra sucursal." }
        val contract = row.checkHandoff(context)
        if (contract.conflict != null) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                database.pendingPaymentDao().noteHandoffConflict(row.venueId, row.attemptId, "handoff_contrato_contradictorio:${contract.conflict}")
            }
            error("El registro no coincide con su intento original. La evidencia permanece guardada para revisión.")
        }
        val snapshot = runCatching { com.google.gson.JsonParser.parseString(row.paymentContextJson).asJsonObject }.getOrNull()
        fun text(name: String): String? = runCatching { snapshot?.get(name)?.takeUnless { it.isJsonNull }?.asString }.getOrNull()
        val captured = ShiftBelonging.fromStored(row.shiftMembership, row.localShiftSessionId, null, row.cashDrawerSessionId)
        val coherent = snapshot != null && (row.shiftMembership == "UNKNOWN" ||
            (text("shiftMembership") == row.shiftMembership && text("localShiftSessionId") == row.localShiftSessionId &&
                text("cashDrawerSessionId") == row.cashDrawerSessionId))
        if (!coherent) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                database.paymentAttemptDao().anotarProblemaDeSnapshot(row.venueId, row.attemptId, "snapshot_caja_ilegible_o_contradictorio")
            }
            Timber.e("El contexto redundante del intento %s no acredita otra pertenencia; se conserva su dueño original.", row.attemptId)
            return context.withShiftBelonging(captured)
        }
        val remote = text("shiftId")
        val originalStaff = text("staffId")?.takeIf { it.isNotBlank() }
        val originalContext = if (originalStaff == null) context else when (context) {
            is com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext.FastPayment -> context.copy(staffId = originalStaff)
            is com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext.OrderPayment -> context.copy(staffId = originalStaff)
            is com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext.AngelPayPayment -> context.copy(staffId = originalStaff)
            is com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext.RefundPayment -> context.copy(staffId = originalStaff)
        }
        return originalContext.withShiftBelonging(ShiftBelonging.fromStored(row.shiftMembership, row.localShiftSessionId, remote, row.cashDrawerSessionId))
    }

    /** Guarda la identidad antes del POST; una respuesta perdida se consulta, nunca se vuelve a emitir. */
    suspend fun iniciarCriptoDurable(
        venueId: String, request: com.jaac.avoqado_tpv.core.data.network.CryptoPaymentRequest,
        terminalRequestId: String? = null,
    ): com.jaac.avoqado_tpv.core.data.network.CryptoPaymentData {
        val key = request.idempotencyKey ?: CuidV1.next()
        require(key.matches(Regex("c[a-z0-9]{24}"))) { "La operación cripto necesita su llave original." }
        val previous = database.localCryptoOperationDao().leer(venueId, key)
        val canonical = request.copy(idempotencyKey = key, staffId = previous?.staffId ?: request.staffId)
        val body = localGson.toJsonTree(canonical).asJsonObject.apply { addProperty("terminalPaymentRequestId", terminalRequestId) }.toString()
        val dao = database.localCryptoOperationDao()
        val fresh = if (previous != null) {
            autoridadLocal(venueId, "payments:create")
            check(previous.requestJson == body) { "La llave cripto ya identifica otro contrato." }
            false
        } else guardarNuevaObligacionDeCaja(venueId, terminalRequestId = terminalRequestId) { belonging ->
            if (belonging.kind == "MANAGED") {
                val originalShift = database.localShiftSessionDao().leer(venueId, requireNotNull(belonging.localSessionId))
                if (originalShift?.openingStatus != "CONFIRMED" || originalShift.serverShiftId.isNullOrBlank())
                    throw ShiftMappingPendingException("El pago cripto espera la apertura de su caja. Vuelve a consultar antes de generar el QR.")
            }
            val previous = dao.leer(venueId, key)
            if (previous != null) {
                check(previous.requestJson == body) { "La llave cripto ya identifica otro contrato." }
                false
            } else {
                val now = System.currentTimeMillis()
                dao.insertar(com.jaac.avoqado_tpv.core.data.local.entity.LocalCryptoOperationEntity(
                    idempotencyKey = key, venueId = venueId, staffId = request.staffId, requestJson = body, terminalPaymentRequestId = terminalRequestId,
                    shiftMembership = belonging.kind, localShiftSessionId = belonging.localSessionId,
                    cashDrawerSessionId = belonging.cashDrawerSessionId, serverShiftId = belonging.serverShiftId,
                    emissionStatus = "PROCESSING", createdAt = now, updatedAt = now))
                true
            }
        }
        val result = try {
            val response = if (fresh) apiService.initiateDurableCryptoPayment(venueId, canonical) else apiService.getCryptoOperation(venueId, key)
            check(response.isSuccessful && response.body()?.success == true) { "El inicio cripto está pendiente de consultar. No generes otro pago." }
            response.body()?.data ?: error("El inicio cripto no tiene un resultado acreditado.")
        } catch (error: Exception) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                val saved = dao.leer(venueId, key)
                dao.guardarResultado(venueId, key, "UNCERTAIN", saved?.financialStatus, saved?.financialRecorded,
                    saved?.operationResultJson, error.message, saved?.requestId, System.currentTimeMillis())
            }
            throw error
        }
        guardarResultadoCripto(venueId, key, result)
        return com.jaac.avoqado_tpv.core.data.network.CryptoPaymentData(
            requestId = result.requestId?.takeIf { it.isNotBlank() } ?: error("La emisión cripto requiere revisión; no se generará otro QR."),
            paymentId = result.paymentId ?: error("Falta el pago cripto."),
            paymentUrl = result.paymentUrl ?: error("La emisión cripto requiere revisión; no se generará otro QR."),
            expiresAt = result.expiresAt ?: error("Falta la vigencia cripto."),
            expiresInSeconds = result.expiresInSeconds ?: 0, cryptoAddress = result.cryptoAddress, cryptoSymbol = result.cryptoSymbol)
    }

    /** La consulta acreditada del servidor es la única que libera la obligación contable, no cancelar la UI. */
    suspend fun consultarCriptoDurable(venueId: String, key: String): com.jaac.avoqado_tpv.features.shift.data.dto.CryptoOperationResultDto {
        val row = database.localCryptoOperationDao().leer(venueId, key) ?: error("No se encontró la operación cripto.")
        val authority = autoridadLocal(venueId, "payments:create")
        val response = apiService.getCryptoOperation(venueId, row.idempotencyKey)
        check(response.isSuccessful && response.body()?.success == true) { "El pago cripto sigue pendiente de consulta." }
        val result = response.body()?.data ?: error("Falta el resultado cripto.")
        verificarAutoridad(authority, "payments:create")
        guardarResultadoCripto(venueId, key, result)
        return result
    }

    suspend fun consultarCriptoPorSolicitud(venueId: String, requestId: String):
        com.jaac.avoqado_tpv.features.shift.data.dto.CryptoOperationResultDto? =
        database.localCryptoOperationDao().porSolicitud(venueId, requestId)?.let { consultarCriptoDurable(venueId, it.idempotencyKey) }

    /** Un aviso aceptado sobrevive PIN/venue/pantalla; se consulta después, sin inferir cobrado por una señal del proveedor. */
    suspend fun anotarAvisoCripto(venueId: String, paymentId: String, requestId: String) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            val dao = database.localCryptoOperationDao()
            val row = dao.leer(venueId, paymentId) ?: return@withContext
            val old = row.operationResultJson?.let { localGson.fromJson(it,
                com.jaac.avoqado_tpv.features.shift.data.dto.CryptoOperationResultDto::class.java) }
            check(old?.requestId == null || old.requestId == requestId) { "El aviso cripto contradice su identidad." }
            val snapshot = old ?: com.jaac.avoqado_tpv.features.shift.data.dto.CryptoOperationResultDto(
                paymentId = paymentId, requestId = requestId)
            check(dao.guardarResultado(venueId, row.idempotencyKey, row.emissionStatus, row.financialStatus,
                row.financialRecorded, localGson.toJson(snapshot), "Aviso recibido: pendiente de consulta exacta", requestId, System.currentTimeMillis()) == 1) {
                "El aviso cripto contradice su correlación guardada."
            }
        }
    }

    private suspend fun guardarResultadoCripto(venueId: String, key: String,
        result: com.jaac.avoqado_tpv.features.shift.data.dto.CryptoOperationResultDto) {
        check(result.operation?.idempotencyKey == key && result.paymentId == key) { "El resultado cripto no corresponde a esta operación." }
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            check(database.localCryptoOperationDao().guardarResultado(venueId, key, result.operation?.emissionStatus ?: "UNCERTAIN",
                result.operation?.financialStatus, result.operation?.financialRecorded, localGson.toJson(result), null, result.requestId, System.currentTimeMillis()) == 1) {
                "El resultado cripto contradice su correlación guardada."
            }
        }
    }

    /** T2 consulta dentro de su claim/transacción inmediatamente antes del POST CLOSE; C7 legacy sigue conservadora. */
    suspend fun obligacionesDelCierreLocal(venueId: String, sessionId: String, offset: Int = 0):
        com.jaac.avoqado_tpv.features.shift.domain.LocalShiftObligationPage = database.withTransaction {
        val dao = database.localShiftSessionDao()
        check(dao.leer(venueId, sessionId) != null) { "No se encontró la caja original." }
        val total = dao.contarObligaciones(venueId, sessionId)
        val last = ((total - 1).coerceAtLeast(0) / 20) * 20
        val start = (offset.coerceAtLeast(0) / 20 * 20).coerceAtMost(last)
        com.jaac.avoqado_tpv.features.shift.domain.LocalShiftObligationPage(total, dao.paginaObligaciones(venueId, sessionId, start), start)
    }

    suspend fun puedeEnviarCierreLocal(venueId: String, sessionId: String): Boolean = database.withTransaction {
        val row = database.localShiftSessionDao().leer(venueId, sessionId) ?: return@withTransaction false
        row.localStatus == "CLOSED" && database.localShiftSessionDao().contarObligaciones(venueId, sessionId) == 0
    }

    /** Sólo hechos durables: el total/esperado del negocio NO se infiere de cached_shift. */
    suspend fun proyeccionLocalDeCaja(venueId: String): LocalShiftSessionEntity? = database.withTransaction {
        val dao = database.localShiftSessionDao()
        dao.abierta(venueId) ?: dao.ultima(venueId)
    }

    /** Adaptador de lectura para pintar Room ANTES de cualquier HTTP; usa el mismo proyector. */
    suspend fun leerCajaLocal(venueId: String): CajaLocalSnapshot? = database.withTransaction {
        val row = proyeccionLocalDeCaja(venueId)?.let(::sinFondoSiNoVe) ?: return@withTransaction null
        CajaLocalSnapshot(proyectar(row), row, resumirCajaLocal(row))
    }

    /**
     * Codex código r1 #3 y r3 #3 (Permisos 4d-3): UN lector para el fondo. Quien no ve la caja del negocio no lo ve en la tarjeta, en
     * la caja vinculada ni en el historial, aunque lo haya guardado otra persona. Sólo para pantallas: lo que se escribe lee Room directo.
     */
    private fun sinFondoSiNoVe(row: LocalShiftSessionEntity): LocalShiftSessionEntity =
        if (runCatching { autoridadLocal(row.venueId, *VER_CAJA_DEL_NEGOCIO) }.isSuccess) row
        else row.copy(startingCash = null, remoteStartingCash = null)

    /** Detalle acotado de la MISMA página de barrera. Un solo SELECT, sin N+1 ni ACK genérico. */
    suspend fun efectivoRevisableDelCierre(venueId: String, page: com.jaac.avoqado_tpv.features.shift.domain.LocalShiftObligationPage): Set<Long> = database.withTransaction {
        val ids = page.rows.filter { it.owner == "PAYMENT" }.mapNotNull { it.ownerId.toLongOrNull() }
        if (ids.isEmpty()) return@withTransaction emptySet()
        val placeholders = ids.joinToString(",") { "?" }
        val sql = "SELECT id FROM pending_payments WHERE venue_id = ? AND id IN ($placeholders) " +
            "AND acknowledged = 0 AND sync_status NOT IN ('PENDING','SYNCING') " +
            "AND (sync_status = 'FAILED' OR requiere_revision = 1) " +
            "AND (UPPER(reference_number) LIKE 'CASH-%' OR UPPER(authorization_number) LIKE 'EFECTIVO%')"
        database.openHelper.readableDatabase.query(sql, (listOf<Any>(venueId) + ids).toTypedArray()).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getLong(0)) }
        }
    }

    suspend fun resumenLocalDeCaja(venueId: String, localSessionId: String): LocalShiftSummary? =
        database.localShiftSessionDao().leer(venueId, localSessionId)?.let(::resumirCajaLocal)

    /** Codex código r1 #3 (Permisos 4d-3): el fondo sólo lo ve quien ve la caja del negocio, aunque lo haya guardado otra persona. */
    private fun resumirCajaLocal(row: LocalShiftSessionEntity) = LocalShiftSummary(
        row.startingCash?.takeIf { runCatching { autoridadLocal(row.venueId, *VER_CAJA_DEL_NEGOCIO) }.isSuccess }?.let(::BigDecimal),
        row.countedCash?.let(::BigDecimal), row.localStatus, row.openingStatus, row.closeStatus, row.adoptionNotice)

    suspend fun sesionesLocales(venueId: String, offset: Int): LocalShiftPage = database.withTransaction {
        val dao = database.localShiftSessionDao()
        val total = dao.contar(venueId)
        val last = ((total - 1).coerceAtLeast(0) / 20) * 20
        val start = (offset.coerceAtLeast(0) / 20 * 20).coerceAtMost(last)
        LocalShiftPage(total, dao.pagina(venueId, start).map(::sinFondoSiNoVe), start)
    }

    /** Una caja vista en el servidor no finge un gesto OPEN de este aparato; lo pendiente local gana. */
    suspend fun registrarCajaRemotaConocida(
        venueId: String, remote: com.jaac.avoqado_tpv.features.shift.data.dto.ShiftDto,
    ): Result<LocalShiftSessionEntity> = registrarCaja(venueId, remote.comoIdentidad(), localGson.toJson(remote))

    /**
     * D24: lo mismo con una caja que llegó con cifras o sin ellas. Guardarla pide poder ver CUÁL caja está abierta: `shifts:read`
     * o el permiso de cobrar (Cocina en Testarudo). Lo demás de la autoridad (sucursal, sesión, token, Caja prendida) no cambia.
     */
    private suspend fun registrarCaja(
        venueId: String, remote: com.jaac.avoqado_tpv.features.shift.data.dto.ShiftIdentityDto, evidencia: String,
    ): Result<LocalShiftSessionEntity> = resultadoLocal {
        val authority = autoridadParaVerLaCaja(venueId)
        val id = remote.id
        check(remote.venueId == venueId && !id.isNullOrBlank() && remote.status == "OPEN") { "No se recibió una caja abierta de esta sucursal." }
        // Permisos 4d-3 (Codex plan r4 #6): quien no cobra ni ve turnos recibe la caja sin su fondo, para poder cerrarla con PIN.
        val veElFondo = runCatching { autoridadLocal(venueId, *VER_CAJA_DEL_NEGOCIO) }.isSuccess
        val cash = remote.startingCash?.toBigDecimalOrNull()?.let(::canonicalCashCount)
        check(cash != null || !veElFondo) { "Falta el fondo de la caja remota." }
        val openedAt = remote.startTime ?: error("Falta la hora de apertura de la caja remota.")
        val openedBy = remote.staffId ?: error("Falta quién abrió la caja remota.")
        var usaLaCajaNueva = false
        val saved = database.withTransaction {
            verificarParaVerLaCaja(authority)
            val dao = database.localShiftSessionDao()
            val current = dao.abierta(venueId) ?: dao.ultima(venueId)
            // Una caja que este aparato ya conoció y ya no está abierta aquí nunca se vuelve a abrir por una respuesta atrasada
            // (Codex r1 #2 de D65). D24 (Codex r1 #8): sea cual sea la última caja; antes sólo valía si la última quedó en REVIEW,
            // y una foto vieja de A podía reabrirla aquí después de que B ya se cerró y confirmó.
            val yaConocida = dao.porServidor(venueId, id)
            if (yaConocida != null && yaConocida.localStatus != "OPEN") {
                verificarParaVerLaCaja(authority)
                return@withTransaction current ?: yaConocida
            }
            // D65: el REVIEW de un cierre sólo observado no es un gesto de este aparato pendiente: no tapa la caja nueva.
            val cierreObservado = current != null && esCierreRemotoObservado(current) && yaConocida == null
            // Codex código r1 #3: la caja que entró sin fondo (la vio alguien sin permiso) lo recibe cuando la lee quien sí lo ve.
            if (current != null && current.serverShiftId == id && current.startingCash == null && cash != null && veElFondo)
                dao.rellenarFondo(venueId, current.localSessionId, cash, System.currentTimeMillis())
            if (current != null && (current.localStatus == "OPEN" || current.serverShiftId == id ||
                    current.openingStatus in listOf("PENDING", "SYNCING", "REVIEW") ||
                    current.closeStatus in listOf("PENDING", "SYNCING") || (current.closeStatus == "REVIEW" && !cierreObservado))) {
                verificarParaVerLaCaja(authority)
                return@withTransaction dao.leer(venueId, current.localSessionId) ?: current
            }
            val now = maxOf(System.currentTimeMillis(), (current?.createdAt ?: 0L) + 1)
            val row = LocalShiftSessionEntity(localSessionId = CuidV1.next(), venueId = venueId, openingKind = "REMOTE",
                serverShiftId = id, cashDrawerSessionId = remote.cashDrawerSessionId, openingStatus = "CONFIRMED",
                originalOpenedAt = openedAt, startingCash = cash, openedByStaffId = openedBy,
                localStatus = "OPEN", openingEvidenceJson = evidencia, createdAt = now, updatedAt = now)
            dao.insertar(row)
            verificarParaVerLaCaja(authority)
            usaLaCajaNueva = cierreObservado
            row
        }
        // D65: Inicio, Caja y el kiosco se enteran de que ya hay caja sin esperar a que alguien reabra la pantalla.
        if (usaLaCajaNueva) _shiftChanges.tryEmit(Unit)
        saved
    }

    /** T2 entrega el resultado de la MISMA petición; GET parcial no puede inventar el fondo aplicado. */
    suspend fun registrarResultadoAperturaLocal(
        venueId: String, localSessionId: String, response: com.jaac.avoqado_tpv.features.shift.data.dto.ShiftDto,
        claimToken: String? = null,
    ): Result<LocalShiftSessionEntity> = resultadoLocal {
        // hz:14c40593:D7: quien sube la caja que otra persona abrió sin red puede no ver turnos; guardar CUÁL quedó no pide permiso (4d-3).
        val authority = autoridadParaVerLaCaja(venueId)
        check(response.venueId == venueId && response.id.isNotBlank() && !response.cashDrawerSessionId.isNullOrBlank()) { "La respuesta no identifica la pareja de esta caja." }
        val disposition = response.openingDisposition
        check(disposition in listOf("OWN", "ADOPTED")) { "Falta el resultado de la apertura." }
        val applied = response.fondoAplicado?.toBigDecimalOrNull()?.let(::canonicalCashCount) ?: error("Falta el fondo aplicado por el servidor.")
        database.withTransaction {
            verificarParaVerLaCaja(authority)
            val dao = database.localShiftSessionDao()
            val original = dao.leer(venueId, localSessionId) ?: error("No se encontró la apertura local.")
            check(original.openingKind == "LOCAL" && original.openingOperationId == localSessionId) { "La respuesta no corresponde a una apertura local." }
            check(original.claimToken == claimToken) { "La operación ya tiene otro responsable de sincronización." }
            // S1 devuelve la llave de la pareja ajena al adoptar; sólo OWN debe hacer eco de K.
            if (disposition == "OWN") check(response.localId == localSessionId) { "La respuesta pertenece a otra apertura." }
            if (original.openingStatus == "CONFIRMED") {
                check(original.serverShiftId == response.id && original.cashDrawerSessionId == response.cashDrawerSessionId &&
                    original.openingDisposition == disposition && original.remoteStartingCash == applied) { "La respuesta contradice la apertura ya acreditada." }
                verificarParaVerLaCaja(authority)
                return@withTransaction original // No reescribir evidencia original ni conteos por una repetición.
            }
            val notice = if (disposition == "ADOPTED") "Ya había una caja abierta con fondo $applied. Tu apertura de ${original.startingCash} no se registró como una caja nueva." else null
            check(dao.confirmarApertura(venueId, localSessionId, response.id, response.cashDrawerSessionId!!, disposition!!,
                applied, localGson.toJson(response), notice, System.currentTimeMillis(), claimToken) == 1) { "La apertura cambió. Vuelve a consultar su estado." }
            val saved = dao.leer(venueId, localSessionId)!!
            verificarParaVerLaCaja(authority)
            saved
        }
    }

    /** Un gesto EXPLÍCITO nuevo sobre la pareja real; el cierre de la apertura ajena sigue en REVIEW. */
    suspend fun adoptarCajaRemotaParaNuevosGestos(venueId: String, sourceLocalId: String): Result<LocalShiftSessionEntity> = resultadoLocal {
        val authority = autoridadLocal(venueId, "tpv-shifts:create")
        database.withTransaction {
            verificarAutoridad(authority, "tpv-shifts:create")
            val dao = database.localShiftSessionDao()
            val source = dao.leer(venueId, sourceLocalId) ?: error("No se encontró la apertura que requiere revisión.")
            check(source.openingDisposition == "ADOPTED" && source.openingStatus == "CONFIRMED" &&
                source.serverShiftId != null && source.cashDrawerSessionId != null && source.remoteStartingCash != null) { "La pareja remota no está acreditada." }
            val alreadyOpen = dao.abierta(venueId)
            if (source.adoptionAcceptedAt != null) {
                check(alreadyOpen?.openingKind == "REMOTE" && alreadyOpen.serverShiftId == source.serverShiftId) { "La caja remota ya se adoptó; consulta su estado actual." }
                return@withTransaction alreadyOpen
            }
            check(alreadyOpen == null || alreadyOpen.localSessionId == sourceLocalId) { "Ya hay otra caja abierta en este aparato." }
            val now = maxOf(System.currentTimeMillis(), (dao.ultima(venueId)?.createdAt ?: 0L) + 1)
            check(dao.aceptarAdopcion(venueId, sourceLocalId, source.serverShiftId, source.cashDrawerSessionId, now) == 1) { "La caja cambió. Vuelve a abrir Caja." }
            val row = LocalShiftSessionEntity(localSessionId = CuidV1.next(), venueId = venueId, openingKind = "REMOTE",
                serverShiftId = source.serverShiftId, cashDrawerSessionId = source.cashDrawerSessionId,
                openingStatus = "CONFIRMED", originalOpenedAt = localGson.fromJson(source.openingEvidenceJson,
                    com.jaac.avoqado_tpv.features.shift.data.dto.ShiftDto::class.java).startTime, startingCash = source.remoteStartingCash,
                openedByStaffId = localGson.fromJson(source.openingEvidenceJson,
                    com.jaac.avoqado_tpv.features.shift.data.dto.ShiftDto::class.java).staffId,
                localStatus = "OPEN", createdAt = now, updatedAt = now)
            dao.insertar(row)
            verificarAutoridad(authority, "tpv-shifts:create")
            row
        }
    }

    /** Una pasada acotada; el disparador y la cadencia siguen siendo de WorkManager. */
    suspend fun sincronizarAperturasLocales(venueId: String? = secureStorage.getVenueId()): Int {
        if (venueId.isNullOrBlank() || secureStorage.getVenueId() != venueId) return 0
        var completed = 0
        for (candidate in database.localShiftSessionDao().porReproducir(venueId)) {
            if (candidate.openingStatus !in listOf("PENDING", "SYNCING")) continue
            // El SERVIDOR ya dijo que ni quien la abrió ni quien está adentro pueden abrir caja: espera a alguien que pueda, sin insistir en
            // cada pasada (cada 403 es una nota en la bitácora del dueño).
            if (candidate.lastError?.startsWith(APERTURA_SIN_PERMISO) == true && runCatching { autoridadLocal(venueId, "tpv-shifts:create") }.isFailure) continue
            val row = reclamarSesion(candidate, opening = true) ?: continue
            val token = requireNotNull(row.claimToken)
            try {
                val request = localGson.fromJson(row.openingRequestJson, OpenShiftRequest::class.java)
                // hz:14c40593:D7: con la firma de quien abrió, el SERVIDOR mide SU permiso; a quien está adentro no se le pide. Sin ella, como antes.
                val firmada = request.firmaDeAutor != null
                val authority = if (firmada) autoridadDeLaSesion(venueId) else autoridadLocal(venueId, "tpv-shifts:create")
                suspend fun verificar() {
                    if (!firmada) return verificarAutoridad(authority, "tpv-shifts:create")
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    check(autoridadDeLaSesion(venueId) == authority) { "La sesión o configuración cambió. Vuelve a abrir Caja." }
                }
                check(request.operationId == row.openingOperationId && request.localId == row.localSessionId && request.staffId == row.openedByStaffId)
                verificar()
                val response = apiService.openShift(venueId, request)
                if (!response.isSuccessful || response.body()?.success != true) {
                    soltarSesion(row, if (response.code() in listOf(400, 404, 422)) "REVIEW" else "PENDING", "Apertura HTTP ${response.code()}: consulta o reintenta con la misma llave.")
                    continue
                }
                verificar()
                database.withTransaction {
                    registrarResultadoAperturaLocal(venueId, row.localSessionId, response.body()!!.data, token).getOrThrow()
                    check(database.localShiftSessionDao().liberar(venueId, row.localSessionId, token, "PENDING", null, System.currentTimeMillis()) == 1)
                }
                completed++
            } catch (cancelled: kotlinx.coroutines.CancellationException) { soltarAlDetenerse(row); throw cancelled }
              catch (error: Exception) { soltarSesion(row, "PENDING", error.message ?: "La apertura espera conexión."); com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.anotarSiSeCorto(error) }
        }
        if (completed > 0) _shiftChanges.tryEmit(Unit)
        return completed
    }

    suspend fun sincronizarCierresLocales(venueId: String? = secureStorage.getVenueId()): Int {
        if (venueId.isNullOrBlank() || secureStorage.getVenueId() != venueId) return 0
        var completed = 0
        for (candidate in database.localShiftSessionDao().porReproducir(venueId)) {
            if (candidate.openingStatus != "CONFIRMED" || candidate.closeStatus !in listOf("PENDING", "SYNCING")) continue
            val row = reclamarSesion(candidate, opening = false) ?: continue
            try {
                // Permisos 4d-3: un cierre autorizado por el PIN de un gerente lo sube quien esté dentro (el relevo), SIEMPRE con su token;
                // el permiso de esa sesión nunca lo sustituye (el SERVIDOR exige la autorización de ESA caja, ESE cierre y esa cajera).
                val pin = row.closeRequestJson?.let { localGson.fromJson(it, LocalCloseShiftRequest::class.java).autorizacionDelCierre?.token }
                val authority = if (pin != null) autoridadDeLaSesion(venueId) else autoridadLocal(venueId, "tpv-shifts:close")
                suspend fun verificar() {
                    if (pin == null) return verificarAutoridad(authority, "tpv-shifts:close")
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    check(autoridadDeLaSesion(venueId) == authority) { "La sesión o configuración cambió. Vuelve a abrir Caja." }
                }
                val id = requireNotNull(row.closeOperationId)
                // Una respuesta perdida se consulta por SU operación, nunca en los diez turnos recientes.
                if (row.closeWireRequestJson != null) {
                    val prior = apiService.getShiftOperation(venueId, id, pin)
                    if (prior.isSuccessful && prior.body()?.success == true &&
                        guardarCierreAcreditado(row, prior.body()!!.operation, prior.body()!!.shift?.id, prior.body()!!.shift?.status, localGson.toJson(prior.body()))) { completed++; continue }
                    if (!prior.isSuccessful && prior.code() != 404) {
                        if (pin != null && pinRechazado(prior.code(), prior.errorBody()?.string())) soltarSesion(row, "REVIEW", TEXTO_PIN_RECHAZADO)
                        else soltarSesion(row, "PENDING", "Consulta del cierre HTTP ${prior.code()}; se conserva su conteo.")
                        continue
                    }
                }
                val wire = database.withTransaction {
                    verificar()
                    val dao = database.localShiftSessionDao()
                    val actual = dao.leer(venueId, row.localSessionId) ?: error("Falta la caja original.")
                    check(actual.claimToken == row.claimToken && actual.closeOperationId == id)
                    if (dao.contarObligaciones(venueId, row.localSessionId) != 0) return@withTransaction null
                    check(actual.openingDisposition != "ADOPTED" && actual.serverShiftId != null)
                    val request = localGson.fromJson(actual.closeRequestJson, LocalCloseShiftRequest::class.java)
                        .resolve(actual.serverShiftId, actual.cashDrawerSessionId)
                    val json = localGson.toJson(request)
                    check(dao.fijarCierreDeEnvio(venueId, row.localSessionId, row.claimToken!!, actual.closeRequestJson!!, json) == 1)
                    verificar()
                    request
                }
                if (wire == null) { soltarSesion(row, "PENDING", "El cierre espera los registros de su caja."); continue }
                verificar()
                val response = apiService.closeShift(venueId, wire.shiftId, wire)
                if (!response.isSuccessful || response.body()?.success != true) {
                    // Codex código r2 #2: el PIN que el SERVIDOR rechaza no se arregla reintentando (antes: «pendiente» para siempre).
                    if (pin != null && pinRechazado(response.code(), response.errorBody()?.string())) soltarSesion(row, "REVIEW", TEXTO_PIN_RECHAZADO)
                    else soltarSesion(row, if (response.code() in listOf(400, 404, 422)) "REVIEW" else "PENDING", "Cierre HTTP ${response.code()}; se conserva su conteo.")
                    continue
                }
                verificar()
                if (guardarCierreAcreditado(row, response.body()!!.operation, response.body()!!.data.id, response.body()!!.data.status, localGson.toJson(response.body()))) completed++
                else soltarSesion(row, "PENDING", "El servidor no acreditó la operación exacta del cierre.")
            } catch (cancelled: kotlinx.coroutines.CancellationException) { soltarAlDetenerse(row); throw cancelled }
              catch (error: Exception) { soltarSesion(row, "PENDING", error.message ?: "El cierre espera conexión."); com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler.anotarSiSeCorto(error) }
        }
        if (completed > 0) _shiftChanges.tryEmit(Unit)
        return completed
    }

    /** El 403 `AUTORIZACION_NO_SIRVE` del SERVIDOR: el PIN de ese cierre no vale (otro 403 sigue siendo transitorio). */
    private fun pinRechazado(code: Int, cuerpo: String?) = code == 403 && cuerpo?.contains("AUTORIZACION_NO_SIRVE") == true

    suspend fun haySesionesPorReproducir(): Boolean = secureStorage.getVenueId()?.let {
        database.localShiftSessionDao().porReproducir(it).isNotEmpty()
    } ?: false

    suspend fun consultarCriptosPendientes(venueId: String? = secureStorage.getVenueId()) {
        if (venueId.isNullOrBlank() || secureStorage.getVenueId() != venueId) return
        for (row in database.localCryptoOperationDao().pendientes(venueId)) {
            try { consultarCriptoDurable(venueId, row.idempotencyKey) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { Timber.w(error, "Cripto conserva su dueño y su llave; no se repite la emisión.") }
        }
    }

    // hz:1c2e2347:D6: NonCancellable como el claimBatch de las ventas: si WorkManager detiene la pasada justo cuando Room ya
    // confirmó el reclamo, un withContext cancelable tira la fila y nadie la suelta hasta que venza su reclamo de 2 min.
    private suspend fun reclamarSesion(candidate: LocalShiftSessionEntity, opening: Boolean): LocalShiftSessionEntity? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { database.withTransaction {
        val dao = database.localShiftSessionDao()
        val row = dao.leer(candidate.venueId, candidate.localSessionId) ?: return@withTransaction null
        if (dao.anterioresSinResolver(row.venueId, row.createdAt, row.localSessionId) != 0) return@withTransaction null
        if (!opening && (row.openingDisposition == "ADOPTED" || dao.contarObligaciones(row.venueId, row.localSessionId) != 0)) return@withTransaction null
        val now = System.currentTimeMillis()
        if (dao.reclamar(row.venueId, row.localSessionId, java.util.UUID.randomUUID().toString(), now, now + 120_000, opening) != 1) null
        else dao.leer(row.venueId, row.localSessionId)
    } }

    /**
     * hz:1c2e2347:D6: WorkManager detuvo la pasada (el internet se cayó con el WiFi «conectado» y la red dejó de estar validada):
     * la caja vuelve a PENDING para que la pasada de reconexión la suba al momento. Antes quedaba apartada 2 min, la pasada de
     * reconexión se la saltaba y esperaba el periódico de 15 min con la red ya buena.
     * Seguro por lo mismo que el soltarSinTerminar de las ventas (D7): quien la tenía ya no escribe, `liberar` es CAS por su
     * token (si ya se confirmó, 0 filas) y el siguiente envío consulta su operación y reenvía la MISMA (`closeOperationId`,
     * `openingOperationId`), igual que al vencer el reclamo. No toca `closeRequestJson` (el PIN del cierre se conserva).
     */
    private suspend fun soltarAlDetenerse(row: LocalShiftSessionEntity) {
        try { soltarSesion(row, "PENDING", "La sincronización se detuvo antes de terminar; se reintenta.") }
        catch (error: Exception) { Timber.w(error, "No se pudo soltar la caja al detenerse la pasada; vence su reclamo en 2 min.") }
    }

    /**
     * NonCancellable (hz:1c2e2347:D6, Codex r1 #2): soltar también cuando la pasada ya se detuvo, por ejemplo tras un error de red
     * que llega 2 ms antes que la detención (medido en la PAX). Room 2.7 hoy corre la escritura aunque la corrutina esté cancelada,
     * pero eso es un detalle suyo: aquí no se depende de él.
     */
    private suspend fun soltarSesion(row: LocalShiftSessionEntity, status: String, error: String?) = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
        val changed = database.localShiftSessionDao().liberar(row.venueId, row.localSessionId, requireNotNull(row.claimToken), status, error, System.currentTimeMillis())
        // «Sin permiso» también cambia lo que se lee en pantalla; sólo la primera vez, para no recargar Caja en cada pasada.
        val sinPermiso = error != row.lastError && error?.startsWith(APERTURA_SIN_PERMISO) == true
        if (changed == 1 && (status == "REVIEW" || sinPermiso)) _shiftChanges.tryEmit(Unit)
    }

    private suspend fun guardarCierreAcreditado(row: LocalShiftSessionEntity, operation: com.jaac.avoqado_tpv.features.shift.data.dto.ShiftOperationDto?, shiftId: String?, shiftStatus: String?, evidence: String): Boolean {
        if (operation == null || operation.operationId != row.closeOperationId || operation.kind != "CLOSE" || shiftId != row.serverShiftId || shiftStatus != "CLOSED" ||
            operation.state !in listOf("APPLIED", "CONFLICT") ||
            (operation.shiftId != null && operation.shiftId != shiftId) ||
            (row.cashDrawerSessionId != null && operation.cashDrawerSessionId != row.cashDrawerSessionId) ||
            operation.submittedCountedCash != row.countedCash || !mismoInstanteValido(operation.closedAtLocal, row.closedAtLocal)) return false
        return database.withTransaction {
            val dao = database.localShiftSessionDao()
            if (dao.confirmarCierre(row.venueId, row.localSessionId, requireNotNull(row.claimToken), requireNotNull(row.closeOperationId),
                if (operation.state == "CONFLICT") "REVIEW" else "CONFIRMED", evidence, System.currentTimeMillis()) != 1) return@withTransaction false
            check(dao.liberar(row.venueId, row.localSessionId, row.claimToken, "PENDING",
                if (operation.state == "CONFLICT") "Otra operación cerró esta caja; tu conteo se conserva sin aplicar." else null, System.currentTimeMillis()) == 1)
            true
        }
    }

    /** El servidor normaliza Z a .000Z; sólo dos instantes válidos e iguales acreditan la captura. */
    private fun mismoInstanteValido(received: String?, captured: String?): Boolean {
        if (received == null || captured == null) return false
        return try {
            java.time.Instant.parse(received) == java.time.Instant.parse(captured)
        } catch (_: java.time.format.DateTimeParseException) {
            false
        }
    }

    private fun proyectar(row: LocalShiftSessionEntity): Shift = Shift(
        id = row.serverShiftId ?: row.localSessionId, venueId = row.venueId, staffId = row.openedByStaffId, staffName = "",
        startTime = row.originalOpenedAt, endTime = row.closedAtLocal,
        status = if (row.localStatus == "CLOSED") com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus.CLOSED else com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus.OPEN,
        startingCash = row.startingCash?.let(::BigDecimal) ?: BigDecimal.ZERO, endingCash = null,
        totalSales = BigDecimal.ZERO, totalTips = BigDecimal.ZERO, totalOrders = 0, totalCashPayments = BigDecimal.ZERO,
        totalCardPayments = BigDecimal.ZERO, totalVoucherPayments = BigDecimal.ZERO, totalOtherPayments = BigDecimal.ZERO,
        totalProductsSold = 0, durationMinutes = null, cashDrawerSessionId = row.cashDrawerSessionId, localShiftSessionId = row.localSessionId,
        openingDisposition = row.openingDisposition, fondoAplicado = row.remoteStartingCash?.let(::BigDecimal), financialTotalsKnown = false,
    )

    private val localGson = com.google.gson.Gson()

    /** [permissions]: basta UNO de ellos (D24: ver cuál caja está abierta = `shifts:read` o el permiso de cobrar). */
    private fun autoridadLocal(venueId: String, vararg permissions: String): LocalShiftAuthority {
        val sesion = autoridadDeLaSesion(venueId)
        check(permissions.any { com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository.enLaUltimaListaEfectiva(secureStorage, it) }) {
            // D8 (hz:1d10e3f9:D8): cobrar sin «Cobrar» dice qué hacer (también llega al POS en un cobro POS → TPV).
            if (permissions.toList() == listOf(com.jaac.avoqado_tpv.features.permissions.presentation.PermisoDeCobrar.PERMISO)) {
                com.jaac.avoqado_tpv.features.permissions.presentation.PermisoDeCobrar.MOTIVO
            } else "No tienes permiso para esta operación."
        }
        return sesion
    }

    /**
     * La sesión de ESTA sucursal, sin mirar permisos. Permisos 4d-3: un cierre autorizado por el PIN de un gerente no pide «Cerrar caja»
     * a la sesión (lo autoriza el PIN); el SERVIDOR exige la autorización de esa caja, ese cierre y esa persona.
     */
    private fun autoridadDeLaSesion(venueId: String): LocalShiftAuthority {
        val staff = secureStorage.getStaffId()
        val token = secureStorage.getToken()
        check(secureStorage.getVenueId() == venueId && !staff.isNullOrBlank() && !token.isNullOrBlank()) { "Verifica la sesión de esta sucursal antes de guardar Caja." }
        // El wrapper isShiftSystemEnabled oculta errores. El genérico propaga fallos; ausente nunca es OFF.
        val mode = if (secureStorage.contains("enable_shifts")) secureStorage.getBoolean("enable_shifts", true) else null
        return LocalShiftAuthority(venueId, staff, token, secureStorage.getKioskVenueId(), mode)
    }

    /**
     * Permisos 4d-3: saber CUÁL caja del negocio está abierta (sin cifras) ya no pide permiso: el SERVIDOR la dice a cualquiera del
     * negocio, para que quien no ve la caja pueda cerrarla con el PIN de un gerente. El fondo sólo viaja a quien cobra o ve turnos.
     */
    private fun autoridadParaVerLaCaja(venueId: String): LocalShiftAuthority =
        runCatching { autoridadLocal(venueId, *VER_CAJA_DEL_NEGOCIO) }.getOrElse { autoridadDeLaSesion(venueId) }

    private suspend fun verificarParaVerLaCaja(authority: LocalShiftAuthority) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        check(autoridadParaVerLaCaja(authority.venueId) == authority) { "La sesión o configuración cambió. Vuelve a abrir Caja." }
    }

    /** Con [autorizacion], la sesión (que debe ser la que pidió el PIN); sin ella, la sesión con «Cerrar caja». */
    private fun autoridadDelCierre(venueId: String, autorizacion: AutorizacionDeCierre?): LocalShiftAuthority =
        if (autorizacion == null) autoridadLocal(venueId, "tpv-shifts:close") else autoridadDeLaSesion(venueId).also {
            check(it.staffId == autorizacion.staffId) { "Entró otra persona después del PIN. Pide el PIN otra vez." }
        }

    private suspend fun verificarAutoridadDelCierre(authority: LocalShiftAuthority, autorizacion: AutorizacionDeCierre?) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        check(autoridadDelCierre(authority.venueId, autorizacion) == authority) { "La sesión o configuración cambió. Vuelve a abrir Caja." }
    }

    private suspend fun verificarAutoridad(authority: LocalShiftAuthority, vararg permissions: String) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        check(autoridadLocal(authority.venueId, *permissions) == authority) { "La sesión o configuración cambió. Vuelve a abrir Caja." }
    }

    private fun conteoLocal(action: CashReconciliationAction?, value: BigDecimal?): String? {
        check((action == CashReconciliationAction.COUNTED) == (value != null)) { "El conteo requiere una acción y un importe válidos." }
        return value?.let { canonicalCashCount(it) ?: error("El conteo de efectivo no es válido.") }
    }

    private suspend fun <T> resultadoLocal(block: suspend () -> T): Result<T> = try {
        Result.Success(block())
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        // Uno anidado (`guardarCierreLocal` dentro de `closeShift`) ya trae su mensaje: envolverlo otra vez en ValidationError le
        // pegaba al cajero el «Validation error: » de `ApiException.message` (D3, QA 2-nov).
        Timber.w(error, "No se pudo guardar el gesto local de Caja")
        Result.Error(error)
    } catch (error: Exception) {
        Timber.w(error, "No se pudo guardar el gesto local de Caja")
        // Al cajero sólo le llegan los motivos de `check`/`error`, escritos para él; nunca el texto de SQLite o de un parser (M-3).
        Result.Error(ApiException.ValidationError((error as? IllegalStateException)?.message ?: "No se pudo guardar Caja en este aparato."))
    }

    private companion object {
        /**
         * D24 (N86 de Testarudo, 22-nov): saber CUÁL caja del negocio está abierta y pasarse a ella. Antes pedía `shifts:read` y
         * Cocina (que cobra, pero no ve turnos) se quedaba en la caja de ayer. El permiso de cobrar basta: es el mismo que pide
         * guardar una venta en la caja ([guardarNuevaObligacionDeCaja]), y la ruta del SERVIDOR pide lo mismo.
         */
        val VER_CAJA_DEL_NEGOCIO = arrayOf("shifts:read", "payments:create")
        const val TEXTO_PIN_RECHAZADO = "El servidor no aceptó el PIN del gerente para este cierre. Se conserva su conteo; un gerente debe revisar la caja."
        val MAX_CASH_COUNT: BigDecimal = BigDecimal("99999999.99")
        const val CLOSE_RECOVERY_LIMIT = 10

        /**
         * El techo REAL del servidor (`TOPE_DE_TURNOS_POR_PAGINA` en `shift.tpv.service.ts`). Pedir
         * más no trae más: el servidor lo recorta en silencio y lo devuelve recortado en
         * `meta.pageSize`. Pedirlo ya recortado deja explícito lo que de todas formas va a pasar.
         */
        const val PAGE_SIZE_TURNOS = 50

        /**
         * Tope duro de páginas por consulta (50 × 10 = 500 turnos, ~16 meses de un negocio diario).
         * Existe para que un `meta` mentiroso no se convierta en un bucle de red en una terminal de
         * 1 GB. Al llegar aquí se AVISA en el log: el resultado va truncado.
         */
        const val TOPE_DE_PAGINAS = 10
    }
}

/** Página fija de hasta 20 pagos; total exacto independiente de lo visible. */
data class PaginaPagosDelCierre(val total: Int, val pagos: List<PendingPaymentEntity>, val offset: Int)

private data class LocalShiftAuthority(val venueId: String, val staffId: String, val token: String, val kioskVenueId: String?, val shiftsEnabled: Boolean?)
data class LocalShiftPage(val total: Int, val sessions: List<LocalShiftSessionEntity>, val offset: Int)
data class CajaLocalSnapshot(val shift: Shift, val row: LocalShiftSessionEntity, val summary: LocalShiftSummary)
