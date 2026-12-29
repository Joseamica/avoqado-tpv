package com.jaac.avoqado_tpv.features.onlineorders.data

import com.jaac.avoqado_tpv.core.data.local.dao.CachedTimeEntryDao
import com.jaac.avoqado_tpv.core.data.local.dao.dejaSinSaberLaAsistencia
import com.jaac.avoqado_tpv.core.data.local.dao.recordar
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity
import com.jaac.avoqado_tpv.core.data.manager.LockScreenManager
import com.jaac.avoqado_tpv.core.data.manager.MaintenanceManager
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.domain.models.Result as AppResult
import com.jaac.avoqado_tpv.core.presentation.screens.avisoALaVista
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaPorImprimir
import com.jaac.avoqado_tpv.features.onlineorders.domain.EstadoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.Folio
import com.jaac.avoqado_tpv.features.onlineorders.domain.PaginaDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.SeccionDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.tarjetasQueAvisan
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateProvider
import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository
import com.jaac.avoqado_tpv.features.shift.presentation.CachedShiftInfo
import com.jaac.avoqado_tpv.features.shift.presentation.turnoPermiteVender
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntryStatus
import com.jaac.avoqado_tpv.features.timeclock.domain.repository.TimeEntryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.math.BigDecimal
import javax.inject.Inject
import javax.inject.Singleton

/**
 * El vigía de «Pedidos por pagar»: vive con la actividad ([iniciar]) y, mientras haya sesión guardada, le pregunta al SERVIDOR por los
 * folios cada `pollSeconds` (30 con el recuadro, 600 sin él). Ninguna pantalla lo arranca ni lo para: así también corre cuando
 * `SplashScreen` restaura la sesión sin pasar por el login.
 *
 * **Latido.** Sólo manda `x-online-orders-to-pay: 1` si la terminal PUEDE COBRAR ahora, con la misma condición completa que habilita
 * «Cobrar» en `WelcomeScreen`: `(turnoPermiteVender(…) || !sistemaDeTurnos) && (entradaRegistrada || !checadaObligatoria)`. Se calcula
 * en cada vuelta contra los repositorios (nunca contra lo que una pantalla recuerde): cerrar la caja sin volver al inicio quita la
 * cabecera en la vuelta siguiente.
 *
 * **Sin red** se conserva la última lista y [EstadoDeFolios.sinConexion] es true. Un 4xx es una respuesta, no un apagón.
 *
 * **D661 · pagados con tarjeta en línea («No, entran solos»).** Mientras el SERVIDOR diga que hay uno por abrir (`tarjetasPorAbrir`),
 * la terminal suena cada [REPETIR_TIMBRE_MS], sólo con una lectura en vivo ([tarjetasQueAvisan]: sin red, tras un 4xx o con la copia
 * vieja, no) y sin los que otra caja cobra; y no espera más de [SONDEO_CON_TARJETAS_S] para volver a preguntar. Ruling 45: este sondeo
 * (y sólo éste) manda `x-online-orders-card-alert: 1`, y sólo con la app al frente y el aviso a la vista de la cajera ([cajaQueAvisa],
 * Ruling 68): así la tienda sólo ofrece la tarjeta mientras una caja pueda sonar y enseñarla. La comanda de lo ya cobrado sale de aquí
 * ([imprimirComandas]), de una lectura fresca de `comandasPorImprimir`, nunca de la respuesta de abrir, y un papel a la vez (la terminal
 * tiene UNA impresora). Ruling 67: sin turno (o sin entrada registrada) sigue sonando y anunciándose (el aviso dice «Abre tu turno…» o
 * «Registra tu entrada…», [EstadoDeFolios.sinTurno], [EstadoDeFolios.sinEntrada]). Ruling 69: lo que ESTA caja abrió y cuya comanda no
 * sale aquí (sin impresora o el papel falló) se avisa hasta que salga en otra o la cajera lo descarte ([EstadoDeFolios.comandasSinSalir]).
 * hz:a5bfc2b4:D1: la de un pedido de SALIDA la avisa toda terminal prendida, la haya cobrado quien la haya cobrado: a esa hora nadie está
 * cobrando. Ya, si aquí falló su papel; si no, [ESPERA_DE_SALIDA_MS] después de su hora, también sin red ([avisarSinLista]). La terminal que
 * despierta tarde espera además [ESPERA_AL_DESPERTAR_MS]: primero saca sus papeles o conecta su WiFi.
 *
 * **hz:a5bfc2b4:D1 · la hora de la salida.** Con la pantalla apagada el sistema duerme este bucle y una vuelta tarda minutos. Mientras
 * algo pagado espere su salida, cada lectura buena deja puesta la alarma de esa hora en la terminal que imprime ([programarAlarma]).
 *
 * Constructor primario `internal` (con reloj) para las pruebas; el que usa Hilt es el secundario (Dagger rechaza los defaults).
 */
