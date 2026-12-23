package com.jaac.avoqado_tpv.features.shift.data.dto

import com.google.gson.annotations.SerializedName
import com.jaac.avoqado_tpv.features.shift.domain.CashDrawerSummary
import com.jaac.avoqado_tpv.features.shift.domain.CashReconciliationAction
import com.jaac.avoqado_tpv.features.shift.domain.CashReconciliationOutcome
import com.jaac.avoqado_tpv.features.shift.domain.CashReconciliationResult
import com.jaac.avoqado_tpv.features.shift.domain.Shift
import com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus
import java.math.BigDecimal

/**
 * Shift DTOs
 *
 * Data transfer objects for shift management endpoints.
 * Maps to backend endpoints:
 * - POST /tpv/venues/:venueId/shifts/open
 * - POST /tpv/venues/:venueId/shifts/:shiftId/close
 * - GET /tpv/venues/:venueId/shift
 */

/**
 * Wrapper for GET /shift endpoint response
 *
 * Backend returns: {"shift": ShiftDto | null}
 * This wrapper handles the case when no shift is active (shift = null)
 */
data class CurrentShiftResponse(
    @SerializedName("shift")
    val shift: ShiftDto?
)

/** También lee el detalle legado: los campos financieros adicionales se ignoran. */
data class KnownShiftState(val id: String? = null, val venueId: String? = null, val status: String? = null)

/**
 * D24: una caja abierta del servidor SIN cifras (GET /tpv/venues/:id/shift/identity): lo que este aparato guarda de ella.
 * Todo nulable: lo valida quien la guarda, nunca se convierte en totales.
 */
data class ShiftIdentityDto(
    val id: String? = null, val venueId: String? = null, val status: String? = null, val startTime: String? = null,
    val staffId: String? = null, val startingCash: String? = null, val cashDrawerSessionId: String? = null,
)

/** D24: `{ shift, known }` de GET /tpv/venues/:id/shift/identity. */
data class ShiftIdentityResponse(val shift: ShiftIdentityDto? = null, val known: KnownShiftState? = null)

/** D24: lo mismo de una caja que vino CON cifras (GET /shift), para guardarla por el mismo camino. */
fun ShiftDto.comoIdentidad() = ShiftIdentityDto(id, venueId, status, startTime, staffId, startingCash, cashDrawerSessionId)

/**
 * Wrapper for POST /shifts/open and POST /shifts/:id/close endpoint responses
 *
 * Backend returns: {"success": true, "data": ShiftDto}
 * This is the standard success response format used by the backend.
 */
data class ShiftResponse(
    @SerializedName("success")
    val success: Boolean,

    @SerializedName("data")
    val data: ShiftDto,

    /** Additive, request-scoped close result. Missing on open/old-server responses. */
    @SerializedName("reconciliation")
    val reconciliation: CashReconciliationDto? = null,
    @SerializedName("operation") val operation: ShiftOperationDto? = null
)

data class CashReconciliationDto(
    @SerializedName("outcome")
    val outcome: CashReconciliationOutcome,

    @SerializedName("countedCash")
    val countedCash: String? = null,

    @SerializedName("cashDifference")
    val cashDifference: String? = null,
    /** Fase 5: arqueo del cajón físico que cubrió el turno. Opcional — el server lo omite si no hay caja. */
    @SerializedName("cashDrawer")
    val cashDrawer: CashDrawerSummaryDto? = null
)

data class CashDrawerSummaryDto(
    @SerializedName("sessionId") val sessionId: String,
    @SerializedName("status") val status: String? = null,
    @SerializedName("deviceName") val deviceName: String? = null,
    @SerializedName("openedAt") val openedAt: String? = null,
    @SerializedName("closedAt") val closedAt: String? = null,
    @SerializedName("expectedAmount") val expectedAmount: Double,
    @SerializedName("counted") val counted: Boolean,
    @SerializedName("actualAmount") val actualAmount: Double? = null,
    @SerializedName("overShort") val overShort: Double? = null
)

/**
 * Wrapper for GET /shifts endpoint response (shift history)
 *
 * Backend returns: {"success": true, "data": [ShiftDto, ...], "meta": {...}}
 * This handles the paginated list response format.
 */
data class ShiftHistoryResponse(
    @SerializedName("success")
    val success: Boolean,

    @SerializedName("data")
    val data: List<ShiftDto>,

    @SerializedName("meta")
    val meta: PaginationMeta?
)

/**
 * Pagination metadata for shift history.
 *
 * 🔴 Los campos NUEVOS son nullable a propósito (5-sep-2026). Gson NO distingue «el servidor mandó
 * false» de «el servidor no mandó nada»: con un `Boolean` no-nulo, una respuesta vieja sin el campo
 * llegaría como `false` y el paginador concluiría «no hay más páginas» — el mismo truncado
 * silencioso que viene a arreglar. Con `Boolean?`, ausente es `null` y se puede decidir aparte.
 *
 * ⚠️ `totalRecords` NUNCA se llena: el servidor manda `totalCount` (verificado en
 * `avoqado-server/src/services/tpv/shift.tpv.service.ts`), así que Gson lo deja en 0. Se conserva
 * por compatibilidad de firma —hay llamadas posicionales en las pruebas— y se añade `totalCount`
 * con el nombre real. Nadie lee ninguno de los dos hoy.
 */
