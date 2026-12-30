package com.jaac.avoqado_tpv.features.timeclock.data.repository

import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.timeclock.data.dto.toDomain
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntry
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntryStatus
import com.jaac.avoqado_tpv.features.timeclock.domain.repository.TimeEntryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TimeEntryRepositoryImpl @Inject constructor(
    private val apiService: ApiService,
    private val secureStorage: SecureStorage,
) : TimeEntryRepository {

    override suspend fun findActiveEntryForStaff(
        venueId: String,
        staffId: String,
        deFondo: Boolean,
    ): Result<TimeEntry?> = withContext(Dispatchers.IO) {
        try {
            Timber.d("⏱ Finding active entry for staff: $staffId")

            // Use self-service endpoint - no shifts:manage permission required
            val response = apiService.getMyTimeEntries(
                venueId = venueId,
                staffId = staffId,
                limit = 10, // Get recent entries to find active one
                segundoPlano = if (deFondo) "1" else null,
            )

            if (response.isSuccessful) {
                val entries = response.body()?.data?.map { it.toDomain(VenueTimeZone.get(secureStorage)) } ?: emptyList()
                val activeEntry = entries.firstOrNull { it.status == TimeEntryStatus.CLOCKED_IN || it.status == TimeEntryStatus.ON_BREAK }
                Timber.i("✅ Active entry for staff: ${activeEntry?.id ?: "none"}")
                Result.success(activeEntry)
            } else {
                // En `w`: el Inicio la lee cada 15 s y cada `e` es un reporte de Crashlytics.
                Timber.w("⚠️ Find active entry failed (${response.code()})")
                // Con su código: 502-504 y 520-527 = el servidor no contestó (ApiException.servidorNoContesto);
                // un 4xx sí es una respuesta. `ColaDeChecadas.asistencia` decide con eso si usa la entrada guardada.
                // Un 404 tampoco es «no tiene entrada»: el SERVIDOR contesta 200 con la lista vacía.
                Result.failure(ApiException.HttpError(response.code(), "HTTP ${response.code()}"))
            }
        } catch (e: CancellationException) {
            throw e // la soltaron (salió del Inicio, o hay otra más nueva): no es una falla
        } catch (e: IOException) {
            // Sin red, host que no resuelve, conexión rechazada o tiempo agotado.
            Timber.w(e, "⚠️ Find active entry: sin red")
            Result.failure(ApiException.NetworkError(e))
        } catch (e: Exception) {
            Timber.e(e, "❌ Find active entry error")
            Result.failure(e)
        }
    }
}