@Singleton
class VigiaDeFolios internal constructor(
    private val folios: FoliosRepository,
    private val shifts: ShiftRepository,
    private val asistencia: TimeEntryRepository,
    private val ajustes: TpvSettingsRepository,
    private val storage: SecureStorage,
    private val reloj: () -> Long,
    /** D661: el timbre de los pagados en línea ([Timbre.sonar]). */
    private val timbre: () -> Unit,
    /** hz:a5bfc2b4:D1: pone la alarma para dentro de esos milisegundos, en lugar de la que hubiera; null la quita ([Despertador.poner]). */
    private val ponerAlarma: (Long?) -> Unit,
    /**
     * D661 (Ruling 45 · 68): ¿la caja puede anunciarse como «puedo avisar»? Recibe la pantalla que la cajera tiene enfrente
     * ([rutaALaVista]); sólo con la app al frente y el aviso a la vista.
     */
    private val anunciaQueAvisa: (String?) -> Boolean,
    /** D661: la comanda de lo cobrado en línea (reclamo + papel + confirmación). */
    private val comanda: ComandaDeApoyo,
    /** hz:a5bfc2b4:D1: los cobros de ESTA terminal que el SERVIDOR puede no tener todavía ([cobradosAqui]). */
    private val cola: PendingPaymentDao,
    /** La última checada que confirmó este aparato: la misma que usa Inicio cuando no se puede preguntar (hz:4c6cc82a:D17). */
    private val checadas: CachedTimeEntryDao,
) {
    @Inject
    constructor(
        folios: FoliosRepository,
        shifts: ShiftRepository,
        asistencia: TimeEntryRepository,
        ajustes: TpvSettingsRepository,
        storage: SecureStorage,
        timbre: Timbre,
        despertador: Despertador,
        comanda: ComandaDeApoyo,
        cobro: PaymentStateProvider,
        bloqueo: LockScreenManager,
        mantenimiento: MaintenanceManager,
        cola: PendingPaymentDao,
        checadas: CachedTimeEntryDao,
    ) : this(
        folios, shifts, asistencia, ajustes, storage, System::currentTimeMillis, timbre::sonar, despertador::poner,
        cajaQueAvisa(::appAlFrente, cobro, bloqueo, mantenimiento), comanda, cola, checadas,
    )

    /** D661 (Ruling 68): la pantalla que la cajera tiene enfrente (la ruta); la escribe la navegación. */
    @Volatile
    var rutaALaVista: String? = null

    private val _estado = MutableStateFlow(EstadoDeFolios())
    val estado: StateFlow<EstadoDeFolios> = _estado.asStateFlow()

    private val candado = Mutex()
    private val despertar = Channel<Unit>(Channel.CONFLATED)
    /** R79 #6: pide releer las páginas extra. Conflated: con una relectura en vuelo, varios sondeos dejan UNA pendiente. */
    private val releer = Channel<Unit>(Channel.CONFLATED)
    private var trabajo: Job? = null
    /** El alcance de [iniciar]; [soltarExtras] corre ahí (no tiene uno propio). Lo escribe el hilo de [iniciar] y lo lee otro. */
    @Volatile
    private var alcance: CoroutineScope? = null

    /** R97: la pantalla de la lista vigente ([abrirLista]); una que ya no es la vigente no suelta lo de la nueva. */
    private val listaVigente = java.util.concurrent.atomic.AtomicLong()
    /** Lo escribe la vuelta (con [candado]); la vuelta de comandas lo lee sin él para no imprimir lo de otra sucursal. */
    @Volatile
    private var negocioActual: String? = null

    /** ¿El bucle está vivo? No lo está antes de [iniciar] ni cuando la actividad ya se fue. */
    val corriendo: Boolean get() = trabajo?.isActive == true

    /** Arranca el bucle en [scope] (el de la actividad). Idempotente: si ya corre, no hace nada. */
    fun iniciar(scope: CoroutineScope) {
        if (corriendo) return
        alcance = scope
        trabajo = scope.launch {
            // R79 #6: las páginas extra se releen en su propio bucle, así la vuelta de la página 1 (el latido) nunca espera a una
            // relectura lenta. Un solo consumidor ⇒ nunca corren dos; la que está en vuelo termina y se aplica, y la pendiente corre después.
            // ponytail: si cada relectura tarda más que el sondeo, se encadenan sin pausa (una sola en vuelo, acotada a lo que la
            // cajera cargó); se afloja con un respiro entre relecturas si llega a pesar.
            launch {
                for (pedido in releer) {
                    try {
                        SeccionDeFolios.values().forEach { releerSeccion(it) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.w(e, "[Folios] la relectura de las páginas extra falló")
                    }
                }
            }
            // D661: el timbre. Cada 4 s mira si un pagado en línea avisa (lectura en vivo y nadie más lo cobra) y suena. Se mira con el
            // reloj en cada vuelta: una copia que envejece sin que cambie la lista (lectura colgada, terminal dormida) deja de sonar sola.
            // Primero espera: el compás (4 s desde que arranca) no depende de si la primera lectura ganó o no la carrera al arrancar.
            launch {
                while (isActive) {
                    delay(REPETIR_TIMBRE_MS)
                    if (tarjetasQueAvisan(_estado.value, reloj()).isNotEmpty()) sonar()
                }
            }
            while (isActive) {
                val espera = try {
                    vuelta()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e, "[Folios] la vuelta falló")
                    ESPERA_TRAS_FALLO_MS
                }
                // Dormir hasta la hora o hasta que alguien pida sondear ya (conflated: varias peticiones = una).
                withTimeoutOrNull(espera) { despertar.receive() }
            }
        }
    }

    /** Una pantalla de la lista nace: desde ahora es la vigente. Regresa su número, para [soltarExtras]. */
    fun abrirLista(): Long = listaVigente.incrementAndGet()

    /**
     * R92 M3: la pantalla [lista] se fue. Se sueltan las páginas extra (y dejan de releerse cada vuelta); la página 1 y su número
     * siguen para el recuadro del inicio. R97: si ya nació otra pantalla de la lista (la vieja se limpia DESPUÉS de que nace la
     * nueva), no se suelta nada: esas páginas pueden ser de la nueva.
     */
    fun soltarExtras(lista: Long) {
        if (lista != listaVigente.get()) return
        alcance?.launch {
            candado.withLock {
                if (lista != listaVigente.get()) return@withLock
                extras = emptyMap(); cursorExtra = emptyMap()
                extrasAlLlegar = null; cursorExtraAlLlegar = null
                _estado.value = componer(_estado.value)
            }
        }
    }

    /** Pregunta ahora mismo (p. ej. al volver al inicio o tras cobrar) y reinicia la espera. */
    fun sondearYa() {
        despertar.trySend(Unit)
    }

    /**
     * hz:784afc7f:D1: entró alguien con su PIN. La última lectura trae la asistencia de quien estaba («Termina tu descanso…»): la banda espera
     * a la de quien entró, que se pide ya. Los pedidos se quedan: son del negocio, y sin internet son lo único que se ve de ellos.
     */
    fun entroAlguien() {
        _estado.update { it.copy(asistenciaDeOtro = true) }
        sondearYa()
    }

    /** D661 (Ruling 69): ESTA terminal abrió [orderId]: si su comanda no sale aquí, se avisa hasta que salga en otra o se descarte. */
    fun abiertoAqui(orderId: String, folio: String) {
        synchronized(candadoDeAvisos) { abiertosAqui[orderId] = folio }
    }

    /**
     * hz:be9ff982:D1: el SERVIDOR contestó que [orderId], ya pagado y [abiertoAqui], llegó: su comanda debe salir desde ahora, y se avisa también si
     * la red se corta antes de leer la lista que la pide. Sin respuesta no se marca: no se sabe si entró, y la pantalla ya pidió tocarlo otra vez.
     */
    fun quedoRegistrada(orderId: String) {
        synchronized(candadoDeAvisos) { faltanAqui[orderId] = reloj() }
    }

    /** D661 (Ruling 69): la cajera ya avisó a cocina («Entendido»): se quitan las que vio y ya no se vuelven a avisar aquí. */
    fun descartarComandasSinSalir(orderIds: Collection<String>) {
        val vistas = orderIds.toSet()
        synchronized(candadoDeAvisos) {
            comandasQueNoSalieron.keys.removeAll(vistas)
            abiertosAqui.keys.removeAll(vistas)
            faltanAqui.keys.removeAll(vistas)
            vistas.forEach { debioSalir[it] = NUNCA }
        }
        _estado.update { e -> e.copy(comandasSinSalir = e.comandasSinSalir.filterNot { it.orderId in vistas }) }
    }

    private val candadoDeAvisos = Any()
    /** Ruling 69: lo que esta terminal abrió (orderId → folio), los últimos [MAX_ABIERTOS_AQUI]. En memoria, como los descansos. */
    private val abiertosAqui = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > MAX_ABIERTOS_AQUI
    }
    /**
     * hz:be9ff982:D1: de ésos, los que llegaron ([quedoRegistrada]) y cuyo papel no consta que saliera → desde cuándo (reloj). Los quita el papel de
     * esta terminal, una lista pedida después que ya no lo pida o «Entendido»: sin eso, un corte horas después avisaría de pedidos viejos.
     */
    private val faltanAqui = LinkedHashMap<String, Long>()
    /** Ruling 69: de ésos, los que no salieron aquí (orderId → folio). */
    private val comandasQueNoSalieron = LinkedHashMap<String, String>()
    /** Ruling 108: de ésos, cuándo (reloj) falló aquí el papel con el reclamo de ESTA terminal (sin impresora o permiso no hay reclamo). */
    private val reclamoPropioDesde = HashMap<String, Long>()
    /**
     * hz:a5bfc2b4:D1: los pedidos de salida que vio esta terminal → cuándo debió salir su papel, en hora del SERVIDOR: su `sale` si llegó a
     * verlo esperando; si no, o si se soltó antes («Preparar ya» en otra caja), la primera vez que lo vio por imprimir. [NUNCA] =
     * «Entendido», ya salió aquí o alguien lo marcó «Listo». Que el SERVIDOR deje de pedirlo no lo borra: puede tenerlo apartado otra
     * que tampoco pueda. Los últimos [MAX_DE_SALIDA].
     */
    private val debioSalir = object : LinkedHashMap<String, Long>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > MAX_DE_SALIDA
    }
    /** De ésos, desde cuándo (hora del SERVIDOR) esta terminal ve que falta su papel. */
    private val faltaDesde = HashMap<String, Long>()
    /** Desde cuándo (hora del SERVIDOR) no se puede leer la lista; null = la última lectura fue buena. */
    private var sinListaDesde: Long? = null
    /** De ésos, los que la última lectura buena trajo esperando su hora o por imprimir: con lo que se decide cuando no hay lista. */
    private var porSalir: List<ComandaPorImprimir> = emptyList()

    private fun yaDebioSalir(orderId: String, enElServidor: Long): Boolean {
        val hora = debioSalir[orderId] ?: return false
        val desde = faltaDesde[orderId] ?: sinListaDesde ?: return false
        return enElServidor - hora >= ESPERA_DE_SALIDA_MS && enElServidor - desde >= ESPERA_AL_DESPERTAR_MS
    }

    /**
     * Ruling 69: la comanda de [c] no salió aquí; si ESTA terminal abrió el pedido, se avisa ya (sin esperar la lectura siguiente).
     * hz:a5bfc2b4:D1: y si es de salida y falló el papel ([papelFallo]), también. Sin impresora o sin permiso no: otra lo puede estar
     * sacando, y se espera ([yaDebioSalir]).
     * [conReclamo] (Ruling 108): falló con el reclamo de esta terminal vivo, que el SERVIDOR deja fuera de la lista hasta que venza.
     */
    private fun noSalioAqui(c: ComandaPorImprimir, conReclamo: Boolean = false, papelFallo: Boolean = conReclamo) {
        val avisar = synchronized(candadoDeAvisos) {
            (c.orderId in abiertosAqui || papelFallo && (debioSalir[c.orderId] ?: NUNCA) != NUNCA).also {
                if (it) {
                    comandasQueNoSalieron[c.orderId] = c.folio
                    if (conReclamo) reclamoPropioDesde[c.orderId] = reloj() else reclamoPropioDesde.remove(c.orderId)
                }
            }
        }
        if (avisar) _estado.update { e -> if (e.comandasSinSalir.any { it.orderId == c.orderId }) e else e.copy(comandasSinSalir = e.comandasSinSalir + c) }
    }

    /**
     * Ruling 69: con cada lectura buena, lo que el SERVIDOR ya no pide (salió en otra terminal, o aquí) deja de avisarse. Ruling 108:
     * menos mientras viva el reclamo de ESTA terminal ([RECLAMO_DEL_SERVIDOR_MS] desde que su papel falló): el SERVIDOR la omite aunque su
     * papel no haya salido (sin papel). Vencido el reclamo, si no regresó a la lista es que salió en otra o el pedido se cerró. Se mide a la
     * hora en que se PIDIÓ la lista ([pedidaEn]): con la de llegada, el que vencía en el camino se caía del aviso (N86, 23-dic).
     * hz:a5bfc2b4:D1: y las de salida que sigue pidiendo pasada su espera se agregan aquí, aunque esta terminal no haya podido ni intentarlo.
     */
    private fun comandasSinSalir(pagina: PaginaDeFolios, pedidaEn: Long): List<ComandaPorImprimir> = synchronized(candadoDeAvisos) {
        val lista = pagina.comandasPorImprimir
        val vivas = lista.mapTo(HashSet()) { it.orderId }
        val enElServidor = pagina.horaDelServidor?.toEpochMilli() ?: pedidaEn
        val esperan = mutableListOf<ComandaPorImprimir>()
        // Ya está hecha: no hay a quién avisarle, aunque el SERVIDOR siga pidiendo su papel.
        descartarComandasSinSalir(pagina.porEntregar.filter { it.esDeSalida && it.estado == LISTO }.map { it.orderId })
        for (p in pagina.porEntregar) {
            // Sin `sale` y con [Folio.salida] = se devolvió completo: ya no se prepara, y nunca avisa.
            val sale = p.salida?.sale
            if (sale != null) {
                esperan += ComandaPorImprimir(p.orderId, p.folio)
                if (debioSalir[p.orderId] != NUNCA) debioSalir[p.orderId] = sale.toEpochMilli()
            } else if (p.esDeSalida && p.orderId in vivas) {
                debioSalir.putIfAbsent(p.orderId, enElServidor)
            }
        }
        sinListaDesde = null
        faltanAqui.entries.removeIf { (id, desde) -> id !in vivas && pedidaEn >= desde }
        for (c in lista) if (c.orderId in debioSalir) {
            debioSalir.computeIfPresent(c.orderId) { _, hora -> if (hora == NUNCA) hora else minOf(hora, enElServidor) }
            faltaDesde.putIfAbsent(c.orderId, enElServidor)
        }
        faltaDesde.keys.retainAll(debioSalir.keys)
        porSalir = esperan + lista.filter { it.orderId in debioSalir }
        for (c in lista) if (yaDebioSalir(c.orderId, enElServidor)) comandasQueNoSalieron.putIfAbsent(c.orderId, c.folio)
        comandasQueNoSalieron.keys.retainAll { id ->
            id in vivas || reclamoPropioDesde[id]?.let { pedidaEn - it < RECLAMO_DEL_SERVIDOR_MS } == true
        }
        reclamoPropioDesde.keys.retainAll(comandasQueNoSalieron.keys)
        comandasQueNoSalieron.map { (id, folio) -> lista.firstOrNull { it.orderId == id } ?: ComandaPorImprimir(id, folio) }
    }

    /**
     * hz:a5bfc2b4:D1: esta vuelta no pudo leer la lista (red, 5xx o 4xx). Lo que se avisaba se queda, y se agrega lo de salida que ya debió
     * salir según lo último que se leyó (o que se cobró aquí, [cobradosAqui]): sin red tampoco salió aquí.
     * hz:be9ff982:D1: y lo que llegó aquí ([faltanAqui]), con la misma espera desde que llegó y desde que no hay lista.
     */
    private suspend fun avisarSinLista(venueId: String) {
        val enElServidor = reloj() + _estado.value.desfaseDelServidorMs
        val cobrados = cobradosAqui(venueId, enElServidor)
        val tarde = synchronized(candadoDeAvisos) {
            val sinLista = enElServidor - (sinListaDesde ?: enElServidor.also { sinListaDesde = it })
            for ((c, hora) in cobrados) if (debioSalir[c.orderId] != NUNCA) debioSalir[c.orderId] = hora
            val llegaron = faltanAqui.filterValues { minOf(sinLista, reloj() - it) >= ESPERA_AL_DESPERTAR_MS }
                .keys.mapNotNull { id -> abiertosAqui[id]?.let { ComandaPorImprimir(id, it) } }
            ((porSalir + cobrados.keys).filter { yaDebioSalir(it.orderId, enElServidor) } + llegaron)
                .filter { comandasQueNoSalieron.putIfAbsent(it.orderId, it.folio) == null }
        }
        if (tarde.isNotEmpty()) _estado.update { it.copy(comandasSinSalir = it.comandasSinSalir + tarde) }
    }

    /**
     * hz:a5bfc2b4:D1: los de salida que la última lista trajo por pagar, cuya hora ya llegó y que ESTA terminal ya cobró completos (su cobro
     * sigue en la cola, o subió después de esa lista), con su hora. Sin red nadie más lo sabe.
     */
    private suspend fun cobradosAqui(venueId: String, enElServidor: Long): Map<ComandaPorImprimir, Long> {
        val leida = _estado.value
        val yaEsHora = leida.porPagar.filter { f -> f.salida?.prepararA?.let { it.toEpochMilli() <= enElServidor } == true }
        if (yaEsHora.isEmpty()) return emptyMap()
        val filas = try {
            cola.deLasCuentas(venueId, yaEsHora.map { it.orderId })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "[Folios] no se pudo leer la cola de cobros: no se sabe qué se cobró aquí")
            return emptyMap()
        }
        // Uno que subió antes de esa lista ya viene restado en `falta`; uno que el SERVIDOR rechazó lo revisa un gerente.
        val cobros = filas.filter {
            !it.permanent && (it.syncStatus != PendingPaymentEntity.SYNC_STATUS_SUCCESS || it.createdAt > (leida.actualizadoEnMs ?: 0L))
        }
        return yaEsHora
            .filter { f -> cobros.filter { it.orderId == f.orderId }.sumOf { it.amount.toBigDecimalOrNull() ?: BigDecimal.ZERO } >= f.falta }
            .associate { ComandaPorImprimir(it.orderId, it.folio) to it.salida!!.prepararA!!.toEpochMilli() }
    }

    /**
     * Agrega la página siguiente de [seccion]. Regresa true si la cargó (o si ya no había más) y false si falló: además
     * [EstadoDeFolios.errorAlCargarMas] queda en true hasta el siguiente intento, para el «No se pudieron cargar más».
     */
    suspend fun cargarMas(seccion: SeccionDeFolios): Boolean = candado.withLock {
        val venueId = negocioConSesion() ?: return@withLock false
        val cursor = _estado.value.nextCursors[seccion] ?: return@withLock true
        val pagina = folios.cargarMas(venueId, seccion, cursor).getOrElse {
            Timber.w(it, "[Folios] no se pudo cargar más de $seccion")
            _estado.value = _estado.value.copy(errorAlCargarMas = true)
            return@withLock false
        }
        agregarPagina(seccion, pagina.de(seccion), pagina.siguientes[seccion])
        _estado.value = componer(_estado.value.copy(errorAlCargarMas = false))
        true
    }

    /**
     * «Se prepara al llegar»: la página siguiente de guardados (sin búsqueda; la búsqueda va del ViewModel directo al SERVIDOR). Como
     * [cargarMas]: true si la cargó o ya no había más, false si falló.
     */
    suspend fun cargarMasAlLlegar(): Boolean = candado.withLock {
        val venueId = negocioConSesion() ?: return@withLock false
        val cursor = _estado.value.siguienteAlLlegar ?: return@withLock true
        val pagina = folios.cargarMasAlLlegar(venueId, cursor).getOrElse {
            Timber.w(it, "[Folios] no se pudieron cargar más guardados")
            _estado.value = _estado.value.copy(errorAlCargarMas = true)
            return@withLock false
        }
        extrasAlLlegar = extrasAlLlegar.orEmpty() + pagina.alLlegar
        cursorExtraAlLlegar = pagina.siguienteAlLlegar
        _estado.value = componer(_estado.value.copy(errorAlCargarMas = false))
        true
    }

    // «Se prepara al llegar»: la página 1 de la última vuelta buena y lo que se cargó con «Cargar más» (null = nada cargado).
    // ponytail: las páginas extra de guardados no se releen en cada vuelta (las de folios sí): uno que ya llegó o se canceló puede seguir
    // a la vista hasta que la página 1 se quede sin cursor o la pantalla se cierre; su botón contesta lo que el SERVIDOR sabe (nunca cobra
    // dos veces). Si llega a confundir, se releen como [releerSeccion].
    private var pagina1AlLlegar: List<com.jaac.avoqado_tpv.features.onlineorders.domain.Guardado> = emptyList()
    private var cursorAlLlegarPagina1: String? = null
    private var extrasAlLlegar: List<com.jaac.avoqado_tpv.features.onlineorders.domain.Guardado>? = null
    private var cursorExtraAlLlegar: String? = null

    /** Lo que trajo la página 1 de la última vuelta buena (las páginas extra viven aparte, en [extras]). */
    private var pagina1Pagar: List<Folio> = emptyList()
    private var pagina1Entregar: List<Folio> = emptyList()
    private var cursoresPagina1: Map<SeccionDeFolios, String> = emptyMap()
    /** Una página de «Cargar más». [id] no cambia al releerla: así una relectura sabe cuáles son SUYAS (R92 M1). */
    private class PaginaExtra(val id: Long, val folios: List<Folio>)

    /** Las páginas que la cajera cargó con «Cargar más», en orden, por sección (una página vacía también cuenta). */
    private var extras: Map<SeccionDeFolios, List<PaginaExtra>> = emptyMap()
    private var ultimoIdDePagina = 0L
    /** Cursor tras la última página extra de cada sección; sin llave = no hay más. */
    private var cursorExtra: Map<SeccionDeFolios, String> = emptyMap()

    private fun olvidarListas() {
        pagina1Pagar = emptyList(); pagina1Entregar = emptyList(); cursoresPagina1 = emptyMap()
        extras = emptyMap(); cursorExtra = emptyMap()
        pagina1AlLlegar = emptyList(); cursorAlLlegarPagina1 = null
        extrasAlLlegar = null; cursorExtraAlLlegar = null
        // hz:a5bfc2b4:D1: lo de salida es del negocio y de la sesión que lo leyeron; lo que se abrió aquí se queda, como siempre.
        synchronized(candadoDeAvisos) {
            comandasQueNoSalieron.keys.retainAll(abiertosAqui.keys)
            debioSalir.clear(); faltaDesde.clear(); sinListaDesde = null; porSalir = emptyList()
        }
    }

    /** «Cargar más»: agrega la página al final con su cursor. */
    private fun agregarPagina(seccion: SeccionDeFolios, items: List<Folio>, siguiente: String?) {
        extras = extras + (seccion to extras[seccion].orEmpty() + PaginaExtra(++ultimoIdDePagina, items))
        cursorExtra = if (siguiente == null) cursorExtra - seccion else cursorExtra + (seccion to siguiente)
        quitarDeLaOtra(seccion, items)
    }

    /**
     * Relectura: pone [items] en la página [id]. Sin [siguiente] ya no hay más: se sueltan [despues] (las que ESTA relectura iba a
     * leer después), nunca una página que la cajera agregó mientras tanto (R92 M1). El cursor sólo cambia si la página es la última.
     * false si la página ya no está (otra vuelta, la pantalla o la sesión la soltó): una relectura vieja no la revive.
     */
    private fun reemplazarPagina(seccion: SeccionDeFolios, id: Long, items: List<Folio>, siguiente: String?, despues: Set<Long>): Boolean {
        val paginas = extras[seccion].orEmpty()
        if (paginas.none { it.id == id }) return false
        val nuevas = paginas
            .map { if (it.id == id) PaginaExtra(id, items) else it }
            .filterNot { siguiente == null && it.id in despues }
        extras = extras + (seccion to nuevas)
        if (nuevas.last().id == id) cursorExtra = if (siguiente == null) cursorExtra - seccion else cursorExtra + (seccion to siguiente)
        quitarDeLaOtra(seccion, items)
        return true
    }

    /** Un folio sólo vive en UNA sección: lo que llegó a [seccion] sale de las páginas extra de la otra (la lectura más nueva manda). */
    private fun quitarDeLaOtra(seccion: SeccionDeFolios, items: List<Folio>) {
        val ids = items.mapTo(HashSet()) { it.orderId }
        val otra = SeccionDeFolios.values().first { it != seccion }
        extras[otra]?.let { pgs -> extras = extras + (otra to pgs.map { p -> PaginaExtra(p.id, p.folios.filter { it.orderId !in ids }) }) }
    }

    /**
     * Página 1 + extras, sin repetir un `orderId` (Dc1-m1): ni entre páginas que se recorrieron, ni dentro de una sección, ni entre las
     * dos; manda la página 1. El conteo NO sale de aquí: viene tal cual del SERVIDOR en [base].
     */
    private fun componer(base: EstadoDeFolios): EstadoDeFolios {
        val vistos = (pagina1Pagar + pagina1Entregar).mapTo(HashSet()) { it.orderId }
        val xPagar = extras[SeccionDeFolios.POR_PAGAR].orEmpty().flatMap { it.folios }.filter { vistos.add(it.orderId) }
        val xEntregar = extras[SeccionDeFolios.POR_ENTREGAR].orEmpty().flatMap { it.folios }.filter { vistos.add(it.orderId) }
        // El cursor de una sección con páginas extra es el de la última que se cargó; sin ellas, el de la página 1.
        val cur = buildMap {
            for (sec in SeccionDeFolios.values()) {
                val c = if (extras[sec].isNullOrEmpty()) cursoresPagina1[sec] else cursorExtra[sec]
                if (c != null) put(sec, c)
            }
        }
        val guardados = pagina1AlLlegar.mapTo(HashSet()) { it.clave }
        val xAlLlegar = extrasAlLlegar.orEmpty().filter { guardados.add(it.clave) }
        return base.copy(
            porPagar = pagina1Pagar + xPagar, porEntregar = pagina1Entregar + xEntregar, nextCursors = cur,
            alLlegar = pagina1AlLlegar + xAlLlegar,
            siguienteAlLlegar = if (extrasAlLlegar == null) cursorAlLlegarPagina1 else cursorExtraAlLlegar,
        )
    }

    /**
     * R79 #6: relee, en orden, las páginas extra de [seccion] que había al empezar (nunca más) desde el cursor de la página 1 de la
     * última vuelta. Cada página se aplica al llegar. Si una ya no trae siguiente, las de después que iba a leer se sueltan (sin
     * camino a ellas: nunca se quedan tarjetas viejas). Si una lectura falla se queda lo que se veía y el siguiente sondeo lo intenta
     * otra vez.
     */
    private suspend fun releerSeccion(seccion: SeccionDeFolios) {
        val (venueId, ids, inicio) = candado.withLock { Triple(negocioActual, extras[seccion].orEmpty().map { it.id }, cursoresPagina1[seccion]) }
        if (venueId == null || ids.isEmpty()) return
        var cursor = inicio
        var i = 0
        while (cursor != null && i < ids.size) {
            val pagina = folios.cargarMas(venueId, seccion, cursor).getOrElse {
                Timber.w(it, "[Folios] no se pudo releer $seccion")
                return
            }
            val siguiente = pagina.siguientes[seccion]
            val despues = ids.drop(i + 1).toSet()
            val sigue = candado.withLock {
                (negocioActual == venueId && reemplazarPagina(seccion, ids[i], pagina.de(seccion), siguiente, despues))
                    .also { if (it) _estado.value = componer(_estado.value) }
            }
            if (!sigue) return
            cursor = siguiente
            i++
        }
    }

    /** Una vuelta; regresa cuánto esperar antes de la siguiente. */
    private suspend fun vuelta(): Long = candado.withLock {
        val venueId = negocioConSesion()
        if (venueId == null) {
            // Sin sesión: no consulta, y no se queda lo del negocio anterior en pantalla.
            negocioActual = null
            olvidarListas()
            if (_estado.value != EstadoDeFolios()) _estado.value = EstadoDeFolios()
            programarAlarma(null)
            return@withLock ESPERA_SIN_SESION_MS
        }
        if (negocioActual != venueId) {
            _estado.value = EstadoDeFolios()
            olvidarListas()
            negocioActual = venueId
        }
        // Antes de leer la lista: si el SERVIDOR ya sabe que salieron, no las vuelve a pedir (hz:a5bfc2b4:D1).
        comanda.confirmarPendientes(venueId)
        // Ruling 45 · 68: «esta caja suena y enseña los pagados en línea» sólo con la app al frente y el aviso a la vista de la cajera
        // (se mira en cada vuelta, con la pantalla que tiene enfrente). Ruling 67: sin turno o sin entrada no cobra aquí, pero sigue
        // sonando, anunciándose y diciendo por dónde se entra.
        val conTurno = turnoAbierto(venueId)
        val persona = storage.getStaffId()
        // Ronda 4: la entrada se mira también sin turno: el Inicio la pide primero, y el aviso lo dice en ese orden.
        val entrada = if (ajustes.getCurrentSettings().requireClockInToLogin) estadoDeLaEntrada(venueId) else TimeEntryStatus.CLOCKED_IN.name
        val conEntrada = entrada == TimeEntryStatus.CLOCKED_IN.name
        val cobra = conTurno && conEntrada
        val pedidaEn = reloj()
        val pagina = folios.listar(venueId, cobra, avisaTarjetas = anunciaQueAvisa(rutaALaVista)).getOrElse { error ->
            // Red caída o 5xx = «sin conexión»; un 4xx (401/403/404) sí es respuesta: la lista ya no es fiable y se dice «desactualizado».
            _estado.value = if (esRespuesta(error)) _estado.value.copy(desactualizado = true) else _estado.value.copy(sinConexion = true)
            avisarSinLista(venueId)
            // Sin ninguna lista todavía (arranque sin red): el recuadro sale con «Sin conexión» sólo si este negocio ya lo había visto.
            if (_estado.value.actualizadoEnMs == null) {
                _estado.value = _estado.value.copy(recuadroVistoAntes = storage.getRecuadroPorPagarVisto(venueId))
            }
            Timber.w(error, "[Folios] sin respuesta del servidor")
            return@withLock ESPERA_TRAS_FALLO_MS
        }
        if (storage.getStaffId() != persona) return@withLock 0L // cambió la persona a media lectura: se lee otra vez con la suya
        val ahora = reloj()
        pagina1Pagar = pagina.porPagar; pagina1Entregar = pagina.porEntregar; cursoresPagina1 = pagina.siguientes
        // R79 #6: las páginas extra NO regresan a la página 1; se releen después de esta vuelta (ver [releerSeccion]). Una sección
        // cuya página 1 ya no trae cursor no tiene camino a ellas: se sueltan YA (nunca quedan tarjetas viejas, p. ej. un «Listo»).
        for (sec in SeccionDeFolios.values()) if (sec !in pagina.siguientes) { extras = extras - sec; cursorExtra = cursorExtra - sec }
        pagina1AlLlegar = pagina.alLlegar; cursorAlLlegarPagina1 = pagina.siguienteAlLlegar
        if (pagina.siguienteAlLlegar == null) { extrasAlLlegar = null; cursorExtraAlLlegar = null }
        val visto = pagina.showTile || pagina.alLlegar.isNotEmpty() || pagina.conteo.alLlegar > 0 || pagina.tarjetasPorAbrir.isNotEmpty()
        if (storage.getRecuadroPorPagarVisto(venueId) != visto) storage.setRecuadroPorPagarVisto(venueId, visto)
        _estado.value = componer(
            pagina.aEstado(ahora, pedidaEn, sinTurno = !conTurno, sinEntrada = !conEntrada)
                .copy(enDescanso = entrada == TimeEntryStatus.ON_BREAK.name, errorAlCargarMas = _estado.value.errorAlCargarMas),
        )
        if (extras.values.any { it.isNotEmpty() }) releer.trySend(Unit)
        programarAlarma(pagina)
        imprimirComandas(venueId, pagina)
        segundosDeEspera(pagina) * 1000L
    }

    /**
     * hz:a5bfc2b4:D1: deja la alarma [MARGEN_MS] después de la próxima salida de [pagina] (null = sin sesión), a lo que falta según el
     * SERVIDOR: el reloj de la terminal puede estar corrido. Sin nada esperando o sin impresora aquí, la quita. Con la hora y el margen ya
     * pasados no la toca: ponerla sonaría en cada vuelta y la pantalla nunca se apagaría. Si truena, la vuelta sigue.
     */
    private fun programarAlarma(pagina: PaginaDeFolios?) {
        try {
            if (pagina?.proximaSalida == null || !comanda.puedeImprimir()) {
                ponerAlarma(null)
                return
            }
            // El margen se suma ANTES de comparar: una lectura entre la hora y la alarma la deja para el mismo momento.
            val faltan = pagina.proximaSalida.toEpochMilli() + MARGEN_MS - (pagina.horaDelServidor?.toEpochMilli() ?: reloj())
            if (faltan > 0) ponerAlarma(faltan)
        } catch (e: Exception) {
            Timber.w(e, "⏰ [Folios] No se pudo programar la hora de la próxima salida")
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // D661: la comanda de lo cobrado en línea, de una lectura FRESCA (`comandasPorImprimir`), aunque la respuesta de abrir se haya
    // perdido, la cajera haya salido de la pantalla, la app se haya reiniciado, la lista esté paginada o el día ya se haya cerrado. El
    // SERVIDOR decide quién imprime (el reclamo) y su confirmación la saca de la lista.
    // ═══════════════════════════════════════════════════════════════════════════

    private val candadoDeComandas = Any()
    private var vueltaDeComandasViva = false
    /** La lista que llegó mientras corría una vuelta: se recorre al terminarla (la más nueva gana; sin comandas, se borra). */
    private var listaQueEspera: Pair<String, PaginaDeFolios>? = null
    /** orderId → cuándo (reloj) no salió aquí su papel o no se pudo leer. En memoria: reiniciar la app lo olvida, que es lo seguro. */
    private val descansos = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Si aquí falló un papel hace menos de [DESCANSO_DE_COMANDA_MS]. Por tiempo: el descanso del que sacó otra terminal nadie lo quita. */
    val hayPapelPendiente: Boolean get() = descansos.values.any { reloj() - it < DESCANSO_DE_COMANDA_MS }

    /** Una vuelta a la vez; la lista que llega mientras tanto no se pierde. Nunca bloquea al sondeo (corre en su propio trabajo). */
    private fun imprimirComandas(venueId: String, pagina: PaginaDeFolios) {
        val scope = alcance ?: return
        val hay = pagina.comandasPorImprimir.isNotEmpty()
        synchronized(candadoDeComandas) {
            if (vueltaDeComandasViva) {
                listaQueEspera = if (hay) venueId to pagina else null
                return
            }
            if (!hay) return
            vueltaDeComandasViva = true
        }
        scope.launch {
            var siguiente: Pair<String, PaginaDeFolios>? = venueId to pagina
            while (siguiente != null) {
                recorrerComandas(siguiente.first, siguiente.second)
                siguiente = synchronized(candadoDeComandas) {
                    listaQueEspera.also {
                        listaQueEspera = null
                        if (it == null) vueltaDeComandasViva = false
                    }
                }
            }
        }.invokeOnCompletion { causa ->
            // Cancelada (la actividad se fue), aun antes de empezar: se suelta para que la siguiente lectura abra otra vuelta.
            if (causa != null) synchronized(candadoDeComandas) {
                vueltaDeComandasViva = false
                listaQueEspera = null
            }
        }
    }

    /**
     * De uno en uno (nunca hasta 50 lecturas a la vez) y un papel a la vez: esta terminal tiene UNA impresora detrás de un candado, así
     * que el papel lo saca la propia vuelta. Si uno se atora, la vuelta lo espera con su lista (lo que llega mientras tanto se guarda, ver
     * [imprimirComandas]) y sigue cuando la impresora se suelta: lanzar otro detrás sólo estacionaba otro hilo, y una marca de «en curso»
     * podía quedarse pegada si su trabajo se cancelaba antes de empezar. Antes de leer un pedido se pregunta en el aparato si podría sacar
     * su papel: un modelo sin impresora no lee nada (y avisa lo que esta caja abrió, Ruling 69), y lo que descansa se salta.
     */
    private suspend fun recorrerComandas(venueId: String, pagina: PaginaDeFolios) {
        for (c in pagina.comandasPorImprimir) {
            if (negocioActual != venueId) return
            try {
                if (!comanda.puedeImprimir()) {
                    noSalioAqui(c)
                    continue
                }
                if (enDescanso(c.orderId)) continue
                // Sus renglones: la fila de «Por entregar» de esta MISMA lectura o, si no está ahí (página siguiente, o ya cerrado por el
                // corte del día), ESE pedido por su camino (Ruling 14). Una lectura fallida descansa: no se relee en cada sondeo.
                val pedido = pagina.porEntregar.firstOrNull { it.orderId == c.orderId }
                    ?: folios.leerPedido(venueId, c.orderId).getOrElse {
                        Timber.w(it, "🧾 [Folios] Comanda de %s: no se pudo leer el pedido; descansa", c.folio)
                        descansar(c.orderId)
                        null
                    }
                if (pedido == null || !pedido.necesitaImprimir || negocioActual != venueId) continue
                // hz:a5bfc2b4:D1: uno que no viene en la primera página de «Por entregar» apenas aquí se sabe que es de salida.
                if (pedido.esDeSalida) {
                    if (pedido.estado == LISTO) descartarComandasSinSalir(listOf(c.orderId))
                    else synchronized(candadoDeAvisos) { debioSalir.putIfAbsent(c.orderId, reloj() + _estado.value.desfaseDelServidorMs) }
                }
                if (pedido.productos.isEmpty()) {
                    descansar(c.orderId)
                    continue
                }
                // ponytail: un papel atorado dentro del SDK detiene esta vuelta (y su hilo de IO) hasta que la impresora conteste; es UNO
                // solo y las demás no podrían salir de todos modos. Si llegara a pasar seguido, se le pone tope al SDK.
                // Ruling 50: si su reclamo envejeció esperando la impresora, no sale y NO descansa: el siguiente sondeo la vuelve a pedir
                // (el SERVIDOR la lista otra vez en cuanto el reclamo vence).
                val resultado = comanda.intentar(venueId, pedido.aComanda(), ComandaDeApoyo.EDAD_MAXIMA_DEL_RECLAMO_MS)
                if (resultado == ResultadoDeComanda.NO_SALIO) {
                    descansar(c.orderId)
                    noSalioAqui(c, conReclamo = true)
                }
                // Nadie la apartó: en cuanto entre quien sí puede imprimir, sale en la siguiente lectura.
                if (resultado == ResultadoDeComanda.SIN_PERMISO) noSalioAqui(c)
                // hz:a5bfc2b4:D1: ya salió. Si la red se cae antes de la siguiente lectura, la última todavía la trae por imprimir.
                if (resultado == ResultadoDeComanda.IMPRESA) {
                    synchronized(candadoDeAvisos) { faltanAqui.remove(c.orderId) }
                    if (pedido.esDeSalida) descartarComandasSinSalir(listOf(c.orderId))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "🧾 [Folios] La comanda de %s falló", c.folio)
                descansar(c.orderId)
                noSalioAqui(c, papelFallo = true)
            }
        }
    }

    private fun descansar(orderId: String) {
        descansos[orderId] = reloj()
    }

    /** Ese pedido falló aquí hace menos de [DESCANSO_DE_COMANDA_MS] (de paso olvida los descansos ya vencidos). */
    private fun enDescanso(orderId: String): Boolean {
        val ahora = reloj()
        descansos.entries.removeIf { ahora - it.value >= DESCANSO_DE_COMANDA_MS }
        return descansos.containsKey(orderId)
    }

    private fun Folio.aComanda() = ComandaDeFolio(orderId, folio, nombre, nota, productos)

    private fun sonar() = try {
        timbre()
    } catch (e: Exception) {
        Timber.w(e, "🔔 [Folios] No sonó el aviso de pagados en línea")
    }

    private fun negocioConSesion(): String? {
        if (storage.getToken().isNullOrBlank()) return null
        return storage.getVenueId()?.takeIf { it.isNotBlank() }
    }

    /**
     * D661: con pagados en línea por abrir, o con comandas que el SERVIDOR sigue pidiendo, nunca más de [SONDEO_CON_TARJETAS_S], aunque
     * la tienda cambie de modo o se apague: una comanda que no salió (o cuyo reclamo venció) se vuelve a intentar en un sondeo, no en 10 min.
     */
    private fun segundosDeEspera(p: PaginaDeFolios): Long {
        val segundos = (p.pollSeconds ?: if (p.showTile) 30 else 600).coerceIn(5, 3600)
        val pendientes = p.tarjetasPorAbrir.isNotEmpty() || p.comandasPorImprimir.isNotEmpty()
        return (if (pendientes) minOf(segundos, SONDEO_CON_TARJETAS_S) else segundos).toLong()
    }

    /** `turnoPermiteVender || !sistemaDeTurnos`, igual que «Cobrar». */
    private suspend fun turnoAbierto(venueId: String): Boolean = !storage.isShiftSystemEnabled() || hayTurnoParaVender(venueId)

    private suspend fun hayTurnoParaVender(venueId: String): Boolean =
        when (val r = shifts.getCurrentShift(venueId)) {
            is AppResult.Success -> turnoPermiteVender(r.data, sinConexion = false, ultimoConocido = null)
            is AppResult.Error -> {
                // El servidor no contestó: vale el último turno abierto que ESTE aparato confirmó (como «Cobrar»).
                val sinServidor = r.exception.servidorNoContesto
                val guardado = if (sinServidor) shifts.getCachedOpenShift(venueId) else null
                turnoPermiteVender(null, sinServidor, guardado?.let { CachedShiftInfo(true, it.staffName, 0) })
            }
        }

    /** El de quien usa la terminal, el mismo que enseña el Inicio (con o sin turno); null = no tiene entrada, o no se sabe. */
    private suspend fun estadoDeLaEntrada(venueId: String): String? {
        val staffId = storage.getStaffId() ?: return null
        return asistencia.findActiveEntryForStaff(venueId, staffId).fold(
            onSuccess = { checadas.recordar(venueId, staffId, it); it?.status?.name },
            onFailure = { e -> if (e.dejaSinSaberLaAsistencia) runCatching { checadas.leer(venueId, staffId) }.getOrNull()?.status else null },
        )
    }

    /** Un 4xx es una respuesta del servidor (no hay "sin conexión"); lo demás (red, 5xx, 502-504) sí. */
    private fun esRespuesta(error: Throwable): Boolean =
        error is BackendHttpException && error.statusCode in 400..499

    private fun PaginaDeFolios.aEstado(ahora: Long, pedidaEn: Long, sinTurno: Boolean, sinEntrada: Boolean) = EstadoDeFolios(
        showTile = showTile,
        counts = conteo,
        porPagar = porPagar,
        porEntregar = porEntregar,
        nextCursors = siguientes,
        sinConexion = false,
        actualizadoEnMs = ahora,
        desfaseDelServidorMs = horaDelServidor?.let { it.toEpochMilli() - ahora } ?: 0L,
        tarjetasPorAbrir = tarjetasPorAbrir,
        sinTurno = sinTurno,
        sinEntrada = sinEntrada,
        comandasSinSalir = comandasSinSalir(this, pedidaEn),
    )

    private fun PaginaDeFolios.de(seccion: SeccionDeFolios) = if (seccion == SeccionDeFolios.POR_PAGAR) porPagar else porEntregar

    companion object {
        const val ESPERA_TRAS_FALLO_MS = 30_000L
        const val ESPERA_SIN_SESION_MS = 10_000L
        /**
         * hz:a5bfc2b4:D1: cuánto después de la hora de una salida suena la alarma. El SERVIDOR lo suelta en los segundos 10 y 40: así la
         * primera pregunta ya lo encuentra suelto.
         */
        const val MARGEN_MS = 45_000L
        /** D661: cada cuánto suena mientras haya un pagado en línea por abrir. */
        const val REPETIR_TIMBRE_MS = 4_000L
        /** D661 (Ruling 69): cuántos pedidos abiertos aquí se recuerdan para avisar si su comanda no sale (los más nuevos). */
        const val MAX_ABIERTOS_AQUI = 50
        /** D661: tras un papel que no salió (o una lectura fallida), ese pedido descansa antes de volver a intentarse aquí. */
        const val DESCANSO_DE_COMANDA_MS = 3 * 60_000L
        /** D661: mientras haya pagados en línea por abrir, el sondeo nunca espera más que esto, diga lo que diga `pollSeconds`. */
        const val SONDEO_CON_TARJETAS_S = 30
        /** D661 · Ruling 108: lo que dura un reclamo de comanda en el SERVIDOR (`PRINT_CLAIM_TTL_MS`); mientras, la omite de la lista. */
        const val RECLAMO_DEL_SERVIDOR_MS = 90_000L
        /**
         * hz:a5bfc2b4:D1: cuánto después de su hora avisa una terminal que no sabe si la comanda de salida salió. Una dormida despierta a los
         * 45 s ([MARGEN_MS]) y saca los papeles uno por uno: con menos, la de junto avisaría en falso en cada clase con un grupo grande.
         */
        const val ESPERA_DE_SALIDA_MS = 150_000L
        /**
         * hz:a5bfc2b4:D1: y cuánto desde que ESTA terminal ve que falta, o desde que no puede leer la lista: la que despierta tarde no enseña
         * una franja que se quita sola a los segundos. En una prendida no retrasa nada: a los [ESPERA_DE_SALIDA_MS] ya pasaron.
         */
        const val ESPERA_AL_DESPERTAR_MS = 45_000L
        /** hz:a5bfc2b4:D1: cuántos pedidos de salida se recuerdan (los más nuevos). */
        const val MAX_DE_SALIDA = 200
        private const val NUNCA = Long.MAX_VALUE
        private const val LISTO = "READY"
    }
}

/**
 * D661 (Ruling 45 · 68, enmendado): la caja se anuncia como «puedo avisar» sólo si la cajera puede VER el aviso: la app al frente y
 * [avisoALaVista] con lo que hay en pantalla (una venta en curso en el cobro con tarjeta, el bloqueo, el mantenimiento).
 */
internal fun cajaQueAvisa(
    alFrente: () -> Boolean,
    cobro: PaymentStateProvider,
    bloqueo: LockScreenManager,
    mantenimiento: MaintenanceManager,
): (String?) -> Boolean = { ruta ->
    alFrente() && avisoALaVista(
        ruta,
        ventaEnCurso = cobro.isChargeAttemptActive() || cobro.isCharging(),
        bloqueada = bloqueo.isLocked.value,
        mantenimiento = mantenimiento.isInMaintenance.value,
    )
}

/** Ruling 45: el PROCESO al frente (al menos STARTED). Leerlo fuera del hilo principal está bien: no cambia el estado. */
private fun appAlFrente(): Boolean =
    androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
