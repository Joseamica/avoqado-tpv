package com.jaac.avoqado_tpv.features.tables.data

import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.network.PermisoRequeridoException
import com.jaac.avoqado_tpv.features.permissions.presentation.override.AutorizacionDeGerente
import com.jaac.avoqado_tpv.features.permissions.presentation.override.conGerente
import com.jaac.avoqado_tpv.features.tables.data.sync.TableSyncCoordinator
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeCuenta
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import kotlinx.coroutines.CancellationException
import timber.log.Timber
import java.math.BigDecimal
import javax.inject.Inject

internal const val PERMISO_DE_JUNTAR = "orders:merge"
internal const val MOTIVO_PIN_JUNTAR = "Para juntar estas cuentas"
private val EFECTIVO_POR_SUBIR = setOf(MESA_COBRO_SIN_SINCRONIZAR, MESA_COBRO_POR_REVISAR)

/** hz:14c40593:D17: lo que contesta un cambio de importe o de personas mientras esta terminal tiene un cobro que el SERVIDOR no conoce. */
internal const val CAMBIO_CON_COBRO_SIN_SINCRONIZAR =
    "Esta cuenta tiene un cobro sin sincronizar: espera a que se sincronice para hacer este cambio."
internal const val CAMBIO_CON_COBRO_POR_REVISAR = "Esta cuenta tiene un cobro por revisar: avisa al gerente antes de hacer este cambio."
internal const val CAMBIO_SIN_REVISAR = "No se pudo revisar si esta cuenta tiene un cobro sin sincronizar. Intenta de nuevo."

