package com.jaac.avoqado_tpv.features.payment.data.ledger

import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentLedgerMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.jaac.avoqado_tpv.core.remotepayment.AvisoDeCobrosPendientes
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** hz:14c40593:D5: el campo del contexto guardado con el intento ([PaymentAttemptLedger.anotarCuentaVista]). */
private const val VERSION_VISTA = "versionVista"

/**
 * La Libreta — the single write-ahead API every payment path calls (spec §4.4).
 *
 * Guarantees:
 *  - Writes are committed BEFORE returning (Room suspend DAO = committed on return),
 *    so `openAttempt`+`markAuthorizing` form the pre-SDK barrier.
 *  - Post-SDK marks run inside NonCancellable + IO: they survive screen pops and
 *    ViewModel clears (the Mindform window).
 *  - A failed pre-SDK write refuses processor entry. Post-SDK failures retain the
 *    uncertainty barrier and evidence; they never authorize another charge.
 *  - Financial durability is independent of optional shadow telemetry settings.
 */
@Singleton
class PaymentAttemptLedger(
    private val dao: PaymentAttemptDao,
    private val settingsRepository: TpvSettingsRepository,
    /** Codex TPV r1 #1: sin cablear nunca certifica el cese ([PilaDePantallas.SIN_CABLEAR]). */
    private val pilaDePantallas: PilaDePantallas = PilaDePantallas.SIN_CABLEAR,
) {
    /**
     * Hilt cablea la pila REAL. Constructor SECUNDARIO a propósito (mismo patrón que `RemotePaymentInbox`): un default en el
     * constructor `@Inject` genera una sobrecarga sintética que Dagger rechaza.
     */
    @Inject constructor(
        dao: PaymentAttemptDao,
        settingsRepository: TpvSettingsRepository,
        pila: PilaDePantallasDeAndroid,
    ) : this(dao, settingsRepository, pila as PilaDePantallas)

    /** hz:14c40593:D5: la cuenta que se acaba de revisar para cobrarla, con su versión. Se la queda el siguiente cobro de ESA cuenta. */
    @Volatile private var cuentaVista: Pair<String, Int>? = null

    /**
     * El efectivo de «Método de Pago» no abre intento: la suya se queda aquí con su llave, para sus reintentos y para cuando lo suba la cola.
     * ponytail: en memoria. Si la app muere antes de que suba, sube sin ella (el SERVIDOR lo registra igual); guardarla pide una columna.
     */
    private val vistaDelEfectivo = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Justo antes de cobrar: la versión de [orderId] que se vio. `null` = no se sabe cuál, y la de una revisión anterior ya no vale. */
    fun anotarCuentaVista(orderId: String, version: Int?) { cuentaVista = version?.let { orderId to it } }

    /** El efectivo [attemptId] de [orderId] ya se va a guardar: se queda con la versión que se acaba de revisar, si es de esa cuenta. */
    fun efectivoDeLaCuentaVista(attemptId: String, orderId: String) {
        val vista = cuentaVista?.takeIf { it.first == orderId } ?: return
        cuentaVista = null
        vistaDelEfectivo[attemptId] = vista.second
    }

    /**
     * La versión que se vio al cobrar con [attemptId]; `null` si no era de una mesa o no se pudo leer: nunca frena un registro. La venta del
     * motor propio vive en `intentos` y no pasa por [abrirIntento]: lleva la de la última revisión de [cuentaRevisada] (en memoria, como el efectivo).
     */
    suspend fun versionVista(attemptId: String, cuentaRevisada: String? = null): Int? = vistaDelEfectivo[attemptId] ?: try {
        withContext(Dispatchers.IO) {
            dao.getById(attemptId)?.let { com.google.gson.JsonParser.parseString(it.paymentContextJson).asJsonObject.get(VERSION_VISTA)?.asInt }
                ?: cuentaVista?.takeIf { it.first == cuentaRevisada && dao.esVentaDelMotor(attemptId) }?.second
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.w(error, "📒 [Libreta] sin la versión de la cuenta de %s", attemptId)
        null
    }

    fun observarIntento(attemptId: String, venueId: String) = dao.observeAttempt(attemptId, venueId)

    fun observeUnresolvedCount(venueId: String): kotlinx.coroutines.flow.Flow<Int> = dao.observeUnresolvedCount(venueId)

    /**
     * 🔴 Ronda 20: los intentos que abrió ESTE proceso. En memoria A PROPÓSITO: muere con el proceso, que es justo lo que se
     * quiere saber — una fila a media venta que NO está aquí la dejó un proceso muerto, y su llamada nativa murió con él (el
     * SDK vive en el proceso de la app). Se anota ANTES de reservar: no existe el instante «fila viva que no está en la lista».
     * Sin reloj: una hora del aparato que salta hacia atrás no puede convertir un cobro vivo en huérfano.
     */
    private val intentosDeEsteProceso: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * 🔴 Founder, 25-sep: el TOKEN de este proceso. Viaja en cada reserva ([PaymentAttemptEntity.processToken]) y en cada
     * pregunta «¿qué aparta el aparato?». Sin reloj y en memoria, como [intentosDeEsteProceso]: muere con el proceso, y
     * con él la llamada nativa que protegía.
     */
    private val processToken: String = java.util.UUID.randomUUID().toString()

    /**
     * B1 (Pre-B, Codex r3 #9): lo que el BUILD dice de este aparato — marca y SDK compilado. Seam de pruebas: el carril
     * `testSandboxDebugUnitTest` compila PAX/Blumon, y la Nexgo sólo se puede simular cambiando esto.
     */
    @androidx.annotation.VisibleForTesting internal var marcaDelBuild: MarcaDelBuild = MarcaDelBuild.DE_ESTE_BUILD

    /** Ronda 21 (Codex r19, P2-1): reloj MONOTÓNICO de este proceso — una corrección de la hora del aparato no lo mueve. */
    @androidx.annotation.VisibleForTesting internal var relojMonotonico: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    /**
     * Ronda 21 (Codex r19, P2-1): desde cuándo está cada intento «en duda», en [relojMonotonico]. La espera del aviso del banco
     * se medía con `updated_at` (reloj de pared): una corrección de la hora hacia adelante adelantaba la liberación, y hacia
     * atrás la dejaba apartada. En memoria, como [intentosDeEsteProceso]: sólo este proceso sabe cuánto tiempo REAL lleva.
     * ponytail: una entrada por intento en duda del proceso (decenas al día); si crecieran, podarlas al cerrar la fila.
     */
    private val enDudaDesde = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Empieza a contar la espera de esta duda (si ya contaba, conserva el inicio más antiguo). */
    fun anotarEnDuda(attemptId: String) {
        enDudaDesde.putIfAbsent(attemptId, relojMonotonico())
    }

    /**
     * Ronda 21 (Codex r19, P2-1): cuánto falta, en el reloj monotónico, para que esta duda lleve [esperaMs] en duda. Una duda
     * que este proceso no conocía empieza a contar AHORA: de un proceso anterior no se puede probar cuánto tiempo pasó.
     */
    fun faltaParaLiberarSola(attemptId: String, esperaMs: Long): Long {
        val ahora = relojMonotonico()
        val desde = enDudaDesde.putIfAbsent(attemptId, ahora) ?: ahora
        return (esperaMs - (ahora - desde)).coerceAtLeast(0L)
    }

    /**
     * 🔒 D26 (22-nov, founder: «si dice rechazado, ¿por qué tendríamos que congelar el pago?»). La ÚNICA verdad de «esta terminal
     * sigue cobrando»: un intento de ESTE proceso tiene el lector o el SDK en uso AHORA. Es un hecho del proceso, nunca una nota de
     * la libreta: antes, cualquier fila que se quedara en `KERNEL_ACTIVO`/`AUTORIZANDO`/`INDETERMINADO` sin el fin del SDK (una
     * excepción, una pantalla que se fue, un código raro) apartaba la terminal hasta reiniciar la app.
     *  - Entra al reservar ([abrirIntento]): desde ahí el intento puede abrir el lector.
     *  - Sale cuando consta que el SDK ya no corre con él: su pantalla terminó el flujo sin cancelarse ([sueltaElLector]), o la
     *    libreta escribe un hecho que lo prueba ([marcarSdkRegreso], [markKernelRefused], [markDiscardedBeforeCharge],
     *    [markSinAutorizacion]).
     *  - Y deja de contar sola a los [TOPE_LECTOR_EN_USO_MS] (en [relojMonotonico]): una corrutina cancelada no prueba que la llamada
     *    nativa terminó, así que ahí no se suelta; el tope es lo más que el SDK puede seguir dentro.
     * Mientras cuenta, todo sigue como antes (las filas deciden: aparta el aparato, no se certifica el cese). Sin intento en uso, las
     * notas de este proceso ya no apartan nada; siguen sirviendo para lo suyo: cercar SU venta con dinero en juego y el barrido.
     * En memoria a propósito: muere con el proceso, y con él la llamada nativa.
     */
    private class LectorEnUso(val desde: Long, val solicitud: String?, val esVenta: Boolean)
    private val lectorEnUso = java.util.concurrent.ConcurrentHashMap<String, LectorEnUso>()

    /**
     * D26 (Codex r1 #1 y #2): cada paso al SDK (lector, autorización, cierre EMV) vuelve a contar el tope desde ahora: el tope es de
     * UNA llamada, no del cobro entero (tarjeta + PIN + banco pueden pasar de [TOPE_LECTOR_EN_USO_MS] sin que nada esté trabado).
     */
    private fun renueva(attemptId: String, aunVencida: Boolean) {
        // Codex r2 #2: sólo la entrada al lector o a la autorización (con la solicitud comprobada abierta bajo [candadoDelCese]) puede
        // revivir una marca vencida; tras el banco no (si el cese ya se certificó, una sonda posterior no vuelve a decir «viva»).
        lectorEnUso.computeIfPresent(attemptId) { _, uso ->
            if (aunVencida || relojMonotonico() - uso.desde < TOPE_LECTOR_EN_USO_MS) LectorEnUso(relojMonotonico(), uso.solicitud, uso.esVenta) else uso
        }
    }

    /**
     * D26 (Codex r3 #4): tras el aprobado del banco sigue el cierre EMV (`CompleteEmvTrans`), con sus propios 150 s, aunque la marca ya
     * hubiera vencido mientras esperaba al banco, salvo que el cese ya se haya certificado (entonces no revive: una sonda posterior no
     * vuelve a decir «viva» y el aprobado se registra igual). Nunca lanza: el aprobado ya quedó escrito.
     */
    private suspend fun renuevaParaElCierreEmv(attemptId: String) {
        try {
            candadoDelCese.withLock { renueva(attemptId, aunVencida = !solicitudYaNoAdmite(attemptId)) }
        } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (e: Exception) {
            Timber.w(e, "📒 [Libreta] no se pudo renovar el lector para el cierre EMV de %s", attemptId)
        }
    }

    /**
     * D26 (Codex r2 #2): ¿la solicitud del POS de [attemptId] ya no admite que algo suyo entre al SDK (cese certificado, cancel
     * aceptado, desenlace emitido o lápida)? Con el tope, el cese se puede certificar con una fila `KERNEL_ACTIVO` de este proceso; sin
     * esto, la autorización que siguiera cobraría DESPUÉS del certificado. Ilegible ⇒ no admite (no se entra a ciegas).
     */
    private suspend fun solicitudYaNoAdmite(attemptId: String): Boolean = try {
        val solicitud = dao.getById(attemptId)?.terminalPaymentRequestId
        solicitud != null && dao.cercaDeSolicitud(solicitud).let { it != null && it != "LIBRE" }
    } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (e: Exception) { true }

    /** Ordena [cerrarSolicitudSiCeso] contra [relanzaConElLector]: o se certifica el cese, o se relanza; nunca las dos. */
    private val candadoDelCese = Mutex()

    /**
     * 🔒 D26 (Codex r1 #1): AngelPay relanza el SDK con la MISMA llave tras la sesión vencida (D308), sin reservar otra vez. Sólo si el
     * intento todavía tiene el lector (no venció su tope ni lo soltó) y su solicitud del POS no se cerró, se canceló ni tuvo desenlace;
     * entonces renueva el tope. Bajo el mismo candado que el certificado de cese. false = no se relanza (el rechazo es el final).
     */
    suspend fun relanzaConElLector(attemptId: String): Boolean = candadoDelCese.withLock {
        val uso = lectorEnUso[attemptId] ?: return@withLock false
        if (relojMonotonico() - uso.desde >= TOPE_LECTOR_EN_USO_MS) return@withLock false
        val cerca = uso.solicitud?.let { solicitud ->
            try { dao.cercaDeSolicitud(solicitud) } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (e: Exception) { "ILEGIBLE" }
        }
        if (cerca != null && cerca != "LIBRE") {
            Timber.w("📒 [Libreta] NO se relanza %s: su solicitud %s ya está %s", attemptId, uso.solicitud, cerca)
            return@withLock false
        }
        lectorEnUso[attemptId] = LectorEnUso(relojMonotonico(), uso.solicitud, uso.esVenta)
        true
    }

    /**
     * 🔒 D26 (Codex r1 #2): el flujo de la PAX terminó SIN cancelarse. Suelta el lector salvo que la fila diga que una llamada al SDK
     * pudo quedar dentro sin regreso comprobado (lector, autorización, o un estado posterior sin `sdk_returned_at`: una excepción a
     * media llamada no prueba que la llamada nativa terminó). Ésa cuenta hasta el tope. Nunca lanza (salvo la cancelación).
     */
    suspend fun sueltaElLectorAlTerminarElFlujo(attemptId: String) {
        val fila = try { dao.getById(attemptId) } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (e: Exception) {
            Timber.e(e, "📒 [Libreta] no se pudo leer %s al terminar el flujo: su lector cuenta hasta el tope", attemptId); return
        }
        val puedeSeguirDentro = fila != null && (
            fila.state == PaymentAttemptEntity.STATE_KERNEL_ACTIVO || fila.state == PaymentAttemptEntity.STATE_AUTORIZANDO ||
                (fila.sdkReturnedAt == null && fila.state in ESTADOS_TRAS_EL_HOST))
        if (puedeSeguirDentro) Timber.w("📒 [Libreta] el flujo de %s terminó con la fila en %s sin regreso del SDK: su lector cuenta hasta el tope", attemptId, fila?.state)
        else sueltaElLector(attemptId)
    }


    /** D26: el intento [attemptId] ya no tiene el SDK dentro (su pantalla lo comprobó). Idempotente. */
    fun sueltaElLector(attemptId: String) {
        if (lectorEnUso.remove(attemptId) != null) Timber.d("📒 [Libreta] el intento %s soltó el lector", attemptId)
    }

    /** D26: ¿algún intento de ESTE proceso, salvo [excepto], tiene el lector o el SDK en uso ahora (dentro del tope)? */
    fun hayLectorEnUso(excepto: String? = null): Boolean {
        val ahora = relojMonotonico()
        return lectorEnUso.any { (id, uso) -> id != excepto && ahora - uso.desde < TOPE_LECTOR_EN_USO_MS }
    }

    /**
     * hz:a5bfc2b4:D1: ¿una VENTA tiene el lector ahora? Por ella espera el papel que sale solo. Un reembolso no cuenta: en la N86 no usa el
     * lector, y su marca queda puesta hasta el tope en varias salidas (aprobado, en duda, «atrás» antes de la tarjeta).
     */
    fun hayVentaConElLector(): Boolean {
        val ahora = relojMonotonico()
        return lectorEnUso.values.any { it.esVenta && ahora - it.desde < TOPE_LECTOR_EN_USO_MS }
    }

    /** D26: ¿algún intento de ESTA solicitud del POS tiene el lector o el SDK en uso ahora? Lo pregunta la sonda y el cancel. */
    fun hayLectorEnUsoDeLaSolicitud(requestId: String): Boolean {
        val ahora = relojMonotonico()
        return lectorEnUso.values.any { it.solicitud == requestId && ahora - it.desde < TOPE_LECTOR_EN_USO_MS }
    }

    /**
     * D26: el token con el que se pregunta «¿qué corre en este proceso?» (aparta el aparato, puede seguir vivo, la cuarentena de este
     * proceso). Con un intento en uso, el de siempre: las filas deciden como antes. Sin ninguno, uno que no es de nadie: ninguna nota
     * de este proceso cuenta como cobro corriendo. NUNCA se escribe en una fila: las filas llevan [processToken].
     */
    private fun tokenDeLoQueCorre(enUso: Boolean): String = if (enUso) processToken else SIN_PROCESO

    /**
     * 🔴 Ronda 20 (founder, 23-sep: «no debería trabarse nunca»). Al reabrir, lo que un proceso MUERTO dejó a medias pasa AL
     * INSTANTE a «en duda» — antes esperaba la cuarentena por reloj (10 min) con la terminal apartada, y medido en la N86 eso
     * era exactamente lo que el cajero veía: «resuélvelo o cobra con otra terminal», sin nada que tocar.
     *  · KERNEL_ACTIVO / AUTORIZANDO ⇒ INDETERMINADO `proceso_terminado`: pudo cobrar; se consulta y, sin rastro, se libera.
     *  · PREPARANDO ⇒ DESCARTADA: ninguna llamada capaz de cobrar empezó.
     * Lo que abrió ESTE proceso no se toca. Nunca lanza: un fallo deja la limpieza para la siguiente.
     */
    suspend fun cuarentenaDeHuerfanos(now: Long = System.currentTimeMillis()): Int = try {
        withContext(NonCancellable + Dispatchers.IO) {
            var n = 0
            for (fila in dao.posiblesHuerfanos()) {
                if (fila.attemptId in intentosDeEsteProceso) continue
                n += if (fila.state == PaymentAttemptEntity.STATE_PREPARANDO) dao.descartarPreparandoHuerfano(fila.attemptId, fila.stateVersion, now)
                else dao.cuarentenarHuerfano(fila.attemptId, fila.state, fila.stateVersion, now).also { if (it == 1) anotarEnDuda(fila.attemptId) }
            }
            if (n > 0) Timber.w("📒 [Libreta] %d cobro(s) que dejó un proceso muerto pasan AL INSTANTE a «en duda»", n)
            n
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.e(error, "📒 [Libreta] no se pudo poner en duda lo que dejó un proceso muerto")
        0
    }

    /**
     * Ronda 20: ¿esta duda puede liberarse SOLA (si el servidor lo acepta)? Un Pago rápido de AngelPay en INDETERMINADO sin
     * evidencia, sin veredicto y sin veto — las MISMAS condiciones que el CAS de la liberación local, que es quien decide de
     * verdad — y NUNCA una duda por RELOJ de este proceso: esa fila puede tener todavía el lector dentro.
     */
    fun puedeLiberarseSola(fila: PaymentAttemptEntity, venueId: String): Boolean =
        fila.venueId == venueId && !fila.legacyShadow && fila.processor == PaymentAttemptEntity.PROCESSOR_ANGELPAY &&
            fila.kind == PaymentAttemptEntity.KIND_SALE && fila.terminalPaymentRequestId == null &&
            fila.state == PaymentAttemptEntity.STATE_INDETERMINADO && fila.hostApproved != true && fila.serverOutcome == null &&
            fila.serverProcessorEvidence != PaymentAttemptEntity.SERVER_PROCESSOR_EVIDENCE_APPROVED && fila.serverVeto == null &&
            !hayDineroSinEscribir(fila.attemptId) &&
            !(fila.lastError == PaymentAttemptEntity.CUARENTENA_POR_ANTIGUEDAD && fila.attemptId in intentosDeEsteProceso)

    /** PAX operator recovery is never offered for a call still alive in this process. */
    fun puedeConciliarBlumon(fila: PaymentAttemptEntity, venueId: String): Boolean =
        fila.processor == PaymentAttemptEntity.PROCESSOR_BLUMON && puedeDeclararseEnDuda(fila, venueId)

    /** La misma guarda para la PAX y la Nexgo: lo que usa la declaración revisada (`declareChecked`), abierta a la Nexgo por el banner verde. */
    fun puedeDeclararseEnDuda(fila: PaymentAttemptEntity, venueId: String): Boolean =
        fila.venueId == venueId && !fila.legacyShadow &&
            (fila.processor == PaymentAttemptEntity.PROCESSOR_BLUMON || fila.processor == PaymentAttemptEntity.PROCESSOR_ANGELPAY) &&
            fila.kind == PaymentAttemptEntity.KIND_SALE && fila.state == PaymentAttemptEntity.STATE_INDETERMINADO &&
            !(fila.lastError == PaymentAttemptEntity.CUARENTENA_POR_ANTIGUEDAD && fila.attemptId in intentosDeEsteProceso)

    /** Lo que el banner verde puede ofrecer declarar: con el token de ESTE proceso, que sabe qué cuarentena por reloj sigue viva. */
    fun observarCobrosDeclarables(
        venueId: String,
        limite: Int = DeclaracionDesdeElAviso.TOPE_DE_LA_CONSULTA,
    ): kotlinx.coroutines.flow.Flow<List<CobroDeclarable>> = dao.observarCobrosDeclarables(venueId, processToken, limite)

    fun isEnabled(): Boolean =
        true // Financial durability is mandatory; the setting only controls shadow observability.

    /** Admisión y reserva comparten RoomTx; el SDK corre sólo después de que ésta termina. */
    suspend fun openAttemptForShift(
        shiftRepository: com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository,
        attemptId: String, venueId: String, processor: String, amountCents: Long, tipCents: Long,
        recordingRoute: String, contextJson: String, kind: String = PaymentAttemptEntity.KIND_SALE,
    ): Boolean = try {
        val json = com.google.gson.JsonParser.parseString(contextJson).asJsonObject
        val requestId = json.get("terminalPaymentRequestId")?.takeUnless { it.isJsonNull }?.asString
        candadoDeEvidencia.withLock {
            // 🔴 hz:nube0000:naa0a0de (Codex r4 H3 / r19 del PR #75): LA PUERTA corre AQUÍ, ANTES de la transacción de Caja, y cada
            // escritura suya confirma sola. Dentro de esa transacción, si se revertía (la sesión cambió en la última comprobación,
            // se canceló), Room deshacía la marca de dinero y la memoria ya la había soltado. Dentro, la reserva sólo MIRA la memoria
            // ([abrirIntento] con `evidenceLockHeld`): con el candado tomado de punta a punta, nadie la cambia en medio.
            puertaBajoCandado()
            shiftRepository.guardarNuevaObligacionDeCaja(venueId, kind == PaymentAttemptEntity.KIND_REFUND, requestId) { belonging ->
            json.addProperty("shiftMembership", belonging.kind)
            json.addProperty("localShiftSessionId", belonging.localSessionId)
            json.addProperty("cashDrawerSessionId", belonging.cashDrawerSessionId)
            json.addProperty("shiftId", belonging.serverShiftId)
            abrirIntento(attemptId, venueId, processor, amountCents, tipCents, recordingRoute, json.toString(), kind, evidenceLockHeld = true)
        } }
    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
      catch (error: Exception) { Timber.w(error, "No se admitió la operación en Caja"); false }

    suspend fun openAttempt(
        attemptId: String,
        venueId: String,
        processor: String,
        amountCents: Long,
        tipCents: Long,
        recordingRoute: String,
        contextJson: String,
        kind: String = PaymentAttemptEntity.KIND_SALE,
    ): Boolean = abrirIntento(attemptId, venueId, processor, amountCents, tipCents, recordingRoute, contextJson, kind)

    private suspend fun abrirIntento(
        attemptId: String,
        venueId: String,
        processor: String,
        amountCents: Long,
        tipCents: Long,
        recordingRoute: String,
        contextJson: String,
        kind: String = PaymentAttemptEntity.KIND_SALE,
        evidenceLockHeld: Boolean = false,
    ): Boolean {
        if (!isEnabled()) return true
        intentosDeEsteProceso += attemptId   // Ronda 20: ANTES de reservar (ver [intentosDeEsteProceso])
        // Cancellation propagates; a failed write cannot become permission to charge.
        return runCatching {
            withContext(Dispatchers.IO) {
                val json = runCatching { com.google.gson.JsonParser.parseString(contextJson).asJsonObject }.getOrNull()
                val order = json?.get("orderId")?.takeUnless { it.isJsonNull }?.asString
                // 🔴 `isNullOrEmpty`, NO `isNullOrBlank`: el SQL de la guarda 1 decide «tiene
                // identidad» con `instr(ctx,'"orderId":"')` y sólo descarta la cadena vacía, así
                // que un id de puros espacios le parecía identidad válida mientras aquí se
                // descartaba — la venta quedaba sin cerca Y el aparato suelto. Los dos criterios
                // tienen que ser el MISMO (hallazgo de Codex, 2026-09-12).
                val fragment = if (order.isNullOrEmpty()) null
                    else "\"orderId\":" + com.google.gson.Gson().toJson(order)
                // 🛑 La CERCA del cobro remoto viaja a la sentencia: una solicitud con lápida, con cancel
                // aceptado o con su desenlace final ya escrito NO admite ningún intento nuevo (C.5 / H.3).
                val solicitudRemota = json?.get("terminalPaymentRequestId")?.takeUnless { it.isJsonNull }
                    ?.asString?.takeIf { it.isNotBlank() }
                // hz:14c40593:D5: sólo la cuenta que se releyó, y una vez; lo que manda la tablet no lo leyó esta terminal.
                val vista = cuentaVista?.takeIf { (cuenta, _) -> cuenta == order && solicitudRemota == null }?.also { cuentaVista = null }
                val contexto = if (vista == null) contextJson else json!!.apply { addProperty(VERSION_VISTA, vista.second) }.toString()
                val belonging = com.jaac.avoqado_tpv.features.shift.domain.ShiftBelonging.fromStored(
                    json?.get("shiftMembership")?.takeUnless { it.isJsonNull }?.asString,
                    json?.get("localShiftSessionId")?.takeUnless { it.isJsonNull }?.asString,
                    json?.get("shiftId")?.takeUnless { it.isJsonNull }?.asString,
                    json?.get("cashDrawerSessionId")?.takeUnless { it.isJsonNull }?.asString,
                )
                val now = System.currentTimeMillis()
                // 🔴 Comprobar-e-insertar en UNA sentencia. La versión anterior consultaba y
                // luego insertaba por separado: dos intentos simultáneos leían «terminal libre»
                // y los dos entraban (medido, 1 esperado y 2 obtenidos).
                val reserve: suspend () -> Long = {
                    // 🔴 Codex, pasada final (P1-1): dinero CONOCIDO de otro intento que la libreta no pudo escribir aparta el
                    // aparato entero mientras no se escriba — la fila por sí sola ya no lo muestra (pudo quedar DESCARTADA).
                    // ponytail: todo el aparato y no sólo su venta, porque cercar sólo la venta exigiría leer la fila, que es
                    // justo lo que está fallando; dura hasta la siguiente pasada de la recuperación (≤ 31 s), que la reescribe.
                    // Codex final-2: primero LA PUERTA — si la base ya puede, lo pendiente se escribe aquí y el cobro sigue.
                    // naa0a0de: con el candado ya tomado ([openAttemptForShift]) la puerta ya corrió FUERA de la transacción de Caja;
                    // aquí, dentro de ella, sólo se mira la memoria: una escritura aquí se podía deshacer después de soltar la memoria.
                    if (if (evidenceLockHeld) evidenciaSinGuardar.isNotEmpty() else puertaBajoCandado()) {
                        Timber.w("📒 [Libreta] reserva RECHAZADA: hay dinero del servidor sin escribir (%s) | attemptId=%s", evidenciaSinGuardar.keys, attemptId)
                        -1L
                    } else dao.reserveTerminal(
                        attemptId = attemptId, venueId = venueId, processor = processor, kind = kind,
                        amountCents = amountCents, tipCents = tipCents, recordingRoute = recordingRoute,
                        contextJson = contexto, orderJsonFragment = fragment, now = now,
                        terminalPaymentRequestId = solicitudRemota, processToken = processToken,
                        shiftMembership = belonging.kind, localShiftSessionId = belonging.localSessionId,
                        cashDrawerSessionId = belonging.cashDrawerSessionId,
                        otroIntentoConElLector = hayLectorEnUso(excepto = attemptId),   // D26
                    ).also { fila ->
                        // D26 (Codex r1 #8): la marca se publica BAJO el mismo candado que la reserva: otra reserva simultánea ya la ve.
                        if (fila > 0L) lectorEnUso[attemptId] = LectorEnUso(relojMonotonico(), solicitudRemota, kind == PaymentAttemptEntity.KIND_SALE)
                    }
                }
                val rowId = if (evidenceLockHeld) reserve() else candadoDeEvidencia.withLock { reserve() }
                if (rowId > 0L) {
                    Timber.d("📒 [Libreta] PREPARANDO | attemptId=%s amount=%d+%d", attemptId, amountCents, tipCents)
                    true
                } else if (dao.getById(attemptId) != null) {
                    // PK collision: this attemptId already has a live row. This is the
                    // split/kiosk reuse signal (spec §6) — a second charge is about to
                    // ride an idempotency key the backend will dedupe into the FIRST
                    // record. Loud, never silent.
                    Timber.e("📒🚨 [Libreta] attemptId REUSE detected | attemptId=%s — possible dedup-swallowed charge", attemptId)
                    false
                } else {
                    // La terminal ya está reservada por otro intento (o la orden tiene un cobro
                    // sin resolver, o la solicitud del POS está cercada). No es un error: es el
                    // candado haciendo su trabajo. Se dice CUÁL, porque la pantalla lo traduce.
                    val cerca = solicitudRemota?.let { cercaDeSolicitud(it) } ?: CercaDeSolicitud.LIBRE
                    Timber.w(
                        "📒 [Libreta] entrada al procesador rechazada | attemptId=%s cerca=%s", attemptId, cerca,
                    )
                    false
                }
            }
        }.getOrElse { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            Timber.e(e, "📒 [Libreta] openAttempt failed — processor entry refused")
            false // No durable attempt means the SDK must not run.
        }
    }

    /**
     * 🔴 «No me acuerdo» NO es prueba de que no se cobró.
     *
     * Un ViewModel recreado (el sistema mató la Activity, el cajero volvió atrás) nace sin
     * memoria del cobro en vuelo: sus banderas en RAM dicen «aquí no empezó nada» aunque en
     * la libreta haya una fila AUTORIZANDO. Decidir con esa memoria hacía que un callback
     * vacío se publicara como «cancelado, no se cobró» sobre un cobro que pudo ocurrir.
     * La libreta sobrevive a la muerte del ViewModel; la memoria no.
     *
     * Devuelve null SÓLO cuando la libreta afirma que no hay nada pendiente. Si la consulta
     * falla, devuelve [CobroSinResolver] con `attemptId` nulo: no se puede afirmar «no se
     * cobró» apoyándose en una libreta que no se pudo leer.
     */
    suspend fun cobroSinResolver(): CobroSinResolver? = try {
        // SIN `withContext(Dispatchers.IO)`: un DAO `suspend` de Room ya ejecuta en su propio
        // executor y suspende sin bloquear a quien llama, así que el envoltorio es redundante.
        // ⚠️ Lo COMPROBADO es sólo eso y que, con el envoltorio puesto, el test de recreación
        // observaba la corrutina detenida en `WaitingForResult`. Que el salto de dispatcher
        // FUERA la causa es una hipótesis NO demostrada — quitarlo cambió el síntoma, no se
        // probó el mecanismo. No apoyarse en esta línea para explicar otros comportamientos.
        dao.findUnresolvedCharge()?.let { CobroSinResolver(it.attemptId) }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.e(error, "📒 [Libreta] no se pudo leer si hay un cobro sin resolver — se asume que SÍ")
        CobroSinResolver(null)
    }

    /**
     * 🔴 Founder, 29-sep-2026: ¿hay una devolución SIN RESOLVER de este pago? Si la hay, no se intenta otra del MISMO pago
     * (sería devolver dos veces); las ventas y las devoluciones de otros pagos siguen. Null si no hay, o si la libreta no se
     * pudo leer: en ese caso la apertura del intento ([openAttempt]) es la segunda puerta, y sin ella no se devuelve nada.
     */
    suspend fun devolucionSinResolver(originalPaymentId: String): PaymentAttemptEntity? = try {
        dao.devolucionSinResolver("\"originalPaymentId\":" + com.google.gson.Gson().toJson(originalPaymentId))
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.e(error, "📒 [Libreta] no se pudo leer si el pago %s tiene una devolución sin resolver", originalPaymentId)
        null
    }

    /**
     * 🔴 ¿Cuál es MI cobro pendiente? Adopción por IDENTIDAD, nunca «el último».
     *
     * Un ViewModel recreado necesita recuperar el intento que dejó en vuelo. Hasta el 2026-09-12
     * bastaba con pedir «el cobro sin resolver» porque sólo podía haber uno: una obligación
     * pendiente apagaba el aparato entero. Desde que cerca su propia venta y deja cobrar las demás,
     * pueden convivir varias — y adoptar la más reciente sería colgarle a esta solicitud el
     * desenlace de otra cuenta: dinero mal atribuido, que es justo lo que la libreta existe
     * para impedir.
     *
     * **Sólo por identidad**: la fila cuyo contexto lleva ESTA `terminalPaymentRequestId`. El id
     * sobrevive a la recreación (vive en el `SavedStateHandle`), así que para un cobro del POS la
     * fila propia SIEMPRE se encuentra por aquí.
     *
     * 🔴 Hubo un respaldo —«si hay UNA sola pendiente sin dueño, adóptala»— y Codex demostró que
     * era un P1 de dinero (2026-09-12): «sin solicitud del POS» también describe a una **venta
     * LOCAL legítima**. Secuencia: A es local e incierta; F0 deja entrar B, del POS; la
     * recuperación registra B antes de que llegue su callback; buscar por la solicitud de B no
     * encuentra nada (REGISTRADO queda fuera) y el respaldo elegía **A**. El callback aprobado de
     * B escribía su autorización sobre A y A quedaba REGISTRADO: la obligación real de A
     * desaparecía del aviso y de la cerca **sin haberse registrado nunca**. Unicidad no demuestra
     * pertenencia.
     *
     * Devolver null aquí NO afirma que no se cobró: quien llama sigue consultando
     * [cobroSinResolver] antes de degradar un callback vacío a «cancelado».
     */
    suspend fun adoptarCobroDeLaSolicitud(requestId: String): CobroSinResolver? = try {
        val fragmento = "\"terminalPaymentRequestId\":" + com.google.gson.Gson().toJson(requestId)
        dao.findUnresolvedForRequest(fragmento)?.let { CobroSinResolver(it.attemptId) }
            ?: run {
                Timber.w("📒 [Libreta] NO se adopta: ninguna fila lleva la solicitud %s", requestId)
                null
            }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.e(error, "📒 [Libreta] no se pudo buscar el cobro de la solicitud %s", requestId)
        null
    }

    /**
     * Fix 4 (D3d): la fila sin resolver de ESTA solicitud —incluida una DESCARTADA con evidencia positiva DURABLE del servidor—
     * tal cual está, o null. Lectura silenciosa (sin el aviso de «no se adopta»): la usa un ViewModel recreado al arrancar el cobro
     * para cargar el veto ANTES de ofrecer cobrar o declarar. Un fallo de lectura es null: quien llama no afirma nada con él.
     */
    suspend fun intentoDeLaSolicitud(requestId: String): PaymentAttemptEntity? = try {
        dao.findUnresolvedForRequest("\"terminalPaymentRequestId\":" + com.google.gson.Gson().toJson(requestId))
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.e(error, "📒 [Libreta] no se pudo leer el intento de la solicitud %s", requestId)
        null
    }

    /** Pre-SDK barrier: committed before the SDK call is allowed to start. */
    suspend fun markAuthorizing(attemptId: String): Boolean = try {
        // 🔴 Codex final-2 (P1-1): la entrada a autorización también pasa por LA PUERTA. B pudo reservar ANTES de que llegara
        // el dinero de A (misma venta); si ese dinero quedó sin escribir, la fila de A no aparta nada y el SQL de aquí no lo ve.
        // Primero se escribe lo pendiente (y entonces la cerca de la venta del CAS lo ve); si no se puede, no se autoriza.
        candadoDeEvidencia.withLock {
            if (puertaBajoCandado()) {
                Timber.w("📒 [Libreta] autorización RECHAZADA: hay dinero del servidor sin escribir (%s) | attemptId=%s", evidenciaSinGuardar.keys, attemptId)
                false
            } else candadoDelCese.withLock { withContext(Dispatchers.IO) {
                // KERNEL_ACTIVO entra aquí como continuación EXPLÍCITA (kernel → autorización
                // online) y sólo por este camino: es del mismo intento, nunca de uno recreado.
                if (solicitudYaNoAdmite(attemptId)) {
                    Timber.w("📒 [Libreta] autorización RECHAZADA: la solicitud del POS ya se cerró o canceló | attemptId=%s", attemptId)
                    false
                } else (dao.casTransition(attemptId,
                    listOf(PaymentAttemptEntity.STATE_PREPARANDO, PaymentAttemptEntity.STATE_KERNEL_ACTIVO),
                    PaymentAttemptEntity.STATE_AUTORIZANDO, System.currentTimeMillis(), processToken = processToken,
                    otroIntentoConElLector = hayLectorEnUso(excepto = attemptId)) == 1).also { if (it) renueva(attemptId, aunVencida = true) }
            } }
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.e(error, "Unable to persist authorization barrier")
        false
    }

    /**
     * 🔴 Write-ahead del kernel: se compromete ANTES de la llamada nativa capaz de
     * aprobar sola (contactless offline, EMV local).
     *
     * Sin esto, el contactless corría con la fila en PREPARANDO — el estado que
     * promete «ninguna llamada capaz de autorizar empezó» y que autoriza a
     * [markDiscardedBeforeCharge] a afirmar «no se cobró». Una muerte del proceso
     * justo después de un `RESULT_OFFLINE_APPROVED` dejaba entonces dinero movido
     * sobre una fila descartable.
     *
     * Devuelve false si no se pudo comprometer: quien llama NO debe entrar al kernel.
     */
    suspend fun markKernelEntered(attemptId: String): Boolean = try {
        // 🔴 Codex final-2 (P1-1): el lector puede aprobar SOLO (contactless offline, EMV local) y su CAS no lleva la cerca de la
        // venta: con dinero del servidor sin escribir, tampoco se entra. Misma PUERTA que la autorización.
        candadoDeEvidencia.withLock {
            if (puertaBajoCandado()) {
                Timber.w("📒 [Libreta] entrada al lector RECHAZADA: hay dinero del servidor sin escribir (%s) | attemptId=%s", evidenciaSinGuardar.keys, attemptId)
                false
            } else candadoDelCese.withLock { withContext(Dispatchers.IO) {
                if (solicitudYaNoAdmite(attemptId)) {
                    Timber.w("📒 [Libreta] entrada al lector RECHAZADA: la solicitud del POS ya se cerró o canceló | attemptId=%s", attemptId)
                    false
                } else (dao.casTransition(attemptId, listOf(PaymentAttemptEntity.STATE_PREPARANDO),
                    PaymentAttemptEntity.STATE_KERNEL_ACTIVO, System.currentTimeMillis(), processToken = processToken,
                    otroIntentoConElLector = hayLectorEnUso(excepto = attemptId)) == 1).also { if (it) renueva(attemptId, aunVencida = true) }
            } }
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.e(error, "📒 [Libreta] markKernelEntered failed — kernel entry refused")
        false
    }

    /**
     * The instant the host answers — BEFORE EMV completion, BEFORE publishing
     * Success. approved=false is an explicit host decline → DESCARTADA (spec §4.2).
     *
     * 🔴 Devuelve si la escritura QUEDÓ. Antes era `Unit` y se tragaba el fallo de
     * disco: la app publicaba `Success(OFFLINE_APPROVED)` sobre un cobro que no
     * quedó registrado en ninguna parte. Quien llama no puede declarar éxito con false.
     */
    suspend fun markHostResponded(
        attemptId: String,
        approved: Boolean,
        operationId: String?,
        referenceNumber: String?,
        authCode: String?
    ): Boolean {
        if (!isEnabled()) return true
        if (approved) return aprobacionDelHost(attemptId, operationId, referenceNumber, authCode).also { renuevaParaElCierreEmv(attemptId) }
        return runCatching {
            withContext(NonCancellable + Dispatchers.IO) {
                // 🔴 Codex, pasada final (P1-1): un RECHAZO dice «no se cobró» y va bajo el candado de la evidencia.
                salidaNegativa(attemptId, "rechazo del host") {
                    escribirRespuestaDelHost(attemptId, PaymentAttemptEntity.STATE_DESCARTADA, operationId, referenceNumber, authCode, false)
                }
            }
        }.getOrElse {
            Timber.e(it, "📒 [Libreta] markHostResponded failed — el desenlace NO quedó guardado")
            false
        }
    }

    /**
     * 🔴 D13 (encargo ff3278, 17-nov): las aprobaciones del banco que la libreta NO pudo escribir (Room falló: disco lleno, error de
     * E/S). Antes el `false` de [markHostResponded] se ignoraba y la pantalla decía «Aprobado» limpio. Esta memoria NO reescribe nada
     * después (Codex r4, pasada exhaustiva: reescribir desde la puerta o la recuperación chocaba con la duda de D5, los vetos, la
     * reserva que se revierte y la Nexgo). Sirve para dos cosas mientras el proceso viva:
     *  1. la pantalla no dice «Aprobado» a secas ([aprobacionPendienteDeGuardar], [revisarAprobacionPendiente]);
     *  2. ninguna salida «no se cobró» cierra ese intento ([hayDineroSinEscribir] en [salidaNegativa] y quien lee
     *     [tieneEvidenciaSinGuardar]).
     * Lo deja a salvo el camino de siempre: AUTORIZADO, unos segundos después (cerca la venta y la recuperación lo toma), o el
     * registro, o la cola. ⚠️ Residual declarado: si el proceso muere antes de eso con la base todavía rota, se pierde, igual que
     * antes (el servidor lo tiene si el registro alcanzó a llegar).
     */
    private val aprobacionSinGuardar = java.util.concurrent.ConcurrentHashMap<String, AprobacionDelHost>()

    /** Lo que dijo el banco al aprobar: lo que AUTORIZADO sella en su fila si la primera escritura no entró (Codex r16 #1). */
    private data class AprobacionDelHost(val operationId: String?, val referenceNumber: String?, val authCode: String?)

    /** ¿El banco aprobó este intento y la libreta todavía no lo pudo escribir (en ninguna forma)? */
    fun aprobacionPendienteDeGuardar(attemptId: String): Boolean = aprobacionSinGuardar.containsKey(attemptId)

    /**
     * La aprobación es dinero: aterriza siempre. Codex r1 #1: la memoria se anota ANTES de escribir y todo va bajo
     * [candadoDeEvidencia], dentro de NonCancellable: ninguna salida «no se cobró» se cuela entre la escritura fallida y la memoria.
     * Si falla, UN reintento inmediato (es la misma sentencia de Room, nunca una llamada al SDK). Devuelve si ESTA llamada
     * escribió (contrato de siempre: una aprobación tardía sobre una fila que ya la tenía da false y no la toca).
     */
    private suspend fun aprobacionDelHost(attemptId: String, operationId: String?, referenceNumber: String?, authCode: String?): Boolean =
        withContext(NonCancellable) {
            candadoDeEvidencia.withLock {
                aprobacionSinGuardar[attemptId] = AprobacionDelHost(operationId, referenceNumber, authCode)
                val escribir: suspend () -> Boolean = {
                    try {
                        withContext(Dispatchers.IO) {
                            escribirRespuestaDelHost(attemptId, PaymentAttemptEntity.STATE_HOST_RESPONDIO, operationId, referenceNumber, authCode, true)
                        }
                    } catch (error: Exception) {
                        Timber.e(error, "📒 [Libreta] markHostResponded failed — la aprobación del banco NO quedó guardada | attemptId=%s", attemptId)
                        false
                    }
                }
                if (escribir() || escribir()) {
                    aprobacionSinGuardar.remove(attemptId)
                    return@withLock true
                }
                // El CAS no aplicó o la base no pudo: se decide leyendo.
                val fila = try {
                    withContext(Dispatchers.IO) { dao.getById(attemptId) } ?: run {
                        Timber.e("🚨 [Libreta] el banco aprobó un intento SIN fila en la libreta | attemptId=%s", attemptId)
                        aprobacionSinGuardar.remove(attemptId)
                        return@withLock false
                    }
                } catch (error: Exception) {
                    // Sin poder leer: queda en memoria (aviso y freno de «no se cobró»); el vigilante la vuelve a leer.
                    Timber.e(error, "📒 [Libreta] no se pudo leer el intento aprobado: la aprobación queda en memoria | attemptId=%s", attemptId)
                    return@withLock false
                }
                when {
                    // Ya estaba (repetirla es inocuo) o la fila ya avanzó por el camino de siempre.
                    fila.hostApproved == true || fila.state !in ESPERANDO_AL_BANCO && fila.state != PaymentAttemptEntity.STATE_DESCARTADA -> {
                        aprobacionSinGuardar.remove(attemptId)
                        false
                    }
                    // Codex r19: el orden inverso — la fila ya se cerró como «no se cobró» (una liberación o la declaración del POS ganó)
                    // y DESPUÉS llega la aprobación. NO es el caso de D13 (no falló una escritura): se queda como en main y se reporta.
                    // Marcarla con dinero trababa el cierre de caja sin salida cuando el chip rechazaba el cierre; dejarla libre puede
                    // cobrarse otra vez: es una decisión aparte (anotada en el pizarrón para el founder).
                    fila.state == PaymentAttemptEntity.STATE_DESCARTADA -> {
                        Timber.e("🚨 [Libreta] el banco aprobó un intento que la libreta ya tenía como «no se cobró» (como en main: no se toca) | attemptId=%s kind=%s", attemptId, fila.kind)
                        aprobacionSinGuardar.remove(attemptId)
                        false
                    }
                    // Sigue esperando al banco: la base no escribió. Queda en memoria hasta AUTORIZADO, el registro o la cola.
                    else -> false
                }
            }
        }

    /**
     * D13 (Codex r3 #2 y r4 H5): ¿la aprobación de este intento sigue sin quedar a salvo? Lee la fila: si ya avanzó por el camino de
     * siempre (AUTORIZADO, registro, cola, un veredicto del servidor, la duda de D5) o ya dice que el banco aprobó, se suelta. Nunca
     * escribe. Un fallo de lectura contesta «sigue» (el lado que no oculta el aviso).
     */
    suspend fun revisarAprobacionPendiente(attemptId: String): Boolean {
        if (!aprobacionSinGuardar.containsKey(attemptId)) return false
        val fila = try {
            withContext(NonCancellable + Dispatchers.IO) { dao.getById(attemptId) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return true
        }
        val sigue = fila != null && fila.hostApproved != true &&
            // Codex r13 y r17: AUTORIZADO o REGISTRO_FALLIDO SIN la marca del banco no dejan el cobro recuperable: sigue pendiente.
            (fila.state in ESPERANDO_AL_BANCO || fila.state == PaymentAttemptEntity.STATE_REGISTRO_FALLIDO ||
                fila.state == PaymentAttemptEntity.STATE_AUTORIZADO) &&
            !(fila.state == PaymentAttemptEntity.STATE_INDETERMINADO && fila.lastError == PaymentAttemptEntity.MOTIVO_CHIP_RECHAZO_TRAS_APROBACION)
        if (!sigue) soltarAprobacion(attemptId)
        return sigue
    }

    /** Una transición de [attemptId] que SÍ se escribió la deja a salvo (AUTORIZADO, REGISTRADO, cola, D5; no REGISTRO_FALLIDO). */
    private fun soltarAprobacion(attemptId: String) {
        if (aprobacionSinGuardar.remove(attemptId) != null)
            Timber.w("📒 [Libreta] la aprobación del banco que no se había podido guardar ya quedó a salvo | attemptId=%s", attemptId)
    }

    private suspend fun escribirRespuestaDelHost(
        attemptId: String, to: String, operationId: String?, referenceNumber: String?, authCode: String?, approved: Boolean,
    ): Boolean {
        val n = dao.casHostResponded(
            attemptId,
            listOf(
                PaymentAttemptEntity.STATE_AUTORIZANDO,
                PaymentAttemptEntity.STATE_KERNEL_ACTIVO,
                PaymentAttemptEntity.STATE_PREPARANDO,
                // The live verdict beats the sweep's guess: a charge stuck >quarantine
                // threshold in AUTORIZANDO (hung-then-recovering SaleIcc, AngelPay D308
                // relaunch) may get quarantined to INDETERMINADO by the sweep while still
                // alive — the real host answer (approve OR late explicit decline) must
                // still land, or the row is a permanent false "money moved, no record".
                PaymentAttemptEntity.STATE_INDETERMINADO
            ),
            to, System.currentTimeMillis(),
            operationId, referenceNumber, authCode, approved
        )
        logCas(n, attemptId, to)
        return n == 1
    }

    /** From-PREPARANDO covers contactless offline-approved (no online auth ever runs). */
    suspend fun markAuthorized(attemptId: String, maskedPan: String?, cardBrand: String?, entryMode: String?) {
        if (!isEnabled()) return
        runCatching {
            withContext(NonCancellable + Dispatchers.IO) {
                val n = dao.casWithCardDetails(
                    attemptId,
                    listOf(
                        PaymentAttemptEntity.STATE_HOST_RESPONDIO,
                        PaymentAttemptEntity.STATE_AUTORIZANDO,
                        PaymentAttemptEntity.STATE_KERNEL_ACTIVO,
                        PaymentAttemptEntity.STATE_PREPARANDO,
                        // Live verdict beats the sweep's guess: a still-alive charge quarantined
                        // to INDETERMINADO mid-auth must still be resolvable to AUTORIZADO.
                        PaymentAttemptEntity.STATE_INDETERMINADO
                    ),
                    PaymentAttemptEntity.STATE_AUTORIZADO, System.currentTimeMillis(),
                    maskedPan, cardBrand, entryMode
                )
                logCas(n, attemptId, PaymentAttemptEntity.STATE_AUTORIZADO)
                // Codex r16 #1: AUTORIZADO sólo deja a salvo una aprobación pendiente si TAMBIÉN queda su marca del banco: si después
                // falla el registro, REGISTRO_FALLIDO sin `host_approved` ya no es candidato de la recuperación. Se sella aquí, en
                // el mismo paso (nunca desde otro camino); si el sello no entra, la protección y el aviso siguen.
                if (n == 1) aprobacionSinGuardar[attemptId]?.let { a ->
                    val sellada = runCatching {
                        dao.sellarAprobacionDelHost(attemptId, a.operationId, a.referenceNumber, a.authCode, System.currentTimeMillis()) == 1
                    }.getOrElse {
                        Timber.e(it, "📒 [Libreta] AUTORIZADO entró pero la marca del banco no: la aprobación sigue pendiente | attemptId=%s", attemptId)
                        false
                    }
                    if (sellada) soltarAprobacion(attemptId)
                }
            }
        }.onFailure { Timber.e(it, "📒 [Libreta] markAuthorized failed") }
    }

    suspend fun markRecorded(attemptId: String) = casNonCancellable(
        attemptId,
        from = listOf(
            PaymentAttemptEntity.STATE_AUTORIZADO,
            PaymentAttemptEntity.STATE_HOST_RESPONDIO,
            // Live verdict beats the sweep's guess: a quarantined-but-alive attempt that
            // goes on to record successfully must close as REGISTRADO, not rot forever.
            PaymentAttemptEntity.STATE_INDETERMINADO
        ),
        to = PaymentAttemptEntity.STATE_REGISTRADO, label = "REGISTRADO"
    )

    suspend fun markRecordFailed(attemptId: String, error: String?) {
        if (!isEnabled()) return
        runCatching {
            withContext(NonCancellable + Dispatchers.IO) {
                val n = dao.casWithError(
                    attemptId,
                    listOf(
                        PaymentAttemptEntity.STATE_AUTORIZADO,
                        PaymentAttemptEntity.STATE_HOST_RESPONDIO,
                        // Live verdict beats the sweep's guess: a quarantined-but-alive attempt
                        // whose recording fails must land in REGISTRO_FALLIDO so the queue
                        // handoff (markDeliveredToQueue) can still happen.
                        PaymentAttemptEntity.STATE_INDETERMINADO
                    ),
                    PaymentAttemptEntity.STATE_REGISTRO_FALLIDO, System.currentTimeMillis(), error?.take(500)
                )
                logCas(n, attemptId, PaymentAttemptEntity.STATE_REGISTRO_FALLIDO)
                // D13 (Codex r13): REGISTRO_FALLIDO NO suelta la aprobación pendiente: sin `host_approved` la recuperación no lo
                // toma; lo dejan a salvo la cola (ENTREGADA_A_COLA) o el registro.
                if (n == 1) avisarIncertidumbre(attemptId)
            }
        }.onFailure { Timber.e(it, "📒 [Libreta] markRecordFailed failed") }
    }

    /**
     * Checkpoint 2 · N4 (diseño v3, D3): al NACER una incertidumbre (INDETERMINADO o REGISTRO_FALLIDO) se pide la
     * recuperación por servidor en el acto — reaplicar un veredicto ya guardado sin red, consultar S6 si hay conexión, y
     * el worker de red como respaldo durable. El hook lo cablea [LedgerRecoveryTrigger] al arrancar; sin él (pruebas,
     * arranque a medias) no pasa nada: el barrido periódico y la reconexión siguen cubriendo. Nunca en REGISTRADO.
     */
    @Volatile var onUncertaintyBorn: ((attemptId: String) -> Unit)? = null

    private fun avisarIncertidumbre(attemptId: String) {
        anotarEnDuda(attemptId)   // Ronda 21: la espera del aviso del banco cuenta desde que nace la duda
        runCatching { onUncertaintyBorn?.invoke(attemptId) }
            .onFailure { Timber.e(it, "📒 [Libreta] el aviso de incertidumbre falló (attemptId=%s)", attemptId) }
    }

    /**
     * Checkpoint 2 (E1–E4): aplica el veredicto del servidor sobre un intento — libreta y bandeja en UNA transacción
     * ([PaymentAttemptDao.aplicarVeredictoDelServidor]). Devuelve `Result` a propósito: el consumidor de la COLA necesita
     * saber si la evidencia quedó durable (si no, no marca sincronizada su fila); los demás pueden ignorar el fallo.
     * Nunca lanza: un fallo aquí no puede bloquear un cobro ya hecho.
     */
    suspend fun aplicarVeredictoDelServidor(veredicto: VeredictoDeIntento): Result<ResultadoDelVeredicto> =
        aplicarVeredictoDelServidor(veredicto, System.currentTimeMillis())

    /** Sobrecarga con el reloj por parámetro (una pasada de recuperación estampa todo con el MISMO `now`); no es un default: un
     *  `mockk` que stubea `aplicarVeredictoDelServidor(any())` no casaría con un parámetro por defecto calculado al vuelo. */
    suspend fun aplicarVeredictoDelServidor(veredicto: VeredictoDeIntento, now: Long): Result<ResultadoDelVeredicto> = runCatching {
        withContext(NonCancellable + Dispatchers.IO) {
            val r = dao.aplicarVeredictoDelServidor(veredicto, now)
            Timber.i(
                "📒 [Libreta] veredicto del servidor %s/%s ⇒ %s (transición=%s, bandeja=%s, contradicción=%s) | attemptId=%s",
                veredicto.fuente, veredicto.outcome, r.decision, r.transiciono, r.bandejaResueltaJson != null, r.contradiccion, veredicto.attemptId,
            )
            if (r.contradiccion) {
                Timber.e("🚨 [Libreta] CONTRADICCIÓN con el servidor | attemptId=%s outcome=%s paymentId=%s", veredicto.attemptId, veredicto.outcome, veredicto.paymentId)
            }
            r
        }
    }.onFailure {
        if (it is kotlinx.coroutines.CancellationException) throw it
        Timber.e(it, "📒 [Libreta] no se pudo aplicar el veredicto del servidor | attemptId=%s", veredicto.attemptId)
    }

    /** E2: reaplica un veredicto FINAL ya guardado (sin red) cuando el estado local cambió. Null si no hay nada guardado. */
    suspend fun reaplicarVeredictoGuardado(attemptId: String): ResultadoDelVeredicto? = reaplicarVeredictoGuardado(attemptId, System.currentTimeMillis())

    suspend fun reaplicarVeredictoGuardado(attemptId: String, now: Long): ResultadoDelVeredicto? = runCatching {
        withContext(NonCancellable + Dispatchers.IO) { dao.reaplicarVeredictoGuardado(attemptId, now) }
    }.getOrElse {
        if (it is kotlinx.coroutines.CancellationException) throw it
        Timber.e(it, "📒 [Libreta] no se pudo reaplicar el veredicto guardado | attemptId=%s", attemptId)
        null
    }

    /**
     * Ventana de confirmación (Task 6): la LIBERACIÓN del servidor cierra la fila INDETERMINADO como DESCARTADA y destraba la
     * venta ([PaymentAttemptDao.cerrarPorLiberacionDelServidor]). Nunca lanza; `true` sólo si transicionó.
     */
    suspend fun aplicarLiberacionDelServidor(l: LiberacionDelServidor, now: Long = System.currentTimeMillis()): Result<Boolean> = runCatching {
        // 🔴 D22: la declaración del CAJERO que Avoqado guardó («revisé y no se cobró») no es «no presentó tarjeta» ni el silencio
        // del banco: se cierra con el MISMO CAS que la declaración local, marcada «en Avoqado», y nunca sobre un cobro del POS. Si
        // la fila ya se había cerrado sólo en la libreta (la respuesta del envío se perdió), sólo se le agrega la marca.
        if (l.evidencia == LiberacionDelServidor.CAJERO_REVISO) {
            if (l.requestId != null) return@runCatching false
            return@runCatching salidaNegativa(l.attemptId, "declaración del cajero en Avoqado") {
                declararSinCobroLocalYa(l.attemptId, l.venueId, l.quien, enAvoqado = true) ||
                    run {
                        if (dao.marcarDeclaracionEnAvoqado(l.attemptId, l.venueId, PaymentAttemptEntity.SUFIJO_DECLARADO_EN_AVOQADO) == 1)
                            Timber.w("📒 [Libreta] la declaración local de %s ya estaba en Avoqado: marcada", l.attemptId)
                        false
                    }
            }
        }
        val outcome = if (l.evidencia == "OPERATOR_RECONCILED") PaymentAttemptEntity.SERVER_OPERATOR_NO_INSTRUMENT else PaymentAttemptEntity.SERVER_RELEASED_NO_EVIDENCE
        // 🔴 Pieza C (22-sep): sin `requestId` la liberación es de un cobro LOCAL y va a su propio CAS, que exige
        // `terminal_payment_request_id IS NULL`. Las dos consultas son excluyentes por construcción: una fila del POS
        // nunca la cierra la local, ni al revés — la pertenencia se comprueba dentro del UPDATE, no aquí.
        val motivo = PaymentAttemptEntity.LAST_ERROR_LIBERADA_PREFIX + l.evidencia
        // 🔴 Codex, pasada final (P1-1): una respuesta limpia que ya estaba en vuelo no cierra lo que el servidor ya dijo que
        // tiene dinero, aunque esa evidencia no se haya podido escribir todavía.
        val cerrada = salidaNegativa(l.attemptId, "liberación del servidor") {
            val n =
                if (l.requestId == null) dao.cerrarPorLiberacionLocalDelServidor(l.attemptId, l.venueId, outcome, motivo, now)
                else dao.cerrarPorLiberacionDelServidor(l.attemptId, l.venueId, l.requestId, outcome, motivo, now)
            n == 1
        }
        if (cerrada)
            Timber.w(
                "📒 [Ledger] %s liberada por el servidor (%s, solicitud %s): la venta queda destrabada",
                l.attemptId, l.evidencia, l.requestId ?: "LOCAL (cobro en la terminal)",
            )
        cerrada
    }.onFailure {
        if (it is kotlinx.coroutines.CancellationException) throw it
        Timber.e(it, "📒 [Libreta] no se pudo aplicar la liberación del servidor | attemptId=%s", l.attemptId)
    }

    /**
     * Task 7 · fix 4: la evidencia POSITIVA del servidor sobre el intento (banco APPROVED sin Payment, o un outcome con dinero sin
     * `paymentId`) se hace DURABLE en la fila ([PaymentAttemptDao.marcarEvidenciaPositivaDelServidor]). `NonCancellable`: la
     * escribe también un ViewModel que muere. Nunca lanza; `Result` para que quien llama pueda decir si quedó escrita — pero un
     * fallo aquí NUNCA se lee como «sin evidencia»: el veto en RAM y la contradicción en pantalla no dependen de este retorno.
     */
    /**
     * 🔴 Codex r5-4 (22-sep): hace DURABLE un veto del servidor — pago no atribuible, evidencia de otra terminal o
     * evidencia sin dueño. Los tres viajaban sólo en RAM, y con tres consumidores concurrentes (el sondeo de la
     * pantalla, la recuperación inmediata y el worker) una respuesta LIMPIA y ATRASADA pasaba el CAS y liberaba la
     * venta después de que otra ya había traído la contradicción. `NonCancellable`: lo escribe también un ViewModel
     * que muere. Nunca lanza; un fallo al escribir NO se lee como «sin veto».
     */
    suspend fun marcarVetoDelServidor(venueId: String, attemptId: String, motivo: String, at: Long = System.currentTimeMillis()): Result<Boolean> = runCatching {
        withContext(NonCancellable + Dispatchers.IO) {
            val n = dao.marcarVetoDelServidor(attemptId, venueId, motivo, at)
            if (n == 1) Timber.w("📒 [Libreta] VETO del servidor durable (%s) | attemptId=%s", motivo, attemptId)
            n == 1
        }
    }.onFailure {
        if (it is kotlinx.coroutines.CancellationException) throw it
        Timber.e(it, "📒 [Libreta] no se pudo guardar el veto del servidor | attemptId=%s", attemptId)
    }

    suspend fun marcarEvidenciaPositivaDelServidor(venueId: String, attemptId: String, at: Long = System.currentTimeMillis()): Result<Boolean> =
        // 🔴 Codex, pasada final (P1-1): escritura y memoria bajo el candado de las salidas — ninguna de ellas puede mirar la
        // memoria (vacía) y cerrar la fila mientras esta evidencia está a medio escribirse. `NonCancellable` también para esperar
        // el candado: una pantalla que muere no puede dejar la evidencia sin escribir NI sin recordar.
        withContext(NonCancellable) {
            candadoDeEvidencia.withLock {
                runCatching {
                    withContext(Dispatchers.IO) {
                        val n = dao.marcarEvidenciaPositivaDelServidor(attemptId, venueId, at)
                        if (n == 1) Timber.w("📒 [Libreta] evidencia POSITIVA del servidor (sin Payment) durable | attemptId=%s", attemptId)
                        n == 1
                    }
                }.onSuccess {
                    evidenciaSinGuardar.remove(attemptId)
                }.onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    // 🔴 Ronda 24 (Codex r22, P1-2): el servidor YA dijo que hay dinero; que la escritura falle no lo desdice. Se
                    // recuerda en memoria —bloquea las salidas negativas y la reserva— y la pasada siguiente la vuelve a escribir.
                    evidenciaSinGuardar[attemptId] = venueId
                    Timber.e(it, "📒 [Libreta] no se pudo guardar la evidencia positiva del servidor — queda en memoria y se reintenta | attemptId=%s", attemptId)
                }
            }
        }

    /**
     * 🔴 Ronda 24 (Codex r22, P1-2): la evidencia positiva del servidor que NO se pudo escribir (intento → venue). En memoria a
     * propósito: si la escritura falla, tampoco se podría guardar aquí. Mientras esté, ni el cierre sin red ni la liberación sola
     * la tocan; [reintentarEvidenciaSinGuardar] la vuelve a escribir en cada pasada. ⚠️ Residual declarado: si además el proceso
     * muere antes del reintento, se pierde — el servidor la conserva y la vuelve a dar en la consulta siguiente.
     */
    private val evidenciaSinGuardar = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * 🔴 Codex, pasada final (P1-1): [evidenciaSinGuardar] frenaba sólo la oferta del botón, la declaración y el inicio de la
     * liberación sola. La liberación del servidor, el rechazo del SDK y la reserva del cobro siguiente la ignoraban — y una
     * salida que ya la había mirado (vacía) cerraba igual si la evidencia llegaba antes de su escritura. Ahora la escritura de la
     * evidencia, TODA salida que dice «no se cobró» y la reserva van bajo este candado, y cada una mira la memoria DENTRO de él,
     * junto a su escritura. Serializa escrituras cortas y raras de la libreta; ninguna llama a otra estando dentro.
     */
    private val candadoDeEvidencia = Mutex()

    /** ¿El servidor dijo que hay dinero de este intento y la libreta todavía no lo pudo escribir? También lo lee la pantalla. */
    fun tieneEvidenciaSinGuardar(attemptId: String): Boolean = hayDineroSinEscribir(attemptId)

    /** Dinero CONOCIDO de este intento que la libreta no pudo escribir: la evidencia del servidor o la aprobación del banco (D13). */
    private fun hayDineroSinEscribir(attemptId: String): Boolean =
        evidenciaSinGuardar.containsKey(attemptId) ||
            // Codex r2 #2: si el chip rechazó el cierre (D5), la aprobación ya no es «cobrado»: es la duda, aunque falte escribirla.
            (aprobacionSinGuardar.containsKey(attemptId) && attemptId !in chipRechazoSinEscribir)

    /** Una salida «no se cobró» bajo [candadoDeEvidencia]: con dinero del intento sin escribir, [escribir] ni se llama y da false. */
    private suspend fun salidaNegativa(attemptId: String, etiqueta: String, escribir: suspend () -> Boolean): Boolean =
        candadoDeEvidencia.withLock {
            // Codex final-2: primero LA PUERTA — si la base ya puede, el dinero pendiente se escribe aquí y el SQL de la salida
            // ya lo ve; si no puede, la memoria frena.
            puertaBajoCandado()
            if (hayDineroSinEscribir(attemptId)) {
                Timber.w("📒 [Libreta] %s RECHAZADA: hay dinero de este intento sin escribir | attemptId=%s", etiqueta, attemptId)
                false
            } else escribir().also { if (it) sueltaElLector(attemptId) }   // D26: la salida escrita prueba que el SDK ya no corre
        }

    /**
     * 🔴 LA PUERTA (Codex final-2, decisión del founder 23-sep): antes de decidir —reservar, EMPEZAR a cobrar o decir «no se
     * cobró»— primero se intenta escribir la evidencia del servidor que quedó pendiente. Devuelve si quedó ALGUNA sin escribir:
     * mientras sea así, nadie decide. Con la base sana la escribe en el acto y todo sigue — no traba nada que no estuviera ya
     * trabado por la propia base rota. Se llama SÓLO con [candadoDeEvidencia] tomado (no lo toma: el `Mutex` no es reentrante).
     */
    private suspend fun puertaBajoCandado(now: Long = System.currentTimeMillis()): Boolean {
        // D5 (533d77, Codex r2 #1): la duda «el chip rechazó tras aprobar» que no se pudo escribir se reintenta aquí, antes de cada
        // decisión (reservar, autorizar, declarar), con o sin red. No frena nada: su venta ya está cercada (HOST_RESPONDIO/AUTORIZANDO).
        for (attemptId in chipRechazoSinEscribir.toList()) {
            if (escribirChipRechazoBajoCandado(attemptId) != ChipRechazo.SIN_ESCRIBIR) soltarChipRechazoEscrito(attemptId)
        }
        for ((attemptId, venueId) in evidenciaSinGuardar.entries.toList()) {
            try {
                withContext(Dispatchers.IO) { dao.marcarEvidenciaPositivaDelServidor(attemptId, venueId, now) }
                evidenciaSinGuardar.remove(attemptId)
                Timber.w("📒 [Libreta] la puerta escribió el dinero pendiente del servidor | attemptId=%s", attemptId)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.e(error, "📒 [Libreta] la puerta no pudo escribir el dinero pendiente | attemptId=%s", attemptId)
            }
        }
        return evidenciaSinGuardar.isNotEmpty()
    }

    /** Vuelve a escribir la evidencia pendiente. Devuelve cuántas siguen sin poder escribirse. */
    suspend fun reintentarEvidenciaSinGuardar(now: Long = System.currentTimeMillis()): Int {
        for ((attemptId, venueId) in evidenciaSinGuardar.entries.toList()) marcarEvidenciaPositivaDelServidor(venueId, attemptId, now)
        return evidenciaSinGuardar.size
    }

    /**
     * La fila tal cual está: la pantalla decide leyendo, nunca adivinando. Un fallo de lectura es «no se pudo leer» (null);
     * una lectura CANCELADA se propaga (fix 2, P2): tragarla la volvía «fila inexistente» y quien lee seguía como si la
     * libreta estuviera vacía.
     */
    suspend fun leerIntento(attemptId: String): PaymentAttemptEntity? = runCatching { dao.getById(attemptId) }.getOrElse {
        if (it is kotlinx.coroutines.CancellationException) throw it
        Timber.w(it, "📒 [Libreta] no se pudo leer el intento %s", attemptId)
        null
    }

    /** Compatibilidad: el DAO comprueba el sucesor durable y su contrato en Tx; sin prueba conserva la fuente. */
    suspend fun markDeliveredToQueue(attemptId: String) = casNonCancellable(
        attemptId, from = listOf(PaymentAttemptEntity.STATE_REGISTRO_FALLIDO),
        to = PaymentAttemptEntity.STATE_ENTREGADA_A_COLA, label = "ENTREGADA_A_COLA"
    )

    /**
     * 📒 El desenlace NO se conoce: el SDK volvió sin veredicto del procesador
     * (`U101`, `G505`, `TIMEOUT`…). Ver [DesenlaceDelCobro.INCIERTO].
     *
     * 🔴 Existe porque la alternativa era peor de las dos maneras: marcar DESCARTADA
     * afirma «no se cobró» sobre un cobro que quizá sí ocurrió (y esa fila se PODA a los
     * 7 días, así que la evidencia desaparece), y dejar la fila en AUTORIZANDO deja la
     * verdad al barrido, que tarda 10 minutos en cuarentenarla. INDETERMINADO es el
     * estado que la libreta ya reservaba para esto, y el DAO NUNCA lo poda.
     *
     * `from` deliberadamente corto: sólo desde los dos estados en que todavía no hay
     * veredicto. Un HOST_RESPONDIO, AUTORIZADO o REGISTRADO ya SABE lo que pasó y
     * degradarlo a «no sé» sería perder información, no ganarla.
     *
     * NonCancellable + IO como el resto de marcas post-SDK: se escribe aunque la
     * pantalla muera en el mismo instante.
     */
    suspend fun markIndeterminate(attemptId: String, reason: String) {
        if (!isEnabled()) return
        runCatching {
            withContext(NonCancellable + Dispatchers.IO) {
                val n = dao.casWithError(
                    attemptId,
                    listOf(
                        PaymentAttemptEntity.STATE_AUTORIZANDO,
                        PaymentAttemptEntity.STATE_KERNEL_ACTIVO,
                        PaymentAttemptEntity.STATE_PREPARANDO
                    ),
                    PaymentAttemptEntity.STATE_INDETERMINADO, System.currentTimeMillis(), reason.take(500)
                )
                logCas(n, attemptId, PaymentAttemptEntity.STATE_INDETERMINADO)
                if (n == 1) avisarIncertidumbre(attemptId)
                // 🔴 29-sep: el barrido pudo ponerla en cuarentena POR RELOJ mientras el SDK seguía dentro. Si el SDK regresa sin
                // veredicto, la llamada nativa ya terminó: la duda se queda con su motivo real y el aparato vuelve a cobrar.
                else if (dao.levantarCuarentenaPorReloj(attemptId, System.currentTimeMillis(), reason.take(500)) == 1) {
                    Timber.w("📒 [Libreta] el SDK regresó sin veredicto: la cuarentena por reloj se cambia por «%s» | attemptId=%s", reason, attemptId)
                    avisarIncertidumbre(attemptId)
                }
            }
        }.onFailure { Timber.e(it, "📒 [Libreta] markIndeterminate failed") }
    }

    /** D5 (533d77): lo que quedó del intento cuyo chip rechazó el cierre después de que el banco aprobó. */
    enum class ChipRechazo {
        /** La fila quedó en duda (o ya lo estaba): sin Reintentar, venta cercada, la cierran el servidor o una persona. */
        EN_DUDA,
        /** El servidor ya tiene evidencia de cobro (escrita o sin escribir): la fila conserva la aprobación. */
        HAY_EVIDENCIA,
        /**
         * No se pudo escribir (Room falló o la fila estaba en otro estado). La fila puede seguir aprobada: la pantalla NO marca el
         * fin del SDK, así que la recuperación no la reclama en este proceso, y la duda se reintenta en la puerta y al consultar.
         */
        SIN_ESCRIBIR,
    }

    /**
     * Codex r1 #2: los intentos cuya duda no se pudo escribir, para reintentarla. NO es lo que protege del registro automático (eso
     * lo hace la falta de `sdk_returned_at`, dentro del UPDATE del reclamo). En memoria: mueren con el proceso (residual declarado).
     */
    private val chipRechazoSinEscribir: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** El token de ESTE proceso, para que la recuperación no reclame una venta cuyo SDK sigue aquí dentro (Codex r1 #1). */
    fun tokenDelProceso(): String = processToken

    /**
     * 🔴 D5 (encargo 533d77, opción C, 16-nov): el banco aprobó y la tarjeta rechazó el cierre (`CompleteEmvTrans`). La fila pasa
     * a la DUDA que ya existe ([PaymentAttemptDao.casChipRechazoTrasAprobacion]): sin Reintentar, la venta cercada, y que la
     * cierren el servidor (consulta o aviso del banco) o una persona. Antes la recuperación la registraba sola como cobrada.
     *
     * Va bajo el candado de las salidas: con evidencia de cobro del servidor sin escribir, no se quita la aprobación. Se llama
     * ANTES de [marcarSdkRegreso]. Nunca lanza.
     */
    suspend fun markChipRechazoTrasAprobacion(attemptId: String): ChipRechazo {
        // Codex r3 #1: lo que el bloque ya decidió bajo el candado. Si quien llama se canceló mientras tanto, `withContext` lanza la
        // cancelación AL VOLVER aunque todo se haya guardado: no es «la duda no quedó escrita».
        var decidido: ChipRechazo? = null
        val desenlace = try {
            withContext(NonCancellable + Dispatchers.IO) {
                candadoDeEvidencia.withLock {
                    puertaBajoCandado()
                    escribirChipRechazoBajoCandado(attemptId).also {
                        // Codex r2 #2 (D13): la duda escrita sustituye a la aprobación que faltaba guardar.
                        if (it == ChipRechazo.EN_DUDA) soltarAprobacion(attemptId)
                        // naa0a0de (Codex r1 #3): la duda sin escribir se anota DENTRO del candado: si no, una reserva podía pasar por
                        // la puerta entre el fallo y la anotación y no reintentarla.
                        if (it == ChipRechazo.SIN_ESCRIBIR) chipRechazoSinEscribir.add(attemptId)
                        decidido = it
                    }
                }
            }
        } catch (error: Exception) {
            decidido ?: run {
                Timber.e(error, "📒 [Libreta] markChipRechazoTrasAprobacion failed — la duda no quedó escrita | attemptId=%s", attemptId)
                // Sólo si el bloque ni siquiera decidió (no debería pasar: nada ahí lanza).
                chipRechazoSinEscribir.add(attemptId)
                ChipRechazo.SIN_ESCRIBIR
            }
        }
        // Codex r2 #1: el SIN_ESCRIBIR ya se anotó dentro del candado; volver a anotarlo aquí resucitaba una duda que otra puerta
        // acababa de escribir y soltar.
        if (desenlace != ChipRechazo.SIN_ESCRIBIR) soltarChipRechazoEscrito(attemptId)
        return desenlace
    }

    /**
     * Codex r3 (rediseño de la familia «duda no escrita»): mientras la duda no esté escrita, la pantalla NO marca el fin del SDK
     * (`sdk_returned_at`), así que la fila cuenta como cobro corriendo de ESTE proceso: el reclamo de la recuperación no la toma
     * (condición dentro de su UPDATE, [PaymentAttemptDao.claimRecoveryConElSdkFuera]) y no hay carrera con ninguna memoria. En
     * cuanto la duda queda escrita (o el servidor tiene evidencia), se marca el fin del SDK, que SÍ ocurrió: la pantalla sólo
     * anota aquí intentos cuyo `CompleteEmvTrans` ya regresó.
     */
    private suspend fun soltarChipRechazoEscrito(attemptId: String) {
        // D13 (Codex r5 #2): la duda escrita (o la evidencia del servidor) sustituye a la aprobación que faltaba guardar, también
        // cuando la escribe la puerta de OTRO cobro; si no, la pantalla seguía leyendo «hay dinero» y escondía la salida de D5.
        soltarAprobacion(attemptId)
        if (!chipRechazoSinEscribir.remove(attemptId)) return
        marcarSdkRegreso(attemptId)
    }

    /** Se llama SÓLO con [candadoDeEvidencia] tomado (el `Mutex` no es reentrante). Nunca lanza. */
    private suspend fun escribirChipRechazoBajoCandado(attemptId: String): ChipRechazo = try {
        withContext(NonCancellable + Dispatchers.IO) {
            if (evidenciaSinGuardar.containsKey(attemptId)) return@withContext ChipRechazo.HAY_EVIDENCIA
            val n = dao.casChipRechazoTrasAprobacion(attemptId, System.currentTimeMillis())
            logCas(n, attemptId, PaymentAttemptEntity.STATE_INDETERMINADO)
            if (n == 1) {
                Timber.w("📒 [Libreta] el banco aprobó y el chip rechazó el cierre: queda EN DUDA | attemptId=%s", attemptId)
                avisarIncertidumbre(attemptId)
                return@withContext ChipRechazo.EN_DUDA
            }
            val fila = dao.getById(attemptId) ?: return@withContext ChipRechazo.SIN_ESCRIBIR
            when {
                fila.serverOutcome != null || fila.serverProcessorEvidence == PaymentAttemptEntity.SERVER_PROCESSOR_EVIDENCE_APPROVED ||
                    fila.serverVeto != null || fila.serverPaymentId != null -> ChipRechazo.HAY_EVIDENCIA
                fila.state == PaymentAttemptEntity.STATE_INDETERMINADO &&
                    fila.lastError == PaymentAttemptEntity.MOTIVO_CHIP_RECHAZO_TRAS_APROBACION -> ChipRechazo.EN_DUDA
                else -> ChipRechazo.SIN_ESCRIBIR
            }
        }
    } catch (error: Exception) {
        Timber.e(error, "📒 [Libreta] no se pudo escribir la duda del chip | attemptId=%s", attemptId)
        ChipRechazo.SIN_ESCRIBIR
    }

    /** Reintenta escribir la duda de este intento si quedó pendiente (la pantalla, al consultar; también sin red). Nunca lanza. */
    suspend fun reintentarChipRechazo(attemptId: String) {
        if (attemptId in chipRechazoSinEscribir) markChipRechazoTrasAprobacion(attemptId)
    }

    /** Codex r2 #3: la duda de este intento no se pudo escribir — la pantalla la trata como duda, no como «evidencia de cobro». */
    fun chipRechazoPendienteDeEscribir(attemptId: String): Boolean = attemptId in chipRechazoSinEscribir

    /**
     * 🔒 B1 (21-oct, «ninguna duda de cobro sin salida»): TODA la interacción de este intento con el SDK TERMINÓ — el SDK regresó
     * y la terminal ya no vuelve a él con este intento ([PaymentAttemptEntity.sdkReturnedAt]). Desde aquí, un HOST_RESPONDIO,
     * AUTORIZADO, REGISTRO_FALLIDO o INDETERMINADO de este proceso ya no «puede seguir vivo» ([PaymentAttemptEntity.SQL_PUEDE_SEGUIR_VIVO]):
     * lo que falte (registrar, conciliar) es dinero, y ése lo decide el servidor.
     *
     * 🔴 Sólo donde el regreso está COMPROBADO y es el FINAL:
     *  - PAX: después de que regresa `CompleteEmvTrans` (con éxito o con error), o donde el host ya contestó y no hay cierre EMV
     *    (contactless, o chip que no pide ARPC), y en cada salida de rechazo o sin veredicto que ya no vuelve al SDK. NUNCA en
     *    `markHostResponded`, que se escribe ANTES del cierre EMV.
     *  - AngelPay: al recibir el resultado del SDK embebido cuando ya no se relanza (la sesión expirada relanza con la MISMA llave).
     *  - NUNCA en un `catch` ni en un `finally` de la corrutina: una excepción no prueba que la llamada nativa terminó.
     *
     * NonCancellable + IO como el resto de marcas post-SDK. Nunca lanza: si no se escribe, el intento sigue «pudiendo estar vivo»
     * hasta que este proceso muera — el lado seguro (no se certifica nada).
     */
    suspend fun marcarSdkRegreso(attemptId: String) {
        sueltaElLector(attemptId)   // D26: el regreso comprobado del SDK es el fin de su uso del lector
        runCatching {
            withContext(NonCancellable + Dispatchers.IO) {
                val n = dao.marcarSdkRegreso(attemptId, System.currentTimeMillis())
                if (n == 1) Timber.d("📒 [Libreta] el SDK regresó: terminó su interacción con el intento | attemptId=%s", attemptId)
                else Timber.w("📒 [Libreta] marcarSdkRegreso sin fila | attemptId=%s", attemptId)
            }
        }.onFailure { Timber.e(it, "📒 [Libreta] marcarSdkRegreso failed — el intento sigue contando como vivo | attemptId=%s", attemptId) }
    }

    /**
     * 🔒 B1: ¿con qué cobra ESTE aparato? Sólo [EjecucionDelCobro.EMBEBIDO] certifica el cese (Codex r3 #9). Lee los ajustes
     * en el momento: un ajuste ilegible es [EjecucionDelCobro.DESCONOCIDO].
     */
    internal fun ejecucionDelCobro(): EjecucionDelCobro =
        EjecucionDelCobro.decidir(marcaDelBuild) { settingsRepository.getCurrentSettings() }

    /**
     * 🔒 Codex TPV r1 #1 (22-oct): ¿la app tiene UNA sola pantalla por tarea, y es nuestra `MainActivity`? Sólo así ninguna
     * pantalla del SDK puede RESTAURARSE: `PaymentActivity.onCreate` del AAR de AngelPay 1.0.21 relanza el cobro con
     * `angelpay_req` al restaurarse, sin pasar por la libreta ([PilaDePantallas]). Sin tareas no hay nada que restaurar. Una pila
     * ilegible —lo que sea que lance, también un `Error` de una clase que este Android no tiene— es «no» (fail-closed).
     */
    internal fun soloLaPantallaPrincipal(): Boolean = try {
        pilaDePantallas.tareas().all { it.pantallas == 1 && it.arribaLaPrincipal }
    } catch (error: Throwable) {
        Timber.e(error, "📒 [Libreta] no se pudo leer la pila de pantallas — no se certifica el cese")
        false
    }

    /**
     * 🔒 B1 (21-oct, «ninguna duda de cobro sin salida»): si NINGÚN intento de esta solicitud puede seguir vivo, la deja CERRADA
     * PARA EJECUCIÓN ([PaymentAttemptDao.cerrarSolicitudSiCeso], con el token de ESTE proceso) y devuelve true; también true si
     * ya lo estaba. Es el certificado con el que el servidor suelta la RANURA de la terminal; nunca dice «no se cobró».
     *
     * 🔴 Sólo con el SDK EMBEBIDO (Pre-B, Codex r3 #9): «todo intento de otro proceso cesó porque su proceso murió» es falso en
     * app-a-app — ahí cobra la app EXTERNA de AngelPay, en su propio proceso, y puede seguir viva aunque la nuestra muera. Con
     * app-a-app, respaldo app-a-app, marca desconocida o ajustes ilegibles devuelve false SIN escribir nada.
     * ⚠️ Residual declarado: la libreta no guarda por intento si cobró embebido o con la app externa; se decide con los ajustes
     * de AHORA. Si el ajuste cambió entre el cobro (app-a-app) y la sonda (embebido), un intento app-a-app de un proceso muerto
     * contaría como cesado.
     *
     * 🔴 Y sólo con UNA pantalla por tarea, la nuestra ([soloLaPantallaPrincipal], Codex TPV r1 #1, para TODAS las marcas): con
     * pantallas apiladas, Android puede restaurar la del SDK de AngelPay, cuyo `PaymentActivity.onCreate` (AAR 1.0.21) relanza el
     * cobro con `angelpay_req`. Con la pila apilada o ilegible devuelve false SIN escribir nada.
     *
     * Nunca lanza (una cancelación se propaga): un fallo de lectura o escritura es false — no se certifica lo que no se pudo ver.
     */
    suspend fun cerrarSolicitudSiCeso(requestId: String): Boolean {
        // D26 (Codex r1 #7): ya CERRADA para ejecución y ningún intento suyo con el lector en uso: el cierre durable rige. Una pantalla
        // del SDK de OTRA venta encima (la pila) no la vuelve a «viva».
        if (!hayLectorEnUsoDeLaSolicitud(requestId) &&
            runCatching { dao.bandejaDe(requestId)?.executionClosedAt }.getOrNull() != null
        ) return true
        val ejecucion = runCatching { ejecucionDelCobro() }.getOrDefault(EjecucionDelCobro.DESCONOCIDO)
        if (ejecucion != EjecucionDelCobro.EMBEBIDO) {
            // Debug y no warning (fix 1, M5): en una terminal app-a-app sale en CADA sonda y es la conducta esperada.
            Timber.d("📒 [Libreta] la solicitud %s NO se cierra para ejecución: el cobro corre %s (sólo el SDK embebido certifica el cese)", requestId, ejecucion)
            return false
        }
        if (!soloLaPantallaPrincipal()) {
            Timber.w("📒 [Libreta] la solicitud %s NO se cierra para ejecución: hay pantallas apiladas (el SDK podría restaurarse) o la pila no se pudo leer", requestId)
            return false
        }
        return try {
            // D26: sin un intento de la solicitud con el lector en uso, ninguna nota de este proceso la mantiene viva. Bajo
            // [candadoDelCese]: un relanzamiento ([relanzaConElLector]) no se cuela entre la pregunta y el cierre.
            val cerrada = candadoDelCese.withLock {
                dao.cerrarSolicitudSiCeso(requestId, tokenDeLoQueCorre(hayLectorEnUsoDeLaSolicitud(requestId)), System.currentTimeMillis())
            }
            if (cerrada) Timber.w("📒 [Libreta] solicitud %s CERRADA PARA EJECUCIÓN: ningún intento suyo puede seguir vivo", requestId)
            else Timber.i("📒 [Libreta] la solicitud %s no se cierra: puede seguir viva o no está reclamada", requestId)
            cerrada
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.e(error, "📒 [Libreta] no se pudo cerrar para ejecución la solicitud %s — no se certifica nada", requestId)
            false
        }
    }

    /**
     * 🔴 El kernel rechazó EXPLÍCITAMENTE y sin salir a autorizar (`CtlssDenied`,
     * `CtlssUseContact`, `EmvNoApp`…): esas negativas se deciden DENTRO de la PAX y
     * nunca llegan al procesador, así que la terminal puede liberarse.
     *
     * Existe por disponibilidad, no por contabilidad: sin ella, cada tarjeta que el
     * kernel rechaza dejaría la caja sin poder cobrar hasta el barrido — y son
     * frecuentes (Testarudo, 2026-09-07: nueve rechazos en tres ventas).
     *
     * 🔴 SÓLO se llama con negativa explícita. Un TIMEOUT o un fallo desconocido pueden
     * esconder una transacción que sí avanzó: ésos se quedan retenidos como INDETERMINADO.
     */
    suspend fun markKernelRefused(attemptId: String, reason: String): Boolean {
        if (!isEnabled()) return true
        return runCatching {
            withContext(NonCancellable + Dispatchers.IO) {
                salidaNegativa(attemptId, "rechazo del kernel") {
                    val n = dao.casWithError(
                        attemptId,
                        listOf(PaymentAttemptEntity.STATE_KERNEL_ACTIVO, PaymentAttemptEntity.STATE_PREPARANDO),
                        PaymentAttemptEntity.STATE_DESCARTADA, System.currentTimeMillis(), reason.take(500)
                    )
                    logCas(n, attemptId, PaymentAttemptEntity.STATE_DESCARTADA)
                    n == 1
                }
            }
        }.getOrElse {
            Timber.e(it, "📒 [Libreta] markKernelRefused failed — la terminal sigue retenida")
            false
        }
    }

    /**
     * 📒 SDK 1.0.19 (18-sep) — «no se cobró», CIERTO: la petición NO salió al host. `AUTORIZANDO → DESCARTADA` por
     * [PaymentAttemptDao.marcarSinAutorizacion]. Dos llamadores, y sólo ellos:
     *  - el SDK de AngelPay armó el resultado con `authorizationAttempted = false` y NUESTRA referencia
     *    ([com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayOutcomeClassifier.decidirSegunElSdk119]
     *    → `SIN_AUTORIZACION`), motivo `sin_autorizacion:…`;
     *  - la invocación que pasó el intento a AUTORIZANDO y sabe que NUNCA lanzó el SDK (la validación falló sin otro camino
     *    que fuera a lanzar; Codex r1, P2), motivo `no_lanzado:<causa>`.
     * Nunca como cierre genérico de una fila AUTORIZANDO: fuera de esos dos, esa fila puede ser un cobro en vuelo.
     *
     * 🔴 NO se reusa [markHostResponded] (`approved = false`): escribe `host_approved = 0`, y entonces la bandeja
     * mandaría `PROCESSOR_DECLINED` —«lo rechazó el banco»—, que es falso: la petición nunca llegó al banco.
     * 🔴 Devuelve si la escritura QUEDÓ. Con `false` quien llama NO afirma «no se cobró»: sigue el camino incierto de
     * siempre. `NonCancellable` + IO como el resto de marcas post-SDK: se escribe aunque la pantalla muera en ese
     * instante. Sin [avisarIncertidumbre]: aquí no nace ninguna incertidumbre. Si después la pantalla no puede sostener
     * ese cierre, lo deshace [reabrirSinAutorizacion] (Codex r2).
     */
    suspend fun markSinAutorizacion(attemptId: String, venueId: String, motivo: String): Boolean {
        return try {
            withContext(NonCancellable + Dispatchers.IO) {
                salidaNegativa(attemptId, "«no se cobró» del SDK") {
                    val n = dao.marcarSinAutorizacion(attemptId, venueId, motivo.take(500), System.currentTimeMillis())
                    logCas(n, attemptId, PaymentAttemptEntity.STATE_DESCARTADA)
                    n == 1
                }
            }
        } catch (error: Exception) {
            // Ni siquiera una cancelación puede convertirse en «no se cobró»: sin la fila escrita, quien llama sigue el
            // camino incierto (NonCancellable ya impide que la escritura se corte a medias).
            Timber.e(error, "📒 [Libreta] markSinAutorizacion falló — el cobro NO se declara «no se cobró»")
            false
        }
    }

    /**
     * Codex r2 (P1-2 residual): REABRE la fila que cerró [markSinAutorizacion] — `DESCARTADA → INDETERMINADO` por
     * [PaymentAttemptDao.reabrirSinAutorizacion], sólo la que escribió ESE cierre (mismo `motivoDelCierre`) — cuando la
     * pantalla no puede sostener el «no se cobró»: no pudo releer la fila después del CAS, o el servidor acreditó dinero de
     * este intento que no quedó escrito. Nace una incertidumbre ([avisarIncertidumbre]): la recuperación le pregunta al
     * servidor. Devuelve si QUEDÓ escrita; nunca lanza (una cancelación se propaga). `NonCancellable` + IO: se escribe aunque
     * la pantalla muera en ese instante.
     *
     * [veto]: sólo cuando se reabre por dinero del servidor que no quedó escrito (Codex H3) — va en el MISMO UPDATE y la venta
     * sigue cercada aunque el proceso muera. Por un simple fallo de relectura, null: es una duda, no dinero conocido.
     */
    suspend fun reabrirSinAutorizacion(attemptId: String, venueId: String, motivoDelCierre: String, razon: String, veto: String?): Boolean =
        runCatching {
            withContext(NonCancellable + Dispatchers.IO) {
                val n = dao.reabrirSinAutorizacion(attemptId, venueId, motivoDelCierre.take(500), razon.take(500), veto, System.currentTimeMillis())
                logCas(n, attemptId, PaymentAttemptEntity.STATE_INDETERMINADO)
                if (n == 1) avisarIncertidumbre(attemptId)
                n == 1
            }
        }.getOrElse {
            if (it is kotlinx.coroutines.CancellationException) throw it
            Timber.e(it, "📒 [Libreta] no se pudo reabrir el cierre sin autorización | attemptId=%s", attemptId)
            false
        }

    /**
     * §3.8 (rechazo mudo): ¿qué fila está apartando el APARATO ahora? ([PaymentAttemptDao.findTerminalHold]). La pantalla
     * la NOMBRA —importe y antigüedad— cuando la barrera rechaza un cobro que mandó el POS. Un fallo de lectura es null:
     * sólo deja de nombrarse; nunca cambia la decisión, que ya tomó la barrera.
     */
    suspend fun retencionDelAparato(): PaymentAttemptEntity? = try {
        dao.findTerminalHold(tokenDeLoQueCorre(hayLectorEnUso()))
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.w(error, "📒 [Libreta] no se pudo leer qué aparta la terminal")
        null
    }

    /**
     * La fila que cerca ESTA venta — la cerca 2 de `reserveTerminal` ([PaymentAttemptEntity.SQL_CERCA_LA_VENTA], con el
     * token de ESTE proceso), leída para poder NOMBRARLA.
     *
     * Con esto la pantalla deja de decir «no se pudo guardar el intento **o** esta venta tiene un cobro
     * pendiente»: son dos causas distintas y el cajero no podía saber cuál le tocó (founder, 21-sep).
     * Un fallo de lectura devuelve null y quien llama cae al texto genérico: nunca se AFIRMA una cerca
     * que no se pudo comprobar.
     */
    suspend fun retencionDeLaVenta(orderId: String): PaymentAttemptEntity? = try {
        // Mismo fragmento que arma `openAttempt` para la sentencia de reserva: un formato distinto
        // buscaría un texto que no existe en el JSON y siempre diría «no hay cerca».
        dao.retencionDeLaVenta("\"orderId\":" + com.google.gson.Gson().toJson(orderId), processToken)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.w(error, "📒 [Libreta] no se pudo leer si la venta %s tiene un cobro sin resolver", orderId)
        null
    }

    /**
     * 🧾 Tienda híbrida (R89): ¿la libreta tiene DINERO EN JUEGO de esta venta que el SERVIDOR todavía no confirma? Es la MISMA
     * cerca 2 de `reserveTerminal` ([PaymentAttemptEntity.SQL_CERCA_LA_VENTA]) con el mismo fragmento que [retencionDeLaVenta]:
     * un cobro con tarjeta corriendo, aprobado y sin registrar (AUTORIZADO, REGISTRO_FALLIDO…) o con evidencia del servidor.
     * La PAX y la Nexgo escriben en la misma libreta. Lo que ya está en la cola (ENTREGADA_A_COLA) o registrado no cuenta.
     * Hito 3: la venta del motor vive en `intentos` ([PaymentAttemptDao.motorCercaLaVenta]) y cuenta igual.
     * A diferencia de [retencionDeLaVenta], un fallo de lectura SE LANZA: quien pregunta para no cobrar dos veces falla cerrado.
     */
    suspend fun hayDineroEnJuegoDeLaVenta(orderId: String): Boolean {
        val fragmento = "\"orderId\":" + com.google.gson.Gson().toJson(orderId)
        return dao.retencionDeLaVenta(fragmento, processToken) != null || dao.motorCercaLaVenta(fragmento)
    }

    /** Hito 3: sólo la mitad del motor de [hayDineroEnJuegoDeLaVenta], para el cobro del SDK (sus propias filas ya las retiene su reserva). */
    suspend fun elMotorApartaLaVenta(orderId: String): Boolean =
        dao.motorCercaLaVenta("\"orderId\":" + com.google.gson.Gson().toJson(orderId))

    /**
     * D9 (Mesas, Codex r3): [PaymentAttemptDao.dineroDeTarjetaDeLaCuenta] —cola y libreta de ESTA cuenta en una sola
     * fotografía— con el token de ESTE proceso. Un fallo de lectura SE LANZA: quien pregunta para no cobrar de más falla cerrado.
     */
    suspend fun dineroDeTarjetaSinConfirmarDeLaCuenta(venueId: String, orderId: String): String? =
        dao.dineroDeTarjetaDeLaCuenta(venueId, orderId, "\"orderId\":" + com.google.gson.Gson().toJson(orderId), processToken)

    /** hz:80ad6cb1:D2 (paso C, Codex c-r5 #1): [PaymentAttemptDao.intentosDeLaVenta] con el token de ESTE proceso. Un fallo SE LANZA. */
    suspend fun intentosDeLaVenta(orderId: String): List<IntentoDeLaVenta> =
        dao.intentosDeLaVenta("\"orderId\":" + com.google.gson.Gson().toJson(orderId), processToken)

    /**
     * 🔴 Decisión del founder (23-sep, «corrige y avisa»): los cobros que la terminal dio por NO cobrados y el servidor SÍ
     * registró, en su caso limpio ([PaymentAttemptEntity.SQL_COBRO_POR_RECONOCER]). Los pinta el aviso con «Entendido». Un
     * fallo al leer no tumba la pantalla: se lee como «nada que confirmar» (la fila sigue en la libreta; no se libera nada).
     */
    fun observarCobrosPorReconocer(venueId: String): kotlinx.coroutines.flow.Flow<List<PaymentAttemptEntity>> =
        dao.observarCobrosPorReconocer(venueId).catch { error ->
            Timber.w(error, "📒 [Libreta] no se pudieron leer los cobros por confirmar")
            emit(emptyList())
        }

    /**
     * «Entendido» (Codex r17/r18, P1): el cajero reconoce un cobro que SÍ pasó. Desde el 25-sep esa fila ya no aparta el
     * aparato —sólo puede cercar SU venta—: el «Entendido» corrige la fila y el aviso. Pasa la fila a REGISTRADO —sin invocar
     * el SDK, sin otro intento y sin declarar «no se cobró»— conservando lo que dijo el lector y dejando quién y cuándo. La
     * regla completa se revalida DENTRO del UPDATE. true = quedó confirmado; false = ya no era confirmable (otro aparato o una
     * respuesta nueva lo cambió) o la escritura falló: la fila queda como estaba (en el aviso y, si tiene venta, cercándola).
     */
    suspend fun reconocerCobroRegistrado(venueId: String, attemptId: String, quien: String, now: Long = System.currentTimeMillis()): Boolean =
        runCatching {
            withContext(NonCancellable + Dispatchers.IO) { dao.reconocerCobroRegistrado(attemptId, venueId, quien, now) == 1 }
        }.onSuccess { confirmado ->
            if (confirmado) Timber.w("📒 [Libreta] %s confirmó que el cobro %s SÍ pasó (registrado por el servidor)", quien, attemptId)
            else Timber.w("📒 [Libreta] el cobro %s ya no se podía confirmar", attemptId)
        }.getOrElse {
            if (it is kotlinx.coroutines.CancellationException) throw it
            Timber.e(it, "📒 [Libreta] no se pudo confirmar el cobro %s", attemptId)
            false
        }

    /** ¿La fila que cerca la VENTA es un cobro que SÍ pasó y el cajero puede confirmar («Entendido»)? Un fallo de lectura es «no». */
    private suspend fun esCobroPorReconocer(fila: PaymentAttemptEntity): Boolean =
        runCatching { dao.esCobroPorReconocer(fila.attemptId) == true }.getOrElse {
            if (it is kotlinx.coroutines.CancellationException) throw it
            false
        }

    /**
     * 🔴 Por qué la libreta NO admitió el intento, en la frase que ve el cajero.
     *
     * Vive aquí —y no en cada variante del ViewModel— porque `PaymentViewModel` está DUPLICADO en
     * `production/` y `sandbox/`: una copia por variante es una copia que se queda atrás.
     *
     * @param orderId la venta que se intentaba cobrar (null en un Pago rápido: ahí no hay cerca 2).
     * @param attemptIdPropio el intento de ESTE cobro — nunca se nombra a sí mismo como lo que aparta.
     */
    suspend fun motivoDeLaBarrera(
        orderId: String?,
        attemptIdPropio: String?,
        ahoraMillis: Long = System.currentTimeMillis(),
    ): String {
        fun describir(fila: PaymentAttemptEntity?): String? = fila
            ?.takeUnless { it.attemptId == attemptIdPropio }
            ?.let { AvisoDeCobrosPendientes.importeYAntiguedad(it.amountCents + it.tipCents, it.createdAt, ahoraMillis) }
        val filaVenta = orderId?.takeIf { it.isNotEmpty() }?.let { retencionDeLaVenta(it) }
        val filaAparato = retencionDelAparato()
        val laVenta = describir(filaVenta)
        val elAparato = describir(filaAparato)
        Timber.w(
            "📒 [Libreta] barrera rechazó el intento %s | venta=%s aparato=%s",
            attemptIdPropio ?: "-", laVenta ?: "sin cerca", elAparato ?: "sin cerca",
        )
        // Decisión del founder (23-sep): si lo que cerca la VENTA es un cobro que SÍ pasó, la salida es el «Entendido», no otra
        // terminal. (El aparato ya sólo lo aparta un cobro corriendo: nunca uno «por reconocer».)
        return AvisoDeCobrosPendientes.barreraDeLaLibreta(
            laVenta, elAparato,
            laVentaYaCobrada = laVenta != null && filaVenta != null && esCobroPorReconocer(filaVenta),
        )
    }

    /**
     * El cajero declara que MIRÓ la terminal y ese cobro local no pasó. La decisión real la toma el CAS
     * ([PaymentAttemptDao.declararSinCobroLocal]), que revalida las cinco condiciones DENTRO del UPDATE:
     * entre ofrecer el botón y tocarlo puede haber llegado el veredicto del servidor.
     *
     * @return true si la fila quedó cerrada y la terminal libre.
     */
    suspend fun declararSinCobroLocal(attemptId: String, venueId: String, quien: String?, enAvoqado: Boolean = false): Boolean = try {
        // Ronda 24 (Codex r22, P1-2): evidencia de dinero conocida y todavía sin escribir ⇒ no se declara nada. Pasada final
        // (P1-1): se mira DENTRO del candado, junto al CAS — mirarla antes dejaba cerrar si la evidencia llegaba en medio.
        // D22: [enAvoqado] = Avoqado contestó que la guardó; sólo cambia la marca que lee la pantalla, no el CAS.
        salidaNegativa(attemptId, "declaración sin cobro") { declararSinCobroLocalYa(attemptId, venueId, quien, enAvoqado) }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.e(error, "📒 [Libreta] no se pudo escribir la declaración de %s", attemptId)
        false
    }

    private suspend fun declararSinCobroLocalYa(attemptId: String, venueId: String, quien: String?, enAvoqado: Boolean): Boolean {
        val motivo = PaymentAttemptEntity.PREFIJO_DECLARADO_SIN_COBRO + (quien?.takeIf { it.isNotBlank() } ?: "sin_identificar") +
            (if (enAvoqado) PaymentAttemptEntity.SUFIJO_DECLARADO_EN_AVOQADO else "")
        val filas = dao.declararSinCobroLocal(attemptId, venueId, motivo, System.currentTimeMillis())
        if (filas == 1) Timber.w("📒 [Libreta] declarado SIN COBRO por el cajero | attemptId=%s motivo=%s", attemptId, motivo)
        else Timber.w("📒 [Libreta] la declaración NO aplicó (evidencia o estado cambiaron) | attemptId=%s", attemptId)
        return filas == 1
    }

    /** ONLY from PREPARANDO: a cancel during AUTORIZANDO has an unknown outcome — the row must live. */
    suspend fun markDiscardedBeforeCharge(attemptId: String, reason: String): Boolean {
        return try {
            withContext(Dispatchers.IO) {
                salidaNegativa(attemptId, "descarte antes del cobro") {
                    dao.casWithError(
                        attemptId, listOf(PaymentAttemptEntity.STATE_PREPARANDO),
                        PaymentAttemptEntity.STATE_DESCARTADA, System.currentTimeMillis(), reason
                    ) == 1
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.e(error, "📒 [Libreta] markDiscardedBeforeCharge failed")
            false
        }
    }

    private suspend fun casNonCancellable(attemptId: String, from: List<String>, to: String, label: String) {
        if (!isEnabled()) return
        runCatching {
            withContext(NonCancellable + Dispatchers.IO) {
                val n = dao.casTransition(attemptId, from, to, System.currentTimeMillis(), processToken = processToken)
                logCas(n, attemptId, to)
                if (n == 1) soltarAprobacion(attemptId)
            }
        }.onFailure { Timber.e(it, "📒 [Libreta] mark%s failed", label) }
    }

    /**
     * 🛑 Por qué una solicitud remota ya no admite otro intento (o [CercaDeSolicitud.LIBRE]).
     *
     * La pantalla la consulta cuando una barrera de la libreta falla, para decir lo que de verdad pasó
     * («El POS canceló este cobro. No se cobró.» / «Este cobro ya se cerró.») en vez de «No se pudo guardar
     * el intento». Un fallo de lectura NO se traduce como LIBRE: se contesta CERRADA, que es el lado que no
     * cobra de nuevo.
     */
    /**
     * N0/E6 (checkpoint 2): ¿el servidor que entregó ESTA solicitud contesta el vínculo intento→solicitud (S1)? Se lee de
     * la bandeja DURABLE al decidir, no de la copia en memoria del `RemotePaymentRequest`: un duplicado con versión mayor
     * sube la columna después de haber entregado la entidad. 0 ⇒ camino legacy (sin espera). Un error de lectura ⇒ 0:
     * no esperar nunca es el comportamiento de hoy.
     */
    suspend fun capacidadDeVinculo(requestId: String?): Int {
        if (requestId.isNullOrBlank()) return 0
        return try {
            withContext(Dispatchers.IO) { dao.attemptLinkVersionDeSolicitud(requestId) ?: 0 }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.e(error, "📒 [Libreta] no se pudo leer la capacidad de vínculo de %s — se asume 0", requestId)
            0
        }
    }

    suspend fun cercaDeSolicitud(requestId: String?): CercaDeSolicitud {
        if (requestId.isNullOrBlank()) return CercaDeSolicitud.LIBRE
        return try {
            when (dao.cercaDeSolicitud(requestId)) {
                "CANCELADA_POR_EL_POS" -> CercaDeSolicitud.CANCELADA_POR_EL_POS
                "CERRADA" -> CercaDeSolicitud.CERRADA
                "LIBRE" -> CercaDeSolicitud.LIBRE
                else -> CercaDeSolicitud.LIBRE // la bandeja no tiene esa solicitud: nada que cercar
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.e(error, "📒 [Libreta] no se pudo leer la cerca de %s — se asume cerrada", requestId)
            CercaDeSolicitud.CERRADA
        }
    }

    /**
     * 🛑 C.5 — CAS antes de registrar un cobro en EFECTIVO o CRIPTO de una solicitud remota.
     *
     * Devuelve [CercaDeSolicitud.LIBRE] si puede arrancar (y deja marcado `execution_started_at`, con lo
     * que un cancel posterior contesta ACTIVE en vez de afirmar «no se cobró»). Si el cancel del POS ya
     * ganó, o la solicitud ya está cerrada, devuelve el motivo y NO se registra nada. Fail-closed: una
     * lectura/escritura que falla devuelve CERRADA — quien no puede confirmar, no cobra.
     */
    suspend fun iniciarEjecucionNoTarjeta(requestId: String): CercaDeSolicitud = try {
        if (dao.iniciarEjecucionNoTarjeta(requestId, System.currentTimeMillis()) == 1) CercaDeSolicitud.LIBRE
        else when (val cerca = cercaDeSolicitud(requestId)) {
            CercaDeSolicitud.LIBRE -> CercaDeSolicitud.CERRADA // sin fila PROCESSING no hay nada que arrancar
            else -> cerca
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.e(error, "📒 [Libreta] no se pudo marcar el arranque de efectivo/cripto de %s", requestId)
        CercaDeSolicitud.CERRADA
    }

    private fun logCas(updated: Int, attemptId: String, to: String) {
        if (updated == 1) {
            Timber.d("📒 [Libreta] %s | attemptId=%s", to, attemptId)
        } else {
            // Not an error: races (worker vs callback vs manual) resolve by CAS — the loser logs.
            Timber.w("📒 [Libreta] CAS no-match → %s ignored | attemptId=%s", to, attemptId)
        }
    }
}

/**
 * Un cobro cuyo desenlace no se conoce. [attemptId] es null cuando sabemos que NO podemos
 * afirmar que no hubo cobro, pero no hay fila legible que marcar.
 */
class CobroSinResolver(val attemptId: String?)

/**
 * 🛑 Estado de la CERCA de una solicitud remota (C.5 / H.3). LIBRE va primero a propósito: es el caso
 * normal y el default seguro de un `when`.
 */
enum class CercaDeSolicitud {
    /** Admite intentos: ni cancelada, ni cerrada, ni con lápida. */
    LIBRE,

    /** El POS canceló y la terminal lo aceptó: no se cobró y no se va a cobrar. */
    CANCELADA_POR_EL_POS,

    /** Ya salió su desenlace final (o hay lápida): la terminal no la ejecuta; el POS debe reenviarla. */
    CERRADA,
}

/** D13: los estados en que la respuesta del banco todavía cabe por su propio CAS ([PaymentAttemptLedger.markHostResponded]). */
private val ESPERANDO_AL_BANCO = setOf(
    PaymentAttemptEntity.STATE_AUTORIZANDO, PaymentAttemptEntity.STATE_KERNEL_ACTIVO,
    PaymentAttemptEntity.STATE_PREPARANDO, PaymentAttemptEntity.STATE_INDETERMINADO,
)

/**
 * B1 (Pre-B, Codex r3 #9): lo que el BUILD fija del aparato. [procesador] es `BuildConfig.SUPPORTED_PROCESSOR` (BLUMON = PAX,
 * ANGELPAY = Nexgo); los otros dos, los interruptores COMPILADOS del SDK de AngelPay y de su respaldo app-a-app.
 */
data class MarcaDelBuild(
    val procesador: String,
    val sdkAngelPayCompilado: Boolean,
    val respaldoAppAAppCompilado: Boolean,
) {
    companion object {
        val DE_ESTE_BUILD = MarcaDelBuild(
            procesador = com.jaac.avoqado_tpv.BuildConfig.SUPPORTED_PROCESSOR,
            sdkAngelPayCompilado = com.jaac.avoqado_tpv.BuildConfig.ANGELPAY_SDK_ENABLED,
            respaldoAppAAppCompilado = com.jaac.avoqado_tpv.BuildConfig.ANGELPAY_SDK_FALLBACK_ENABLED,
        )
    }
}

/**
 * 🔒 B1 (Pre-B, Codex r3 #9): con qué corre el cobro con tarjeta de este aparato. Sólo [EMBEBIDO] certifica el cese de un
 * intento de otro proceso: el SDK vive en el proceso de la app y muere con él.
 */
enum class EjecucionDelCobro {
    /** El SDK corre DENTRO de nuestro proceso: PAX/Blumon siempre; Nexgo/AngelPay con su SDK embebido. */
    EMBEBIDO,

    /** Puede cobrar la app EXTERNA de AngelPay, en SU proceso: que el nuestro muera no prueba que ella terminó. */
    APP_A_APP,

    /** Marca que la libreta no conoce o ajustes ilegibles: no se certifica nada. */
    DESCONOCIDO;

    companion object {
        /**
         * PAX/Blumon ⇒ [EMBEBIDO]. Nexgo/AngelPay ⇒ [EMBEBIDO] sólo con el MISMO predicado de producción que elige el flujo SDK
         * (`AngelPayPaymentViewModel.isSdkFlowEnabled`: `ANGELPAY_SDK_ENABLED && settings.angelPaySdkEnabled`, SIN el atajo de
         * pruebas `flujoSdkForzadoParaPruebas`) y sin respaldo app-a-app posible (`ANGELPAY_SDK_FALLBACK_ENABLED &&
         * settings.angelPaySdkFallbackEnabled`, `isAppToAppFallbackEnabled`): ese respaldo le entrega la MISMA llave a la app
         * externa. Los builds Nexgo compilan el respaldo apagado, así que en la calle sólo decide `angelPaySdkEnabled`.
         */
        fun decidir(marca: MarcaDelBuild, ajustes: () -> com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings): EjecucionDelCobro =
            when (marca.procesador) {
                PaymentAttemptEntity.PROCESSOR_BLUMON -> EMBEBIDO
                PaymentAttemptEntity.PROCESSOR_ANGELPAY -> try {
                    val actuales = ajustes()
                    when {
                        !(marca.sdkAngelPayCompilado && actuales.angelPaySdkEnabled) -> APP_A_APP
                        marca.respaldoAppAAppCompilado && actuales.angelPaySdkFallbackEnabled -> APP_A_APP
                        else -> EMBEBIDO
                    }
                } catch (error: Exception) {
                    Timber.e(error, "📒 [Libreta] ajustes ilegibles: no se sabe con qué cobra la terminal")
                    DESCONOCIDO
                }
                else -> DESCONOCIDO
            }
    }
}

/**
 * D26: lo más que el SDK puede seguir dentro de un intento sin que su pantalla lo compruebe (una corrutina cancelada a media llamada,
 * la pantalla de AngelPay destruida sin resultado). Pasado esto, el intento deja de apartar la terminal; su fila sigue cercando SU venta
 * si hay dinero en juego. Va de la mano con el techo del SERVIDOR (150 s sin intento abierto, `fix/d26-techo-sigo-cobrando`).
 */
internal const val TOPE_LECTOR_EN_USO_MS = 150_000L

/** D26: token que no es de ningún proceso: con él, ninguna nota de la libreta cuenta como «cobro corriendo» ([PaymentAttemptLedger]). */
private const val SIN_PROCESO = "d26:ningun-intento-con-el-lector"

/** D26: los estados tras la respuesta del host en los que, sin `sdk_returned_at`, el SDK pudo seguir dentro (como [PaymentAttemptEntity.SQL_PUEDE_SEGUIR_VIVO]). */
private val ESTADOS_TRAS_EL_HOST = setOf(
    PaymentAttemptEntity.STATE_HOST_RESPONDIO, PaymentAttemptEntity.STATE_AUTORIZADO,
    PaymentAttemptEntity.STATE_REGISTRO_FALLIDO, PaymentAttemptEntity.STATE_INDETERMINADO,
)
