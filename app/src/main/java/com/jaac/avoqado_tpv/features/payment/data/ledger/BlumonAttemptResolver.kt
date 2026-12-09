package com.jaac.avoqado_tpv.features.payment.data.ledger

import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.cobropropio.esDelMotor
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Resolves a saved PAX attempt. Never invokes the SDK or treats missing bank evidence as a decline. */
@Singleton
class BlumonAttemptResolver @Inject constructor(
    private val ledger: PaymentAttemptLedger,
    private val recovery: LedgerServerRecovery,
    private val api: TerminalAttemptApiService,
    private val storage: SecureStorage,
) {
    enum class State { PENDING, RELEASED, RECORDED, MONEY_EVIDENCE, PERMISSION_REQUIRED, UNAVAILABLE }
    data class Result(
        val state: State,
        val row: PaymentAttemptEntity? = null,
        val serverAnswered: Boolean = false,
        val resultJson: String? = null,
    )

    private val mutex = Mutex()
    private val unsavedVetoes = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val unsavedMoney = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun hasPermission(): Boolean = runCatching {
        PermissionsRepository.enLaUltimaListaEfectiva(storage, "payments:resolve-no-instrument")
    }.getOrDefault(false)

    /** «Revisé la terminal y no se cobró»: la afirmación del CAJERO (founder, 18 y 25-sep). No es «no presentó tarjeta». */
    fun hasCheckPermission(): Boolean = runCatching {
        PermissionsRepository.enLaUltimaListaEfectiva(storage, "payments:reconcile-uncharged")
    }.getOrDefault(false)

    fun observe(venueId: String, attemptId: String) = ledger.observarIntento(attemptId, venueId).map {
        classify(venueId, attemptId, it)
    }

    /** Fresh durable state plus any evidence that could not be saved. Does not contact the bank. */
    suspend fun current(venueId: String, attemptId: String): Result = mutex.withLock {
        inspect(venueId, attemptId)
    }

    suspend fun consult(venueId: String, attemptId: String): Result = mutex.withLock {
        consultLocked(venueId, attemptId)
    }

    private suspend fun consultLocked(venueId: String, attemptId: String, procesadores: Set<String> = SOLO_PAX): Result {
        if (scopedRow(venueId, attemptId, procesadores) == null) return Result(State.UNAVAILABLE)
        // D5 (533d77, Codex r2 #3): si la duda «el chip rechazó tras aprobar» no se pudo escribir, se reintenta aquí (es local:
        // también sin red) antes de consultar.
        ledger.reintentarChipRechazo(attemptId)
        val reading = try {
            recovery.recoverOne(venueId, attemptId, System.currentTimeMillis(), false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return inspect(venueId, attemptId, procesadores)
        }
        recordarVetoSinGuardar(attemptId, reading)
        val result = inspect(venueId, attemptId, procesadores).copy(serverAnswered = reading.servidorContesto, resultJson = reading.bandejaResueltaJson)
        // The response wins even when a durable write failed and the row still says RELEASED.
        return if (reading.evidenciaPositivaSinRegistro || reading.vetoDelServidor != null)
            result.copy(state = State.MONEY_EVIDENCE)
        else result
    }

    /**
     * El veto que trajo esta lectura y no se pudo escribir se recuerda aquí, venga de quien venga la consulta: si no, la fila se ve limpia y
     * se podría declarar «no se cobró» sin red (Codex código r1: la consulta de cada 15 s del banner).
     */
    suspend fun recordarVetoSinGuardar(attemptId: String, lectura: LedgerServerRecovery.LecturaDelIntento) {
        if (lectura.vetoDelServidor == null) return
        // Si ni se puede leer la fila, tampoco consta que se escribió: se recuerda igual.
        if (runCatching { ledger.leerIntento(attemptId)?.serverVeto }.getOrNull() == null) unsavedVetoes.add(attemptId)
    }

    suspend fun declare(venueId: String, attemptId: String): Result = mutex.withLock {
        if (!hasPermission()) return@withLock Result(State.PERMISSION_REQUIRED)
        val before = inspect(venueId, attemptId)
        if (before.state != State.PENDING) return@withLock before
        val row = before.row ?: return@withLock Result(State.UNAVAILABLE)
        if (!ledger.puedeConciliarBlumon(row, venueId)) return@withLock before.copy(state = State.UNAVAILABLE)
        val staffId = storage.getStaffId()
        // One logical declaration across retries, screen recreation and process death. No extra database migration.
        val resolutionId = UUID.nameUUIDFromBytes("pax:no-instrument:$venueId:$attemptId".toByteArray(Charsets.UTF_8)).toString()
        val response = try {
            api.resolveNoInstrument(venueId, attemptId, NoInstrumentResolutionRequest(row.terminalPaymentRequestId, resolutionId))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withLock inspect(venueId, attemptId)
        }
        if (!response.isSuccessful) {
            val code = runCatching {
                com.google.gson.JsonParser.parseString(response.errorBody()?.string().orEmpty()).asJsonObject.get("code")?.asString
            }.getOrNull()
            if (response.code() == 409 && code == "POSITIVE_EVIDENCE_EXISTS") {
                saveMoney(venueId, attemptId)
                return@withLock inspect(venueId, attemptId).copy(state = State.MONEY_EVIDENCE, serverAnswered = true)
            }
            if (response.code() == 401 || response.code() == 403) {
                PermissionsRepository.invalidarListaTrasRechazo(storage, venueId, staffId)
                return@withLock before.copy(state = State.PERMISSION_REQUIRED, serverAnswered = true)
            }
            return@withLock before.copy(serverAnswered = true)
        }
        val body = response.body()
        // A 2xx alone is not evidence for this row. Check both identities and the original POS request.
        if (body?.success != true || body.attemptId != attemptId || body.attempt?.attemptId != attemptId ||
            body.requestId != row.terminalPaymentRequestId) return@withLock before.copy(serverAnswered = true)
        val money = LiberacionDelServidor.acreditaDinero(body.attempt)
        val veto = LiberacionDelServidor.motivoDelVeto(body.attempt)
        var resultJson: String? = null
        withContext(NonCancellable) {
            // Save all evidence from THIS response before any possible release or cancelled-screen return.
            val moneySaved = !money || saveMoney(venueId, attemptId)
            if (veto != null && !ledger.marcarVetoDelServidor(venueId, attemptId, veto).getOrDefault(false)) unsavedVetoes.add(attemptId)
            if (moneySaved) VeredictoDeIntento.desdeConsultaS6(venueId, attemptId, body)?.let {
                resultJson = ledger.aplicarVeredictoDelServidor(it).getOrNull()?.bandejaResueltaJson
            }
            if (!money && veto == null) {
                val kind = runCatching { body.attempt?.resolution?.get("kind")?.asString }.getOrNull()
                if (kind == null || kind == "NO_INSTRUMENT_PRESENTED") {
                    ledger.aplicarLiberacionDelServidor(LiberacionDelServidor(venueId, attemptId, row.terminalPaymentRequestId, "OPERATOR_RECONCILED"))
                }
            }
        }
        val after = inspect(venueId, attemptId).copy(serverAnswered = true, resultJson = resultJson)
        // A successful POST is not a successful local CAS. Only the freshly read row can announce release.
        if (veto != null || (money && after.state != State.RECORDED)) after.copy(state = State.MONEY_EVIDENCE) else after
    }

    /**
     * El cajero deja constancia de que revisó la terminal y no se cobró, con o sin red (founder, 25-sep; antes sólo sin red
     * y sólo gerencia). Sólo cobros LOCALES: los del POS tienen su propio camino. Primero se consulta a Avoqado; con
     * evidencia de dinero no se declara, y la libreta exige que Avoqado haya contestado alguna vez por ese cobro. Queda
     * quién y cuándo; si después aparece el cobro, la terminal avisa. D22 (17-nov): con red, además, la declaración queda en
     * Avoqado ([enviarDeclaracionRevisada]) y la libreta lo marca ([PaymentAttemptEntity.SUFIJO_DECLARADO_EN_AVOQADO]). También en la Nexgo, desde el botón del banner verde
     * (founder, 3-nov): con las mismas condiciones, y lo demás de esta clase sigue siendo sólo de la pantalla de la PAX.
     */
    suspend fun declareChecked(venueId: String, attemptId: String): Result = mutex.withLock {
        if (!hasCheckPermission()) return@withLock Result(State.PERMISSION_REQUIRED)
        val reading = consultLocked(venueId, attemptId, LOS_DOS)
        if (reading.state != State.PENDING) return@withLock reading
        val row = reading.row ?: return@withLock Result(State.UNAVAILABLE)
        if (row.terminalPaymentRequestId != null || row.serverAnsweredAt == null || !ledger.puedeDeclararseEnDuda(row, venueId)) return@withLock reading
        // Recheck session and effective permission AFTER the network suspension as well as in the UI.
        if (!hasCheckPermission()) return@withLock reading.copy(state = State.PERMISSION_REQUIRED)
        val staffId = storage.getStaffId()
        // 🔴 D22 (founder, 17-nov: «Sí, A1»): con red, la declaración también llega a Avoqado — quién (la sesión, nunca el cuerpo),
        // cuándo, el monto según la libreta y la terminal —, y el dueño la ve en la Bitácora. Sin respuesta se anota sólo aquí,
        // como antes. El CAS local va DESPUÉS del envío: la evidencia que llegue en medio gana (salidaNegativa).
        // Si la consulta de ESTA misma llamada no tuvo respuesta (sin red, WiFi sin salida), no se intenta el envío: fallaría igual y
        // haría esperar al cajero otro tope de red. Se anota sólo aquí y la pantalla lo dice.
        if (reading.serverAnswered) {
            // 🔴 hz:nube0000:na1bd1b1 (Codex r1 #1): justo antes de mandarla, la libreta se vuelve a leer. El historial de AngelPay
            // escribe la aprobación directo en Room (no pasa por el candado): si ya quedó escrita, no sale «no se cobró».
            val justoAntes = inspect(venueId, attemptId, LOS_DOS)
            val filaJustoAntes = justoAntes.row
            if (justoAntes.state != State.PENDING || filaJustoAntes == null || filaJustoAntes.terminalPaymentRequestId != null ||
                !ledger.puedeDeclararseEnDuda(filaJustoAntes, venueId))
                return@withLock justoAntes.copy(serverAnswered = true, resultJson = reading.resultJson)
        }
        val envio = if (!reading.serverAnswered) EnvioRevisado.NO_LLEGO else enviarDeclaracionRevisada(venueId, attemptId, row, staffId)
        val enAvoqado = when (envio) {
            EnvioRevisado.GUARDADO -> true
            EnvioRevisado.NO_LLEGO -> false
            EnvioRevisado.HAY_DINERO -> return@withLock inspect(venueId, attemptId, LOS_DOS).copy(state = State.MONEY_EVIDENCE, serverAnswered = true)
            EnvioRevisado.SIN_PERMISO -> return@withLock reading.copy(state = State.PERMISSION_REQUIRED, serverAnswered = true)
            is EnvioRevisado.ConVeto -> return@withLock envio.resultado
        }
        val cerrada = ledger.declararSinCobroLocal(attemptId, venueId, staffId, enAvoqado)
        val despues = inspect(venueId, attemptId, LOS_DOS).copy(resultJson = reading.resultJson)
        // na1bd1b1: el único hueco que la terminal no puede cerrar sin arriesgar el dinero — la aprobación llegó con el envío en
        // camino. La libreta la conserva (el cierre no aplicó) y Avoqado se quedó con la declaración: se deja el rastro para medirlo.
        // El arreglo de fondo es del SERVIDOR (marcar la declaración contradicha cuando llega el cobro).
        // Codex r2 #3: sólo con dinero de ESTE intento (aprobación del banco, evidencia del servidor o el cobro ya registrado); un veto
        // por evidencia de otra terminal no es «llegó dinero de este intento».
        val fila = despues.row
        val dineroPropio = fila != null && (fila.hostApproved == true || fila.serverPaymentId != null ||
            fila.serverProcessorEvidence == PaymentAttemptEntity.SERVER_PROCESSOR_EVIDENCE_APPROVED ||
            fila.serverOutcome in PaymentAttemptEntity.SERVER_OUTCOMES_CON_DINERO)
        if (enAvoqado && !cerrada && dineroPropio)
            Timber.e("🚨 [Libreta] Avoqado guardó «no se cobró» y en medio llegó dinero de este intento: la declaración quedó contradicha | attemptId=%s", attemptId)
        despues
    }

    /** D22: lo que pasó con el envío de la declaración revisada. */
    private sealed interface EnvioRevisado {
        /** Avoqado la guardó: 2xx de ESTE intento, sin dinero ni veto, con el testimonio que se mandó. */
        data object GUARDADO : EnvioRevisado
        /** Sin red, sin respuesta, 5xx o un rechazo que no habla de dinero ni de permiso (p. ej. un servidor viejo): sólo aquí. */
        data object NO_LLEGO : EnvioRevisado
        /** 409 POSITIVE_EVIDENCE_EXISTS: Avoqado tiene evidencia de cobro. No se declara. */
        data object HAY_DINERO : EnvioRevisado
        /** 401/403: Avoqado dice que esta sesión no puede declararlo. No se anota en ningún lado. */
        data object SIN_PERMISO : EnvioRevisado
        /** El 2xx trajo dinero o un veto: ya se guardó lo que trae; no se declara. */
        data class ConVeto(val resultado: Result) : EnvioRevisado
    }

    private suspend fun enviarDeclaracionRevisada(venueId: String, attemptId: String, row: PaymentAttemptEntity, staffId: String?): EnvioRevisado {
        // UNA declaración lógica por intento, en reintentos, pantalla recreada y muerte del proceso; el monto sale de la libreta, así
        // que el cuerpo es idéntico cada vez y el servidor contesta el replay sin escribir otra vez.
        val resolutionId = UUID.nameUUIDFromBytes("tpv:checked:$venueId:$attemptId".toByteArray(Charsets.UTF_8)).toString()
        val response = try {
            api.resolveNoInstrument(
                venueId, attemptId,
                NoInstrumentResolutionRequest(
                    requestId = null, resolutionId = resolutionId, statement = "UNCHARGED_VERIFIED",
                    amountCents = row.amountCents, tipCents = row.tipCents,
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return EnvioRevisado.NO_LLEGO
        }
        if (!response.isSuccessful) {
            val code = runCatching {
                com.google.gson.JsonParser.parseString(response.errorBody()?.string().orEmpty()).asJsonObject.get("code")?.asString
            }.getOrNull()
            return when {
                response.code() == 409 && code == "POSITIVE_EVIDENCE_EXISTS" -> {
                    saveMoney(venueId, attemptId)
                    EnvioRevisado.HAY_DINERO
                }
                response.code() == 401 || response.code() == 403 -> {
                    PermissionsRepository.invalidarListaTrasRechazo(storage, venueId, staffId)
                    EnvioRevisado.SIN_PERMISO
                }
                else -> EnvioRevisado.NO_LLEGO
            }
        }
        val body = response.body()
        // Un 2xx no basta: tiene que ser de ESTE intento, sin solicitud, y publicar el testimonio que se mandó.
        val declaracion = body?.attempt?.resolution
        val esLaNuestra = body?.success == true && body.attemptId == attemptId && body.attempt?.attemptId == attemptId &&
            body.requestId.isNullOrBlank() && declaracion != null &&
            runCatching { declaracion.get("kind")?.asString == "UNCHARGED_VERIFIED" && declaracion.get("id")?.asString == resolutionId }.getOrDefault(false)
        val money = LiberacionDelServidor.acreditaDinero(body?.attempt)
        val veto = LiberacionDelServidor.motivoDelVeto(body?.attempt)
        if (body?.attemptId == attemptId && body.attempt?.attemptId == attemptId && (money || veto != null)) {
            // Lo que trae la respuesta se guarda ANTES de devolver, aunque la pantalla se cierre (el mismo orden que [declare]).
            withContext(NonCancellable) {
                val moneySaved = !money || saveMoney(venueId, attemptId)
                if (veto != null && !ledger.marcarVetoDelServidor(venueId, attemptId, veto).getOrDefault(false)) unsavedVetoes.add(attemptId)
                if (moneySaved) VeredictoDeIntento.desdeConsultaS6(venueId, attemptId, body)?.let { ledger.aplicarVeredictoDelServidor(it) }
            }
            val after = inspect(venueId, attemptId, LOS_DOS).copy(serverAnswered = true)
            return EnvioRevisado.ConVeto(if (after.state == State.RECORDED && veto == null) after else after.copy(state = State.MONEY_EVIDENCE))
        }
        return if (esLaNuestra) EnvioRevisado.GUARDADO else EnvioRevisado.NO_LLEGO
    }

    /**
     * La misma consulta de [declareChecked], ANTES de ofrecer confirmar (Codex plan r1 #2): el banner no ofrece lo que no se puede cumplir.
     * PENDING = se puede ofrecer si [PaymentAttemptEntity.serverAnsweredAt] ya existe; UNAVAILABLE = la llamada puede seguir viva en este proceso.
     */
    suspend fun prepareChecked(venueId: String, attemptId: String): Result = mutex.withLock {
        if (!hasCheckPermission()) return@withLock Result(State.PERMISSION_REQUIRED)
        val reading = consultLocked(venueId, attemptId, LOS_DOS)
        val row = reading.row
        if (reading.state == State.PENDING && (row == null || !ledger.puedeDeclararseEnDuda(row, venueId))) reading.copy(state = State.UNAVAILABLE)
        else reading
    }

    private suspend fun saveMoney(venueId: String, attemptId: String): Boolean {
        val saved = ledger.marcarEvidenciaPositivaDelServidor(venueId, attemptId).getOrDefault(false)
        if (!saved) unsavedMoney.add(attemptId)
        return saved
    }

    private suspend fun scopedRow(venueId: String, attemptId: String, procesadores: Set<String> = SOLO_PAX): PaymentAttemptEntity? =
        ledger.leerIntento(attemptId)?.takeIf {
            storage.getVenueId() == venueId && it.venueId == venueId && it.attemptId == attemptId &&
                it.processor in procesadores && it.kind == PaymentAttemptEntity.KIND_SALE && !it.legacyShadow && !it.esDelMotor()
        }

    private suspend fun inspect(venueId: String, attemptId: String, procesadores: Set<String> = SOLO_PAX): Result =
        classify(venueId, attemptId, scopedRow(venueId, attemptId, procesadores), procesadores)

    private fun classify(venueId: String, attemptId: String, row: PaymentAttemptEntity?, procesadores: Set<String> = SOLO_PAX): Result {
        if (row == null || storage.getVenueId() != venueId || row.venueId != venueId || row.attemptId != attemptId ||
            row.processor !in procesadores || row.kind != PaymentAttemptEntity.KIND_SALE || row.legacyShadow || row.esDelMotor())
            return Result(State.UNAVAILABLE)
        val state = when {
            attemptId in unsavedVetoes || ledger.tieneEvidenciaSinGuardar(attemptId) || row.serverVeto != null -> State.MONEY_EVIDENCE
            row.state == PaymentAttemptEntity.STATE_REGISTRADO && row.serverPaymentId != null -> {
                unsavedMoney.remove(attemptId)
                State.RECORDED
            }
            attemptId in unsavedMoney -> State.MONEY_EVIDENCE
            // D5 (Codex r2 #3): el banco aprobó y el chip rechazó el cierre, pero la duda no se pudo escribir: la fila todavía dice
            // «aprobada». No es evidencia de cobro: es la misma duda. Las declaraciones siguen exigiendo INDETERMINADO en su CAS.
            // Codex r3 #2: con el MOTIVO, para que la pantalla diga lo que pasó y no ofrezca «no presentó tarjeta» (copia sólo para mostrar).
            ledger.chipRechazoPendienteDeEscribir(attemptId) && row.serverProcessorEvidence == null &&
                row.serverOutcome == null && row.serverPaymentId == null ->
                return Result(State.PENDING, row.copy(lastError = PaymentAttemptEntity.MOTIVO_CHIP_RECHAZO_TRAS_APROBACION))
            row.hostApproved == true || row.serverProcessorEvidence == "APPROVED" || row.serverOutcome in PaymentAttemptEntity.SERVER_OUTCOMES_CON_DINERO -> State.MONEY_EVIDENCE
            // RELEASED_NO_EVIDENCE sólo lo tiene la Nexgo (su CAS lo exige): la pantalla de la PAX no cambia.
            row.state == PaymentAttemptEntity.STATE_DESCARTADA &&
                (row.serverOutcome == PaymentAttemptEntity.SERVER_OPERATOR_NO_INSTRUMENT || row.serverOutcome == PaymentAttemptEntity.SERVER_RELEASED_NO_EVIDENCE ||
                    row.lastError?.startsWith("declarado_sin_cobro:") == true) -> State.RELEASED
            row.state == PaymentAttemptEntity.STATE_INDETERMINADO -> State.PENDING
            else -> State.UNAVAILABLE
        }
        return Result(state, row)
    }

    private companion object {
        val SOLO_PAX = setOf(PaymentAttemptEntity.PROCESSOR_BLUMON)
        val LOS_DOS = setOf(PaymentAttemptEntity.PROCESSOR_BLUMON, PaymentAttemptEntity.PROCESSOR_ANGELPAY)
    }
}
