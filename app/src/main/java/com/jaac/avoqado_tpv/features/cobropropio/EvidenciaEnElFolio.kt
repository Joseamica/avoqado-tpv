package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.libreta.LibretaDao
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject

/**
 * Task 16 (C9, C15): la evidencia de dinero del SERVIDOR (aviso del socket o su consulta) va a la tabla donde vive el folio. Decide
 * la FILA, no la forma del folio: si `intentos` tiene ese folio y es de ESA sucursal, la escribe la libreta del motor
 * ([Destino.Motor], sin veredicto en `payment_attempts`); si no (un UUID del SDK, o un folio de 32 hex heredado de la migración que
 * sólo vive en `payment_attempts`), lo de hoy ([Destino.App]). Otra sucursal con el mismo folio no se toca en `intentos`.
 */
class EvidenciaEnElFolio(
    private val ledger: PaymentAttemptLedger,
    /** null = sin motor en este proceso (las pruebas viejas): todo va a `payment_attempts`. */
    private val libreta: () -> Libreta? = { null },
    private val dao: () -> LibretaDao? = { null },
) {
    @Inject constructor(ledger: PaymentAttemptLedger, db: AvoqadoDatabase, motor: dagger.Lazy<MotorDelProceso>) :
        this(ledger, { motor.get().libreta() }, { db.libretaDao() })

    /** [marca] es lo que hoy devuelve `marcarEvidenciaPositivaDelServidor`: con una falla, quien llama no aplica nada más. */
    sealed interface Destino {
        val marca: Result<Boolean>

        data class Motor(override val marca: Result<Boolean>) : Destino
        data class App(override val marca: Result<Boolean>) : Destino
    }

    suspend fun marcar(venueId: String, attemptId: String, pagoId: String?, now: Long): Destino = withContext(NonCancellable) {
        val delMotor = try {
            withContext(Dispatchers.IO) { dao()?.buscar(attemptId)?.takeIf { it.venueId == venueId } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // La base no contestó: no se sabe de qué tabla es; no se escribe nada y la consulta siguiente lo vuelve a intentar.
            Timber.w("🧾 [Motor] no se pudo leer el folio para su evidencia | folio=…%s | %s", attemptId.takeLast(4), e.javaClass.simpleName)
            return@withContext Destino.Motor(Result.failure(e))
        }
        val libretaDelMotor = libreta()
        if (delMotor == null || libretaDelMotor == null) return@withContext Destino.App(ledger.marcarEvidenciaPositivaDelServidor(venueId, attemptId, now))
        Destino.Motor(
            runCatching { withContext(Dispatchers.IO) { libretaDelMotor.guardarEvidenciaDelServidor(AttemptId(attemptId), pagoId) } }
                .onFailure { Timber.w("🧾 [Motor] la evidencia del SERVIDOR no se guardó | folio=…%s | %s", attemptId.takeLast(4), it.javaClass.simpleName) },
        )
    }
}
