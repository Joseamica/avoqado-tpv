package com.jaac.avoqado_tpv.features.tables.data

import com.jaac.avoqado_tpv.features.tables.data.sync.TableSyncCoordinator
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeCuenta
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import kotlinx.coroutines.CancellationException
import timber.log.Timber
import javax.inject.Inject

/** hz:14c40593:D5: «Separar cuenta», igual desde «Ver cuenta» y desde «Cobrar»: si se puede, separarla y pasar a la cuenta nueva. */
class SepararCuenta @Inject constructor(
    private val repository: TablesRepository,
    private val saldos: SaldoDeMesaSinRed,
    private val pendingCart: PendingRoundCart,
    private val dineroDeTarjeta: DineroDeTarjetaDeLaCuenta,
    private val tableSession: TableSession,
    private val coordinador: TableSyncCoordinator,
) {

    /** La [cuenta] como está ahora y, si no se puede separar, el [motivo]. */
    data class Revisada(val cuenta: CuentaParaSeparar, val motivo: String?) {
        /** Un combo se va completo: con uno solo no hay qué separar. */
        val tieneQueSeparar: Boolean get() = cuenta.renglones.distinctBy { it.combo ?: it.id }.size >= 2
    }

    sealed interface Desenlace {
        /** La sesión ya es la de la cuenta nueva: falta entrar a «Cobrar». */
        data object Abierta : Desenlace

        /** No se separó: la hoja sigue abierta y lo dice. */
        data class NoSeSeparo(val motivo: String) : Desenlace

        /** No se sabe si se separó, o quien la pidió ya está en otra cuenta: sólo se avisa. */
        data class SoloAvisa(val aviso: String) : Desenlace
    }

    /** [leida] = la última lectura del SERVIDOR, que salió con ese [sello]. `null` = no se sabe qué productos tiene la cuenta. */
    suspend fun revisar(venueId: String, sesion: TableSession.Active, leida: OrderDetail?, sello: Long): Revisada? {
        val (meseroId, mesero) = if (leida == null) sesion.meseroId to sesion.mesero
        else leida.servedBy?.id to leida.servedBy?.let { "${it.firstName} ${it.lastName}".trim() }
        val abonado = leida?.let { cuenta -> cuenta.tarjeta?.let { it.pagado + it.enCurso } ?: cuenta.paidAmount }
        var cuenta: CuentaParaSeparar? = null
        var ids = emptyList<String>()
        var conTarjeta = false
        val filas = try {
            cuenta = saldos.paraSeparar(venueId, sesion, leida, sello)
            conTarjeta = dineroDeTarjeta.motivo(venueId, sesion.orderId) != null
            saldos.filasParaSeparar(venueId, sesion, leida).also { ids = it.first }.second
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "⚠️ [Tables] No se pudo revisar la cola para separar la cuenta %s", sesion.orderId)
            null
        }
        val motivo = motivoParaNoSeparar(
            cuenta = sesion.orderId,
            ids = ids,
            filas = filas,
            mesaDe = (mesero?.ifBlank { null } ?: "otro mesero").takeIf { repository.ownership.value.isLockedForMe(meseroId) },
            conCobro = conTarjeta || abonado != null && abonado.signum() != 0,
            rondaEnCamino = pendingCart.vaEnCamino(sesion.orderId),
            sinEnviar = pendingCart.tieneSinEnviar(sesion.orderId),
            provisional = sesion.isProvisional,
            delServidor = leida?.noSePuedeSeparar,
        )
        cuenta?.let { return Revisada(it, motivo) }
        return leida?.let { Revisada(it.paraSeparar(cobrable = false), motivo ?: CUENTA_SE_ACTUALIZA) }
    }

    /**
     * Separa [elegidos] de la cuenta de [sesion], que se vuelve a revisar aquí: la hoja pudo estar abierta un rato. Si quien la pidió sigue en
     * ella ([epoca]), la sesión pasa a la cuenta nueva sin importe: lo trae su primera lectura o la cola, nunca la pantalla de antes.
     */
    suspend fun separar(
        venueId: String,
        sesion: TableSession.Active,
        epoca: Long,
        leida: OrderDetail?,
        sello: Long,
        elegidos: Set<String>,
    ): Desenlace {
        val revisada = revisar(venueId, sesion, leida, sello)
        if (revisada == null || revisada.motivo != null) return Desenlace.NoSeSeparo(revisada?.motivo ?: CUENTA_SE_ACTUALIZA)
        val nueva = repository.separarCuenta(venueId, sesion.orderId, sesion.tableId, sesion.etiqueta, revisada.cuenta, elegidos).getOrElse { e ->
            return when (e) {
                is CancellationException -> throw e
                is TablesRepository.SeparacionSinConfirmarException -> Desenlace.SoloAvisa(e.message.orEmpty())
                else -> Desenlace.NoSeSeparo((e as? TablesRepository.CuentaNoSeparadaException)?.message ?: "No se pudo separar la cuenta. Intenta de nuevo.")
            }
        }
        val abierta = sesion.copy(
            orderId = nueva.orderId, orderNumber = nueva.orderNumber, version = nueva.version, total = java.math.BigDecimal.ZERO,
            mode = TableSession.Mode.PAYING, isProvisional = nueva.isProvisional, localOrderId = null, partes = null, sinBorradorAlEntrar = true,
            nombre = null, lugar = sesion.cuentas + 1, cuentas = sesion.cuentas + 1, lugarDeOrigen = sesion.lugar,
        )
        if (tableSession.epoch != epoca) return Desenlace.SoloAvisa("Cuenta separada: «${abierta.etiqueta}» está en la misma mesa.")
        tableSession.start(abierta)
        return Desenlace.Abierta
    }

    /**
     * r1·3: si la separación que crea la cuenta provisional de [sesion] sigue en la cola, se le pregunta otra vez al SERVIDOR (con la misma espera
     * de la hoja). `false` = no hay nada que preguntar. El desenlace se lee después de la cola.
     */
    suspend fun preguntar(venueId: String, sesion: TableSession.Active): Boolean = try {
        val enEspera = saldos.separacionEnEspera(venueId, sesion.orderId)
        enEspera?.let { repository.resolverSeparacion(venueId, it.id, sesion.orderId, sesion.etiqueta) }
        enEspera != null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [Tables] No se pudo preguntar por la separación de %s", sesion.orderId)
        true
    }

    /** Si la cuenta de [sesion] no se pudo separar, la sesión ya regresó a la original y esto es lo que se le dice a quien la atiende. */
    suspend fun regresarSiNoSeSeparo(venueId: String, sesion: TableSession.Active): String? {
        val noSeHizo = coordinador.regresarSiNoSeSeparo(venueId, sesion.orderId) ?: return null
        val detalle = if (noSeHizo.porResolver) {
            "Lo que agregaste y cobraste se quedó en la cuenta original. Está en «Acciones rechazadas»: avísale a un gerente."
        } else {
            noSeHizo.motivo?.takeIf { it.isNotBlank() }
        }
        return listOfNotNull("No se pudo separar «${sesion.etiqueta}».", detalle).joinToString(" ")
    }

    private val TableSession.Active.etiqueta: String get() = etiquetaDeCuenta(tableNumber ?: tableId, lugar)
}
