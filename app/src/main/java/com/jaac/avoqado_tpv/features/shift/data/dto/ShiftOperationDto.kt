package com.jaac.avoqado_tpv.features.shift.data.dto

import com.jaac.avoqado_tpv.features.shift.domain.CashReconciliationAction

/** Petición canónica local. T2 sólo agrega la pareja acreditada; jamás recalcula fecha, actor o conteo. */
data class LocalCloseShiftRequest(
    val venueId: String,
    val operationId: String,
    val closedAtLocal: String,
    val staffId: String,
    val openingOperationId: String?,
    val cashReconciliationAction: CashReconciliationAction?,
    val countedCash: String?,
    val isOfflineReplay: Boolean = true,
    /** Permisos 4d-3: el token del PIN del gerente que autorizó ESTE cierre; null en un cierre normal (Gson no lo manda). */
    val autorizacionDelCierre: AutorizacionDelCierreBody? = null,
) {
    fun resolve(serverShiftId: String, cashDrawerSessionId: String? = null): CloseShiftRequest {
        require(serverShiftId.isNotBlank() && (cashDrawerSessionId == null || cashDrawerSessionId.isNotBlank()))
        return CloseShiftRequest(venueId, serverShiftId, cashReconciliationAction = cashReconciliationAction,
            countedCash = countedCash, operationId = operationId, closedAtLocal = closedAtLocal,
            staffId = staffId, openingOperationId = openingOperationId, cashDrawerSessionId = cashDrawerSessionId,
            isOfflineReplay = isOfflineReplay, autorizacionDelCierre = autorizacionDelCierre)
    }
}

/** Permisos 4d-3: `{ token }` del PIN del gerente para cerrar ESA caja. */
data class AutorizacionDelCierreBody(val token: String)

/** GET de OPEN es parcial; ausencia nunca significa cero, ni APPLIED equivale a countApplied. */
data class ShiftOperationDto(
    val operationId: String? = null,
    val kind: String? = null,
    val state: String? = null,
    val shiftId: String? = null,
    val cashDrawerSessionId: String? = null,
    val openingDisposition: String? = null,
    val closedAtLocal: String? = null,
    val submittedCountedCash: String? = null,
    val countApplied: Boolean? = null,
    val pairStatus: String? = null,
    /** Permisos 4d-3: nombre del gerente que autorizó con su PIN (sólo en un cierre autorizado). */
    val autorizadoPor: String? = null,
    /** Permisos 4d-3 (Codex código r3 #4): quien contó, en el mismo cierre autorizado. */
    val contadoPor: String? = null,
)

data class ShiftOperationResponse(
    val success: Boolean,
    val operation: ShiftOperationDto? = null,
    val shift: ShiftOperationShiftDto? = null,
    val reconciliation: CashReconciliationDto? = null,
)

/** Proyección financiera acotada, distinta del DTO completo de historia/current. */
data class ShiftOperationShiftDto(
    val id: String? = null,
    val venueId: String? = null,
    val status: String? = null,
    val startTime: String? = null,
    val endTime: String? = null,
    val startingCash: String? = null,
    val endingCash: String? = null,
    val totalSales: String? = null,
    val totalTips: String? = null,
    val totalOrders: Int? = null,
    val cashDeclared: String? = null,
    val cashDifference: String? = null,
)
