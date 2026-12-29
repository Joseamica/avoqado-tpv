package com.jaac.avoqado_tpv.features.timeclock.domain.repository

import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntry

/**
 * Lo que el SERVIDOR sabe de la asistencia. Marcar la entrada o la salida va por `ColaDeChecadas`, que la guarda antes de mandarla.
 */
interface TimeEntryRepository {

    /**
     * Find active time entry for a specific staff member
     *
     * @param venueId Venue identifier
     * @param staffId Staff member identifier
     * @param deFondo nadie la pidió en pantalla: con la sesión vencida falla sin enseñar «Verificando sesión…»
     * @return Result with TimeEntry if clocked in, null if not
     */
    suspend fun findActiveEntryForStaff(
        venueId: String,
        staffId: String,
        deFondo: Boolean = false,
    ): Result<TimeEntry?>
}
