package com.jaac.avoqado_tpv.features.payment.data.ledger

import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.SolicitudDeVenta
import com.avoqado.cobropropio.libreta.FilaIlegible
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.libreta.LibretaDao
import androidx.annotation.VisibleForTesting
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.network.CODIGO_ORDEN_INEXISTENTE
import com.jaac.avoqado_tpv.features.cobropropio.CUID_FAST
import com.jaac.avoqado_tpv.features.cobropropio.MotorDelProceso
import com.jaac.avoqado_tpv.features.cobropropio.RegistroDelFolio
import com.jaac.avoqado_tpv.features.cobropropio.tarjetaDelAprobado
import com.jaac.avoqado_tpv.features.payment.data.repository.FastPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.data.repository.OrderPaymentRecorder
import com.jaac.avoqado_tpv.features.payment.domain.model.*
import com.jaac.avoqado_tpv.features.payment.domain.sync.SyncOutcome
import com.jaac.avoqado_tpv.features.payment.domain.sync.classifySyncFailure
import com.jaac.avoqado_tpv.features.payment.domain.usecase.RecordPaymentUseCase
import com.jaac.avoqado_tpv.features.payment.domain.usecase.recordarVentaConSim
import com.jaac.avoqado_tpv.features.payments.domain.models.ResultadoLigaRecibo
import com.jaac.avoqado_tpv.features.payments.domain.repository.PaymentRepository
import com.jaac.avoqado_tpv.features.verification.data.ActionableSalesRepository
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftMappingPendingException
import com.jaac.avoqado_tpv.features.shift.domain.ShiftBelonging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Replays saved approvals only. No processor authorization is reachable from this class. */
@Singleton
class LedgerApprovalRecovery(
    private val dao: PaymentAttemptDao,
    private val fast: FastPaymentRecorder,
    private val order: OrderPaymentRecorder,
    /**
     * 🔴 D3 (encargo 9308a7): ¿se puede registrar AHORA (sesión y red)? Sin sesión cada pasada terminaba en un 401, y sin
     * red en un error de transporte; los dos gastaban uno de los CINCO intentos (`verify_attempts < 5`, que sube al
     * reclamar) de un cobro ya aprobado, y tras cinco la venta quedaba fuera de la recuperación para siempre (desde el D5 mínimo de
     * Cobro simple ya no hay tope, pero un intento sin sesión o sin red sólo alargaría la pausa). Sin sesión o
     * sin red no se reclama ninguna fila: esperan intactas (entrar y reconectar vuelven a pedir la pasada). Se pregunta
     * ANTES DE CADA FILA: un 401 con refresco fallido borra la sesión a media pasada (Codex r1 #1).
     */
    private val puedeRegistrar: () -> Boolean = { true },
    /**
     * 🔴 D5 (encargo 533d77, Codex r1 #1): el token de ESTE proceso. Con él, el reclamo no toma una venta de la PAX cuyo SDK
     * puede seguir dentro (el cierre EMV pendiente). null = el reclamo de siempre (pruebas viejas).
     */
    private val tokenDelProceso: () -> String? = { null },
    /**
     * Task 7 (§8.2): la libreta del motor de ESTE proceso (la de `MotorDelProceso`) y el DAO de su tabla en la base de la app.
     * null = [recoverDelMotor] no registra nada (las pruebas viejas).
     */
    private val libretaDelMotor: () -> Libreta? = { null },
    private val daoDelMotor: () -> LibretaDao? = { null },
    /** Revisión final A4: el reloj de PARED con que [registrarFolio] toma cada folio; las pruebas ponen el del banco. */
    private val relojDePared: () -> Long = System::currentTimeMillis,
    /**
     * Arreglo r2 (B.1): el alcance del PROCESO donde corre cada registro de un folio del motor ([registrarFolio]). Nadie que espera
     * lo cancela: ni el tope de la pantalla, ni el del cierre de Caja, ni la pasada cortada. Esta clase es `@Singleton`.
     */
    private val alcance: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /** Arreglo r5 (R5.8): sólo pruebas. Se llama con el folio justo antes de esperar un registro que ya iba en vuelo (unirse). */
    @VisibleForTesting private val alUnirse: (folio: String) -> Unit = {},
    /** Hito 3: lo que sigue a un registro del motor recién hecho (la venta con SIM en «Pendientes», la solicitud de la tablet). Nunca cambia el registro. */
    private val alRegistrar: suspend (PaymentContext, PaymentReceipt) -> Unit = { _, _ -> },
    /** hz:6e9bf65f:D8: la liga del ticket de un pago que el SERVIDOR ya tiene, la misma de la reimpresión. Sólo lee y nunca lanza. */
    private val liga: suspend (venueId: String, pagoId: String) -> ResultadoLigaRecibo = { _, _ -> ResultadoLigaRecibo.SinRed },
) {
    /** Arreglo r2 (B.1): el registro en vuelo de cada folio; sale del mapa al terminar (bien, mal o con excepción). */
    private val enVuelo = ConcurrentHashMap<String, Deferred<Desenlace>>()

    /** Folios que la CAJERA ya vio «Cobrado» en este proceso ([laCajeraLoVio]). Sólo en memoria: si la app muere, se registran como hoy. */
    private val vistos: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Arreglo r5: cómo terminó UN registro. [sinRespuesta] = Avoqado no contestó (o no se pudo preguntar); un rechazo no lo es. */
    private class Desenlace(val registro: RegistroDelFolio?, val sinRespuesta: Boolean = false)

    /**
     * Hilt cablea la sesión y la red REALES. Constructor secundario a propósito (mismo patrón que [PaymentAttemptLedger]). El motor
     * va por `Lazy`: construir esta clase no arma `MotorDelProceso`; sólo [recoverDelMotor] lo pide.
     */
    @Inject constructor(
        dao: PaymentAttemptDao,
        fast: FastPaymentRecorder,
        order: OrderPaymentRecorder,
        secureStorage: com.jaac.avoqado_tpv.core.data.local.SecureStorage,
        networkMonitor: com.jaac.avoqado_tpv.core.util.NetworkMonitor,
        ledger: PaymentAttemptLedger,
        db: AvoqadoDatabase,
        motor: dagger.Lazy<MotorDelProceso>,
        ventas: ActionableSalesRepository,
        bandeja: dagger.Lazy<com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentInbox>,
        pagos: PaymentRepository,
    ) : this(
        dao, fast, order, { secureStorage.isAuthenticated() && networkMonitor.isConnected() },
        { ledger.tokenDelProceso() }, { motor.get().libreta() }, { db.libretaDao() },
        alRegistrar = { context, recibo ->
            try {
                ventas.recordarVentaConSim(context, recibo)
            } finally {
                // POS → TPV: la solicitud de la tablet queda cobrada aunque la pantalla ya no esté.
                val requestId = context.terminalPaymentRequestId
                val folio = context.idempotencyKey
                if (requestId != null && folio != null) {
                    bandeja.get().cerrarConCobro(requestId, folio, recibo.paymentId, recibo.receiptUrl, recibo.accessKey)
                }
            }
        },
        liga = pagos::getReceiptLink,
    )

    /**
     * hz:4583764e:D3 (condición 13 del motor propio): la pantalla ya dijo «Cobrado» de [folio]. Su Pago rápido se registra SIN la edad del
     * intento, que el SERVIDOR sólo usa para abrir el caso «Tarjeta aprobada tarde»: nadie la cobró de otra forma, aunque el registro
     * llegue minutos después (SERVIDOR o internet caídos). Una cuenta la manda siempre: de ahí sale la hora de su comanda.
     */
    fun laCajeraLoVio(folio: AttemptId) { vistos += folio.valor }

    suspend fun recover(venueId: String, now: Long): Int {
        if (!puedeRegistrar()) {
            Timber.i("📒 [LedgerApproval] sin sesión o sin red: las aprobaciones esperan (no se gasta ningún intento)")
            return 0
        }
        var recovered = 0
        // Let a live SDK/recorder finish first; page size is capped by the DAO.
        val rows = dao.getApprovalRecoveryCandidates(venueId, now - ESPERA_MS, now)
        for (row in rows) {
            if (!puedeRegistrar()) {
                Timber.i("📒 [LedgerApproval] se fue la sesión o la red a media pasada: las demás aprobaciones esperan")
                break
            }
            // 🔴 Cobro simple · D5 mínimo (rescate de F1 `7d12a7c8`): en la PAX sin tope de intentos (antes `verifyAttempts >= 5` ⇒ fuera
            // para siempre). Un aprobado de Blumon TPV nunca se abandona: la pausa es 5 → 5 → 8 → 16 → 32 min y se queda en 32, con la llave
            // del intento. La Nexgo conserva su tope de hoy (Codex d5-minimo r1 #5: no se le cambia nada).
            if (row.venueId != venueId || row.state !in RECOVERABLE ||
                (row.hostApproved != true && row.state != PaymentAttemptEntity.STATE_AUTORIZADO) ||
                (row.verifyAttempts >= 5 && row.processor != PaymentAttemptEntity.PROCESSOR_BLUMON)) continue
            try {
                val acquiredAt = maxOf(now, System.currentTimeMillis())
                val ownedLease = acquiredAt + pausaBlumon(row.verifyAttempts)
                val token = tokenDelProceso()
                val reclamada = if (token != null) dao.claimRecoveryConElSdkFuera(row.attemptId, venueId, acquiredAt, ownedLease, token)
                    else dao.claimRecovery(row.attemptId, venueId, acquiredAt, ownedLease)
                if (reclamada != 1) continue
                val context = restoreContext(row) ?: continue
                val card = CardDetails(
                    maskedPan = row.maskedPan.orEmpty(),
                    cardBrand = CardBrand.entries.firstOrNull { it.name == row.cardBrand } ?: CardBrand.UNKNOWN,
                    entryMode = CardEntryMode.entries.firstOrNull { it.name == row.entryMode } ?: CardEntryMode.OTHER,
                )
                // Direct recorder = exactly one HTTP attempt. The ledger owns retry/backoff;
                // ENTREGADA_A_COLA is excluded because PaymentSyncWorker already owns it.
                val result = kotlinx.coroutines.withTimeout(240_000L) {
                    if (row.recordingRoute == PaymentAttemptEntity.ROUTE_ORDER)
                        order.recordPayment(context, card, row.authCode.orEmpty(), row.referenceNumber.orEmpty())
                    else fast.recordPayment(context, card, row.authCode.orEmpty(), row.referenceNumber.orEmpty())
                }
                val completedAt = maxOf(now, System.currentTimeMillis())
                val receipt = result.getOrNull()
                if (receipt != null && row.processor != PaymentAttemptEntity.PROCESSOR_ANGELPAY) {
                    // Codex (código, P1-6): el checkpoint 2 es Nexgo/AngelPay. Una aprobación Blumon/PAX conserva la recuperación
                    // que tenía ANTES (REST 2xx ⇒ REGISTRADO) hasta el port a PAX; pasarla por el veredicto la dejaba retenida
                    // (el DAO la declara FUERA_DE_ALCANCE) hasta agotar sus cinco intentos.
                    if (dao.completeRecovery(row.attemptId, venueId, ownedLease, PaymentAttemptEntity.STATE_REGISTRADO, completedAt, null) == 1) recovered++
                } else if (receipt != null) {
                    // Checkpoint 2 (E1/E5): el 2xx se aplica como VEREDICTO por la MISMA regla que S5/S6 — REGISTRADO sólo
                    // con un veredicto final aprobado y los mismos montos; una evidencia (segunda captura sin ganador,
                    // colisión, PENDING) se guarda y la fila conserva su estado. Un fallo al persistir deja la fila con su
                    // lease: la siguiente pasada vuelve a registrar (idempotente) y a aplicar.
                    val aplicado = dao.aplicarVeredictoDelServidor(
                        VeredictoDeIntento.desdeRecibo(venueId, row.attemptId, row.terminalPaymentRequestId, receipt), completedAt,
                    )
                    when (aplicado.decision) {
                        ResultadoDelVeredicto.Decision.APLICADO -> if (aplicado.transiciono) recovered++
                        ResultadoDelVeredicto.Decision.GUARDADO_SIN_LIBERAR ->
                            Timber.e("🚨 [LedgerApproval] el servidor conserva %s como %s (sin liberar) | attemptId=%s",
                                receipt.paymentId, receipt.veredictoDelServidor, row.attemptId)
                        // Una fila AngelPay que el DAO declara fuera de alcance (devolución, heredada) sigue el camino anterior.
                        ResultadoDelVeredicto.Decision.FUERA_DE_ALCANCE ->
                            if (dao.completeRecovery(row.attemptId, venueId, ownedLease, PaymentAttemptEntity.STATE_REGISTRADO, completedAt, null) == 1) recovered++
                        // Un rechazo no guardó nada: la fila conserva su estado y su lease; se reintenta con la pausa (≤ 32 min) y S6/F0 la ven.
                        else -> Timber.e("🚨 [LedgerApproval] la libreta RECHAZÓ el veredicto del 2xx (%s) | attemptId=%s paymentId=%s",
                            aplicado.decision, row.attemptId, receipt.paymentId)
                    }
                } else {
                    dao.completeRecovery(row.attemptId, venueId, ownedLease, PaymentAttemptEntity.STATE_REGISTRO_FALLIDO,
                        completedAt, "Cobrado; registro pendiente")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.e(error, "Saved approval still pending registration: %s", row.attemptId)
            }
        }
        return recovered
    }

    /**
     * Task 7 (§8.2): registra en `/fast` los aprobados del motor de [venueId] que la libreta tiene con registro `PENDIENTE` y sin
     * arriendo vigente (`LibretaDao.candidatosAlRegistro`, de 25 en 25, los más viejos primero). Cada folio va con SU folio como
     * llave de idempotencia y como `referenceNumber`: repetirlo (el proceso murió entre el 2xx y `REGISTRADO`) no crea otro pago.
     * [now] es la hora de PARED y decide qué arriendo venció. Sin sesión o sin red no toma ningún folio (no gasta intentos), y se
     * pregunta antes de cada uno, como [recover]. Ninguno se abandona: entre intentos va [pausaBlumon]. Regresa cuántos registró
     * ESTA pasada (arreglo r3, B2.3): un registro que arrancó otro y al que sólo se unió no cuenta.
     * La conectan la Caja (Task 11), el PVM y la vuelta del motor (Tasks 16 y 17).
     *
     * Arreglo r4: al terminar sus candidatos, espera también los registros que ya iban en vuelo de [folios] (los que nombra quien
     * llama: la Caja, los de SUS obligaciones; la vuelta, ninguno). Esa espera la acota quien llama (la Caja, sus 5 s) o el
     * `callTimeout` de la API. Arreglo r5: llama [sinRespuesta] si un registro que esperó (arrancado o unido) no tuvo respuesta de
     * Avoqado, si no hay sesión o red (al empezar o a media pasada) o si la pasada se cortó por una excepción. Un rechazo del
     * SERVIDOR no es «sin respuesta».
     *
     * Arreglo r3 (B2.2): la pasada corre en el [alcance] del proceso y quien llama sólo la espera. Así un tope (el de la Caja) deja
     * de esperar aunque una lectura síncrona de Room no conteste, y la pasada sigue sola: dejar de esperar nunca la cancela. Una
     * excepción fuera de cada folio se loguea (sólo su clase) y la pasada regresa 0.
     */
    suspend fun recoverDelMotor(
        venueId: String,
        now: Long,
        folios: List<String> = emptyList(),
        sinRespuesta: () -> Unit = {},
    ): Int = alcance.async {
        try {
            if (!puedeRegistrar()) {
                Timber.i("📒 [RegistroDelMotor] sin sesión o sin red: los aprobados del motor esperan (no se gasta ningún intento)")
                sinRespuesta()
                return@async 0
            }
            val libreta = libretaDelMotor() ?: run { sinRespuesta(); return@async 0 }
            val candidatos = daoDelMotor()?.candidatosAlRegistro(venueId, now).orEmpty().mapNotNull { runCatching { AttemptId(it) }.getOrNull() }
            var registrados = 0
            for (folio in candidatos) {
                if (!puedeRegistrar()) {
                    Timber.i("📒 [RegistroDelMotor] se fue la sesión o la red a media pasada: los demás aprobados esperan")
                    sinRespuesta()
                    break
                }
                val (trabajo, arrancado) = registroEnVuelo(libreta, folio, now)
                val desenlace = trabajo.await()
                if (desenlace.sinRespuesta) sinRespuesta()
                if (desenlace.registro != null && arrancado) registrados++
            }
            // Arreglo r4 (R4.4, R4.5): sólo los de quien llama, uno por uno del mapa (nunca una copia de todo el mapa).
            for (folio in folios) {
                val enCurso = enVuelo[folio] ?: continue
                alUnirse(folio)
                if (enCurso.await().sinRespuesta) sinRespuesta()
            }
            registrados
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.e("🚨 [RegistroDelMotor] la pasada se cortó (%s)", error.javaClass.simpleName)
            sinRespuesta()
            0
        }
    }.await()

    /**
     * Task 7: UN folio del motor (también lo pide `RegistradorDelMotor.registrarYa`). Toma el arriendo hasta
     * `now + pausaBlumon(intentos)` ([Libreta.tomarRegistro]), arma el contexto de `contextoJson` y la tarjeta de la fila
     * ([tarjetaDelAprobado]), y lo manda ([mandar]) con el folio como llave y referencia. 2xx ⇒ `REGISTRADO` con su pago y su
     * recibo; cualquier otra cosa ⇒ [Libreta.soltarRegistro], y el arriendo vence solo. El log lleva sólo los
     * últimos 4 del FOLIO y la clase de la excepción, nunca su mensaje.
     *
     * Arreglo r2 (B.1): «unirse o arrancar». Si ya hay un registro en vuelo de ese folio en este proceso (la pantalla, la pasada o
     * el cierre de Caja), espera ESE y recibe su resultado, recibo incluido; si no, lo arranca en [alcance]. Dejar de esperar (un
     * tope, una cancelación) nunca cancela el registro. El arriendo durable sigue: es lo que cuida entre procesos.
     * Regresa el registro de ESE intento, o null si no registró: sin el arriendo (lo tiene otro proceso, o la fila ya no está por
     * registrar) también es null, y lo que haya quedado lo dice la fila ([reciboDeLaFila]).
     */
    internal suspend fun registrarFolio(libreta: Libreta, folio: AttemptId, now: Long): RegistroDelFolio? =
        registroEnVuelo(libreta, folio, now).first.await().registro

    /**
     * hz:6e9bf65f:D8: el ticket de un folio que el SERVIDOR registró por su cuenta (con el aviso de Blumon): su evidencia deja el pago en la
     * fila, pero no el recibo. Se le pide la liga de ESE pago y los importes salen de la fila; nunca vuelve a mandar el cobro. null = todavía
     * no se pudo (sin sesión, sin red o con error): quien espera vuelve a preguntar.
     */
    internal suspend fun reciboDelServidor(f: IntentoEntity): PaymentReceipt? {
        val pagoId = f.servidorPagoId ?: return null
        val contexto = contextoDelMotor(f) ?: return null
        if (!puedeRegistrar()) return null
        val ticket = liga(f.venueId, pagoId) as? ResultadoLigaRecibo.Obtenida ?: return null
        return PaymentReceipt(pagoId, ticket.receiptUrl, ticket.accessKey, contexto.amount, contexto.tip, ticket.autofacturaAvailable)
    }

    /** El registro en vuelo de [folio] y si lo arrancó esta llamada (`true`) o ya estaba (`false`, y entonces [alUnirse]). */
    private fun registroEnVuelo(libreta: Libreta, folio: AttemptId, now: Long): Pair<Deferred<Desenlace>, Boolean> {
        var nuevo: Deferred<Desenlace>? = null
        val enCurso = enVuelo.computeIfAbsent(folio.valor) {
            alcance.async(start = CoroutineStart.LAZY) { registrarUnaVez(libreta, folio, now) }.also { nuevo = it }
        }
        val n = nuevo
        if (n != null) {
            n.invokeOnCompletion { enVuelo.remove(folio.valor, n) }
            n.start()
        } else {
            alUnirse(folio.valor)
        }
        return enCurso to (n != null)
    }

    /**
     * El registro mismo, UNO por folio en vuelo ([registroEnVuelo]). Arreglo r5: [Desenlace.sinRespuesta] sólo si no se pudo
     * preguntar (sin sesión o sin red), si el POST falló sin un rechazo definitivo del SERVIDOR, o con una excepción inesperada.
     */
    private suspend fun registrarUnaVez(libreta: Libreta, folio: AttemptId, now: Long): Desenlace {
        val corto = "…" + folio.valor.takeLast(4)
        return try {
            // Task 16 (rutas B4): sin sesión o sin red no se toma el arriendo (no se gasta un intento) ni se escribe nada.
            if (!puedeRegistrar()) return Desenlace(null, sinRespuesta = true)
            val f = libreta.buscar(folio) ?: return Desenlace(null)
            // Revisión final A4: la hora al tomar ESTE folio; una pasada larga no le acorta el arriendo a los últimos.
            val ahora = maxOf(now, relojDePared())
            if (!libreta.tomarRegistro(folio, ahora, ahora + pausaBlumon(f.registroIntentos))) return Desenlace(null)
            val context = contextoDelMotor(f)
            if (context == null) {
                // Revisión final A2: nunca un arriendo eterno. El intento cuenta y vuelve tras su pausa (un arreglo lo destraba solo);
                // con sus intentos agotados, la Caja manda a soporte ([seRegistraSolaDelMotor]). No es de red.
                Timber.e("🚨 [RegistroDelMotor] folio=%s sin contexto completo o con la caja contradictoria: reintenta tras su pausa", corto)
                libreta.soltarRegistro(folio)
                return Desenlace(null)
            }
            val tarjeta = tarjetaDelAprobado(f.marca, f.bin, f.ultimos4, f.entrada, f.tipoDeTarjeta, f.paisEmisor)
            // Hito 3: la PRIMERA toma repite un tropiezo de la red con las esperas del SDK (~7.5 s). Con un solo envío la cuenta quedaba apartada los
            // 5 min de la pausa y la segunda parte de una cuenta dividida no se podía cobrar. Va por la toma y no por quién la pide: la pasada que
            // agenda el «Cobrado» puede ganarle a la pantalla.
            val envios = if (f.registroIntentos == 0) RecordPaymentUseCase.MAX_RETRIES else 1
            val resultado = mandar(context, tarjeta, f.autorizacion.orEmpty(), folio.valor, envios)
            val recibo = resultado.getOrNull()
            if (recibo == null) {
                // Revisión final A2: un 4xx definitivo tampoco lo atora: sigue con su pausa (tope 32 min), como el camino viejo.
                // Arreglo r5 (R5.6): un rechazo del SERVIDOR, en cualquier intento, es una respuesta; los intentos sólo eligen el log.
                val rechazo = classifySyncFailure(resultado.exceptionOrNull()) is SyncOutcome.Permanent
                if (rechazo && f.registroIntentos + 1 >= INTENTOS_DEFINITIVOS) {
                    Timber.e("🚨 [RegistroDelMotor] folio=%s rechazado %d veces por Avoqado: reintenta tras su pausa", corto, f.registroIntentos + 1)
                } else {
                    Timber.w("📒 [RegistroDelMotor] folio=%s sigue por registrar: reintenta tras su pausa", corto)
                }
                libreta.soltarRegistro(folio)
                // Arreglo r6 (R6.2): la apertura de su caja sin confirmar se detiene ANTES del POST, en el aparato: no es «sin respuesta».
                return Desenlace(null, sinRespuesta = !rechazo && resultado.exceptionOrNull() !is ShiftMappingPendingException)
            }
            libreta.marcarRegistrado(folio, recibo.paymentId, Gson().toJson(recibo))
            try {
                alRegistrar(context, recibo)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.w("📒 [RegistroDelMotor] folio=%s registrado; falló lo que sigue (%s)", corto, error.javaClass.simpleName)
            }
            Desenlace(RegistroDelFolio(recibo.paymentId, recibo))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.e("🚨 [RegistroDelMotor] folio=%s sigue por registrar (%s)", corto, error.javaClass.simpleName)
            // Arreglo r6 (R6.3): una fila que Room no puede leer tampoco es «sin respuesta».
            Desenlace(null, sinRespuesta = error !is FilaIlegible)
        }
    }

    /**
     * Hito 3 (D-6): el cobro va a SU cuenta, o a la venta suelta si no tiene; siempre con el folio como llave, así que repetirlo o cambiar de
     * ruta nunca crea otro pago. Sólo si la cuenta ya no existe en ninguna sucursal (404 [CODIGO_ORDEN_INEXISTENTE]) se registra como venta
     * suelta, una vez. Un 409 NO dice que quedó registrado (otro aparato cambió la cuenta en ese instante): se reintenta.
     */
    private suspend fun mandar(
        context: PaymentContext, tarjeta: CardDetails, autorizacion: String, folio: String, envios: Int,
    ): Result<PaymentReceipt> {
        var c = context
        var van = 0
        while (true) {
            // [laCajeraLoVio] se mira en cada envío: la pasada que pide el motor puede ganarle a la marca, y una cuenta que ya no existe acaba suelta.
            val enviado = if (c is PaymentContext.FastPayment && folio in vistos) c.copy(capturadoEnAparato = null) else c
            val resultado = (if (enviado is PaymentContext.OrderPayment) order else fast).recordPayment(enviado, tarjeta, autorizacion, folio)
            val error = resultado.exceptionOrNull() ?: return resultado
            if (c is PaymentContext.OrderPayment && error is BackendHttpException && error.statusCode == 404 &&
                error.errorCode == CODIGO_ORDEN_INEXISTENTE
            ) {
                Timber.w("📒 [RegistroDelMotor] folio=…%s: su cuenta ya no existe, se registra como venta suelta", folio.takeLast(4))
                c = c.comoVentaSuelta()
                continue
            }
            if (++van >= envios || error is ShiftMappingPendingException || !RecordPaymentUseCase.seRepiteEnVivo(error)) return resultado
            delay(RecordPaymentUseCase.INITIAL_RETRY_DELAY_MS shl (van - 1))
        }
    }

    /**
     * Codex r4–r5 (D3, encargo 9308a7): ¿cuándo hace falta OTRA pasada? Se pregunta al terminar [recover]. Cuenta toda
     * aprobación que sigue candidata sin lease: la que se saltó por reciente, la que cumplió sus 2 min DURANTE la pasada y la
     * que no cupo en la página de 50. Lo que esta pasada ya intentó quedó con lease y no cuenta (no hay vuelta sin fin; su
     * reintento sigue el backoff de siempre). Devuelve en cuántos ms, o null si no hace falta o si no se puede registrar
     * ahora (sin sesión o sin red no se sondea: entrar y reconectar vuelven a pedir la pasada).
     * 🔴 Cobro simple · D5 mínimo (Codex código r2 #1 y r3): sin el tope de 5, una fila cuya pausa vence también pide la siguiente pasada.
     * No es un bucle: cada fila sale a lo más una vez por su pausa (5 → 5 → 8 → 16 → 32 min, `ownedLease`), así que el número de POST lo
     * acota la pausa, no esta pasada. Filtrar aquí las ya intentadas dejaba sin pasada a una aprobación nueva detrás de 50 reintentos y a
     * la Nexgo (r3): se queda como en `main`.
     */
    suspend fun cuandoHaceFaltaOtraPasada(venueId: String, now: Long): Long? {
        if (!puedeRegistrar()) return null
        val siguiente = dao.getApprovalRecoveryCandidates(venueId, Long.MAX_VALUE, now)
            .filter { it.venueId == venueId }
            .minOfOrNull { it.createdAt } ?: return null
        return (siguiente + ESPERA_MS - now).coerceAtLeast(0L) + MARGEN_MS
    }

    private suspend fun restoreContext(row: PaymentAttemptEntity): PaymentContext? {
        val context = contextoCompleto(row) ?: return null
        return conCaja(context, row.shiftMembership, row.localShiftSessionId, row.cashDrawerSessionId) ?: run {
            dao.anotarProblemaDeSnapshot(row.venueId, row.attemptId, "snapshot_caja_ilegible_o_contradictorio")
            null // No se inventa un registro financiero a partir de un snapshot contradictorio.
        }
    }

    companion object {
        /**
         * 9e r4 (Codex #4): ¿[recover] puede registrar esta aprobación sola? Lo mismo que exige [restoreContext]: el contexto
         * completo (empleado, llave de registro, comercio, serie y montos) y una caja que no se contradiga. Lo que escribía la
         * 2.9.2 (contexto parcial) nunca se registra solo: la Caja le da el texto de soporte. Nunca lanza.
         */
        fun seRegistraSola(row: PaymentAttemptEntity): Boolean = runCatching {
            if (servidorNuncaLaLibera(row)) return@runCatching false
            val context = contextoCompleto(row) ?: return@runCatching false
            conCaja(context, row.shiftMembership, row.localShiftSessionId, row.cashDrawerSessionId) != null
        }.getOrDefault(false)

        /**
         * 9e r5a (Codex r5 #6): lo que el SERVIDOR ya guardó para una Nexgo y con lo que
         * [PaymentAttemptDao.registrarPorVeredictoDelServidor] nunca la libera: un veto, o un veredicto con otros importes (NULL
         * cuenta como distinto, igual que en `SQL_CONTRADICCION`). Volver a registrar no lo cambia: el texto es el de soporte.
         */
        private fun servidorNuncaLaLibera(row: PaymentAttemptEntity) =
            row.processor == PaymentAttemptEntity.PROCESSOR_ANGELPAY && row.kind == PaymentAttemptEntity.KIND_SALE && !row.legacyShadow &&
                (row.serverVeto != null || (row.serverOutcome != null &&
                    (row.serverAmountCents != row.amountCents || row.serverTipCents != row.tipCents)))

        /**
         * La caja guardada junto al contexto ([membership], [localSession], [drawer]: las columnas de la fila). Con una caja conocida
         * (`MANAGED` o `NO_SHIFT_SYSTEM`) que el contexto contradice, o ilegible, null: no se inventa un registro financiero. Si no,
         * el contexto con esa pertenencia. La misma regla para la fila de la app ([restoreContext]) y la del motor ([contextoDelMotor]).
         */
        private fun conCaja(context: PaymentContext, membership: String?, localSession: String?, drawer: String?): PaymentContext? {
            val known = membership == "MANAGED" || membership == "NO_SHIFT_SYSTEM"
            val belonging = ShiftBelonging.fromStored(membership, localSession, context.shiftId, drawer)
            val contradictoria = belonging.kind == "UNKNOWN" || context.shiftMembership != membership ||
                context.localShiftSessionId != localSession || context.cashDrawerSessionId != drawer
            return if (known && contradictoria) null else context.withShiftBelonging(belonging)
        }

        /**
         * Task 16 (rutas A4/A5): ¿el cierre de Caja puede decir «Se registra solo» de este aprobado del motor? La MISMA validez que
         * usa [registrarFolio] ([contextoDelMotor]) y que todavía no agote sus intentos (revisión final A2: con
         * [INTENTOS_DEFINITIVOS] o más, la Caja manda a soporte, aunque el registrador SIGUE intentando tras su pausa). Nunca lanza.
         */
        fun seRegistraSolaDelMotor(f: IntentoEntity): Boolean = f.registroIntentos < INTENTOS_DEFINITIVOS && contextoDelMotor(f) != null

        /**
         * Revisión final A2 (la raíz): ¿la venta [s] que va a entrar al motor se podría registrar sola si Blumon la aprueba? La misma
         * validez de [contextoDelMotor], con lo que la libreta anotará de ella. Sin esto, la venta no entra (nada sale al banco).
         */
        fun seRegistraraSolaDelMotor(s: SolicitudDeVenta): Boolean {
            val caja = s.caja ?: return false
            return contextoDelMotor(
                caja.contextoJson, s.venueId, s.id.valor, s.importeCentavos, caja.shiftMembership, caja.localShiftSessionId, caja.cashDrawerSessionId,
            ) != null
        }

        /**
         * Arreglo r4: el recibo que [registrarFolio] guardó en la fila con `REGISTRADO` (`registroRecibo`). null si no trae, o si no
         * se puede leer de vuelta (nunca lanza). 🔴 Lleva la llave de acceso del recibo: nunca se loguea.
         */
        @Suppress("SENSELESS_COMPARISON") // Gson no llama al constructor: a un JSON incompleto le quedan null que Kotlin no espera.
        fun reciboDeLaFila(fila: IntentoEntity): PaymentReceipt? = runCatching {
            Gson().fromJson(fila.registroRecibo ?: return null, PaymentReceipt::class.java)
        }.getOrNull()?.takeIf {
            it.paymentId != null && it.receiptUrl != null && it.accessKey != null && it.amount != null && it.tipAmount != null &&
                it.serverRecordedVia != null
        }

        /** Task 16 (rutas A4): con estos intentos, el cierre de Caja deja de decir «Se registra solo» y manda a soporte; Mesas, al gerente (hito 3). */
        internal const val INTENTOS_DEFINITIVOS = 5

        /**
         * Task 7 (§8.2): el contexto de un folio del motor, del `contextoJson` que la Caja congeló al anotar, con las MISMAS
         * exigencias que [contextoCompleto]: empleado, llave = folio, comercio, serie, el importe de la fila (monto + propina, cada uno
         * en centavos que caben en un `Int`) y una caja que no se contradiga ([conCaja]). La hora del intento es la de pared al anotar. null si falta algo; nunca lanza.
         */
        private fun contextoDelMotor(f: IntentoEntity): PaymentContext? = f.contextoJson?.let { json -> contextoDelMotor(
            json, f.venueId, f.attemptId, f.importeCentavos, f.shiftMembership, f.localShiftSessionId,
            f.cashDrawerSessionId,
        ) {
            val operacion = f.operationNumber?.takeIf { n -> n <= Int.MAX_VALUE }?.toInt()
            when (it) {
                is PaymentContext.OrderPayment -> it.copy(blumonOperationNumber = operacion, capturadoEnAparato = f.creadoEnParedMs)
                is PaymentContext.FastPayment -> it.copy(blumonOperationNumber = operacion, capturadoEnAparato = f.creadoEnParedMs)
                else -> it
            }
        } }

        private fun contextoDelMotor(
            contextoJson: String, venueId: String, folio: String, importeCentavos: Long,
            membership: String?, localSession: String?, drawer: String?,
            ajustar: (PaymentContext) -> PaymentContext = { it },
        ): PaymentContext? = runCatching {
            // Hito 3 (D-6): con `orderId` es de una cuenta, y sin un cuid ahí el SERVIDOR nunca lo registraría (400): no es venta suelta.
            val json = JsonParser.parseString(contextoJson).asJsonObject
            val c = ajustar(
                if (!json.has("orderId")) Gson().fromJson(json, PaymentContext.FastPayment::class.java)
                else Gson().fromJson(json, PaymentContext.OrderPayment::class.java).also { if (!CUID_FAST.matches(it.orderId)) return null },
            )
            if (c.venueId != venueId || c.staffId.isNullOrBlank() || c.idempotencyKey != folio ||
                c.merchantAccountId.isNullOrBlank() || c.deviceSerialNumber.isNullOrBlank() ||
                (c.amount + c.tip).movePointRight(2).longValueExact() != importeCentavos) return null
            // Arreglo r2 (B.5): los dos registradores mandan monto y propina en centavos como `Int`; lo que no cabe exacto nunca se registraría.
            c.amount.movePointRight(2).intValueExact()
            c.tip.movePointRight(2).intValueExact()
            conCaja(c, membership, localSession, drawer)
        }.getOrNull()

        /** El contexto guardado, sólo si trae todo lo que hace falta para registrarlo; puede lanzar con un JSON roto. */
        private fun contextoCompleto(row: PaymentAttemptEntity): PaymentContext? {
            val gson = Gson()
            val operation = row.operationId?.toIntOrNull()
            val context: PaymentContext = when {
                row.processor == PaymentAttemptEntity.PROCESSOR_ANGELPAY ->
                    gson.fromJson(row.paymentContextJson, PaymentContext.AngelPayPayment::class.java)
                        .copy(authorizationCode = row.authCode.orEmpty(), referenceNumber = row.referenceNumber.orEmpty(),
                            capturadoEnAparato = row.createdAt)
                row.recordingRoute == PaymentAttemptEntity.ROUTE_ORDER ->
                    gson.fromJson(row.paymentContextJson, PaymentContext.OrderPayment::class.java)
                        // hz:nube0000:na45839e: la hora del intento, para que la cocina no diga la hora en que llegó.
                        .copy(blumonOperationNumber = operation, capturadoEnAparato = row.createdAt)
                row.recordingRoute == PaymentAttemptEntity.ROUTE_FAST ->
                    gson.fromJson(row.paymentContextJson, PaymentContext.FastPayment::class.java)
                        // D7: la hora del intento viaja para que el servidor avise si en medio se cobró en efectivo.
                        .copy(blumonOperationNumber = operation, capturadoEnAparato = row.createdAt)
                else -> return null
            }
            // Old SHADOW rows have only RetryContext/partial JSON. Never invent the missing
            // staff, venue, merchant or order from today's session; keep those for reconciliation.
            if (context.venueId != row.venueId || context.staffId.isNullOrBlank() ||
                context.idempotencyKey != row.attemptId || context.merchantAccountId.isNullOrBlank() ||
                context.deviceSerialNumber.isNullOrBlank() ||
                context.amount.movePointRight(2).longValueExact() != row.amountCents ||
                context.tip.movePointRight(2).longValueExact() != row.tipCents) return null
            return context
        }

        val RECOVERABLE = listOf(PaymentAttemptEntity.STATE_HOST_RESPONDIO,
            PaymentAttemptEntity.STATE_AUTORIZADO, PaymentAttemptEntity.STATE_REGISTRO_FALLIDO)

        /** La espera que [recover] le da a un SDK o registro vivo antes de tomar una fila (`now - ESPERA_MS`). */
        const val ESPERA_MS = 120_000L
        const val MARGEN_MS = 15_000L

        /**
         * Task 7: la pausa entre intentos de registro de un aprobado, con [n] intentos ya hechos: 5 → 5 → 8 → 16 → 32 min, y se
         * queda en 32 (nunca se abandona). La de siempre de [recover] (que la usa para toda fila), y la del registro del motor.
         */
        fun pausaBlumon(n: Int): Long = maxOf(120_000L * (1L shl n.coerceIn(0, 4)), 300_000L)

    }
}