/** hz:14c40593:D5: «Separar cuenta», igual desde «Ver cuenta» y desde «Cobrar»: si se puede, separarla y pasar a la cuenta nueva. Y deshacerlo. */
class SepararCuenta @Inject constructor(
    private val repository: TablesRepository,
    private val saldos: SaldoDeMesaSinRed,
    private val pendingCart: PendingRoundCart,
    private val dineroDeTarjeta: DineroDeTarjetaDeLaCuenta,
    private val tableSession: TableSession,
    private val coordinador: TableSyncCoordinator,
    private val autorizacionDeGerente: AutorizacionDeGerente,
) {

    /** La [cuenta] como está ahora y, si no se puede separar, el [motivo]. */
    data class Revisada(val cuenta: CuentaParaSeparar, val motivo: String?) {
        /** Un combo se va completo: con uno solo no hay qué separar. */
        val tieneQueSeparar: Boolean get() = cuenta.renglones.distinctBy { it.combo ?: it.id }.size >= 2
    }

    /** De qué cuenta se separó ésta y, si eso ya no se deshace, el [motivo]. [sinSubir] = la separación sigue en la cola: deshacerla va detrás. */
    data class ParaDeshacer(val original: String, val motivo: String?, val sinSubir: Boolean)

    sealed interface Desenlace {
        /** La sesión ya es la de la otra cuenta (la nueva o, al deshacer, la original): falta entrar a «Cobrar». */
        data object Abierta : Desenlace

        /** No se separó, o no se deshizo. [sePuedeJuntar] = la cuenta cambió después de separar: queda juntarlas con los importes de ahora. */
        data class NoSePudo(val motivo: String, val sePuedeJuntar: Boolean = false) : Desenlace

        /** No se sabe si se hizo, o quien lo pidió ya está en otra cuenta: sólo se avisa. */
        data class SoloAvisa(val aviso: String) : Desenlace
    }

    /** [leida] = la última lectura del SERVIDOR, que salió con ese [sello]. `null` = no se sabe qué productos tiene la cuenta. */
    suspend fun revisar(venueId: String, sesion: TableSession.Active, leida: OrderDetail?, sello: Long): Revisada? {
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
            mesaDe = mesaDe(sesion, leida),
            conCobro = conTarjeta || conAbono(leida),
            rondaEnCamino = pendingCart.vaEnCamino(sesion.orderId),
            sinEnviar = pendingCart.tieneSinEnviar(sesion.orderId),
            provisional = sesion.isProvisional,
            delServidor = leida?.noSePuedeSeparar,
        )
        cuenta?.let { return Revisada(it, motivo) }
        return leida?.let { Revisada(it.paraSeparar(cobrable = false), motivo ?: CUENTA_SE_ACTUALIZA) }
    }

    /** De quién es la mesa, si esta persona no la puede tocar. */
    private fun mesaDe(sesion: TableSession.Active, leida: OrderDetail?): String? {
        val (meseroId, mesero) = if (leida == null) sesion.meseroId to sesion.mesero
        else leida.servedBy?.id to leida.servedBy?.let { "${it.firstName} ${it.lastName}".trim() }
        return (mesero?.ifBlank { null } ?: "otro mesero").takeIf { repository.ownership.value.isLockedForMe(meseroId) }
    }

    /** ¿Trae un abono, o un cobro en curso? */
    private fun conAbono(leida: OrderDetail?): Boolean =
        leida != null && (leida.tarjeta?.let { it.pagado + it.enCurso } ?: leida.paidAmount).signum() != 0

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
        if (revisada == null || revisada.motivo != null) return Desenlace.NoSePudo(revisada?.motivo ?: CUENTA_SE_ACTUALIZA)
        val nueva = repository.separarCuenta(venueId, sesion.orderId, sesion.tableId, sesion.etiqueta, revisada.cuenta, elegidos).getOrElse { e ->
            return when (e) {
                is CancellationException -> throw e
                is TablesRepository.SeparacionSinConfirmarException -> Desenlace.SoloAvisa(e.message.orEmpty())
                else -> Desenlace.NoSePudo((e as? TablesRepository.CuentaNoSeparadaException)?.message ?: "No se pudo separar la cuenta. Intenta de nuevo.")
            }
        }
        val abierta = sesion.copy(
            orderId = nueva.orderId, orderNumber = nueva.orderNumber, version = nueva.version, total = BigDecimal.ZERO,
            mode = TableSession.Mode.PAYING, isProvisional = nueva.isProvisional, localOrderId = null, partes = null, sinBorradorAlEntrar = true,
            nombre = null, lugar = sesion.cuentas + 1, cuentas = sesion.cuentas + 1,
            rotulos = sesion.rotulos + (sesion.orderId to TableSession.Rotulo(sesion.lugar, if (leida == null) sesion.nombre else leida.customerName)),
        )
        if (tableSession.epoch != epoca) return Desenlace.SoloAvisa("Cuenta separada: «${abierta.etiqueta}» está en la misma mesa.")
        tableSession.start(abierta)
        return Desenlace.Abierta
    }

    /**
     * «Deshacer separación» de la cuenta de [sesion]; `null` = no salió de otra, o no se sabe de cuál. [leida] = su última lectura. [alJuntar] = se
     * van a juntar con los importes de ahora: que el SERVIDOR ya no la deshaga no lo impide.
     */
    suspend fun paraDeshacer(venueId: String, sesion: TableSession.Active, leida: OrderDetail?, alJuntar: Boolean = false): ParaDeshacer? {
        val de = try {
            saldos.deDondeSeSeparo(venueId, sesion, leida) ?: return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "⚠️ [Tables] No se pudo revisar la cola para deshacer la separación de %s", sesion.orderId)
            null
        }
        val original = de?.original ?: leida?.separadaDe?.orderId ?: return null
        val ids = de?.ids.orEmpty()
        val motivo = motivoParaNoDeshacer(
            ids = ids,
            filas = de?.filas,
            separacion = de?.separacion,
            mesaDe = mesaDe(sesion, leida),
            conCobro = conAbono(leida) || algunaTiene(ids) { dineroDeTarjeta.motivo(venueId, it) != null },
            rondaEnCamino = ids.any(pendingCart::vaEnCamino),
            sinEnviar = pendingCart.tieneSinEnviar(sesion.orderId),
            delServidor = leida?.separadaDe?.noSePuedeDeshacer.takeUnless { alJuntar },
        )
        return ParaDeshacer(original, motivo, sinSubir = de?.separacion != null)
    }

    /**
     * Para «Juntar cuentas»: ¿alguna de [cuentas] tiene un cobro de esta terminal que el SERVIDOR todavía no conoce, con tarjeta o en efectivo (en
     * espera o rechazado)? Las juntaría sin contarlo, o diría que no cuando ya nadie está enfrente.
     */
    suspend fun conCobroPorSubir(venueId: String, cuentas: List<String>): Boolean = algunaTiene(cuentas) {
        dineroDeTarjeta.motivo(venueId, it) != null || saldos.pendienteDeSubir(venueId, it) in EFECTIVO_POR_SUBIR
    }

    /**
     * hz:14c40593:D17: por qué no sale todavía un cambio que el SERVIDOR rechaza en una cuenta con un pago (cortesía, descuento, cargo, personas):
     * esta terminal ya cobró la cuenta de [sesion] y él no lo sabe, así que lo aceptaría y al llegar el cobro sobraría dinero. `null` = que salga.
     * Se pregunta al confirmar. [leida] = su última lectura: con ella encuentra el cobro bajo cualquiera de los ids que tuvo la cuenta.
     */
    suspend fun cobroPorSubir(venueId: String, sesion: TableSession.Active, leida: OrderDetail?): String? = try {
        val efectivo = saldos.pendienteDeSubir(
            venueId, sesion.orderId, listOfNotNull(sesion.localOrderId), saldos.origenesDelServidor(leida?.tarjeta),
            // La que se abrió sin red ya se busca por su llave: con la mesa encontraba el cobro de la cuenta anterior de esa mesa.
            sesion.tableId.takeUnless { sesion.isProvisional }, leida?.clientCreatedAt,
        )?.takeIf { it in EFECTIVO_POR_SUBIR }
        when (efectivo ?: dineroDeTarjeta.motivo(venueId, sesion.orderId)) {
            null -> null
            MESA_COBRO_POR_REVISAR, TARJETA_SIN_REGISTRAR -> CAMBIO_CON_COBRO_POR_REVISAR
            else -> CAMBIO_CON_COBRO_SIN_SINCRONIZAR
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [Tables] No se pudo revisar si %s tiene un cobro por subir: el cambio no sale", sesion.orderId)
        CAMBIO_SIN_REVISAR
    }

    /** ¿Alguna de [cuentas] tiene ese [cobro]? Si no se puede leer, cuenta como que sí. */
    private suspend fun algunaTiene(cuentas: List<String>, cobro: suspend (String) -> Boolean): Boolean = try {
        cuentas.any { cobro(it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [Tables] No se pudo revisar si hay un cobro por subir en %s", cuentas)
        true
    }

    /** «Deshacer separación»: los productos y los importes regresan a la cuenta original, y con ellos la sesión. */
    suspend fun deshacer(venueId: String, sesion: TableSession.Active, epoca: Long, leida: OrderDetail?): Desenlace? =
        regresar(venueId, sesion, epoca, leida, "Separación deshecha", "No se pudo deshacer la separación. Intenta de nuevo.") { para ->
            repository.mergeOrders(
                venueId, para.original, sesion.orderId, detrasDeLaCola = para.sinSubir,
                deshacerEn = etiquetaDeCuenta(sesion.tableNumber ?: sesion.tableId, sesion.rotulos[para.original]?.lugar ?: 1),
                origenProvisional = para.sinSubir,
            )
        }

    /**
     * La salida cuando la cuenta cambió después de separar y ya no se deshace: «Juntar cuentas» con los importes de ahora, que pide el permiso
     * de siempre o el PIN de un gerente. `null` = lo cerró.
     */
    suspend fun juntarConLaOriginal(venueId: String, sesion: TableSession.Active, epoca: Long, leida: OrderDetail?): Desenlace? {
        var negado: String? = null
        return regresar(venueId, sesion, epoca, leida, "Las cuentas se juntaron", "No se pudieron juntar las cuentas", alJuntar = true) { para ->
            conGerente(
                permiso = PERMISO_DE_JUNTAR,
                sinConfirmar = TablesRepository.NoConfirmadaException(TablesRepository.JUNTAR_SIN_CONFIRMAR),
                alNegar = { negado = it },
                pedir = { forzar ->
                    autorizacionDeGerente.paraPermiso(venueId, PERMISO_DE_JUNTAR, PERMISO_DE_JUNTAR, MOTIVO_PIN_JUNTAR, forzar = forzar)
                },
                accion = { token ->
                    repository.mergeOrders(
                        venueId, para.original, sesion.orderId, detrasDeLaCola = para.sinSubir, overrideToken = token,
                        origenProvisional = para.sinSubir,
                    )
                },
            )
        } ?: negado?.let { Desenlace.NoSePudo(it) }
    }

    /** Lo que comparten: se revisa otra vez, se [pide][pedir] y, si procedió, la sesión pasa a la original como en [separar]. */
    private suspend fun regresar(
        venueId: String,
        sesion: TableSession.Active,
        epoca: Long,
        leida: OrderDetail?,
        hecho: String,
        alFallar: String,
        alJuntar: Boolean = false,
        pedir: suspend (ParaDeshacer) -> Result<TablesRepository.MergeOutcome>?,
    ): Desenlace? {
        val para = paraDeshacer(venueId, sesion, leida, alJuntar)
        if (para == null || para.motivo != null) return Desenlace.NoSePudo(para?.motivo ?: CUENTA_SE_ACTUALIZA)
        val quedo = (pedir(para) ?: return null).getOrElse { e ->
            if (e is CancellationException) throw e
            regresarSiNoSeSeparo(venueId, sesion)?.let { return Desenlace.SoloAvisa(it) }
            return when (e) {
                is TablesRepository.NoConfirmadaException -> Desenlace.SoloAvisa(e.message.orEmpty())
                is BackendHttpException ->
                    if (e.errorCode == "SEPARACION_CAMBIO") Desenlace.NoSePudo(DESHACER_CAMBIO, sePuedeJuntar = true) else Desenlace.NoSePudo(e.message)
                is PermisoRequeridoException -> Desenlace.NoSePudo(e.message ?: alFallar)
                else -> Desenlace.NoSePudo(alFallar)
            }
        }
        val aviso = if (quedo.queued) "Se aplicará al sincronizar" else hecho
        if (tableSession.epoch != epoca) return Desenlace.SoloAvisa(aviso)
        // La cuenta pudo subir mientras se esperaba y ya no llamarse como en [sesion].
        tableSession.current()?.let { tableSession.regresarALaOriginal(it.orderId, para.original) }
        tableSession.current()?.let {
            tableSession.start(it.copy(total = BigDecimal.ZERO, sinBorradorAlEntrar = !pendingCart.tieneSinEnviar(para.original), aviso = aviso))
        }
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
            listOf("Lo que agregaste y cobraste se quedó en la cuenta original. Está en «Acciones rechazadas»: avísale a un gerente.")
        } else {
            listOfNotNull(
                noSeHizo.motivo?.takeIf { it.isNotBlank() },
                "Lo que cobraste se quedó en la cuenta original.".takeIf { noSeHizo.conCobro },
            )
        }
        return (listOf("No se pudo separar «${sesion.etiqueta}».") + detalle).joinToString(" ")
    }

    private val TableSession.Active.etiqueta: String get() = etiquetaDeCuenta(tableNumber ?: tableId, lugar)
}