data class PaginationMeta(
    @SerializedName("totalRecords")
    val totalRecords: Int,

    @SerializedName("totalPages")
    val totalPages: Int,

    @SerializedName("currentPage")
    val currentPage: Int,

    @SerializedName("pageSize")
    val pageSize: Int,

    /** `true` mientras queden páginas. `null` = servidor viejo que no lo manda. */
    @SerializedName("hasNextPage")
    val hasNextPage: Boolean? = null,

    /** El nombre REAL del total en el servidor. `null` = no vino. */
    @SerializedName("totalCount")
    val totalCount: Int? = null
) {
    /**
     * ¿Queda otra página?
     *
     * Prefiere lo que el servidor AFIRMA; si no lo manda, lo deduce de página/total, que sí llegan
     * con los nombres correctos. Sin ninguno de los dos ⇒ `false`: quedarse corto es una lista
     * truncada, pedir de más contra un servidor que no pagina sería un bucle.
     */
    fun hayOtraPagina(): Boolean = hasNextPage ?: (currentPage in 1 until totalPages)
}

/**
 * Request to open a new shift
 *
 * @param venueId Venue identifier
 * @param staffId Staff member opening the shift
 * @param startingCash Initial cash amount in drawer
 * @param stationId Optional POS station identifier
 */
data class OpenShiftRequest(
    @SerializedName("venueId")
    val venueId: String,

    @SerializedName("staffId")
    val staffId: String,

    @SerializedName("startingCash")
    val startingCash: Double,

    @SerializedName("stationId")
    val stationId: String? = null,
    @SerializedName("operationId") val operationId: String? = null,
    @SerializedName("localId") val localId: String? = null,
    @SerializedName("openedAt") val openedAt: String? = null,
    @SerializedName("isOfflineReplay") val isOfflineReplay: Boolean? = null,
    /** hz:14c40593:D7: la firma de quien abrió (`SecureStorage.getFirmaDeAutor`): con ella vale SU permiso aunque la suba otra persona. */
    @SerializedName("firmaDeAutor") val firmaDeAutor: String? = null
)

/**
 * Request to close an existing shift
 *
 * @param venueId Venue identifier
 * @param shiftId Shift identifier to close
 * @param closeData Legacy declaration payload retained for old callers and integrations
 * @param cashReconciliationAction Explicit additive COUNTED/SKIPPED action; null is legacy
 * @param countedCash Canonical physical drawer total, present only for COUNTED
 */
data class CloseShiftRequest(
    @SerializedName("venueId")
    val venueId: String,

    @SerializedName("shiftId")
    val shiftId: String,

    @SerializedName("closeData")
    val closeData: CloseShiftData? = null,

    /** Null keeps the exact legacy/kiosk wire shape. */
    @SerializedName("cashReconciliationAction")
    val cashReconciliationAction: CashReconciliationAction? = null,

    /** Canonical Decimal(10,2) plain string; present only with COUNTED. */
    @SerializedName("countedCash")
    val countedCash: String? = null,
    @SerializedName("operationId") val operationId: String? = null,
    @SerializedName("closedAtLocal") val closedAtLocal: String? = null,
    @SerializedName("isOfflineReplay") val isOfflineReplay: Boolean? = null,
    @SerializedName("openingOperationId") val openingOperationId: String? = null,
    @SerializedName("cashDrawerSessionId") val cashDrawerSessionId: String? = null,
    @SerializedName("staffId") val staffId: String? = null,
    /** Permisos 4d-3: el PIN del gerente para ESTA caja. Null en un cierre normal: Gson no lo manda. */
    @SerializedName("autorizacionDelCierre") val autorizacionDelCierre: AutorizacionDelCierreBody? = null,
)

/**
 * Legacy close declaration shape. Do not reinterpret these amounts as the new physical count.
 */
data class CloseShiftData(
    @SerializedName("cashDeclared")
    val cashDeclared: Double? = null,

    @SerializedName("cardDeclared")
    val cardDeclared: Double? = null,

    @SerializedName("vouchersDeclared")
    val vouchersDeclared: Double? = null,

    @SerializedName("otherDeclared")
    val otherDeclared: Double? = null,

    @SerializedName("notes")
    val notes: String? = null
)

/**
 * Response DTO for shift data
 *
 * Maps 1:1 with backend Shift model.
 * Contains both legacy fields and new automatic calculation fields.
 */
