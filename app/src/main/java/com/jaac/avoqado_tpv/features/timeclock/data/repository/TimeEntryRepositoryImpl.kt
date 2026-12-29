package com.jaac.avoqado_tpv.features.timeclock.data.repository

import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.features.timeclock.data.dto.ClockInRequestDto
import com.jaac.avoqado_tpv.features.timeclock.data.dto.ClockOutRequestDto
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
    private val apiService: ApiService
) : TimeEntryRepository {

    override suspend fun clockIn(
        venueId: String,
        staffId: String,
        pin: String,
        jobRole: String?,
        checkInPhotoUrl: String?,
        clockInLatitude: Double?,
        clockInLongitude: Double?,
        clockInAccuracy: Float?,
        facadePhotoUrl: String?
    ): Result<TimeEntry> = withContext(Dispatchers.IO) {
        try {
            val hasGps = clockInLatitude != null && clockInLongitude != null
            Timber.d("⏱ Clocking in staff: $staffId at venue: $venueId, hasPhoto: ${checkInPhotoUrl != null}, hasFacade: ${facadePhotoUrl != null}, hasGps: $hasGps")

            val request = ClockInRequestDto(
                staffId = staffId,
                pin = pin,
                jobRole = jobRole,
                checkInPhotoUrl = checkInPhotoUrl,
                facadePhotoUrl = facadePhotoUrl,
                clockInLatitude = clockInLatitude,
                clockInLongitude = clockInLongitude,
                clockInAccuracy = clockInAccuracy
            )

            val response = apiService.timeEntryClockIn(venueId, request)

            if (response.isSuccessful && response.body()?.data != null) {
                val timeEntry = response.body()!!.data!!.toDomain()
                Timber.i("✅ Clock in successful: ${timeEntry.id}")
                Result.success(timeEntry)
            } else {
                val errorMsg = parseErrorMessage(response.errorBody()?.string(), response.code())
                Timber.e("❌ Clock in failed: $errorMsg")
                Result.failure(ApiException.HttpError(response.code(), errorMsg, errorMsg))
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ Clock in error")
            Result.failure(falla(e))
        }
    }

    override suspend fun clockOut(
        venueId: String,
        staffId: String,
        pin: String,
        checkOutPhotoUrl: String?,
        clockOutLatitude: Double?,
        clockOutLongitude: Double?,
        clockOutAccuracy: Float?,
        depositPhotoUrl: String?,
        skipReason: String?
    ): Result<TimeEntry> = withContext(Dispatchers.IO) {
        try {
            val hasGps = clockOutLatitude != null && clockOutLongitude != null
            val hasPhoto = checkOutPhotoUrl != null
            Timber.d("⏱ Clocking out staff: $staffId at venue: $venueId, hasGps: $hasGps, hasPhoto: $hasPhoto, hasDeposit: ${depositPhotoUrl != null}, skipReason: $skipReason")

            val request = ClockOutRequestDto(
                staffId = staffId,
                pin = pin,
                checkOutPhotoUrl = checkOutPhotoUrl,
                depositPhotoUrl = depositPhotoUrl,
                clockOutLatitude = clockOutLatitude,
                clockOutLongitude = clockOutLongitude,
                clockOutAccuracy = clockOutAccuracy,
                skipReason = skipReason
            )

            val response = apiService.timeEntryClockOut(venueId, request)

            if (response.isSuccessful && response.body()?.data != null) {
                val timeEntry = response.body()!!.data!!.toDomain()
                Timber.i("✅ Clock out successful: ${timeEntry.id}, hours: ${timeEntry.totalHours}")
                Result.success(timeEntry)
            } else {
                val errorMsg = parseErrorMessage(response.errorBody()?.string(), response.code())
                Timber.e("❌ Clock out failed: $errorMsg")
                Result.failure(ApiException.HttpError(response.code(), errorMsg, errorMsg))
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ Clock out error")
            Result.failure(falla(e))
        }
    }

    override suspend fun startBreak(timeEntryId: String): Result<TimeEntry> = withContext(Dispatchers.IO) {
        try {
            Timber.d("⏱ Starting break for entry: $timeEntryId")

            val response = apiService.timeEntryStartBreak(timeEntryId)

            if (response.isSuccessful && response.body()?.data != null) {
                val timeEntry = response.body()!!.data!!.toDomain()
                Timber.i("✅ Break started: ${timeEntry.id}")
                Result.success(timeEntry)
            } else {
                val errorMsg = parseErrorMessage(response.errorBody()?.string(), response.code())
                Timber.e("❌ Start break failed: $errorMsg")
                Result.failure(ApiException.HttpError(response.code(), errorMsg, errorMsg))
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ Start break error")
            Result.failure(falla(e))
        }
    }

    override suspend fun endBreak(timeEntryId: String): Result<TimeEntry> = withContext(Dispatchers.IO) {
        try {
            Timber.d("⏱ Ending break for entry: $timeEntryId")

            val response = apiService.timeEntryEndBreak(timeEntryId)

            if (response.isSuccessful && response.body()?.data != null) {
                val timeEntry = response.body()!!.data!!.toDomain()
                Timber.i("✅ Break ended: ${timeEntry.id}")
                Result.success(timeEntry)
            } else {
                val errorMsg = parseErrorMessage(response.errorBody()?.string(), response.code())
                Timber.e("❌ End break failed: $errorMsg")
                Result.failure(ApiException.HttpError(response.code(), errorMsg, errorMsg))
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ End break error")
            Result.failure(falla(e))
        }
    }

    override suspend fun getTimeEntries(
        venueId: String,
        staffId: String?,
        startDate: String?,
        endDate: String?,
        limit: Int,
        offset: Int
    ): Result<List<TimeEntry>> = withContext(Dispatchers.IO) {
        try {
            Timber.d("⏱ Fetching time entries for venue: $venueId, staffId: $staffId")

            // Use self-service endpoint when staffId is provided (no shifts:manage permission required)
            // Use manager endpoint when no staffId (requires shifts:manage permission)
            val response = if (staffId != null) {
                Timber.d("⏱ Using self-service endpoint (no permission required)")
                apiService.getMyTimeEntries(
                    venueId = venueId,
                    staffId = staffId,
                    startDate = startDate,
                    endDate = endDate,
                    limit = limit
                )
            } else {
                Timber.d("⏱ Using manager endpoint (requires shifts:manage)")
                apiService.getTimeEntries(
                    venueId = venueId,
                    staffId = null,
                    startDate = startDate,
                    endDate = endDate,
                    limit = limit,
                    offset = offset
                )
            }

            if (response.isSuccessful && response.body()?.data != null) {
                val entries = response.body()!!.data!!.map { it.toDomain() }
                Timber.i("✅ Fetched ${entries.size} time entries")
                Result.success(entries)
            } else {
                val errorMsg = parseErrorMessage(response.errorBody()?.string(), response.code())
                Timber.e("❌ Get time entries failed: $errorMsg")
                Result.failure(ApiException.HttpError(response.code(), errorMsg, errorMsg))
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ Get time entries error")
            Result.failure(falla(e))
        }
    }

    override suspend fun getActiveTimeEntries(venueId: String): Result<List<TimeEntry>> = withContext(Dispatchers.IO) {
        try {
            Timber.d("⏱ Fetching active time entries for venue: $venueId")

            val response = apiService.getActiveTimeEntries(venueId)

            if (response.isSuccessful && response.body()?.data != null) {
                val entries = response.body()!!.data!!.map { it.toDomain() }
                Timber.i("✅ Found ${entries.size} active staff members")
                Result.success(entries)
            } else {
                val errorMsg = parseErrorMessage(response.errorBody()?.string(), response.code())
                Timber.e("❌ Get active entries failed: $errorMsg")
                Result.failure(ApiException.HttpError(response.code(), errorMsg, errorMsg))
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ Get active entries error")
            Result.failure(falla(e))
        }
    }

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
                val entries = response.body()?.data?.map { it.toDomain() } ?: emptyList()
                val activeEntry = entries.firstOrNull { it.status == TimeEntryStatus.CLOCKED_IN || it.status == TimeEntryStatus.ON_BREAK }
                Timber.i("✅ Active entry for staff: ${activeEntry?.id ?: "none"}")
                Result.success(activeEntry)
            } else {
                val errorMsg = parseErrorMessage(response.errorBody()?.string(), response.code())
                // En `w`: el Inicio la lee cada 15 s y cada `e` es un reporte de Crashlytics.
                Timber.w("⚠️ Find active entry failed (${response.code()}): $errorMsg")
                // Con su código: 502-504 y 520-527 = el servidor no contestó (ApiException.servidorNoContesto);
                // un 4xx sí es una respuesta. HomeViewModel decide con eso si usa la entrada guardada.
                // Un 404 tampoco es «no tiene entrada»: el SERVIDOR contesta 200 con la lista vacía.
                Result.failure(ApiException.HttpError(response.code(), errorMsg))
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

    /** Sin red, host que no resuelve, conexión rechazada o tiempo agotado: no se sabe si el SERVIDOR registró algo. */
    private fun falla(e: Exception): Exception = if (e is IOException) ApiException.NetworkError(e) else e

    /** La persona lo lee en la pantalla: las palabras del SERVIDOR si las hay, nunca el cuerpo crudo (un 502 trae HTML). */
    private fun parseErrorMessage(errorBody: String?, code: Int): String {
        val delServidor = errorBody?.let { """"message"\s*:\s*"([^"]+)"""".toRegex().find(it)?.groupValues?.get(1) }
        return when (code) {
            400 -> delServidor ?: "Solicitud inválida"
            401 -> "PIN incorrecto"
            403 -> delServidor ?: "No tienes permiso para esta acción"
            404 -> "No se encontró el registro"
            409 -> delServidor ?: "Ya estás registrado"
            429 -> delServidor ?: "Demasiados intentos. Espera un momento."
            else -> delServidor ?: "Error del servidor"
        }
    }
}