data class ShiftDto(
    @SerializedName("id")
    val id: String,

    @SerializedName("venueId")
    val venueId: String,

    @SerializedName("staffId")
    val staffId: String,

    @SerializedName("startTime")
    val startTime: String,

    @SerializedName("endTime")
    val endTime: String?,

    @SerializedName("status")
    val status: String,

    @SerializedName("startingCash")
    val startingCash: String,  // Decimal as string from Prisma

    @SerializedName("endingCash")
    val endingCash: String?,

    @SerializedName("totalSales")
    val totalSales: String,

    @SerializedName("totalTips")
    val totalTips: String,

    @SerializedName("totalOrders")
    val totalOrders: Int,

    // NEW AUTOMATIC FIELDS (from backend enhancement)
    @SerializedName("totalCashPayments")
    val totalCashPayments: String,

    @SerializedName("totalCardPayments")
    val totalCardPayments: String,

    @SerializedName("totalVoucherPayments")
    val totalVoucherPayments: String,

    @SerializedName("totalOtherPayments")
    val totalOtherPayments: String,

    @SerializedName("totalProductsSold")
    val totalProductsSold: Int,

    // Staff relationship (for display)
    @SerializedName("staff")
    val staff: StaffDto?,

    /** Additive fields: absent on open shifts and old backend versions. */
    @SerializedName("cashDeclared")
    val cashDeclared: String? = null,

    @SerializedName("cashDifference")
    val cashDifference: String? = null,
    @SerializedName("cashDrawerSessionId") val cashDrawerSessionId: String? = null,
    @SerializedName("localId") val localId: String? = null,
    @SerializedName("cajaCreada") val cajaCreada: Boolean? = null,
    @SerializedName("shiftCreado") val shiftCreado: Boolean? = null,
    @SerializedName("reintento") val reintento: Boolean? = null,
    @SerializedName("openingDisposition") val openingDisposition: String? = null,
    @SerializedName("fondoAplicado") val fondoAplicado: String? = null
)

/**
 * Simplified Staff DTO for display
 */
data class StaffDto(
    @SerializedName("id")
    val id: String,

    @SerializedName("firstName")
    val firstName: String,

    @SerializedName("lastName")
    val lastName: String
)

/**
 * Mapper: ShiftDto → Shift (domain model)
 */
fun ShiftDto.toDomain(): Shift {
    return Shift(
        id = id,
        venueId = venueId,
        staffId = staffId,
        staffName = staff?.let { "${it.firstName} ${it.lastName}" } ?: "",
        startTime = startTime,
        endTime = endTime,
        status = when (status.uppercase()) {
            "OPEN" -> ShiftStatus.OPEN
            "CLOSING" -> ShiftStatus.CLOSING
            "CLOSED" -> ShiftStatus.CLOSED
            else -> ShiftStatus.CLOSED
        },
        startingCash = BigDecimal(startingCash),
        endingCash = endingCash?.let { BigDecimal(it) },
        totalSales = BigDecimal(totalSales),
        totalTips = BigDecimal(totalTips),
        totalOrders = totalOrders,
        totalCashPayments = BigDecimal(totalCashPayments),
        totalCardPayments = BigDecimal(totalCardPayments),
        totalVoucherPayments = BigDecimal(totalVoucherPayments),
        totalOtherPayments = BigDecimal(totalOtherPayments),
        totalProductsSold = totalProductsSold,
        durationMinutes = calculateDurationMinutes(startTime, endTime),
        cashDeclared = cashDeclared?.let(::BigDecimal),
        cashDifference = cashDifference?.let(::BigDecimal),
        cashDrawerSessionId = cashDrawerSessionId, openingDisposition = openingDisposition,
        fondoAplicado = fondoAplicado?.let(::BigDecimal)
    )
}

fun CashReconciliationDto.toDomain(): CashReconciliationResult = CashReconciliationResult(
    outcome = outcome,
    cashDeclared = countedCash?.let(::BigDecimal),
    cashDifference = cashDifference?.let(::BigDecimal),
    cashDrawer = cashDrawer?.let {
        CashDrawerSummary(
            sessionId = it.sessionId,
            status = it.status,
            deviceName = it.deviceName,
            openedAt = it.openedAt,
            closedAt = it.closedAt,
            expectedAmount = BigDecimal.valueOf(it.expectedAmount),
            counted = it.counted,
            actualAmount = it.actualAmount?.let(BigDecimal::valueOf),
            overShort = it.overShort?.let(BigDecimal::valueOf)
        )
    }
)

/**
 * Calculate shift duration in minutes
 *
 * - If shift is OPEN (endTime = null): Calculate duration from startTime to NOW
 * - If shift is CLOSED (endTime != null): Calculate duration from startTime to endTime
 */
private fun calculateDurationMinutes(startTime: String, endTime: String?): Int? {
    return try {
        val start = java.time.Instant.parse(startTime)
        val end = if (endTime != null) {
            java.time.Instant.parse(endTime)
        } else {
            java.time.Instant.now()  // For open shifts, calculate until now
        }
        val duration = java.time.Duration.between(start, end).toMinutes().toInt()

        // Log warning if duration is 0 or negative (data quality issue)
        if (duration <= 0) {
            timber.log.Timber.w("⚠️ Invalid duration: $duration minutes (start: $startTime, end: ${endTime ?: "NOW"})")
        }

        duration
    } catch (e: Exception) {
        timber.log.Timber.e(e, "❌ Failed to calculate duration (start: $startTime, end: $endTime)")
        null
    }
}
