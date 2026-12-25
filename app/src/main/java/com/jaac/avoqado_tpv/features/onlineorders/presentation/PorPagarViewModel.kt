package com.jaac.avoqado_tpv.features.onlineorders.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.util.CurrencyFormatter
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.onlineorders.data.AUTORIZACION_NO_SIRVE
import com.jaac.avoqado_tpv.features.onlineorders.data.AccionDeFolio
import com.jaac.avoqado_tpv.features.onlineorders.data.FoliosRepository
import com.jaac.avoqado_tpv.features.onlineorders.data.LlavesDeAutorizacion
import com.jaac.avoqado_tpv.features.onlineorders.data.PedidoYaCambio
import com.jaac.avoqado_tpv.features.onlineorders.data.VigiaDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio
import com.jaac.avoqado_tpv.features.onlineorders.domain.EstadoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.Folio
import com.jaac.avoqado_tpv.features.onlineorders.domain.Guardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.ResultadoCancelarGuardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.ResultadoYaLlego
import com.jaac.avoqado_tpv.features.onlineorders.domain.hayAlLlegar
import com.jaac.avoqado_tpv.features.onlineorders.domain.PaginaDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.Salida
import com.jaac.avoqado_tpv.features.onlineorders.domain.SeccionDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.TarjetaPorAbrir
import com.jaac.avoqado_tpv.features.payment.domain.model.SplitType
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.permissions.presentation.PermisoDeCobrar
import com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion
import com.jaac.avoqado_tpv.features.permissions.presentation.override.AutorizacionDeGerente
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.math.RoundingMode
import java.text.Normalizer
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject

/** Textos de «Pedidos por pagar» en la TPV: mockups v2 §2 y reglas de UX (`ux-critica-v2.md`), que ganan sobre el plan. */
object TextosPorPagar {
    const val TITULO = "Pedidos por pagar"
    fun tituloFolio(folio: String) = "Folio $folio"
    /** Mockup 2d: bajo el monto de «Método de pago» al cobrar un folio. */
    fun folioDelCobro(folio: String, nombre: String?, pagadoConSaldo: java.math.BigDecimal? = null, yaPago: java.math.BigDecimal? = null) =
        "Folio $folio" + (nombre?.trim()?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "") + abonoDelCobro(pagadoConSaldo, yaPago)

    /**
     * Parte 2 (2e·3, Codex r5 F2): lo ya pagado, para que la cajera no lo vuelva a cobrar. El número es el del SERVIDOR ([yaPago]); «con saldo»
     * sólo si esta pantalla lo acaba de cobrar con saldo y es todo el abono. Sin el número del SERVIDOR, lo cobrado con saldo aquí.
     */
    private fun abonoDelCobro(pagadoConSaldo: java.math.BigDecimal?, yaPago: java.math.BigDecimal?): String {
        val saldo = pagadoConSaldo?.takeIf { it.signum() > 0 }
        val abono = yaPago?.takeIf { it.signum() > 0 }
        return when {
            saldo != null && (abono == null || abono.compareTo(saldo) == 0) -> " · ya pagó ${CurrencyFormatter.format(saldo)} con saldo"
            abono != null && saldo != null -> " · ya pagó ${CurrencyFormatter.format(abono)} (${CurrencyFormatter.format(saldo)} con saldo)"
            abono != null -> " · ya pagó ${CurrencyFormatter.format(abono)}"
            else -> ""
        }
    }
    const val BUSCAR = "Folio o nombre"
    const val POR_PAGAR = "Por pagar"
    const val POR_ENTREGAR = "Por entregar"
    const val VACIO = "No hay pedidos por pagar"
    /** Renglón de un guardado cuyo producto ya no tiene nombre (se quitó del menú). */
    const val PRODUCTO_NO_DISPONIBLE = "Producto ya no disponible"
    const val VACIO_AYUDA = "Cuando alguien pida por el QR, aparece aquí con su folio y su nombre."
    const val NADA_POR_ENTREGAR = "Nada por entregar."
    fun resultados(n: Int) = if (n == 1) "1 resultado" else "$n resultados"
    fun sinResultados(texto: String) = "No encontramos «$texto»"
    /** Rumbo A (Codex r3 #1): una búsqueda sin resultados nunca invita a «venta normal» (la lista pudo quedarse vieja o el folio
     *  acaba de convertirse); esa invitación sólo sale de lo que el SERVIDOR contesta del folio. Igual en ANDROID. */
    const val SIN_RESULTADOS_AYUDA = "Revisa que esté bien escrito. Si ya se pagó, búscalo en «Por entregar»."
    const val PUEDE_HABER_MAS = "Puede haber más: toca «Cargar más» para seguir buscando."
    const val SIN_CONEXION_TITULO = "Pedidos por pagar · Sin conexión:"
    /** D661 · W1: sin red no se ven los pagados en línea; cobrarlos en caja haría un segundo cobro cuando otra caja los abra. */
    /** Codex r2 #3: nunca «cóbralo como venta normal» sin red: la lista pudo quedarse vieja y el pedido ya estar saldado. */
    const val SIN_CONEXION_CUERPO = "los pedidos nuevos no se ven. Si ya pagó en línea, no lo cobres: ábrelo cuando vuelva la conexión."
    /** Sin ninguna lista: no se sabe qué pedidos hay (uno pudo pagarse o pasar a caja): nunca se invita a cobrarlo como venta normal. */
    const val SIN_CONEXION_SIN_LISTA = "los pedidos no se ven hasta que vuelva la conexión."
    const val ENTREGA_SIN_RED = "«Listo» y «Entregado» vuelven con la conexión"
    const val PREPARAR_SIN_RED = "«Preparar ya» vuelve con la conexión"
    const val FOLIO_SIN_RED = "Sin conexión: este folio se cobra cuando vuelva la conexión."
    const val SIN_ACTUALIZAR = "Sin actualizar: la lista puede no estar al día."
    const val LEYENDO = "Leyendo folios…"
    const val NO_SE_PUDO_CARGAR = "No se pudo cargar."
    const val NO_SE_PUDIERON_CARGAR_MAS = "No se pudieron cargar más."
    const val REINTENTAR = "Reintentar"
    const val CARGAR_MAS = "Cargar más"
    const val LISTO = "Listo"
    const val ENTREGADO = "Entregado"
    fun productos(n: Int) = if (n == 1) "1 producto" else "$n productos"
    fun venceEn(minutos: Long) = "Vence en $minutos min"
    fun venceALas(hora: String) = "Vence a las $hora"
    fun vencioALas(hora: String) = "Venció a las $hora"
    fun pagado(cuando: String) = "Pagado $cuando"
    fun pidioALas(hora: String) = "Pidió a las $hora"
    fun faltaDe(falta: String, total: String) = "Falta $falta de $total"
    fun yaPago(monto: String) = "Ya pagó $monto"
    const val NOTA = "Nota:"
    const val TOTAL = "Total"
    fun cobrar(monto: String) = "Cobrar $monto"
    const val CANCELAR_FOLIO = "Cancelar folio"
    fun cancelarTitulo(folio: String) = "¿Cancelar el folio $folio?"
    fun cancelarCuerpo(nombre: String?) =
        (nombre?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it lo verá" } ?: "Lo verá") +
            " cancelado en su celular. Úsalo para un pedido falso o si ya no lo quiere."
    const val NO = "No"
    const val SI_CANCELAR = "Sí, cancelar"
    const val ENTENDIDO = "Entendido"
    fun entregadoA(folio: String, nombre: String?) = conNombre(folio, "entregado a", "entregado", nombre)
    fun listoPara(folio: String, nombre: String?) = conNombre(folio, "listo para", "listo", nombre)
    fun cancelado(folio: String) = "Folio $folio cancelado"
    private fun conNombre(folio: String, con: String, sin: String, nombre: String?) =
        nombre?.trim()?.takeIf { it.isNotEmpty() }?.let { "$folio $con $it" } ?: "$folio $sin"

    // Diálogos (2c·4, 2c·5 y los fallos de las acciones).
    val VENCIDO = AvisoDeFolio("Este pedido ya venció", "Cóbralo como venta normal en «Cobrar».")
    fun yaPagado(hora: String?) = AvisoDeFolio(
        "Este folio ya se pagó",
        "Lo cobró otra caja${hora?.let { " a las $it" }.orEmpty()}. Ya está en «Por entregar».",
        boton = "Ver en «Por entregar»",
        irAPorEntregar = true,
    )
    /**
     * hz:a5bfc2b4:D1: uno para la salida de su clase que otra caja ya cobró: espera su hora en «Por entregar», con los que salen
     * solos. Sin [cuando] = se pagó, pero no se pudo leer a qué hora sale.
     */
    fun yaPagadoDeSalida(hora: String?, cuando: String?) = AvisoDeFolio(
        "Este folio ya se pagó",
        "Lo cobró otra caja${hora?.let { " a las $it" }.orEmpty()}.${cuando?.let { " Sale sola $it." }.orEmpty()}",
        boton = "Ver en «Por entregar»",
        irAPorEntregar = true,
    )
    val YA_NO_ESTA = AvisoDeFolio(
        "Este folio ya no está por pagar",
        // Codex r3 #1: «ya se entregó» = ya se pagó; sin saber cuál de las dos, nunca se invita a cobrarlo otra vez.
        "Venció, se canceló o ya se entregó: revísalo en «Por entregar» antes de volver a cobrar.",
    )
    fun noSePudoRevisar(sinRed: Boolean) =
        AvisoDeFolio("No se pudo revisar el folio", if (sinRed) FOLIO_SIN_RED else "Inténtalo de nuevo.")
    val CON_COBRO = AvisoDeFolio(
        "No se puede cancelar",
        "Este folio ya tiene un cobro, o uno en curso en la terminal. Si ya se cobró, primero se reembolsa.",
    )
    /** R78: este aparato ya lo cobró y el registro sigue en su cola; el SERVIDOR aún lo ve «por pagar». */
    val COBRO_SUBIENDOSE = AvisoDeFolio("Hay un cobro de este folio subiéndose", "Espera a que suba.", especifico = true)
    /** R83: este aparato lo cobró, el SERVIDOR rechazó el registro para siempre y nadie lo ha revisado (dinero en la caja). */
    val COBRO_SIN_REGISTRAR = AvisoDeFolio(
        "Este folio tiene un cobro sin registrar en esta terminal",
        // Inicio › «Caja» › «Cerrar caja»: con ventas sin revisar no cierra; enseña «La caja espera a las ventas guardadas».
        "Pídele a un gerente que lo revise en «Caja» › «Cerrar caja» antes de volver a cobrarlo.",
        especifico = true,
    )
    /** R83: esta terminal está cobrando o registrando una tarjeta (la tarjeta no tiene fila en la cola hasta que su registro falla). */
    val COBRO_EN_CURSO = AvisoDeFolio("Hay un cobro en curso en esta terminal", "Espera a que termine.", especifico = true)
    /** R89: la libreta tiene un cobro con tarjeta de esta cuenta aprobado y sin registrar (p. ej. el registro falló tras salir del éxito).
     *  R91: en el aparato no hay un camino para que un gerente lo «revise», así que el aviso no manda a nadie. */
    val COBRO_CON_TARJETA_SIN_REGISTRAR = AvisoDeFolio(
        "La tarjeta de este folio ya se aprobó",
        "La terminal lo está registrando. No lo cobres otra vez.",
        especifico = true,
    )
    // Parte 2 (P2): saldo o tarjeta de regalo.
    const val SALDO_O_TARJETA = "Saldo o tarjeta de regalo"
    const val NECESITA_CONEXION = "Necesita conexión"
    const val COMPROBANDO_SALDO = "Comprobando el cobro con saldo…"
    val SALDO_COMPROBANDO = AvisoDeFolio(COMPROBANDO_SALDO, "Espera a que termine.", especifico = true)
    val SALDO_SIN_CONFIRMAR = AvisoDeFolio(
        "No pudimos confirmar el cobro con saldo",
        "Revisa la conexión. No cobres este folio otra vez: al tocar «Cobrar» se vuelve a comprobar.",
        especifico = true,
    )
    fun saldoNoSalio(texto: String) = AvisoDeFolio("No se cobró con saldo", texto, especifico = true)
    fun pagadoConSaldo(folio: String) = AvisoDeFolio(
        "Pagado con saldo",
        "El folio $folio ya está pagado. Está en «Por entregar».",
        boton = "Ver en «Por entregar»",
        irAPorEntregar = true,
    )
    /** hz:a5bfc2b4:D1: como [yaPagadoDeSalida], cuando lo pagó un cobro con saldo que se recuperó. */
    fun pagadoConSaldoDeSalida(folio: String, cuando: String?) = AvisoDeFolio(
        "Pagado con saldo",
        "El folio $folio ya está pagado.${cuando?.let { " Sale sola $it." }.orEmpty()}",
        boton = "Ver en «Por entregar»",
        irAPorEntregar = true,
    )
    fun saldoConfirmado(falta: String) = AvisoDeFolio("Cobro con saldo confirmado", "Faltan $falta. Toca «Cobrar» para cobrar lo que falta.", especifico = true)
    /** S14: la línea de la cuenta de la clienta (como el MCP: «Con cuenta: Ana L. · Premio −$45.00»). */
    fun conCuenta(nombre: String) = "Con cuenta: $nombre"
    fun beneficio(nombre: String, monto: java.math.BigDecimal) = "$nombre −${CurrencyFormatter.format(monto)}"
    fun yMas(n: Int) = "y $n más"
    /** Full-testing H2: sin red, el folio con un cobro con saldo sin confirmar dice lo mismo que el diálogo, nunca «cóbralo como venta normal». */
    const val SALDO_EN_DUDA_SIN_RED = "Hay un cobro con saldo sin confirmar. No cobres este folio otra vez: se comprueba al volver la conexión."
    /** Full-testing H2: la marca de la lista. */
    const val SALDO_SIN_CONFIRMAR_MARCA = "Cobro con saldo sin confirmar"
    /** D12: el almacén cifrado de los cobros con saldo no se dejó leer (no se sabe si el folio tiene un cobro en duda). */
    val SALDO_ILEGIBLE = AvisoDeFolio(
        com.jaac.avoqado_tpv.features.giftcards.data.TextosDeSaldo.ILEGIBLE_TITULO,
        com.jaac.avoqado_tpv.features.giftcards.data.TextosDeSaldo.ILEGIBLE,
        especifico = true,
    )
    const val SALDO_ILEGIBLE_MARCA = "Cobro con saldo sin revisar"
    /** D12 r4: «Cancelar folio» se revisa otra vez justo antes de mandar (el diálogo pudo abrirse antes de la duda). */
    val SALDO_NO_CANCELA = AvisoDeFolio(
        "No se canceló el folio",
        "Este folio puede tener un cobro con saldo sin confirmar. Revisa en el panel si ya está pagado antes de cancelarlo.",
    )
    /** D12: sin red, un folio de una terminal cuyo almacén de saldo no se lee. */
    const val SALDO_ILEGIBLE_SIN_RED = "No se pudo revisar si este folio tiene un cobro con saldo sin confirmar. No lo cobres aquí: " +
        "revisa en el panel si ya está pagado."
    /** Full-testing H5 (mockup 2e·3): arriba del monto, cuando ya hubo un abono. */
    const val FALTA = "Falta"
    val YA_CAMBIO = AvisoDeFolio("Este folio ya cambió", "Otra caja, el panel o el cliente lo cambió. La lista se está actualizando.")
    val SIN_PAGAR = AvisoDeFolio("Este folio no está pagado", "Cóbralo antes de entregarlo.")

    // D661: pagados con tarjeta en línea en «No, entran solos». Abrir = cobrar (lo cobra el SERVIDOR). Los mismos textos del POS.
    const val SECCION_PAGADOS_EN_LINEA = "Pagados en línea · ábrelo para cobrar"
    const val PAGADO_EN_LINEA_AYUDA = "Pagó con tarjeta en línea: se cobra al abrirlo y sale su comanda."
    const val ABRIR_Y_COBRAR = "Abrir y cobrar"
    const val ABRIENDO = "Abriendo…"
    /** Abrir es cobrar una tarjeta: necesita conexión. Se dice en el botón, antes de tocarlo. */
    const val ABRIR_NECESITA_CONEXION = "Abrir y cobrar necesita conexión"
    const val COBRANDO_EN_OTRA_CAJA = "Cobrándose en otra caja…"
    const val PAGADOS_EN_LINEA_SIN_PERMISO = "Pide a quien pueda atender pedidos que lo abra."
    /** Dónde quedó tras abrirlo (aquí u otra caja ya lo había abierto). */
    fun abiertoEnPorEntregar(folio: String) = "El pedido $folio ya está en «Por entregar»."
    /** Otra caja ya lo abrió y ya se cerró (entregado, «No lo recogió» o devuelto). */
    fun pedidoYaCerrado(folio: String) = "El pedido $folio ya está cerrado: no hay nada que abrir."
    const val YA_NO_DISPONIBLE = "Ese pedido ya no está disponible"
    /** Sin red al abrir: no se sabe si llegó; el SERVIDOR nunca lo cobra dos veces. */
    const val ABRIR_SIN_CONEXION = "Sin conexión: no se pudo confirmar. Al volver la conexión la lista dice dónde quedó; nunca se cobra dos veces."
    const val CONFIRMANDO_EL_PAGO = "Confirmando el pago con el banco. Espera unos segundos."
    fun yaAbierto(folio: String) = AvisoDeFolio(
        "Este pedido ya se abrió",
        abiertoEnPorEntregar(folio),
        boton = "Ver en «Por entregar»",
        irAPorEntregar = true,
    )
    fun yaCerrado(folio: String) = AvisoDeFolio("Este pedido ya se cerró", pedidoYaCerrado(folio))
    val YA_NO_DISPONIBLE_AVISO = AvisoDeFolio(YA_NO_DISPONIBLE, "Se liberó sin cobrarse o venció. No se cobró nada.")
    fun noSeAbrio(texto: String) = AvisoDeFolio("No se abrió el pedido", texto)
    /** Un 5xx no dice si se cobró: la relectura lo dice y el SERVIDOR nunca lo cobra dos veces. */
    val ABRIR_SIN_CONFIRMAR = AvisoDeFolio(
        "No se pudo confirmar",
        "La lista se está actualizando y dirá dónde quedó el pedido; nunca se cobra dos veces.",
    )
    /** Ruling 19 / 68: la banda de la app y la línea del recuadro mientras suena. */
    const val PAGADO_EN_LINEA_POR_ABRIR = "Pedido pagado en línea · ábrelo para cobrar"
    fun avisoDePagadosEnLinea(n: Int) = if (n > 1) "$PAGADO_EN_LINEA_POR_ABRIR ($n por abrir)" else PAGADO_EN_LINEA_POR_ABRIR
    fun pagadosEnLinea(n: Int) = if (n == 1) "1 pagado en línea" else "$n pagados en línea"
    const val VER = "Ver"
    /** Ruling 67: sin turno abierto (o sin entrada registrada), el recuadro y la banda dicen por dónde se entra. */
    fun abreTuTurno(n: Int) = if (n > 1) "Abre la caja para abrir los $n pedidos pagados" else "Abre la caja para abrir el pedido pagado"
    fun registraTuEntrada(n: Int) =
        if (n > 1) "Registra tu entrada para abrir los $n pedidos pagados" else "Registra tu entrada para abrir el pedido pagado"
    /** Ruling 69 · hz:a5bfc2b4:D1: las comandas que no salieron ([EstadoDeFolios.comandasSinSalir]). */
    fun comandaNoSalio(folio: String) = "La comanda del pedido $folio no salió en esta terminal: avísale a cocina"
    /** Dice cuáles, para avisarle a cocina; con más de seis, las primeras cinco y cuántas más. */
    fun comandasNoSalieron(folios: List<String>): String {
        val (nombrados, ultimo) = if (folios.size > 6) folios.take(5) to "${folios.size - 5} más" else folios.dropLast(1) to folios.last()
        return "Las comandas de los pedidos ${nombrados.joinToString()} y $ultimo no salieron en esta terminal: avísale a cocina"
    }
    /** Ruling 70: el pedido abierto ya no vino en la lista: se relee antes de volver a ofrecer «Listo» o «Entregado». */
    const val ACTUALIZANDO = "Actualizando…"

    // «Se prepara al llegar» (pedir sin caja prendida): la tabla «Textos fijos», igual que en ANDROID. iOS los copia igual.
    fun seccionAlLlegar(n: Int) = "Se prepara al llegar · $n"
    const val NOTA_AL_LLEGAR = "Los pidieron antes de que abrieras caja. No van a cocina hasta que el cliente llegue y los cobres."
    /** hz:be9ff982:D1: con alguno ya pagado en línea a la vista: a ésos no se les cobra. */
    const val NOTA_AL_LLEGAR_CON_PAGADOS = "Los pidieron antes de que abrieras caja. No van a cocina hasta que el cliente llegue."
    const val PAGADO = "Pagado"
    const val CONFIRMANDO_PAGO_EN_LINEA = "Confirmando el pago"
    /** El aviso al tocar «Ya llegó» (la marca del renglón se queda corta). */
    const val CONFIRMANDO_PAGO_ESPERA = "Confirmando el pago: espera unos segundos y vuelve a tocar «Ya llegó». No lo cobres."
    const val AVISANDO = "Avisando…"
    const val YA_ESTA_PAGADO = "Ya está pagado: entrégalo"
    const val VENCIO_PAGADO = "Venció: el dueño lo devuelve o lo marca entregado desde el panel. No lo cobres."
    const val YA_LLEGO_SIN_CONEXION = "Sin conexión: «Ya llegó» necesita internet"
    const val LLEGADA_DE_PAGADO_SIN_CONFIRMAR = "No se pudo confirmar si ya llegó: vuelve a tocar «Ya llegó» o búscalo en «Por entregar»"
    fun noSeComoQuedoPagado(folio: String) = "No sé cómo quedó el pedido $folio: no lo cobres y revisa con el gerente"
    fun motivoYaLlegoPagado(folio: String) = "Ya llegó el pedido $folio"
    /** hz:a5bfc2b4:D1: los que son para la salida de su clase. */
    const val NOTA_DE_SALIDA = "Los pidieron para cuando termine su clase: cóbralos cuando pasen y salen solos a su hora."
    /** hz:a5bfc2b4:D1: el aviso de Android mientras la terminal saca las comandas de una salida (`ServicioDeSalida`). */
    const val TITULO_AVISO_DE_SALIDA = "Pedidos de la salida"
    const val AVISO_DE_SALIDA = "Al pendiente de sus comandas."
    /** hz:a5bfc2b4:D1: pagado y esperando su hora; el SERVIDOR lo manda a preparar solo. [cuando] null = la hora no se pudo leer. */
    fun saleSola(cuando: String?) = "Pagado · sale sola ${cuando ?: "a su hora"}"
    /** hz:a5bfc2b4:D1: el grupo de abajo de «Por entregar»: ya pagados que esperan la hora de su salida. Igual en ANDROID. */
    const val SALEN_SOLOS = "Salen solos a su hora"
    const val PREPARAR_YA = "Preparar ya"
    const val SI_PREPARAR = "Sí, preparar"
    fun prepararTitulo(folio: String) = "¿Preparar $folio ya?"
    /** [salida]: «de hoy, 09:00», «de mañana, 09:00» o «del 24 dic, 09:00» ([diaDeLaSalida]). */
    fun prepararCuerpo(salida: String) = "Es para la salida $salida. Si lo mandas ahora, sale su comanda en este momento."
    fun sePrepara(folio: String) = "$folio se está preparando"
    const val REEMBOLSADO_NO_SE_PREPARA = "Reembolsado: este pedido ya no se prepara."
    /**
     * Sin poder leer la lista y ya pasada su hora ([yaEsSuHoraSinRed]). No da por hecho que falte: otra caja en línea pudo sacar su comanda.
     * El porqué («Sin conexión» o «Sin actualizar») lo dice la franja de la lista. Igual en ANDROID y WINDOWS.
     */
    const val ES_SU_HORA_SIN_RED = "Ya es su hora. Si su comanda no ha salido en otra caja, prepáralo: aquí puede salir después."
    const val YA_LLEGO = "Ya llegó"
    const val VENCIO = "Venció"
    const val CANCELADO = "Cancelado"
    /** Sin red y sin ninguna lista (la app arrancó sin red): la sección no se puede ver. */
    const val SIN_CONEXION_NO_SE_PUEDE_VER = "Sin conexión: no se puede ver"
    /** El renglón de abajo del recuadro del Inicio. */
    fun alLlegar(n: Int) = if (n == 1) "1 se prepara al llegar" else "$n se preparan al llegar"
    const val CANCELAR_PEDIDO = "Cancelar pedido"
    const val NO_CANCELAR = "No cancelar"
    fun cancelarGuardadoPregunta(folio: String, nombre: String?) =
        nombre?.trim()?.takeIf { it.isNotEmpty() }?.let { "¿Cancelar el pedido $folio de $it? No se le cobra nada." }
            ?: "¿Cancelar el pedido $folio? No se le cobra nada."
    fun nadaPorCobrar(folio: String) = "Folio $folio: no hay nada por cobrar"
    const val YA_QUEDO_PAGADO = "Ya quedó pagado: entrégalo"
    const val YA_SE_ENTREGO = "Este pedido ya se entregó"
    const val SE_CANCELO = "Este pedido se canceló"
    const val VENCIO_COBRALO = "Este pedido venció: cóbralo como venta nueva"
    fun yaNoHay(productos: List<String>) = "Ya no hay ${productos.joinToString(", ")}: cóbralo como venta nueva"
    const val UNO_YA_NO_DISPONIBLE = "Uno de los productos ya no está disponible"
    const val NO_SE_PUEDE_CONVERTIR = "No se puede pasar a cuenta: cóbralo como venta nueva"
    fun noSeComoQuedo(folio: String) = "No sé cómo quedó el pedido $folio: revisa con el gerente antes de cobrar"
    fun cambioDeTotal(ahora: String, antes: String, razon: String) = "Cambió desde la noche: ahora $ahora (era $antes; $razon). ¿Cobrar $ahora?"
    fun fichaInactiva(ahora: String) = "Su cuenta de cliente ya no está activa: ahora $ahora sin sus puntos. ¿Cobrar $ahora?"
    /** Por qué cambió el total, por cada `quitar` del SERVIDOR (lo que no se conoce se omite). */
    val RAZONES_DE_CAMBIO = mapOf(
        "PUNTOS" to "sus puntos ya se usaron en otra compra",
        "PREMIO" to "su premio ya se usó",
        "CUPON" to "su cupón ya no aplica",
    )
    const val CAMBIO_UN_PRECIO = "cambió un precio"
    const val NO_COBRAR = "No cobrar"
    const val YA_NO_ESTA_EN_LA_LISTA = "Este pedido ya no está en la lista"
    /** Rumbo A (founder, 5-dic): igual en ANDROID. La pestaña de folios de la terminal se llama «Por pagar» ([POR_PAGAR]). */
    const val NO_SE_PUDO_CONFIRMAR_LLEGADA = "No se pudo confirmar si ya llegó: vuelve a tocar «Ya llegó» o búscalo en «Por pagar»"
    /**
     * Un 403 de permiso del SERVIDOR: el siguiente toque ([toca]) pide el PIN de un gerente aunque el aparato crea que sí puede. Con el PIN
     * apagado en el negocio ([conPin] falso) no se promete.
     */
    private fun sinPermiso(que: String, toca: String, conPin: Boolean) = if (conPin) "$que: $toca otra vez y un gerente pone su PIN" else que
    fun sinPermisoYaLlego(conPin: Boolean) = sinPermiso("Tu puesto ya no puede recibir pedidos en línea", "toca «Ya llegó»", conPin)
    fun sinPermisoCancelarGuardado(conPin: Boolean) = sinPermiso("Tu puesto ya no puede cancelar pedidos", "toca «Cancelar pedido»", conPin)
    fun sinPermisoAccion(conPin: Boolean) = sinPermiso("Tu puesto ya no tiene este permiso", "tócalo", conPin)
    // Permisos 4d-2 (hz:a3cf9914:D28): el PIN de un gerente en «Listo», «Entregado», «Cancelar folio», «Cancelar pedido» y «Ya llegó».
    const val PIN_SIN_RED = "Necesitas conexión para pedir autorización"
    const val PIN_YA_NO_SIRVE = "La autorización ya no sirve. Pide el PIN otra vez."
    /** «Ya llegó» con el PIN de un gerente, sin `payments:create` propio: la cuenta nace y no se abre el cobro. */
    const val LO_COBRA_QUIEN_PUEDE = "Ya está en Por pagar: lo cobra quien tenga permiso de cobrar"
    /** La respuesta de «Listo», «Entregado» o «Cancelar folio» se perdió: se relee el pedido (nada se reenvía solo). */
    const val ACTUALIZANDO_PEDIDO = "No se pudo confirmar. Actualizando pedido…"
    const val ESTADO_SIN_CONFIRMAR = "Sin conexión. Estado sin confirmar."
    fun folioQuedo(folio: String, como: String) = "El folio $folio quedó $como"
    fun motivoCancelarPedido(folio: String) = "Cancelar el pedido $folio"
    fun yaLlegoACaja(folio: String) = "Este pedido ya llegó a caja como folio $folio: búscalo en la lista"
    fun motivoYaLlego(folio: String, hasta: String, sin: List<String>) =
        "Ya llegó el pedido $folio · hasta $hasta" + if (sin.isEmpty()) "" else " · sin ${sin.joinToString(" / ")}"
    /** Lo que se quita en «Ya llegó» (`quitar` del SERVIDOR), como lo lee el gerente en el diálogo del PIN. */
    val BENEFICIO_QUE_SE_QUITA = mapOf("CUPON" to "cupón", "PREMIO" to "premio", "PUNTOS" to "puntos")
    const val CLIENTA_YA_CANCELO = "El cliente ya lo había cancelado"
    fun yaLlegoComoFolio(folio: String) = "Este pedido ya llegó a caja como folio $folio. Pide a un gerente que lo revise."
    const val GUARDADO_YA_VENCIO = "Este pedido ya venció"
    /** Cancelar contestó algo que esta versión no conoce: no se dice que se canceló. */
    const val NO_SE_PUDO_CANCELAR = "No se pudo cancelar el pedido"
    /** Cancelar sin respuesta: pudo cancelarse; la relectura lo dice. */
    const val NO_SE_PUDO_CONFIRMAR_CANCELACION = "No se pudo confirmar si se canceló"
    /** «Ya llegó» con ese folio ya cobrándose aquí: la cuenta ya existe y espera en «Por pagar». */
    fun folioYaEnPorPagar(folio: String) = "El folio $folio ya está en «Por pagar»: cóbralo desde ahí"
    /** Un rechazo del SERVIDOR: nunca su texto crudo ni «cóbralo como venta nueva» (la cuenta pudo nacer). */
    fun noSePudoAbrir(folio: String) = "No se pudo abrir el pedido $folio: intenta de nuevo"
    /**
     * «Ya llegó» que no sabe cómo quedó (sin respuesta, la relectura de su cuenta no contestó a tiempo, o algo falló antes de abrir el
     * cobro): con «Entendido», como todos. La terminal no recuerda nada: el SERVIDOR contesta dónde quedó al volver a tocar «Ya llegó».
     */
    fun noSePudoConfirmarLlegada(folio: String) = AvisoDeFolio(tituloFolio(folio), NO_SE_PUDO_CONFIRMAR_LLEGADA)
}

/**
 * Un diálogo con un solo botón. [irAPorEntregar]: al cerrarlo se vuelve a la lista, sin búsqueda, para ver «Por entregar». El de uno ya pagado
 * en línea trae además «Entendido» y deja la búsqueda en su folio (ver [PorPagarViewModel.cerrarAviso]).
 */
data class AvisoDeFolio(
    val titulo: String,
    val cuerpo: String,
    val boton: String = TextosPorPagar.ENTENDIDO,
    val irAPorEntregar: Boolean = false,
    /** Dice exactamente dónde quedó la cuenta (ya pagada, dinero sin registrar, otro cobro abierto): si lo da el cobro de un «Ya llegó»,
     *  se queda; uno que no lo dice (reintentar, venció, ya no está) cede a «No se pudo confirmar si ya llegó…». */
    val especifico: Boolean = irAPorEntregar,
)

/** El diálogo «Cambió desde la noche»: el guardado y lo que contestó el SERVIDOR. Nunca se cobra sin que la caja lo confirme. */
data class CambioPendiente(val guardado: Guardado, val cambio: ResultadoYaLlego.CambioDeTotal)

/**
 * Lo que necesita la pantalla de cobro de siempre para cobrar un folio (llaves de `AppNavigation`): lo que falta (nunca el total),
 * la cuenta, el folio y [folio], que el cobro usa al confirmarse (P4). Siempre pago completo: Nexgo no cobra en partes.
 */
data class AperturaDeCobro(
    val initialAmount: String,
    val orderId: String,
    val orderNumber: String,
    val splitType: String = SplitType.FULLPAYMENT.value,
    val folio: ComandaDeFolio,
) : java.io.Serializable

data class PorPagarUi(
    val folios: EstadoDeFolios = EstadoDeFolios(),
    val busqueda: String = "",
    /** La búsqueda tiene 3 caracteres o más: la lista es de resultados. */
    val buscando: Boolean = false,
    /** Lo que se pinta: filtrado por la búsqueda y sin lo que esta caja acaba de sacar. */
    val porPagar: List<Folio> = emptyList(),
    val porEntregar: List<Folio> = emptyList(),
    val numeroPorPagar: Int = 0,
    val numeroPorEntregar: Int = 0,
    /** hz:a5bfc2b4:D1: los que esperan su hora («Salen solos a su hora · N»); [numeroPorEntregar] no los cuenta. */
    val numeroEnEspera: Int = 0,
    /**
     * `orders:update`: «Abrir y cobrar» un pagado en línea. Permisos 4d-2: «Listo», «Entregado», «Cancelar folio», «Cancelar pedido» y
     * «Ya llegó» se ven sin el permiso y, al tocarlos, un gerente pone su PIN.
     */
    val puedeEntregar: Boolean = false,
    /** El folio abierto (su versión más nueva de la lista, o la que se abrió si ya no está). */
    val seleccionado: Folio? = null,
    /** Folios con una acción en curso (releer, cancelar, Listo, Entregado): un segundo toque no hace nada. */
    val ocupados: Set<String> = emptySet(),
    val aviso: AvisoDeFolio? = null,
    /** hz:be9ff982:D1: [aviso] es de uno ya pagado en línea: llega cuando el SERVIDOR contesta y sólo se cierra con sus botones. */
    val avisoDePagado: Boolean = false,
    val toast: String? = null,
    /** Parte 2: `giftCards:redeem`, «Saldo o tarjeta de regalo». */
    val puedeUsarSaldo: Boolean = false,
    /** Folios cuyo cobro con saldo guardado en el aparato se está comprobando con el SERVIDOR. */
    val comprobandoSaldo: Set<String> = emptySet(),
    /** Folios con un cobro con saldo que no se pudo confirmar: no se cobran ni se cancelan hasta comprobarlo. */
    val saldoSinConfirmar: Set<String> = emptySet(),
    /** D12: el almacén cifrado de los cobros con saldo no se dejó leer: CUALQUIER folio puede tener un cobro en duda. */
    val saldoIlegible: Boolean = false,
    /** D661: los pagados en línea por abrir (sin los que esta caja acaba de abrir). */
    val tarjetasPorAbrir: List<TarjetaPorAbrir> = emptyList(),
    /** D661 (R2-6): el SERVIDOR dijo «confirmando el pago»: esperan una lectura buena posterior antes de volver a ofrecerse. */
    val cobrandoEnOtraCaja: Set<String> = emptySet(),
    /** D661 (Ruling 70): el pedido abierto no vino en la última lista buena: se relee y, mientras, sin «Listo» ni «Entregado». */
    val seleccionadoActualizando: Boolean = false,
    /** «Se prepara al llegar»: los guardados a la vista. Con búsqueda (3+), lo cargado que coincide más lo que halló el SERVIDOR. */
    val alLlegar: List<Guardado> = emptyList(),
    /** El conteo del SERVIDOR (para «Se prepara al llegar · N»). */
    val numeroAlLlegar: Int = 0,
    /** Con búsqueda: cuántos guardados coinciden en el SERVIDOR (no sólo los cargados). */
    val coincidenciasAlLlegar: Int? = null,
    /** Hay otra página de guardados (de la búsqueda, si la hay): «Cargar más». */
    val hayMasAlLlegar: Boolean = false,
    /** La sección se pinta (lista o conteo), aunque `showTile` sea falso. */
    val seccionAlLlegar: Boolean = false,
    /** Sin red y sin ninguna lista: «Sin conexión: no se puede ver». */
    val alLlegarSinLista: Boolean = false,
    val cambioDeTotal: CambioPendiente? = null,
    /** El guardado cuyo «Ya llegó» está saliendo: sólo su tarjeta dice «Abriendo…» (los demás botones van en gris, [LLAVE_YA_LLEGO]). */
    val yaLlegoDe: String? = null,
) {
    /** D12: el folio no se cobra ni se cancela aquí: tiene un cobro con saldo sin confirmar, o no se sabe porque el almacén no se lee. */
    fun saldoEnDuda(orderId: String): Boolean = orderId in saldoSinConfirmar || saldoIlegible

    /** hz:a5bfc2b4:D1: [porEntregar] en sus dos grupos: los que ya toca entregar, en el orden de siempre, y los que esperan, por su hora. */
    val yaTocaEntregar: List<Folio> get() = porEntregar.filterNot { it.esperaSuHora }
    val salenSolos: List<Folio> get() = porEntregar.filter { it.esperaSuHora }.sortedBy { it.salida?.run { sale ?: hora } }
}

/**
 * «Pedidos por pagar» (P3): la lista viene del vigía (P1); aquí se busca, se abre un folio, se relee antes de cobrar y se
 * cancela, se marca «Listo» o «Entregado». Sin red no se cobra ni se toca un folio: la lista sólo se lee.
 */
@HiltViewModel
class PorPagarViewModel @Inject constructor(
    private val vigia: VigiaDeFolios,
    private val folios: FoliosRepository,
    private val permisos: PermissionsRepository,
    private val storage: SecureStorage,
    // R78/R83: los cobros de ESTE aparato que el SERVIDOR todavía no tiene (en cola, o rechazados sin revisar).
    private val cola: PendingPaymentDao,
    // R83: la tarjeta que esta terminal está cobrando o registrando ahora (todavía sin fila en la cola).
    private val cobroEnCurso: com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder,
    // R89: la libreta de cobros con tarjeta (PAX y Nexgo): lo aprobado que el SERVIDOR todavía no registra.
    private val libreta: com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger,
    // Parte 2 (P2): el cobro con saldo guardado en el aparato, y lo que se hace cuando un folio queda pagado.
    private val saldo: com.jaac.avoqado_tpv.features.giftcards.data.CobroConSaldoRepository,
    private val despuesDeCobrar: com.jaac.avoqado_tpv.features.onlineorders.data.DespuesDeCobrarFolio,
    // Permisos 4d-2: el PIN de un gerente (el diálogo lo pinta `AppNavigation` para toda la app).
    private val autorizacionDeGerente: AutorizacionDeGerente,
) : ViewModel() {

    private data class Local(
        val busqueda: String = "",
        /** El folio (orderId) por el que «Ver en «Por entregar»» puso [busqueda]; null si la tecleó ella. */
        val verDe: String? = null,
        val puedeEntregar: Boolean = false,
        val seleccionado: Folio? = null,
        val ocupados: Set<String> = emptySet(),
        /** Lo que esta caja canceló, marcó «Listo» o «Entregado» (orderId →), escondido mientras el SERVIDOR lo traiga igual (R94). */
        val quitados: Map<String, Quitado> = emptyMap(),
        /**
         * hz:a5bfc2b4:D1: lo que esta caja adelantó con «Preparar ya» y el SERVIDOR ya confirmó: se ve y se cuenta como suelto aunque la lista
         * todavía lo traiga esperando (una lectura de antes, o la última si se fue la red).
         */
        val adelantados: Set<String> = emptySet(),
        val aviso: AvisoDeFolio? = null,
        /**
         * hz:be9ff982:D1: lo que contestó el «Ya llegó» de cada uno ya pagado en línea (orderId →), hasta que se cierra. Llega cuando llega:
         * sale uno por uno y sólo con la lista a la vista ([avisoDePagado]), nunca encima del folio de otra persona.
         */
        val avisosDePagados: Map<String, AvisoDeFolio> = emptyMap(),
        val toast: String? = null,
        val puedeUsarSaldo: Boolean = false,
        val comprobandoSaldo: Set<String> = emptySet(),
        val saldoSinConfirmar: Set<String> = emptySet(),
        val saldoIlegible: Boolean = false,
        /** D661: pagados en línea que esta caja ya abrió: no se ofrecen otra vez mientras el SERVIDOR los siga trayendo por abrir. */
        val abiertosAqui: Set<String> = emptySet(),
        /** D661 (R2-6): «confirmando el pago» (409) → `actualizadoEnMs` de la lista que se veía; espera una lectura buena POSTERIOR. */
        val confirmando: Map<String, Long?> = emptyMap(),
        /** D661 (Ruling 70): lo que contestó la relectura del pedido abierto que la lista dejó de traer, y de qué lista salió. */
        val releido: Releido? = null,
        /** D661 (Ruling 70): la relectura en vuelo (orderId y la lista que la pidió): una por lista. */
        val releyendo: Pair<String, Long?>? = null,
        /**
         * Permisos 4d-2: lo que el SERVIDOR negó con un 403 de permiso aunque el rol del aparato diga otra cosa. El botón sigue a la vista y
         * el siguiente toque pide el PIN de un gerente (`forzar`); se olvida al verse otra vez la pantalla.
         */
        val negados: Set<String> = emptySet(),
        val cambioDeTotal: CambioPendiente? = null,
        val yaLlegoDe: String? = null,
        /** Lo que halló el SERVIDOR con la búsqueda, junto con SU `q` (nunca se enseña el de otra `q`). */
        val coincidencias: BusquedaAlLlegar? = null,
    ) {
        val avisoDePagado get() = avisosDePagados.entries.firstOrNull()?.takeIf { aviso == null && seleccionado == null }

        /** [orderId] salió de la lista: si «Ver en «Por entregar»» la dejó en él, vuelve completa (quedaba en «No encontramos…»). */
        fun alSalir(orderId: String?) = if (orderId != null && orderId == verDe) copy(busqueda = "", verDe = null) else this
    }

    private data class BusquedaAlLlegar(val q: String, val guardados: List<Guardado>, val siguiente: String?, val coincidencias: Int?)

    private data class Releido(val deLaLista: Long?, val folio: Folio)

    /**
     * R92 M2 / R94 / R96 / R97: un folio que esta caja sacó, con la [seccion], el [estado] y lo que faltaba ([faltaCentavos]) ANTES
     * de mandar la acción. [marca] = `actualizadoEnMs` de la lista que se veía al confirmarse (su conteo todavía lo cuenta).
     */
    private data class Quitado(val marca: Long?, val seccion: SeccionDeFolios, val estado: String, val faltaCentavos: Long)

    private val local = MutableStateFlow(Local())

    /**
     * Parte 2 (Codex r1 #4): lo cobrado con saldo de cada folio en esta pantalla (centavos), venga de «Saldo o tarjeta de regalo» o de una
     * comprobación que lo recuperó. El cobro de lo que falta lo dice bajo el monto («ya pagó $X con saldo»).
     */
    private val pagadoConSaldo = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Permisos 4d-2: lo que se manda con la acción; [token] null = sin autorización (la persona tiene el permiso). */
    private class Envio(val token: String?)

    private data class Pin(val persona: String?, val token: String)

    /**
     * Permisos 4d-2: el PIN de gerente de cada llave (folio o guardado + acción), sólo en memoria (nunca en disco) y sólo de quien lo
     * pidió. Se olvida con toda respuesta definitiva; con la respuesta perdida (sin red o 5xx) se queda, y el siguiente toque de la MISMA
     * persona lo reusa sin pedir otro PIN (el SERVIDOR no lo gasta dos veces).
     */
    private val pines = java.util.concurrent.ConcurrentHashMap<String, Pin>()

    /**
     * Codex código r1 #4 y r2 #3: el «Cobrar $90.00» CON el PIN de un gerente que salió sin respuesta, por guardado y de quien lo
     * confirmó. El siguiente «Ya llegó» de ESA persona vuelve a abrir ESE diálogo (lo que la caja ve es lo que se manda) y, al confirmarlo,
     * su PIN sigue guardado. «No cobrar» o cualquier respuesta definitiva lo olvidan. Sin PIN no se recuerda: el SERVIDOR vuelve a cotizar.
     */
    private data class TotalConfirmado(val persona: String?, val cambio: ResultadoYaLlego.CambioDeTotal)
    private val totalesConfirmados = java.util.concurrent.ConcurrentHashMap<String, TotalConfirmado>()

    /**
     * Permisos 4d-2: ¿hace falta el PIN de un gerente para [llave]? Un PIN en memoria de la misma persona se manda aunque ya tenga el
     * permiso (Codex r3, R1 #7). Si le falta el primero de [requeridos] (o el SERVIDOR se lo negó, [Local.negados]: se pregunta con
     * `forzar`), se pide el PIN atado a la llave; uno sirve para los dos permisos de «Ya llegó». null = no se manda nada: canceló, se
     * negó o no hay red (estos dos se avisan).
     */
    private suspend fun autorizar(
        venueId: String, llave: String, requeridos: List<String>, motivo: String, folio: String, di: (AvisoDeFolio) -> Unit = { avisar(it) },
    ): Envio? {
        val persona = storage.getStaffId()
        // Cambió quien usa la caja: los PIN de la anterior no le sirven.
        if (pines.values.any { it.persona != persona }) pines.clear()
        if (totalesConfirmados.values.any { it.persona != persona }) totalesConfirmados.clear()
        pines[llave]?.let { return Envio(it.token) }
        val negados = local.value.negados
        val falta = requeridos.firstOrNull { it in negados } ?: requeridos.firstOrNull { !permisos.hasPermission(it) } ?: return Envio(null)
        val titulo = TextosPorPagar.tituloFolio(folio)
        if (vigia.estado.value.sinConexion) {
            di(AvisoDeFolio(titulo, TextosPorPagar.PIN_SIN_RED))
            return null
        }
        return when (val a = autorizacionDeGerente.paraPermiso(venueId, falta, falta, motivo, operationKey = llave, forzar = falta in negados)) {
            Autorizacion.NoHaceFalta -> Envio(null)
            is Autorizacion.ConPin -> Envio(a.token).also { pines[llave] = Pin(persona, a.token) }
            Autorizacion.Cancelada -> null
            is Autorizacion.Negada -> {
                di(AvisoDeFolio(titulo, a.texto))
                null
            }
        }
    }

    /** R97: el número de esta pantalla en el vigía; al limpiarse sólo suelta lo suyo. */
    private val lista = vigia.abrirLista()

    val ui: StateFlow<PorPagarUi> = combine(vigia.estado, local, ::componer)
        .stateIn(viewModelScope, SharingStarted.Eagerly, componer(vigia.estado.value, local.value))

    /** La hora que ve la cajera es la del negocio. */
    val zona: ZoneId get() = VenueTimeZone.get(storage)

    /** La hora del SERVIDOR según la última lectura (el reloj del aparato puede estar corrido). */
    private fun ahoraDelServidor(): Instant = Instant.ofEpochMilli(System.currentTimeMillis() + vigia.estado.value.desfaseDelServidorMs)

    /**
     * Full-testing H2: los folios con un cobro con saldo guardado en el aparato se ven «sin confirmar» desde que se abre la lista, también
     * sin red y sin haberlos abierto (la app pudo morir con la solicitud guardada).
     */
    private fun leerSaldosPendientes() {
        // D12 r3: el lector nunca lanza; null = el almacén no se deja leer y CUALQUIER folio puede tener un cobro en duda.
        val pendientes = saldo.pendientes()?.map { it.orderId }
        local.update {
            if (pendientes == null) it.copy(saldoIlegible = true)
            else it.copy(saldoIlegible = false, saldoSinConfirmar = it.saldoSinConfirmar + pendientes)
        }
    }

    /** La última lectura buena vista (para repetir la búsqueda de guardados con cada lectura nueva). Antes de `init`: el collect la usa. */
    private var ultimaLectura: Long? = null

    /**
     * Codex r2 #8: el saldo liquidó la cuenta pero sus renglones no se pudieron leer: su comanda sale con la primera lectura buena que trae
     * el folio con renglones (una vez). ponytail: en memoria de esta pantalla; si se cierra antes de esa lectura (segundos: se pide ya),
     * cocina se queda sin papel. Pasar al almacén del cobro con saldo si llega a pasar.
     */
    private val comandasPendientes = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    init {
        leerSaldosPendientes()
        // R94: un folio que ya no viene en ninguna lista se olvida (el SERVIDOR ya confirmó lo que se hizo con él).
        viewModelScope.launch {
            vigia.estado.collect { e ->
                val vivos = (e.porPagar + e.porEntregar).mapTo(HashSet()) { it.orderId }
                val porAbrir = e.tarjetasPorAbrir.mapTo(HashSet()) { it.orderId }
                // R2-6: sólo una lectura BUENA que salió después del «confirmando» dice dónde quedó el pedido (sin red o tras un 4xx, no).
                val lecturaBuena = !e.sinConexion && !e.desactualizado
                local.update { l ->
                    l.alSalir(l.verDe?.takeIf { it !in vivos }).copy(
                        quitados = if (l.quitados.keys.all { it in vivos }) l.quitados else l.quitados.filterKeys { it in vivos },
                        adelantados = if (l.adelantados.all { it in vivos }) l.adelantados else l.adelantados.filterTo(HashSet()) { it in vivos },
                        // D661: lo abierto aquí se olvida cuando el SERVIDOR ya no lo trae por abrir.
                        abiertosAqui = if (l.abiertosAqui.all { it in porAbrir }) l.abiertosAqui else l.abiertosAqui.filterTo(HashSet()) { it in porAbrir },
                        confirmando = if (lecturaBuena) l.confirmando.filterValues { it == e.actualizadoEnMs } else l.confirmando,
                    )
                }
                // Ruling 70: el pedido abierto ya no vino en esta lista buena (devuelto, cerrado u otra caja lo sacó): se relee para ver cómo
                // quedó. Mientras, el detalle no ofrece «Listo» ni «Entregado» (ver `componer`).
                val l = local.value
                val abierto = l.seleccionado?.orderId
                if (abierto != null && lecturaBuena && pideRelectura(e, l, abierto)) releerAbierto(abierto, e.actualizadoEnMs)
                if (lecturaBuena && comandasPendientes.isNotEmpty()) {
                    (e.porPagar + e.porEntregar).forEach { f ->
                        if (f.productos.isNotEmpty() && comandasPendientes.remove(f.orderId)) {
                            despuesDeCobrar.alConfirmarse(ComandaDeFolio(f.orderId, f.folio, f.nombre, f.nota, f.productos, esDeSalida = f.esDeSalida))
                        }
                    }
                }
                // Con una búsqueda de guardados en el SERVIDOR, cada lectura buena nueva la vuelve a pedir (lo convertido sale).
                if (lecturaBuena && e.actualizadoEnMs != ultimaLectura) {
                    ultimaLectura = e.actualizadoEnMs
                    if (l.coincidencias != null) buscarAlLlegar(l.busqueda)
                }
            }
        }
        leerPermisos()
    }

    /** Los permisos del rol (al abrir y cada vez que la pantalla vuelve a verse); lo que el SERVIDOR negó se vuelve a intentar sin PIN. */
    private fun leerPermisos() {
        viewModelScope.launch {
            val entregar = permisos.hasPermission(PERMISO_ENTREGAR)
            // Parte 2: el mismo permiso exacto que el SERVIDOR pide para cobrar con saldo.
            val usarSaldo = permisos.hasPermission("giftCards:redeem")
            local.update { it.copy(puedeEntregar = entregar, puedeUsarSaldo = usarSaldo, negados = emptySet()) }
        }
    }

    /**
     * Cada vez que la pantalla vuelve a verse (también al regresar de un cobro): el vigía pregunta ya. Así un folio recién
     * cobrado aquí no sigue enseñando «Cobrar» hasta la siguiente vuelta.
     */
    fun pantallaVisible() {
        vigia.sondearYa()
        leerPermisos()
        leerSaldosPendientes()
        // Rumbo A: nada de «Ya llegó» se repone al volver (no hay «Revisar» ni memoria): la tarjeta, si sigue viva, dice «Ya llegó».
        // Parte 2: si se volvió del saldo con el cobro en duda, el folio abierto lo comprueba otra vez.
        local.value.seleccionado?.let { revisarSaldo(it) }
    }

    fun buscar(texto: String) {
        local.update { it.copy(busqueda = texto, verDe = null) }
        buscarAlLlegar(texto)
    }

    /** Parte 2 (P2): un folio con un cobro con saldo guardado en el aparato lo comprueba ANTES de dejar cobrarlo. */
    fun abrir(folio: Folio) {
        local.update { it.copy(seleccionado = folio) }
        revisarSaldo(folio)
    }
    fun cerrarFolio() = local.update { it.copy(seleccionado = null) }
    fun toastMostrado() = local.update { it.copy(toast = null) }
    fun reintentar() = vigia.sondearYa()

    /** Volvió de un cobro que terminó: a la lista, y que el vigía pregunte ya (el folio deja de estar por pagar). */
    fun cobroTerminado() {
        cerrarFolio()
        vigia.sondearYa()
    }

    /** [ver]: su botón principal; falso = el «Entendido» que el de un pagado trae junto a «Ver en «Por entregar»»: la lista se queda como está. */
    fun cerrarAviso(ver: Boolean = true) = local.update {
        val pagado = it.avisoDePagado
        when {
            // La lista queda en ese folio (puede ir varias pantallas abajo); si la última lectura todavía no lo trae, completa.
            pagado != null -> {
                val queda = it.copy(avisosDePagados = it.avisosDePagados - pagado.key)
                if (!ver || !pagado.value.irAPorEntregar) return@update queda
                val folio = vigia.estado.value.porEntregar.firstOrNull { f -> f.orderId == pagado.key }
                queda.copy(busqueda = folio?.folio.orEmpty(), verDe = folio?.orderId)
            }
            it.aviso?.irAPorEntregar == true -> it.copy(aviso = null, seleccionado = null, busqueda = "")
            else -> it.copy(aviso = null)
        }
    }

    fun cargarMas(seccion: SeccionDeFolios) {
        viewModelScope.launch { vigia.cargarMas(seccion) }
    }

    /** R92 M3: la lista se cierra: el vigía deja de releer las páginas extra (la página 1 sigue para el recuadro). */
    override fun onCleared() {
        vigia.soltarExtras(lista)
        super.onCleared()
    }

    /**
     * Relee el folio en el SERVIDOR antes de abrir el cobro (diseño §5): sólo si sigue por pagar devuelve la apertura, con lo
     * que falta AHORA, y llama [abrir] con ella. Vencido, ya pagado, cancelado o sin respuesta: deja su aviso y devuelve null
     * (no empieza ningún cobro). El folio sigue ocupado («Cobrar» en espera) hasta que [abrir] termina (el lector listo).
     */
    suspend fun cobrar(folio: Folio, abrir: suspend (AperturaDeCobro) -> Unit = {}): AperturaDeCobro? = cobrarFolio(folio, { abrir(it); true })

    /**
     * Parte 2 (mockup 2e·3): el saldo no alcanzó. Abre el cobro de siempre del folio abierto por lo que falta AHORA (se relee, como
     * «Cobrar»), con «ya pagó $X con saldo» bajo el monto.
     */
    suspend fun cobrarResto(pagadoConSaldoCents: Long, abrir: suspend (AperturaDeCobro) -> Unit = {}): AperturaDeCobro? {
        val folio = ui.value.seleccionado ?: return null
        sumarPagadoConSaldo(folio.orderId, pagadoConSaldoCents)
        return cobrarFolio(folio, { abrir(it); true })
    }

    // MARK: «Se prepara al llegar»: «Ya llegó», cambio de total, cancelar y búsqueda en el SERVIDOR
    // Rumbo A (founder, 5-dic): el SERVIDOR es la única verdad del guardado. «Ya llegó» es idempotente por `guardadoId` (si ya lo convirtió,
    // contesta `YA_LLEGO` con su folio y su estado), así que la terminal no recuerda nada: ni «Revisar», ni el total confirmado.

    /**
     * «Ya llegó» (nunca se encola: sin red el botón está en gris). Va SIEMPRE sin cuerpo. Si la cuenta ya existe, se cobra como «Cobrar»
     * de hoy, en el mismo orden, y [abrir] es el mismo de «Cobrar». La llave [LLAVE_YA_LLEGO] deja el botón en «Abriendo…» hasta que
     * [abrir] regresa (lector listo) o sale un aviso. El POST usa el tope de 25 s del cliente HTTP; sólo la relectura lleva
     * [TOPE_RELECTURA_MS]. Uno ya pagado en línea va por [yaLlegoPagado] y nunca abre el cobro.
     */
    suspend fun yaLlego(g: Guardado, abrir: suspend (AperturaDeCobro) -> Boolean = { true }): AperturaDeCobro? {
        if (g.orderId != null) {
            yaLlegoPagado(g, g.orderId)
            return null
        }
        val id = g.guardadoId ?: return null
        totalesConfirmados[id]?.takeIf { it.persona == storage.getStaffId() }?.let { c ->
            local.update { it.copy(cambioDeTotal = CambioPendiente(g, c.cambio)) }
            return null
        }
        return mandarYaLlego(g, abrir)
    }

    /**
     * «Cobrar $90.00»: el MISMO «Ya llegó» con el total que vio la caja (el texto `ahora` tal cual) y lo que se quita. [mostrado] es lo
     * que enseñaba el diálogo: si ya no es el pendiente (otro guardado u otra cotización), no se confirma nada. Lo confirmado no se
     * recuerda: si la respuesta se pierde, el siguiente «Ya llegó» va sin cuerpo y, si el SERVIDOR vuelve a cotizar, sale otra vez el
     * diálogo (nunca se cobra sin confirmar).
     */
    suspend fun cobrarConElTotalNuevo(mostrado: CambioPendiente, abrir: suspend (AperturaDeCobro) -> Boolean = { true }): AperturaDeCobro? {
        val pendiente = local.value.cambioDeTotal?.takeIf { it == mostrado } ?: return null
        // Permisos 4d-2: sin el permiso ya no se cierra: el «Ya llegó» con el total nuevo pide el PIN atado a ESE total.
        if (!puedeMandarYaLlego()) return null
        return mandarYaLlego(pendiente.guardado, abrir, cambio = pendiente.cambio)
    }

    fun noCobrarElTotalNuevo() = local.update { l ->
        l.cambioDeTotal?.guardado?.guardadoId?.let { totalesConfirmados.remove(it) }
        l.copy(cambioDeTotal = null)
    }

    private fun puedeMandarYaLlego() = !vigia.estado.value.sinConexion && LLAVE_YA_LLEGO !in local.value.ocupados

    /**
     * Un solo «Ya llegó» de un GUARDADO en vuelo por pantalla ([LLAVE_YA_LLEGO], del toque hasta que el cobro se abre o sale un aviso):
     * mientras, los demás «Ya llegó», «Cancelar pedido», el «Cobrar $X» del cambio de total y el «Cobrar» manual de TODO folio van en gris
     * (el sondeo puede traer la cuenta nueva antes que la respuesta). El de uno ya pagado en línea ([yaLlegoPagado]) no apaga a nadie más.
     * Sin cuerpo, salvo el «Cobrar $X» del diálogo ([totalAceptado] y [quitar]).
     * [llaveTomada]: «Cancelar pedido» ya la tiene y se la pasa.
     */
    private suspend fun mandarYaLlego(
        g: Guardado,
        abrir: suspend (AperturaDeCobro) -> Boolean,
        llaveTomada: Boolean = false,
        /** El total que confirmó la caja en el diálogo («Cobrar $90.00»); sin él, «Ya llegó» va sin cuerpo. */
        cambio: ResultadoYaLlego.CambioDeTotal? = null,
    ): AperturaDeCobro? {
        // hz:be9ff982:D1: uno ya pagado en línea no tiene guardado: este camino, el único que puede abrir el cobro, no lo alcanza.
        val id = g.guardadoId ?: return null
        val totalAceptado = cambio?.ahora
        val quitar = cambio?.quitar
        val venueId = storage.getVenueId()?.takeIf { it.isNotBlank() }
        if (!llaveTomada && (venueId == null || !puedeMandarYaLlego() || llaveDeGuardado(g.clave) in local.value.ocupados ||
                !ocupar(LLAVE_YA_LLEGO))
        ) return null
        local.update { it.copy(yaLlegoDe = g.clave) }
        try {
            if (venueId == null) return null
            if (storage.sucursalSuspendida()) return avisar(sucursalSuspendida(g.folio))
            // Permisos 4d-2: sin `orders:update` o `payments:create`, el PIN de un gerente atado a ESTE guardado, total y beneficios.
            val llave = LlavesDeAutorizacion.deYaLlego(id, totalAceptado, quitar)
            val envio = autorizar(venueId, llave, PERMISOS_YA_LLEGO, motivoDeYaLlego(g, totalAceptado, quitar), g.folio) ?: return null
            // Ya sale la petición: el diálogo de cambio de total que había ya no aplica (si vuelve a cambiar, vuelve).
            local.update { l -> l.copy(cambioDeTotal = l.cambioDeTotal?.takeIf { c -> c.guardado.guardadoId != id }) }
            val r = folios.yaLlego(venueId, id, totalAceptado, quitar, envio.token)
            // Sin respuesta, el PIN se queda para el siguiente toque; cualquier otra respuesta es definitiva y lo olvida.
            if (r != ResultadoYaLlego.SinRespuesta) pines.remove(llave)
            // Sólo con el PIN de un gerente (sin PIN, el siguiente «Ya llegó» va sin cuerpo y vuelve a enseñar el total, como siempre).
            if (r == ResultadoYaLlego.SinRespuesta && cambio != null && envio.token != null) {
                totalesConfirmados[id] = TotalConfirmado(storage.getStaffId(), cambio)
            } else if (r != ResultadoYaLlego.SinRespuesta) {
                totalesConfirmados.remove(id)
            }
            return when (r) {
                ResultadoYaLlego.SinRespuesta -> avisarLlegadaSinConfirmar(g.folio)
                is ResultadoYaLlego.Cobrar -> cobrarLaCuenta(g, r, abrir)
                is ResultadoYaLlego.CambioDeTotal -> {
                    local.update { it.copy(cambioDeTotal = CambioPendiente(g, r)) }
                    null
                }
                else -> {
                    if (r is ResultadoYaLlego.SinPermiso) local.update { it.copy(negados = it.negados + PERMISOS_YA_LLEGO) }
                    avisar(avisoDeYaLlego(r, g.folio, ahoraDelServidor(), zona))
                }
            }
        } finally {
            local.update { it.copy(ocupados = it.ocupados - LLAVE_YA_LLEGO, yaLlegoDe = null) }
            // Pase lo que pase: la página 1 y, si hay búsqueda, otra vez el SERVIDOR (un guardado hallado sólo así no se queda vivo).
            vigia.sondearYa()
            buscarAlLlegar(local.value.busqueda)
        }
    }

    /**
     * hz:be9ff982:D1: «Ya llegó» de uno que la clienta ya pagó en línea. Sólo con internet (no se encola) y pide sólo `orders:update`. Aquí no
     * nace nada por cobrar: ocupa sólo SU renglón y no regresa ninguna apertura. Corre en el ViewModel, como [abrirYCobrar]: abrir el cobro de
     * otro folio quita la pantalla, y desde ella esta petición se cortaría sin aviso.
     */
    private fun yaLlegoPagado(g: Guardado, orderId: String) {
        val di: (AvisoDeFolio) -> Unit = { a -> local.update { it.copy(avisosDePagados = it.avisosDePagados + (orderId to a)) } }
        if (vigia.estado.value.sinConexion) {
            di(AvisoDeFolio(TextosPorPagar.tituloFolio(g.folio), TextosPorPagar.YA_LLEGO_SIN_CONEXION))
            return
        }
        val venueId = storage.getVenueId()?.takeIf { it.isNotBlank() } ?: return
        // El «Ya llegó» de un guardado va solo en la pantalla: éste lo espera.
        if (LLAVE_YA_LLEGO in local.value.ocupados || !ocupar(orderId)) return
        viewModelScope.launch {
            try {
                val llave = LlavesDeAutorizacion.deFolio(AccionDeFolio.YA_LLEGO, orderId)
                val motivo = TextosPorPagar.motivoYaLlegoPagado(g.folio)
                val envio = autorizar(venueId, llave, listOf(PERMISO_ENTREGAR), motivo, g.folio, di) ?: return@launch
                // Ruling 69, como «Preparar ya»: ANTES de mandarlo (la respuesta se puede perder). Si su papel no sale aquí, se avisa.
                vigia.abiertoAqui(orderId, g.folio)
                val r = folios.yaLlegoPagado(venueId, orderId, envio.token)
                if (r is ResultadoYaLlego.Entregar) vigia.quedoRegistrada(orderId)
                // Sin respuesta o con el banco sin contestar (el SERVIDOR no lo gastó), el PIN se queda para el siguiente toque; cualquier otra
                // respuesta es definitiva y lo olvida.
                if (r != ResultadoYaLlego.SinRespuesta && r != ResultadoYaLlego.ConfirmandoPago) pines.remove(llave)
                if (r is ResultadoYaLlego.SinPermiso) local.update { it.copy(negados = it.negados + PERMISO_ENTREGAR) }
                di(avisoDeYaLlegoPagado(r, g.folio))
            } finally {
                local.update { it.copy(ocupados = it.ocupados - orderId) }
                vigia.sondearYa()
                buscarAlLlegar(local.value.busqueda)
            }
        }
    }

    /** La cuenta ya existe: «Cobrar» de hoy con un folio mínimo (la relectura trae el de verdad), con tope sólo en la relectura. */
    private suspend fun cobrarLaCuenta(g: Guardado, r: ResultadoYaLlego.Cobrar, abrir: suspend (AperturaDeCobro) -> Boolean): AperturaDeCobro? {
        // Cualquier falla antes de abrir el cobro: «No se pudo confirmar si ya llegó…» (nunca «cóbralo como venta normal»). Se arma al
        // fallar: si en la espera le quitaron el permiso, se dice eso.
        val sinConfirmar = { avisoSinConfirmar(r.folio) }
        if (vigia.estado.value.sinConexion) return avisar(sinConfirmar())
        // La llave de la cuenta desde que se conoce: el «Cobrar» manual del mismo folio queda en gris hasta que esto termine. Si ya la
        // tiene un «Cobrar» de «Por pagar» en curso, ése la cobra.
        if (!ocupar(r.orderId)) {
            return avisar(AvisoDeFolio(TextosPorPagar.tituloFolio(r.folio), TextosPorPagar.folioYaEnPorPagar(r.folio), especifico = true))
        }
        val cuenta = Folio(
            orderId = r.orderId, onlineOrderId = null, folio = r.folio, estado = "", nombre = g.nombre, telefono = null, nota = null,
            creadoEn = null, venceEn = null, total = java.math.BigDecimal.ZERO, falta = java.math.BigDecimal.ZERO, estadoDePago = null,
            necesitaImprimir = false, productos = emptyList(), esDeSalida = g.salida != null,
        )
        return cobrarFolio(cuenta, abrir, siFalla = sinConfirmar, llaveTomada = true, puedeCobrar = r.puedeCobrar)
    }

    /** Toda salida de «Ya llegó» que no sabe cómo quedó (tocar «Ya llegó» otra vez es seguro: con el PIN, el mismo). */
    private fun avisoSinConfirmar(folio: String): AvisoDeFolio = TextosPorPagar.noSePudoConfirmarLlegada(folio)

    private fun avisarLlegadaSinConfirmar(folio: String): AperturaDeCobro? = avisar(avisoSinConfirmar(folio))

    /** «Cancelar pedido» (sin dinero: el guardado no tiene cuenta). Sólo el SERVIDOR sabe si la clienta ya había llegado. */
    fun cancelarGuardado(g: Guardado, abrir: suspend (AperturaDeCobro) -> Boolean = { true }) {
        // hz:be9ff982:D1: uno ya pagado en línea no se cancela en caja: lo devuelve el dueño desde el panel.
        val id = g.guardadoId ?: return
        if (vigia.estado.value.sinConexion) return
        val venueId = storage.getVenueId()?.takeIf { it.isNotBlank() } ?: return
        // Su propia llave (Codex r2, regresión 2): un cancelar en curso no frena el «Cobrar» de otros folios. Mientras sale un «Ya llegó»,
        // no se cancela nada.
        if (LLAVE_YA_LLEGO in local.value.ocupados) return
        val llave = llaveDeGuardado(g.clave)
        if (!ocupar(llave)) return
        viewModelScope.launch {
            // Permisos 4d-2: sin `orders:cancel-unpaid`, el PIN de un gerente atado a ESTE guardado.
            val llaveDelPin = LlavesDeAutorizacion.deGuardado(id)
            var conPin = false
            val r = try {
                val envio = autorizar(venueId, llaveDelPin, listOf(PERMISO_CANCELAR), TextosPorPagar.motivoCancelarPedido(g.folio), g.folio)
                    ?: return@launch
                conPin = envio.token != null
                folios.cancelarGuardado(venueId, id, envio.token)
            } finally {
                local.update { it.copy(ocupados = it.ocupados - llave) }
            }
            // Sin respuesta, el PIN se queda para el siguiente toque; cualquier otra respuesta es definitiva y lo olvida.
            if (r != ResultadoCancelarGuardado.SIN_RESPUESTA) pines.remove(llaveDelPin)
            // Codex plan r3 (nuevo #2): con el PIN de un gerente, que ya llegó NUNCA se vuelve un cobro: se dice dónde quedó.
            if (r == ResultadoCancelarGuardado.YA_LLEGO && conPin) {
                // Codex código r1 #3: pudo cobrarse ya en otra caja: nunca «cóbralo desde ahí»; la lista dice dónde quedó.
                avisar(AvisoDeFolio(TextosPorPagar.tituloFolio(g.folio), TextosPorPagar.yaLlegoACaja(g.folio)))
                vigia.sondearYa()
                buscarAlLlegar(local.value.busqueda)
                return@launch
            }
            // Ya había llegado a caja y esta caja puede cobrar: el «Ya llegó» del MISMO guardado dice dónde quedó (sigue su fila). Si hay
            // otro «Ya llegó» saliendo, o sin red, el aviso de sin confirmar (tocar «Ya llegó» otra vez es seguro).
            if (r == ResultadoCancelarGuardado.YA_LLEGO && puedeYaLlegoSinPin()) {
                if (vigia.estado.value.sinConexion || !ocupar(LLAVE_YA_LLEGO)) {
                    avisarLlegadaSinConfirmar(g.folio)
                } else {
                    mandarYaLlego(g, abrir, llaveTomada = true)
                }
                return@launch
            }
            val texto = when (r) {
                ResultadoCancelarGuardado.CANCELADO -> null
                ResultadoCancelarGuardado.CANCELADO_POR_CLIENTA -> TextosPorPagar.CLIENTA_YA_CANCELO
                ResultadoCancelarGuardado.YA_LLEGO -> TextosPorPagar.yaLlegoComoFolio(g.folio)
                ResultadoCancelarGuardado.VENCIDO -> TextosPorPagar.GUARDADO_YA_VENCIO
                ResultadoCancelarGuardado.YA_NO_ESTA -> TextosPorPagar.YA_NO_ESTA_EN_LA_LISTA
                ResultadoCancelarGuardado.SIN_RESPUESTA -> TextosPorPagar.NO_SE_PUDO_CONFIRMAR_CANCELACION
                is ResultadoCancelarGuardado.SIN_PERMISO -> TextosPorPagar.sinPermisoCancelarGuardado(r.conPin)
                ResultadoCancelarGuardado.RECHAZO -> TextosPorPagar.NO_SE_PUDO_CANCELAR
                is ResultadoCancelarGuardado.NoSirveElPin -> r.texto.takeIf { it.isNotBlank() } ?: TextosPorPagar.PIN_YA_NO_SIRVE
            }
            local.update {
                when {
                    texto == null -> it.copy(toast = TextosPorPagar.cancelado(g.folio))
                    r is ResultadoCancelarGuardado.SIN_PERMISO ->
                        it.copy(negados = it.negados + PERMISO_CANCELAR, aviso = AvisoDeFolio(TextosPorPagar.tituloFolio(g.folio), texto))
                    else -> it.copy(aviso = AvisoDeFolio(TextosPorPagar.tituloFolio(g.folio), texto))
                }
            }
            vigia.sondearYa()
            buscarAlLlegar(local.value.busqueda)
        }
    }

    private var trabajoDeBusqueda: kotlinx.coroutines.Job? = null

    /**
     * Cada búsqueda de 3 o más letras va al SERVIDOR (`section=alLlegar&q=`), aunque algo cargado ya coincida; lo cargado que coincide
     * nunca se borra. Sin la sección a la vista o sin red no se busca. Espera [ESPERA_BUSQUEDA_MS] sin teclear (la anterior se cancela).
     */
    fun buscarAlLlegar(texto: String) {
        trabajoDeBusqueda?.cancel()
        val q = qDe(texto)
        val venueId = storage.getVenueId()?.takeIf { it.isNotBlank() }
        if (q == null || venueId == null || !hayAlLlegar(vigia.estado.value)) {
            local.update { it.copy(coincidencias = null) }
            return
        }
        // Una búsqueda distinta borra lo de la anterior al empezar (nunca se enseña lo de otra `q`).
        local.update { l -> if (l.coincidencias?.q == q) l else l.copy(coincidencias = null) }
        if (vigia.estado.value.sinConexion) return
        trabajoDeBusqueda = viewModelScope.launch {
            kotlinx.coroutines.delay(ESPERA_BUSQUEDA_MS) // como ANDROID: una petición cuando dejan de teclear
            val pagina = folios.cargarMasAlLlegar(venueId, null, q).getOrNull()
            if (pagina == null) {
                // Sin respuesta: lo hallado antes se queda, salvo lo que la lista buena ya dice que dejó la sección (cabe en la página y ya
                // no lo trae). Lo ya convertido en cuenta lo quita `componer` de toda la sección.
                val e = vigia.estado.value
                val enLaSeccion = e.alLlegar.mapTo(HashSet()) { it.clave }.takeIf { e.siguienteAlLlegar == null }
                if (enLaSeccion != null) local.update { l ->
                    val c = l.coincidencias?.takeIf { it.q == q } ?: return@update l
                    l.copy(coincidencias = c.copy(guardados = c.guardados.filter { it.clave in enLaSeccion }))
                }
                return@launch
            }
            local.update { l ->
                if (qDe(l.busqueda) != q) l
                else l.copy(coincidencias = BusquedaAlLlegar(q, pagina.alLlegar, pagina.siguienteAlLlegar, pagina.conteo.alLlegarCoincidencias))
            }
        }
    }

    /** «Cargar más» de la sección: con búsqueda, la MISMA `q` con su cursor; sin búsqueda, la página siguiente del vigía. */
    fun cargarMasAlLlegar() {
        val l = local.value
        val q = qDe(l.busqueda)
        if (q == null) {
            viewModelScope.launch { vigia.cargarMasAlLlegar() }
            return
        }
        val actual = l.coincidencias?.takeIf { it.q == q } ?: return
        val cursor = actual.siguiente ?: return
        val venueId = storage.getVenueId()?.takeIf { it.isNotBlank() } ?: return
        viewModelScope.launch {
            val pagina = folios.cargarMasAlLlegar(venueId, cursor, q).getOrNull() ?: return@launch
            local.update {
                if (it.coincidencias !== actual) it
                else it.copy(
                    coincidencias = actual.copy(
                        guardados = (actual.guardados + pagina.alLlegar).distinctBy { g -> g.clave },
                        siguiente = pagina.siguienteAlLlegar,
                        coincidencias = pagina.conteo.alLlegarCoincidencias ?: actual.coincidencias,
                    ),
                )
            }
        }
    }

    private fun sumarPagadoConSaldo(orderId: String, cents: Long) {
        if (cents > 0) pagadoConSaldo.merge(orderId, cents, Long::plus)
    }

    /**
     * [siFalla]: sólo «Ya llegó» (con su llave de la cuenta ya tomada, [llaveTomada]); se arma al fallar. La relectura lleva tope y
     * cualquier falla antes de abrir el cobro (sin red, la cuenta no aparece, «venció», no se pudo leer, el lector no abrió) deja ese
     * aviso; uno específico de ESTE cobro (ya pagada, dinero de la cuenta sin registrar, cobro con saldo) se queda. «Cobrar» de hoy no
     * cambia. El tope cubre la relectura, nunca el saldo ni la cola. [abrir] dice si la pantalla de cobro SÍ se abrió.
     */
    private suspend fun cobrarFolio(
        folio: Folio,
        abrir: suspend (AperturaDeCobro) -> Boolean,
        siFalla: (() -> AvisoDeFolio)? = null,
        /** Permisos 4d-2 (Codex código r1 #1): lo que dijo el SERVIDOR al convertir con el PIN de un gerente; null = no lo dijo. */
        puedeCobrar: Boolean? = null,
        llaveTomada: Boolean = false,
    ): AperturaDeCobro? {
        val venueId = storage.getVenueId()?.takeIf { it.isNotBlank() }
        if (!llaveTomada) {
            // Un «Ya llegó» está saliendo: su cuenta (que el sondeo ya pudo traer) la abre él; ningún «Cobrar» manual mientras.
            if (vigia.estado.value.sinConexion || venueId == null || LLAVE_YA_LLEGO in local.value.ocupados) return null
            if (!ocupar(folio.orderId)) return null
        }
        // Cada aviso de ESTE cobro (no el que esté en pantalla, que puede ser de otro folio). Con [siFalla], el que no dice dónde quedó la
        // cuenta que acaba de nacer cede al de sin confirmar.
        val di: (AvisoDeFolio) -> AperturaDeCobro? = { a -> avisar(if (siFalla == null || a.especifico) a else siFalla()) }
        try {
            if (venueId == null || vigia.estado.value.sinConexion) return siFalla?.let { avisar(it()) }
            // Parte 2: un cobro con saldo de este folio guardado en el aparato se comprueba primero (misma llave); con cualquier
            // desenlace se avisa y NO se sigue a cobrar en el mismo toque (lo que falta cambió, o no se sabe si ya se cobró).
            comprobarSaldo(folio)?.let { return di(it) }
            // R78/R83/R89: el SERVIDOR sólo sabe del cobro cuando sube; hasta entonces la relectura lo daría «por pagar» otra vez.
            dineroSinConfirmar(venueId, folio.orderId)?.let { return di(it) }
            if (storage.sucursalSuspendida()) return avisar(sucursalSuspendida(folio.folio))
            val apertura = if (siFalla == null) {
                releer(venueId, folio, pagadoConSaldo[folio.orderId], di)
            } else {
                // La relectura de «Ya llegó», con tope: sin respuesta a tiempo no se sabe dónde quedó la cuenta que acaba de nacer.
                var contesto = false
                val leida = withTimeoutOrNull(TOPE_RELECTURA_MS) { releer(venueId, folio, pagadoConSaldo[folio.orderId], di).also { contesto = true } }
                if (!contesto) return avisar(siFalla())
                leida
            }
            // Permisos 4d-2: «Ya llegó» (también con el PIN de un gerente) abre el cobro sólo a quien tiene `payments:create` propio; sin
            // él la cuenta se queda en «Por pagar» (también si se lo quitaron mientras se releía, Codex r4 #2).
            // Codex código r1 #1 y r2 #2: si el SERVIDOR (que leyó los permisos al convertir) contestó `puedeCobrar`, manda él; sin el campo
            // (SERVIDOR viejo), la lista del aparato y lo que el SERVIDOR ya negó. Sólo en este cobro: «Cobrar» directo no consulta (r2 #4).
            // Codex código r2 #1 y r3 #1-2: si el SERVIDOR (que acaba de leer los permisos de ESTA sesión) dice otra cosa que la lista
            // guardada (hasta 5 min), se baja la de hoy ANTES de seguir, para que «Forma de pago» la use. Nunca se deja sin lista: tirarla
            // dejaba a «Caja» sin ella y, con red lenta, el cobro decía «Debes abrir la caja antes de cobrar» (recorrido en la N86, 16-dic).
            // Codex código r5: con tope, para que «Abriendo…» no espere más; si no baja a tiempo o falla, sigue la guardada, la misma lista
            // vieja de cualquier folio (Parada r3, regla D8: el SERVIDOR registra igual una tarjeta aprobada y avisa al dueño).
            if (puedeCobrar != null && permisos.ultimaListaGuardada()?.contains(PERMISO_COBRAR) != puedeCobrar) {
                withTimeoutOrNull(TOPE_LISTA_DE_PERMISOS_MS) { permisos.getPermissions(forceRefresh = true) }
            }
            // Codex código r6: con «sí», el cobro abre sólo si la lista guardada también dice «Cobrar»: la guarda de «Caja» la lee al
            // vincular la caja y, vieja, diría «Debes abrir la caja». Si no, se queda en «Por pagar», como cualquier folio con esa lista.
            val cobra = puedeCobrar?.let { it && permisos.ultimaListaGuardada()?.contains(PERMISO_COBRAR) == true }
            if (apertura != null && siFalla != null && !(cobra ?: puedeCobrarSegunElAparato())) {
                return avisar(AvisoDeFolio(TextosPorPagar.tituloFolio(folio.folio), TextosPorPagar.LO_COBRA_QUIEN_PUEDE, especifico = true))
            }
            if (apertura == null || abrir(apertura)) return apertura
            siFalla?.let { avisar(it()) }
            return null
        } finally {
            local.update { it.copy(ocupados = it.ocupados - folio.orderId) }
        }
    }

    /** hz:77a30fe8:D2: con la sucursal suspendida no se EMPIEZA ningún cobro de un folio; comprobar uno que ya salió, sí. */
    private fun sucursalSuspendida(folio: String) = AvisoDeFolio(TextosPorPagar.tituloFolio(folio), PermisoDeCobrar.MOTIVO_SUSPENDIDA)

    private fun revisarSaldo(folio: Folio) {
        if (saldo.saldoDe(folio.orderId) == com.jaac.avoqado_tpv.features.giftcards.data.SaldoGuardado.Ninguno) return
        viewModelScope.launch { comprobarSaldo(folio)?.let { aviso -> local.update { it.copy(aviso = aviso) } } }
    }

    /**
     * Parte 2 (P1/P2): si el folio tiene un cobro con saldo guardado en el aparato, se le pregunta al SERVIDOR por SU llave (y, si no
     * aparece, se reenvía el MISMO cobro: [com.jaac.avoqado_tpv.features.giftcards.data.CobroConSaldoRepository.resolver]). null = no había
     * ninguno; si no, el aviso de lo que pasó. Mientras se comprueba, el folio dice «Comprobando el cobro con saldo…».
     */
    private suspend fun comprobarSaldo(folio: Folio): AvisoDeFolio? {
        if (saldo.saldoDe(folio.orderId) == com.jaac.avoqado_tpv.features.giftcards.data.SaldoGuardado.Ninguno) return null
        var libre = false
        local.update {
            libre = folio.orderId !in it.comprobandoSaldo
            if (libre) it.copy(comprobandoSaldo = it.comprobandoSaldo + folio.orderId) else it
        }
        if (!libre) return TextosPorPagar.SALDO_COMPROBANDO
        val d = try {
            saldo.resolver(folio.orderId)
        } finally {
            local.update { it.copy(comprobandoSaldo = it.comprobandoSaldo - folio.orderId) }
        }
        val enDuda = d == com.jaac.avoqado_tpv.features.giftcards.data.DesenlaceDeSaldo.Incierto
        local.update {
            it.copy(saldoSinConfirmar = if (enDuda) it.saldoSinConfirmar + folio.orderId else it.saldoSinConfirmar - folio.orderId)
        }
        return when (d) {
            null -> null
            com.jaac.avoqado_tpv.features.giftcards.data.DesenlaceDeSaldo.Incierto -> TextosPorPagar.SALDO_SIN_CONFIRMAR
            com.jaac.avoqado_tpv.features.giftcards.data.DesenlaceDeSaldo.Ilegible -> {
                local.update { it.copy(saldoIlegible = true) }
                TextosPorPagar.SALDO_ILEGIBLE
            }
            is com.jaac.avoqado_tpv.features.giftcards.data.DesenlaceDeSaldo.NoSalio -> TextosPorPagar.saldoNoSalio(d.texto)
            is com.jaac.avoqado_tpv.features.giftcards.data.DesenlaceDeSaldo.Cobrado -> {
                vigia.sondearYa()
                sumarPagadoConSaldo(folio.orderId, d.montoCents)
                if (d.restanteCents == 0L) {
                    // El saldo pagó todo (la app murió antes de confirmarlo): se acepta y sale su comanda, una vez. Desde «Ya llegó» el folio es
                    // provisional (sin renglones): se relee para que la comanda lleve lo que pidió. hz:a5bfc2b4:D1: uno de salida también se
                    // relee, para decir a qué hora sale; su papel lo saca el vigía, así que se confirma aunque no se haya podido leer.
                    val leido = if (folio.productos.isNotEmpty() && !folio.esDeSalida) null
                    else storage.getVenueId()?.takeIf { it.isNotBlank() }?.let { folios.leerPedido(it, folio.orderId).getOrNull() }
                    val completo = leido ?: folio.takeIf { it.productos.isNotEmpty() || it.esDeSalida }
                    val deSalida = folio.esDeSalida || leido?.esDeSalida == true
                    if (completo != null) {
                        despuesDeCobrar.alConfirmarse(
                            ComandaDeFolio(completo.orderId, completo.folio, completo.nombre, completo.nota, completo.productos, esDeSalida = deSalida),
                        )
                    } else {
                        // Nunca una comanda vacía: sale con la primera lectura buena que traiga sus renglones (ver `comandasPendientes`).
                        comandasPendientes.add(folio.orderId)
                        timber.log.Timber.w("🧾 [Folios] ${folio.folio}: pagado con saldo; su comanda sale con la siguiente lectura")
                    }
                    val sale = leido?.salida?.sale
                    if (deSalida && (leido == null || sale != null)) {
                        TextosPorPagar.pagadoConSaldoDeSalida(folio.folio, sale?.let { cuandoSale(it, ahoraDelServidor(), zona) })
                    } else {
                        TextosPorPagar.pagadoConSaldo(folio.folio)
                    }
                } else {
                    TextosPorPagar.saldoConfirmado(CurrencyFormatter.format(java.math.BigDecimal.valueOf(d.restanteCents, 2)))
                }
            }
        }
    }

    /**
     * R89: el ÚNICO lugar que responde «¿esta terminal tiene dinero de esta cuenta que el SERVIDOR todavía no confirma?» — si
     * sí, cobrar el folio otra vez sería cobrarle dos veces a la clienta. null = nada; si no, el aviso de la fuente que lo tiene:
     *  (b) un cobro con tarjeta en curso o registrándose en esta terminal ([PaymentStateHolder.isCharging]);
     *  (a) la cola de la terminal: rechazado sin revisar, o todavía subiendo (el mismo predicado que frena el cierre de caja);
     *  (c) la libreta (PAX y Nexgo): un cobro con tarjeta aprobado y sin registrar, aunque ya no tenga fila en la cola.
     * Falla CERRADO: si una fuente no se puede leer, tampoco se arriesga un segundo cobro.
     */
    private suspend fun dineroSinConfirmar(venueId: String, orderId: String): AvisoDeFolio? = try {
        when {
            cobroEnCurso.isCharging() -> TextosPorPagar.COBRO_EN_CURSO
            cola.hayCobroSinRegistrar(venueId, orderId) -> TextosPorPagar.COBRO_SIN_REGISTRAR
            cola.hayCobroSubiendose(venueId, orderId) -> TextosPorPagar.COBRO_SUBIENDOSE
            libreta.hayDineroEnJuegoDeLaVenta(orderId) -> TextosPorPagar.COBRO_CON_TARJETA_SIN_REGISTRAR
            else -> null
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        timber.log.Timber.e(e, "🧾 [Folios] No se pudo leer la cola de cobros de la terminal: no se abre el cobro")
        TextosPorPagar.noSePudoRevisar(sinRed = false)
    }

    fun cancelar(folio: Folio) {
        // D12 r4 (Codex r3 #2): el diálogo pudo abrirse antes de que el folio quedara en duda; se revisa otra vez justo antes de
        // mandar. Con un cobro con saldo en duda o el almacén ilegible no se cancela (el saldo pudo haberse cobrado).
        val guardado = saldo.saldoDe(folio.orderId)
        if (guardado != com.jaac.avoqado_tpv.features.giftcards.data.SaldoGuardado.Ninguno || ui.value.saldoEnDuda(folio.orderId)) {
            local.update {
                when (guardado) {
                    com.jaac.avoqado_tpv.features.giftcards.data.SaldoGuardado.Ilegible -> it.copy(saldoIlegible = true, aviso = TextosPorPagar.SALDO_NO_CANCELA)
                    is com.jaac.avoqado_tpv.features.giftcards.data.SaldoGuardado.EnDuda ->
                        it.copy(saldoSinConfirmar = it.saldoSinConfirmar + folio.orderId, aviso = TextosPorPagar.SALDO_NO_CANCELA)
                    com.jaac.avoqado_tpv.features.giftcards.data.SaldoGuardado.Ninguno -> it.copy(aviso = TextosPorPagar.SALDO_NO_CANCELA)
                }
            }
            return
        }
        accion(folio, Accion.CANCELAR)
    }
    fun listo(folio: Folio) = accion(folio, Accion.LISTO)
    fun entregado(folio: Folio) = accion(folio, Accion.ENTREGADO)

    /** hz:a5bfc2b4:D1: «Preparar ya», ya confirmado en su diálogo: adelanta uno que espera su hora. */
    fun prepararYa(folio: Folio) = accion(folio, Accion.PREPARAR)

    /**
     * D661: «Abrir y cobrar» un pedido pagado con tarjeta en línea. Abrir ES cobrar: el SERVIDOR cobra la tarjeta apartada y lo pasa a
     * «Por entregar» (nunca el lector de esta terminal). Sale SÓLO de este toque: entrar, buscar o «Cargar más» nunca abren nada. Sólo
     * el que la lista de ahora trae por abrir, con red, con `orders:update` y si nadie más lo está cobrando; nunca se encola. Pase lo
     * que pase el vigía relee: el SERVIDOR dice dónde quedó, el timbre para y la comanda sale de esa lectura (no de esta respuesta).
     */
    fun abrirYCobrar(tarjeta: TarjetaPorAbrir) {
        val venueId = storage.getVenueId()?.takeIf { it.isNotBlank() } ?: return
        val pantalla = ui.value
        // La versión de la lista de AHORA (el «cobrando» pudo cambiar desde que se pintó el botón).
        val vigente = pantalla.tarjetasPorAbrir.firstOrNull { it.orderId == tarjeta.orderId } ?: return
        if (storage.sucursalSuspendida()) return local.update { it.copy(aviso = sucursalSuspendida(vigente.folio)) }
        if (botonDeAbrir(vigente, pantalla)?.activo != true || !ocupar(vigente.orderId)) return
        viewModelScope.launch {
            // Ruling 69 (enmendado): ANTES de mandarlo. Una respuesta perdida, un 5xx o «confirmando» pueden ser una apertura real de ESTA
            // caja; el aviso sólo sale si después el SERVIDOR lista su comanda (la de un pedido que nadie abrió nunca viene).
            vigia.abiertoAqui(vigente.orderId, vigente.folio)
            val r = folios.aceptar(venueId, vigente.orderId, abrirPagadoEnLinea = true)
            // La lista que se veía al contestar: «confirmando» espera una lectura buena POSTERIOR a ésta.
            val marca = vigia.estado.value.actualizadoEnMs
            local.update { l ->
                val base = l.copy(ocupados = l.ocupados - vigente.orderId)
                r.fold(
                    onSuccess = {
                        base.copy(abiertosAqui = l.abiertosAqui + vigente.orderId, toast = TextosPorPagar.abiertoEnPorEntregar(vigente.folio))
                    },
                    onFailure = { e ->
                        if ((e as? BackendHttpException)?.errorCode == "ONLINE_ORDER_CONFIRMING_PAYMENT") {
                            base.copy(confirmando = l.confirmando + (vigente.orderId to marca), toast = TextosPorPagar.CONFIRMANDO_EL_PAGO)
                        } else {
                            base.copy(aviso = avisoDeAbrir(e, vigente))
                        }
                    },
                )
            }
            vigia.sondearYa()
        }
    }

    /** Dónde quedó el pedido según el SERVIDOR (409 `ORDER_STATE_CHANGED`), o por qué no se supo. */
    private fun avisoDeAbrir(e: Throwable, tarjeta: TarjetaPorAbrir): AvisoDeFolio = when {
        e is PedidoYaCambio -> when (e.estado) {
            "ACCEPTED", "READY" -> TextosPorPagar.yaAbierto(tarjeta.folio)
            "COMPLETED" -> TextosPorPagar.yaCerrado(tarjeta.folio)
            else -> TextosPorPagar.YA_NO_DISPONIBLE_AVISO
        }
        sinRed(e) -> AvisoDeFolio("Sin conexión", TextosPorPagar.ABRIR_SIN_CONEXION)
        // Un 4xx es una respuesta: se dice su texto. Un 5xx no dice si se cobró: el SERVIDOR nunca lo cobra dos veces y la relectura dice dónde quedó.
        e is BackendHttpException && e.statusCode in 400..499 -> TextosPorPagar.noSeAbrio(e.message)
        else -> TextosPorPagar.ABRIR_SIN_CONFIRMAR
    }

    private suspend fun releer(
        venueId: String,
        folio: Folio,
        pagadoConSaldoCents: Long? = null,
        /** Por dónde sale cada aviso (el cobro que relee lleva la cuenta del suyo). */
        di: (AvisoDeFolio) -> AperturaDeCobro? = { avisar(it) },
    ): AperturaDeCobro? {
        val primera = folios.listar(venueId, puedeCobrar = false).getOrElse { return di(TextosPorPagar.noSePudoRevisar(sinRed(it))) }
        val ahora = primera.horaDelServidor ?: ahoraDelServidor()
        val vivo = buscarEn(venueId, primera, SeccionDeFolios.POR_PAGAR, folio.orderId)
            .getOrElse { return di(TextosPorPagar.noSePudoRevisar(sinRed(it))) }
        if (vivo != null && vivo.falta.signum() > 0) {
            // Vencer es del trabajo del SERVIDOR (cada 30 s); la caja no empieza uno cuya hora ya pasó. Con abono nunca vence.
            if (!vivo.tieneAbono && vivo.venceEn?.isAfter(ahora) == false) return di(TextosPorPagar.VENCIDO)
            return AperturaDeCobro(
                initialAmount = vivo.falta.setScale(2, RoundingMode.HALF_UP).toPlainString(),
                orderId = vivo.orderId,
                orderNumber = vivo.folio,
                folio = ComandaDeFolio(
                    vivo.orderId, vivo.folio, vivo.nombre, vivo.nota, vivo.productos,
                    pagadoConSaldo = pagadoConSaldoCents?.let { java.math.BigDecimal.valueOf(it, 2) },
                    yaPago = vivo.abono.takeIf { it.signum() > 0 },
                    esDeSalida = vivo.esDeSalida,
                ),
            )
        }
        val pagado = vivo ?: buscarEn(venueId, primera, SeccionDeFolios.POR_ENTREGAR, folio.orderId)
            .getOrElse { return di(TextosPorPagar.noSePudoRevisar(sinRed(it))) }
        vigia.sondearYa()
        // hz:a5bfc2b4:D1: uno de salida que otra caja ya cobró puede estar esperando su hora: por id (o, si no se pudo leer, por la lista)
        // se sabe a qué hora sale.
        val porId = if (folio.esDeSalida || pagado?.esDeSalida == true) folios.leerPedido(venueId, folio.orderId) else null
        val leido = porId?.getOrNull() ?: pagado
        leido?.salida?.sale?.let { sale ->
            return di(TextosPorPagar.yaPagadoDeSalida(leido.pagadoEn?.let { hora(it, zona) }, cuandoSale(sale, ahora, zona)))
        }
        if (pagado != null) {
            val pagadoALas = pagado.pagadoEn?.let { hora(it, zona) }
            return di(if (porId?.isFailure == true) TextosPorPagar.yaPagadoDeSalida(pagadoALas, cuando = null) else TextosPorPagar.yaPagado(pagadoALas))
        }
        // Uno de salida que tampoco se pudo leer por id puede estar pagado y esperando su hora: no se sabe, y se dice.
        porId?.onFailure { return di(TextosPorPagar.noSePudoRevisar(sinRed(it))) }
        // Codex r4 #1: fuera de las dos listas no se sabe si venció, se canceló o se entregó (pagado): la hora guardada no basta para
        // invitar a «venta normal». VENCIDO sólo con el folio todavía en la lista del SERVIDOR y su hora pasada (arriba).
        return di(TextosPorPagar.YA_NO_ESTA)
    }

    /** [orderId] en [seccion], desde la página ya leída y siguiendo sus cursores. */
    private suspend fun buscarEn(venueId: String, primera: PaginaDeFolios, seccion: SeccionDeFolios, orderId: String): Result<Folio?> {
        var pagina = primera
        // ponytail: tope de 20 páginas (2,000 folios); más allá se da por no encontrado y no se cobra.
        repeat(MAX_PAGINAS) {
            val lista = if (seccion == SeccionDeFolios.POR_PAGAR) pagina.porPagar else pagina.porEntregar
            lista.firstOrNull { it.orderId == orderId }?.let { return Result.success(it) }
            val cursor = pagina.siguientes[seccion] ?: return Result.success(null)
            pagina = folios.cargarMas(venueId, seccion, cursor).getOrElse { return Result.failure(it) }
        }
        return Result.success(null)
    }

    /**
     * [fallo]: el título si no se hizo. Permisos 4d-2: [permiso] y [motivo] del PIN de un gerente; [quedo] es como lo dice la relectura
     * que confirma una respuesta perdida, y [yaQuedo] lo que debe traer el pedido releído para darla por hecha.
     */
    private enum class Accion(
        val fallo: String,
        val seccion: SeccionDeFolios,
        val deLaLlave: AccionDeFolio,
        val permiso: String,
        val motivo: String,
        val quedo: String,
    ) {
        CANCELAR(
            "No se pudo cancelar el folio", SeccionDeFolios.POR_PAGAR, AccionDeFolio.CANCELAR, PERMISO_CANCELAR, "Cancelar el folio", "cancelado",
        ),
        LISTO(
            "No se pudo marcar «Listo»", SeccionDeFolios.POR_ENTREGAR, AccionDeFolio.LISTO, PERMISO_ENTREGAR, "Marcar listo el folio", "listo",
        ),
        ENTREGADO(
            "No se pudo marcar «Entregado»", SeccionDeFolios.POR_ENTREGAR, AccionDeFolio.ENTREGADO, PERMISO_ENTREGAR,
            "Marcar entregado el folio", "entregado",
        ),
        /** hz:a5bfc2b4:D1: adelantar uno que espera su hora. */
        PREPARAR(
            "No se pudo mandar a preparar", SeccionDeFolios.POR_ENTREGAR, AccionDeFolio.PREPARAR, PERMISO_ENTREGAR,
            "Preparar ya el folio", "en preparación",
        ),
        ;

        fun yaQuedo(f: Folio): Boolean = when (this) {
            CANCELAR -> f.estado.startsWith("CANCELLED")
            // Codex código r1 #2: READY con marca (devolviéndose) no es «quedó listo».
            LISTO -> f.estado == ESTADO_LISTO && f.marca == null
            // Devuelto o «No lo recogió» también es COMPLETED, pero no es «entregado».
            ENTREGADO -> f.estado == ESTADO_ENTREGADO && f.marca == null
            // Por id puede llegar suelto y con su salida: lo que ya no trae es la hora de salir.
            PREPARAR -> f.estado == ESTADO_ACEPTADO && f.marca == null && f.salida?.sale == null
        }

        /** Codex código r1 #2: el folio siguió a otro estado (otra caja, el panel o una devolución): ya no hay nada que reintentar. */
        fun yaCambio(f: Folio, antes: Folio): Boolean = f.marca != null || f.estado.startsWith("CANCELLED") || when (this) {
            CANCELAR -> f.estado != antes.estado
            LISTO -> f.estado == ESTADO_ENTREGADO
            ENTREGADO -> false
            PREPARAR -> f.salida?.sale == null
        }
    }

    private fun accion(folio: Folio, accion: Accion) {
        val venueId = storage.getVenueId()?.takeIf { it.isNotBlank() } ?: return
        if (vigia.estado.value.sinConexion || !ocupar(folio.orderId)) return
        // R97: la huella es la del folio ANTES de mandar la acción (la versión más nueva de la lista ahora, o la que se tocó).
        // Nunca después de la respuesta: una vuelta que llega en medio ya lo trae cambiado (p. ej. READY) y lo escondería así.
        val antes = vigia.estado.value.let { e -> (e.porPagar + e.porEntregar).firstOrNull { it.orderId == folio.orderId } } ?: folio
        viewModelScope.launch {
            val llave = LlavesDeAutorizacion.deFolio(accion.deLaLlave, folio.orderId)
            try {
                // Permisos 4d-2: sin el permiso, el PIN de un gerente atado a ESTE folio y ESTA acción.
                val envio = autorizar(venueId, llave, listOf(accion.permiso), "${accion.motivo} ${folio.folio}", folio.folio) ?: return@launch
                val r = when (accion) {
                    Accion.CANCELAR -> folios.cancelar(venueId, folio.orderId, envio.token)
                    Accion.LISTO -> folios.listo(venueId, folio.orderId, envio.token)
                    Accion.ENTREGADO -> folios.entregado(venueId, folio.orderId, envio.token)
                    Accion.PREPARAR -> {
                        // Ruling 69, como «Abrir y cobrar»: ANTES de mandarlo (la respuesta se puede perder). Si su papel no sale aquí, se avisa.
                        vigia.abiertoAqui(folio.orderId, folio.folio)
                        folios.prepararYa(venueId, folio.orderId, envio.token)
                    }
                }
                if (r.exceptionOrNull()?.let(::respuestaPerdida) == true) {
                    confirmarConRelectura(venueId, folio, accion, llave, antes)
                    return@launch
                }
                pines.remove(llave)
                accionContestada(folio, accion, antes, r)
            } finally {
                local.update { it.copy(ocupados = it.ocupados - folio.orderId) }
                vigia.sondearYa()
            }
        }
    }

    /** La respuesta definitiva de «Listo», «Entregado», «Preparar ya» o «Cancelar folio» (la que no se perdió). */
    private fun accionContestada(folio: Folio, accion: Accion, antes: Folio, r: Result<Unit>) {
        // I1: la lista que se ve al confirmarse; mientras sea ésa, su conteo todavía cuenta el folio.
        val marca = vigia.estado.value.actualizadoEnMs
        local.update { l ->
            r.fold(
                onSuccess = {
                    val base = if (accion == Accion.PREPARAR) {
                        l.copy(adelantados = l.adelantados + folio.orderId)
                    } else {
                        // Cancelar sólo se ofrece por pagar; lo demás, por entregar.
                        l.copy(quitados = l.quitados + (folio.orderId to Quitado(marca, accion.seccion, antes.estado, antes.faltaCentavos)))
                    }
                    // Con «Listo» no sale: vuelve en la lectura siguiente.
                    base.alSalir(folio.orderId.takeIf { accion == Accion.ENTREGADO }).copy(
                        seleccionado = l.seleccionado?.takeIf { it.orderId != folio.orderId },
                        toast = when (accion) {
                            Accion.CANCELAR -> TextosPorPagar.cancelado(folio.folio)
                            Accion.LISTO -> TextosPorPagar.listoPara(folio.folio, folio.nombre)
                            Accion.ENTREGADO -> TextosPorPagar.entregadoA(folio.folio, folio.nombre)
                            Accion.PREPARAR -> TextosPorPagar.sePrepara(folio.folio)
                        },
                    )
                },
                onFailure = { e ->
                    // Permisos 4d-2: un 403 de permiso deja el botón y obliga a pedir el PIN en el siguiente toque.
                    val negado = (e as? BackendHttpException)?.let { it.statusCode == 403 && it.errorCode != AUTORIZACION_NO_SIRVE } == true
                    l.copy(aviso = avisoDeFallo(e, accion), negados = if (negado) l.negados + accion.permiso else l.negados)
                },
            )
        }
    }

    /**
     * Permisos 4d-2: la respuesta de «Listo», «Entregado», «Preparar ya» o «Cancelar folio» se perdió (sin red o 5xx): se relee el pedido.
     * Si ya quedó, se dice y se olvida el PIN; si no se sabe, el PIN se queda en memoria y el siguiente toque lo reusa. Nada se reenvía solo.
     */
    private suspend fun confirmarConRelectura(venueId: String, folio: Folio, accion: Accion, llave: String, antes: Folio) {
        val titulo = TextosPorPagar.tituloFolio(folio.folio)
        avisar(AvisoDeFolio(titulo, TextosPorPagar.ACTUALIZANDO_PEDIDO))
        val aviso = folios.leerPedido(venueId, folio.orderId).fold(
            onSuccess = { f ->
                if (accion.yaQuedo(f)) {
                    pines.remove(llave)
                    AvisoDeFolio(titulo, TextosPorPagar.folioQuedo(folio.folio, accion.quedo))
                } else if (accion.yaCambio(f, antes)) {
                    pines.remove(llave)
                    TextosPorPagar.YA_CAMBIO
                } else {
                    AvisoDeFolio(accion.fallo, "Inténtalo de nuevo.")
                }
            },
            onFailure = { AvisoDeFolio(titulo, TextosPorPagar.ESTADO_SIN_CONFIRMAR) },
        )
        avisar(aviso)
    }

    private fun respuestaPerdida(e: Throwable) = sinRed(e) || (e as? BackendHttpException)?.let { it.statusCode >= 500 } == true

    /** Ruling 70: [orderId] no viene en la lista buena [e] y nadie lo releyó (ni lo está releyendo) para ESA lista. */
    private fun pideRelectura(e: EstadoDeFolios, l: Local, orderId: String): Boolean =
        e.actualizadoEnMs != null && (e.porPagar + e.porEntregar).none { it.orderId == orderId } &&
            l.releido?.let { it.folio.orderId == orderId && it.deLaLista == e.actualizadoEnMs } != true &&
            l.releyendo != (orderId to e.actualizadoEnMs)

    private fun releerAbierto(orderId: String, deLaLista: Long?) {
        val venueId = storage.getVenueId()?.takeIf { it.isNotBlank() } ?: return
        local.update { it.copy(releyendo = orderId to deLaLista) }
        viewModelScope.launch {
            val leido = folios.leerPedido(venueId, orderId).getOrNull()
            local.update { l ->
                val base = if (l.releyendo == orderId to deLaLista) l.copy(releyendo = null) else l
                // Sin respuesta, sigue sin acciones hasta la lista siguiente (que lo vuelve a pedir).
                if (leido != null && l.seleccionado?.orderId == orderId) base.copy(releido = Releido(deLaLista, leido)) else base
            }
        }
    }

    private fun avisoDeFallo(e: Throwable, accion: Accion): AvisoDeFolio = when {
        // D661 (Ruling 36 · 71): devuelto, devolviéndose o «No lo recogió» NO es «hecho» (con marca, o con `ORDER_CLOSED_NOT_DELIVERED`
        // aunque no la traiga): se dice el texto del SERVIDOR y la relectura lo pinta.
        e is PedidoYaCambio && e.cerradoSinEntregar -> AvisoDeFolio(TextosPorPagar.YA_CAMBIO.titulo, e.message)
        // Sin marca, como siempre (también un COMPLETED: otra caja ya lo entregó).
        e is PedidoYaCambio -> TextosPorPagar.YA_CAMBIO
        // Permisos 4d-2: el PIN ya no sirve (vencido, usado o de un gerente que ya no puede): el texto del SERVIDOR.
        e is BackendHttpException && e.errorCode == AUTORIZACION_NO_SIRVE -> AvisoDeFolio(accion.fallo, e.message)
        e is BackendHttpException && e.statusCode == 403 -> AvisoDeFolio(accion.fallo, TextosPorPagar.sinPermisoAccion(e.overridable))
        else -> when ((e as? BackendHttpException)?.errorCode) {
            "ORDER_HAS_PAYMENTS" -> TextosPorPagar.CON_COBRO
            "ORDER_STATE_CHANGED" -> TextosPorPagar.YA_CAMBIO
            "PAYMENT_REQUIRED" -> TextosPorPagar.SIN_PAGAR
            else -> AvisoDeFolio(accion.fallo, "Inténtalo de nuevo.")
        }
    }

    private fun sinRed(e: Throwable) = e is IOException

    /** false si el folio ya tiene una acción en curso. */
    private fun ocupar(orderId: String): Boolean {
        var libre = false
        local.update {
            libre = orderId !in it.ocupados
            if (libre) it.copy(ocupados = it.ocupados + orderId) else it
        }
        return libre
    }

    private fun avisar(aviso: AvisoDeFolio): AperturaDeCobro? {
        local.update { it.copy(aviso = aviso) }
        return null
    }

    private fun componer(e: EstadoDeFolios, l: Local): PorPagarUi {
        // R92 M2 / R94 / R96: lo que esta caja sacó sigue escondido sólo mientras el SERVIDOR lo traiga EXACTAMENTE como estaba
        // (misma sección, mismo estado y mismo saldo): una relectura vieja no lo regresa con sus botones. Si lo trae distinto, se ve:
        // un cancelado que revive por dinero tardío llega ACCEPTED en «Por entregar», o en «Por pagar» igual pero con un abono
        // (falta menos) y hay que cobrarle el resto. Si ya no viene, se olvida (ver `init`).
        fun escondido(f: Folio, seccion: SeccionDeFolios) =
            l.quitados[f.orderId]?.let { it.seccion == seccion && it.estado == f.estado && it.faltaCentavos == f.faltaCentavos } == true
        // hz:a5bfc2b4:D1: lo adelantado aquí ya no espera, lo traiga como lo traiga la lista (es SU renglón cambiado, nunca otro: no sale doble).
        fun suelto(f: Folio) = if (f.orderId in l.adelantados) f.copy(salida = null) else f
        val pagar = e.porPagar.filterNot { escondido(it, SeccionDeFolios.POR_PAGAR) }
        val entregar = e.porEntregar.filterNot { escondido(it, SeccionDeFolios.POR_ENTREGAR) }.map(::suelto)
        // R92 I1: a la lista en que se sacó, el SERVIDOR todavía lo contaba; desde la vuelta siguiente ya viene descontado.
        fun sinDescontar(f: Folio, seccion: SeccionDeFolios) = escondido(f, seccion) && l.quitados[f.orderId]?.marca == e.actualizadoEnMs
        // hz:a5bfc2b4:D1: mientras la lista lo traiga esperando, el SERVIDOR lo contó abajo: se pasa al número de arriba (si no se sacó después).
        val adelantados = e.porEntregar.filter { it.esperaSuHora && it.orderId in l.adelantados }
        val yaTocaEntregar = e.counts.yaTocaEntregar + adelantados.count { !escondido(it, SeccionDeFolios.POR_ENTREGAR) }
        // Ruling 70: el abierto que la lista buena ya no trae se ve con lo que contestó su relectura (de ESA lista); mientras, sin acciones.
        val enLista = l.seleccionado?.let { s -> (e.porPagar + e.porEntregar).firstOrNull { it.orderId == s.orderId } }?.let(::suelto)
        val releido = l.releido?.takeIf { it.folio.orderId == l.seleccionado?.orderId }
        val actualizando = l.seleccionado != null && enLista == null && !e.sinConexion && !e.desactualizado &&
            e.actualizadoEnMs != null && releido?.deLaLista != e.actualizadoEnMs
        // «Se prepara al llegar»: lo cargado que coincide (nunca se pierde) más lo que halló el SERVIDOR con ESTA búsqueda, sin repetir.
        val q = qDe(l.busqueda)
        val delServidor = l.coincidencias?.takeIf { q != null && it.q == q }
        // Codex r2 #7: un guardado cuyo folio ya es cuenta («Por pagar»/«Por entregar») sale de TODA la sección (páginas de «Cargar más»
        // y búsqueda incluidas): nunca ofrece «Ya llegó» de algo que ya se cobra o se entrega. ponytail: por código de folio (el guardado
        // no trae `orderId`; la cuenta nace con el mismo código). hz:be9ff982:D1: uno ya pagado en línea sí lo trae, y sale por él.
        val cuentas = e.porPagar + e.porEntregar
        val sinCuentaAbajo = { g: Guardado -> cuentas.none { if (g.orderId != null) it.orderId == g.orderId else it.folio == g.folio } }
        val locales = filtrarGuardados(e.alLlegar, l.busqueda).filter(sinCuentaAbajo)
        val vistos = locales.mapTo(HashSet()) { it.clave }
        val guardados = if (delServidor == null) locales
        else locales + delServidor.guardados.filter { sinCuentaAbajo(it) && vistos.add(it.clave) }
        return PorPagarUi(
            folios = e,
            busqueda = l.busqueda,
            buscando = textoDeBusqueda(l.busqueda).length >= MIN_BUSQUEDA,
            porPagar = filtrarFolios(pagar, l.busqueda),
            porEntregar = filtrarFolios(entregar, l.busqueda),
            numeroPorPagar = numeroDeSeccion(e.counts.porPagar, e.porPagar.count { sinDescontar(it, SeccionDeFolios.POR_PAGAR) }),
            numeroPorEntregar = numeroDeSeccion(
                yaTocaEntregar, e.porEntregar.count { !it.esperaSuHora && sinDescontar(it, SeccionDeFolios.POR_ENTREGAR) },
            ),
            numeroEnEspera = numeroDeSeccion(e.counts.enEspera, adelantados.size),
            puedeEntregar = l.puedeEntregar,
            seleccionado = l.seleccionado?.let { s -> enLista ?: releido?.folio ?: s },
            ocupados = l.ocupados,
            aviso = l.aviso ?: l.avisoDePagado?.value,
            avisoDePagado = l.avisoDePagado != null,
            toast = l.toast,
            puedeUsarSaldo = l.puedeUsarSaldo,
            comprobandoSaldo = l.comprobandoSaldo,
            saldoSinConfirmar = l.saldoSinConfirmar,
            saldoIlegible = l.saldoIlegible,
            tarjetasPorAbrir = e.tarjetasPorAbrir.filterNot { it.orderId in l.abiertosAqui },
            cobrandoEnOtraCaja = l.confirmando.keys,
            seleccionadoActualizando = actualizando,
            alLlegar = guardados,
            numeroAlLlegar = e.counts.alLlegar,
            coincidenciasAlLlegar = delServidor?.coincidencias,
            hayMasAlLlegar = if (q == null) e.siguienteAlLlegar != null else delServidor?.siguiente != null,
            seccionAlLlegar = hayAlLlegar(e),
            alLlegarSinLista = e.actualizadoEnMs == null && e.sinConexion,
            cambioDeTotal = l.cambioDeTotal,
            yaLlegoDe = l.yaLlegoDe,
        )
    }

    /** «Ya llegó» sin PIN: la persona tiene `orders:update` y `payments:create` (como «Cobrar» de un folio) y el SERVIDOR no los negó. */
    private suspend fun puedeCobrarSegunElAparato() = PERMISO_COBRAR !in local.value.negados && permisos.hasPermission(PERMISO_COBRAR)

    private suspend fun puedeYaLlegoSinPin() = PERMISOS_YA_LLEGO.all { it !in local.value.negados && permisos.hasPermission(it) }

    private companion object {
        const val MAX_PAGINAS = 20
    }
}

private const val MIN_BUSQUEDA = 3

private fun normalizar(texto: String): String =
    Normalizer.normalize(texto, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()

private fun textoDeBusqueda(texto: String) = normalizar(texto).replace("-", "").replace(" ", "")

/** Pausa sin teclear antes de buscar en el SERVIDOR (igual que ANDROID). */
private const val ESPERA_BUSQUEDA_MS = 300L

/** Lo más que «Ya llegó» espera la lista de permisos de hoy antes de abrir el cobro (Codex código r5 #2). */
private const val TOPE_LISTA_DE_PERMISOS_MS = 5_000L

/** Lo más largo que se manda como `q` (el SERVIDOR lo corta igual). */
private const val Q_MAXIMO = 60

/** La `q` que va al SERVIDOR: sin espacios a los lados y hasta [Q_MAXIMO]; null con menos de 3 letras (como [filtrarFolios]). */
private fun qDe(texto: String): String? = texto.trim().take(Q_MAXIMO).takeIf { textoDeBusqueda(it).length >= MIN_BUSQUEDA }

/** El filtro local de los guardados: la misma regla que [filtrarFolios] (por folio sin la W o por nombre sin acentos). */
fun filtrarGuardados(lista: List<Guardado>, texto: String): List<Guardado> {
    val folio = textoDeBusqueda(texto)
    if (folio.length < MIN_BUSQUEDA) return lista
    val nombre = normalizar(texto).trim()
    return lista.filter { normalizar(it.folio).contains(folio) || normalizar(it.nombre.orEmpty()).contains(nombre) }
}

/**
 * R61: con 3 o más caracteres (sin contar espacios ni guiones) busca por folio, sin importar mayúsculas ni la W, y por nombre
 * sin importar acentos. Con menos, no filtra. Igual que ANDROID (`FoliosPorPagar.filtrarFolios`).
 */
fun filtrarFolios(lista: List<Folio>, texto: String): List<Folio> {
    val folio = textoDeBusqueda(texto)
    if (folio.length < MIN_BUSQUEDA) return lista
    val nombre = normalizar(texto).trim()
    return lista.filter { normalizar(it.folio).contains(folio) || normalizar(it.nombre.orEmpty()).contains(nombre) }
}

/**
 * R92 I1: el número de una sección es el del SERVIDOR (`counts`), nunca el largo de la lista ni el mayor de los dos (las páginas
 * cargadas pueden traer folios viejos hasta releerse, R85 #3). Sólo se le resta lo que esta caja sacó y ese conteo todavía cuenta.
 */
fun numeroDeSeccion(conteoDelServidor: Int, sacadosAquiSinDescontar: Int): Int = (conteoDelServidor - sacadosAquiSinDescontar).coerceAtLeast(0)

/** «Cancelar folio» no existe en un folio con dinero ni sin `orders:cancel-unpaid`; sin red vuelve con la conexión. */
/** Full-testing H2: lo que dice el folio sin red. */
fun textoDelFolioSinRed(saldoEnDuda: Boolean, ilegible: Boolean = false): String = when {
    !saldoEnDuda -> TextosPorPagar.FOLIO_SIN_RED
    ilegible -> TextosPorPagar.SALDO_ILEGIBLE_SIN_RED
    else -> TextosPorPagar.SALDO_EN_DUDA_SIN_RED
}

/** D12 r3: la marca de la fila: el cobro con saldo de ESE folio sin confirmar, o el almacén que no se deja leer (cualquier folio). */
fun marcaDeSaldo(ui: PorPagarUi, orderId: String): String? = when {
    orderId in ui.saldoSinConfirmar -> TextosPorPagar.SALDO_SIN_CONFIRMAR_MARCA
    ui.saldoIlegible -> TextosPorPagar.SALDO_ILEGIBLE_MARCA
    else -> null
}

/** Full-testing H5 (mockup 2e·3): «Falta» arriba del monto del cobro cuando la cuenta ya tiene un abono. */
fun muestraFalta(folio: ComandaDeFolio): Boolean =
    (folio.yaPago?.signum() ?: 0) > 0 || (folio.pagadoConSaldo?.signum() ?: 0) > 0

/**
 * Parte 2: tampoco con un cobro con saldo sin confirmar ([saldoEnDuda]): podría haberse cobrado. Permisos 4d-2: sin `orders:cancel-unpaid`
 * también se ve; el toque pide el PIN de un gerente.
 */
fun muestraCancelarFolio(folio: Folio, sinConexion: Boolean, saldoEnDuda: Boolean = false): Boolean =
    !sinConexion && folio.abono.signum() == 0 && !saldoEnDuda

/** «Saldo o tarjeta de regalo» en el folio: [activo] o en gris con su [nota]. */
data class BotonDeSaldo(val activo: Boolean, val nota: String?)

/**
 * Parte 2 (P2): sólo con `giftCards:redeem` y en un folio que todavía debe; sin red sale en gris con «Necesita conexión» (el saldo es en
 * línea a propósito). null = no se muestra.
 */
fun botonDeSaldo(puedeUsarSaldo: Boolean, sinConexion: Boolean, pagado: Boolean): BotonDeSaldo? = when {
    !puedeUsarSaldo || pagado -> null
    sinConexion -> BotonDeSaldo(activo = false, nota = TextosPorPagar.NECESITA_CONEXION)
    else -> BotonDeSaldo(activo = true, nota = null)
}

/**
 * S14 (P2-3): «Con cuenta: Ana L. · Premio −$45.00» — de quién es la cuenta y qué beneficios trae, como lo dice el MCP. Nunca recorta en
 * silencio («y N más»). null sin cuenta ni beneficios (un folio sin cuenta o un SERVIDOR viejo): como hoy, nada.
 */
fun lineaDeLaCuenta(folio: Folio): String? {
    val partes = buildList {
        folio.cliente?.let { add(TextosPorPagar.conCuenta(it)) }
        folio.beneficios.forEach { add(TextosPorPagar.beneficio(it.nombre, it.monto)) }
        (folio.beneficiosTotal - folio.beneficios.size).takeIf { it > 0 }?.let { add(TextosPorPagar.yMas(it)) }
    }
    return partes.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/** «Listo» y «Entregado» sólo con red. Permisos 4d-2: sin `orders:update` también se ven; el toque pide el PIN de un gerente. */
fun muestraListoYEntregado(sinConexion: Boolean): Boolean = !sinConexion

/**
 * D661 (Ruling 36): un pedido devuelto, devolviéndose o que nadie recogió ya no se entrega: no se ofrece «Listo» ni «Entregado».
 * hz:a5bfc2b4:D1: tampoco uno pagado que espera su hora (todavía no se prepara).
 */
fun sePuedeEntregar(folio: Folio): Boolean = folio.marca == null && !folio.esperaSuHora

/** D661: cómo se ve el botón de un pagado en línea. [activo] = se puede tocar; [texto] dice qué hace o por qué no. */
data class BotonDeAbrir(val activo: Boolean, val texto: String)

/** D661: null = sin `orders:update` (no hay botón: se dice a quién pedírselo). Sin red, en gris y lo dice; nunca se encola. */
fun botonDeAbrir(tarjeta: TarjetaPorAbrir, ui: PorPagarUi): BotonDeAbrir? = when {
    !ui.puedeEntregar -> null
    // Primero lo de ESTA caja: su propio cobro en curso nunca se dice «en otra caja».
    tarjeta.orderId in ui.ocupados -> BotonDeAbrir(false, TextosPorPagar.ABRIENDO)
    tarjeta.cobrando || tarjeta.orderId in ui.cobrandoEnOtraCaja -> BotonDeAbrir(false, TextosPorPagar.COBRANDO_EN_OTRA_CAJA)
    ui.folios.sinConexion -> BotonDeAbrir(false, TextosPorPagar.ABRIR_NECESITA_CONEXION)
    else -> BotonDeAbrir(true, TextosPorPagar.ABRIR_Y_COBRAR)
}

/** P6 (R98): «Por entregar» = pagado y sin entregar = ACCEPTED + READY. Un folio READY ya está «Listo». */
fun estaListo(folio: Folio): Boolean = folio.estado == ESTADO_LISTO

/** «Listo» sólo en lo que todavía no lo está; un folio READY ofrece únicamente «Entregado». */
fun muestraBotonListo(folio: Folio, sinConexion: Boolean): Boolean = muestraListoYEntregado(sinConexion) && !estaListo(folio)

private const val ESTADO_ACEPTADO = "ACCEPTED"
private const val ESTADO_LISTO = "READY"
private const val ESTADO_ENTREGADO = "COMPLETED"

// Permisos 4d-2: los nombres EXACTOS de `avoqado-server/src/lib/permissions.ts`.
private const val PERMISO_ENTREGAR = "orders:update"
private const val PERMISO_CANCELAR = "orders:cancel-unpaid"
private const val PERMISO_COBRAR = "payments:create"

/** «Ya llegó» pide los dos; sin alguno, un PIN de gerente pedido por el primero que falta sirve para los dos. */
private val PERMISOS_YA_LLEGO = listOf(PERMISO_ENTREGAR, PERMISO_COBRAR)

/** El motivo del diálogo del PIN de «Ya llegó»: el total que se acepta y lo que se quita, como van en la llave. */
private fun motivoDeYaLlego(g: Guardado, totalAceptado: String?, quitar: List<String>?) = TextosPorPagar.motivoYaLlego(
    g.folio,
    totalAceptado?.let(::pesosDelServidor) ?: CurrencyFormatter.format(g.total),
    quitar.orEmpty().distinct().sorted().mapNotNull { TextosPorPagar.BENEFICIO_QUE_SE_QUITA[it] },
)

/** «Pagado a las 10:05» en «Por entregar»; el de otro día dice cuál («Pagado el 23 dic a las 10:05»). null si el SERVIDOR no manda la hora. */
fun textoDePago(folio: Folio, ahora: Instant, zona: ZoneId): String? = folio.pagadoEn?.let { TextosPorPagar.pagado(cuandoSale(it, ahora, zona)) }

/** [pronto] = 5 min o menos: se pinta en ámbar (nunca en rojo). */
data class Vencimiento(val texto: String, val pronto: Boolean)

/**
 * Con red «Vence en N min» (N hacia arriba: nunca promete de más); sin red la hora fija «Vence a las HH:MM», porque sin red no se
 * sabe si ya venció; ya vencido «Venció a las HH:MM», sin color. null sin hora o con abono (un abono no vence solo).
 * hz:a5bfc2b4:D1: uno para la salida de su clase vence hasta que ella pasa (pueden ser horas): los minutos salen en la última media hora.
 */
fun vencimiento(folio: Folio, ahora: Instant, sinConexion: Boolean, zona: ZoneId): Vencimiento? {
    if (folio.tieneAbono) return null
    val vence = folio.venceEn ?: return null
    if (sinConexion) return Vencimiento(TextosPorPagar.venceALas(hora(vence, zona)), pronto = false)
    if (!vence.isAfter(ahora)) return Vencimiento(TextosPorPagar.vencioALas(hora(vence, zona)), pronto = false)
    val minutos = (Duration.between(ahora, vence).toMillis() + 59_999) / 60_000
    if (folio.salida != null && minutos > 30) return null
    return Vencimiento(TextosPorPagar.venceEn(minutos), pronto = minutos <= 5)
}

/** Sin red: «(de hace N min)» desde la última lista buena. */
fun deHace(actualizadoEnMs: Long, ahoraMs: Long): String {
    val minutos = (ahoraMs - actualizadoEnMs) / 60_000
    return if (minutos <= 0) "(de hace un momento)" else "(de hace $minutos min)"
}

private val HORA = DateTimeFormatter.ofPattern("HH:mm")

fun hora(instante: Instant, zona: ZoneId): String = HORA.format(instante.atZone(zona))

/** Fijos: `MMM` depende del idioma del aparato. */
private val MESES = listOf("ene", "feb", "mar", "abr", "may", "jun", "jul", "ago", "sep", "oct", "nov", "dic")

/** [hoy], [manana] o [otro] con «24 dic»: por fecha en la zona del negocio ([zona]) y contra la hora del SERVIDOR ([ahora]). */
private fun segunElDia(instante: Instant, ahora: Instant, zona: ZoneId, hoy: String, manana: String, otro: (String) -> String): String {
    val dia = instante.atZone(zona).toLocalDate()
    val diaDeHoy = ahora.atZone(zona).toLocalDate()
    return when (dia) {
        diaDeHoy -> hoy
        diaDeHoy.plusDays(1) -> manana
        else -> otro("${dia.dayOfMonth} ${MESES[dia.monthValue - 1]}")
    }
}

/** hz:a5bfc2b4:D1: «a las 08:45» (hoy), «mañana a las 08:45» o «el 24 dic a las 08:45». */
fun cuandoSale(sale: Instant, ahora: Instant, zona: ZoneId): String =
    segunElDia(sale, ahora, zona, hoy = "", manana = "mañana ") { "el $it " } + "a las ${hora(sale, zona)}"

/** hz:a5bfc2b4:D1: «de hoy, 09:00», «de mañana, 09:00» o «del 24 dic, 09:00»: cuándo es la salida de su clase. */
fun diaDeLaSalida(salida: Salida, ahora: Instant, zona: ZoneId): String =
    segunElDia(salida.hora, ahora, zona, hoy = "de hoy", manana = "de mañana") { "del $it" } + ", ${hora(salida.hora, zona)}"

/** hz:a5bfc2b4:D1: «Para la salida de hoy, 09:00 · Yoga» o «Para la salida del 24 dic, 09:00 · Yoga»; sin clase, sin « · …». */
fun lineaDeSalida(salida: Salida, ahora: Instant, zona: ZoneId): String =
    "Para la salida ${diaDeLaSalida(salida, ahora, zona)}" + salida.clase?.let { " · $it" }.orEmpty()

/**
 * hz:a5bfc2b4:D1: sin conexión (o sin poder leer la lista) y con su hora ya pasada según el SERVIDOR ([ahora]): su comanda sólo sale con el
 * permiso del SERVIDOR, así que ya no puede decir «sale sola a las 08:45». Con red no: él la suelta en segundos.
 */
fun yaEsSuHoraSinRed(sale: Instant, e: EstadoDeFolios, ahora: Instant): Boolean = (e.sinConexion || e.desactualizado) && !sale.isAfter(ahora)

/**
 * Las notas de «Se prepara al llegar» según lo que hay a la vista: la de siempre, la de los de salida (hz:a5bfc2b4:D1) o las dos. Con alguno
 * ya pagado en línea (hz:be9ff982:D1), la de siempre no habla de cobrarlos.
 */
fun notasAlLlegar(guardados: List<Guardado>): List<String> = listOfNotNull(
    (if (guardados.any { it.orderId != null }) TextosPorPagar.NOTA_AL_LLEGAR_CON_PAGADOS else TextosPorPagar.NOTA_AL_LLEGAR)
        .takeIf { guardados.isEmpty() || guardados.any { it.salida == null } },
    TextosPorPagar.NOTA_DE_SALIDA.takeIf { guardados.any { it.salida != null } },
)

/** Lo más que espera la RELECTURA de «Ya llegó» (no el POST, que ya tiene el tope de 25 s del cliente HTTP). */
const val TOPE_RELECTURA_MS = 30_000L

/** «Cobrar» de este folio está en gris: ya hay algo en curso con él. */
fun folioOcupado(folio: Folio, ui: PorPagarUi): Boolean = folio.orderId in ui.ocupados || yaLlegoEnVuelo(ui)

/**
 * La llave de la pantalla mientras sale el «Ya llegó» de un GUARDADO (también el que manda un «Cancelar pedido» de uno que ya había llegado):
 * uno a la vez, y ningún «Cobrar» manual mientras. El de uno ya pagado en línea no la toma: ocupa sólo su renglón.
 */
const val LLAVE_YA_LLEGO = "ya-llego"

fun yaLlegoEnVuelo(ui: PorPagarUi): Boolean = LLAVE_YA_LLEGO in ui.ocupados

/** La llave de «Cancelar pedido» de un guardado: sólo ocupa ESE guardado (nunca el «Cobrar» de otro folio). */
fun llaveDeGuardado(clave: String) = "guardado:$clave"

/**
 * Los botones de una tarjeta de guardado van en gris: sale el «Ya llegó» de un guardado o se está cancelando ESE. El de uno ya pagado en
 * línea ocupa sólo el suyo, por su cuenta (hz:be9ff982:D1).
 */
fun guardadoOcupado(g: Guardado, ui: PorPagarUi): Boolean = yaLlegoEnVuelo(ui) || (g.orderId ?: llaveDeGuardado(g.clave)) in ui.ocupados

/** «No encontramos «…»»: buscando y sin nada en ninguna sección. */
fun muestraSinResultados(ui: PorPagarUi): Boolean = ui.buscando && ui.porPagar.isEmpty() && ui.porEntregar.isEmpty() && ui.alLlegar.isEmpty()

/** El cuerpo del aviso «Pedidos por pagar · Sin conexión:». */
fun cuerpoSinConexion(ui: PorPagarUi): String = if (ui.alLlegarSinLista) TextosPorPagar.SIN_CONEXION_SIN_LISTA else TextosPorPagar.SIN_CONEXION_CUERPO

/** «No hay pedidos por pagar»: sin nada en ninguna sección, tampoco en «Se prepara al llegar». PURA (la usa `Lista`). */
fun muestraVacio(ui: PorPagarUi): Boolean =
    !ui.buscando && ui.porPagar.isEmpty() && ui.porEntregar.isEmpty() && ui.folios.nextCursors.isEmpty() && ui.tarjetasPorAbrir.isEmpty() &&
        !ui.seccionAlLlegar

/** El diálogo «Cambió desde la noche»; sus botones son `TextosPorPagar.cobrar(pesosDelServidor(c.ahora))` y `NO_COBRAR`. */
fun textoDeCambioDeTotal(c: ResultadoYaLlego.CambioDeTotal): String {
    val ahora = pesosDelServidor(c.ahora)
    if (c.fichaInactiva) return TextosPorPagar.fichaInactiva(ahora)
    val razones = c.quitar.mapNotNull { TextosPorPagar.RAZONES_DE_CAMBIO[it] }
    val razon = if (razones.isEmpty()) TextosPorPagar.CAMBIO_UN_PRECIO else razones.joinToString(" y ")
    return TextosPorPagar.cambioDeTotal(ahora, pesosDelServidor(c.antes), razon)
}

/**
 * El botón de un guardado: «Abriendo…» mientras SU «Ya llegó» sale, «Necesita conexión» sin red, si no «Ya llegó». El de uno ya pagado en
 * línea dice «Avisando…» (no abre ninguna cuenta) y, sin red, por qué en su propio renglón ([TextosPorPagar.YA_LLEGO_SIN_CONEXION]).
 */
fun textoDeYaLlego(g: Guardado, ui: PorPagarUi): String = when {
    g.orderId != null && g.orderId in ui.ocupados -> TextosPorPagar.AVISANDO
    g.orderId == null && ui.yaLlegoDe == g.clave -> TextosPorPagar.ABRIENDO
    ui.folios.sinConexion && g.orderId == null -> TextosPorPagar.NECESITA_CONEXION
    else -> TextosPorPagar.YA_LLEGO
}

/** El texto `antes`/`ahora` del SERVIDOR como dinero («90.00» → «$90.00»). Sólo para mostrar: lo que se reenvía es el texto tal cual. */
fun pesosDelServidor(texto: String): String =
    runCatching { CurrencyFormatter.format(java.math.BigDecimal(texto.trim())) }.getOrDefault("$$texto")

/** El aviso de cada desenlace de «Ya llegó» que no abre cobro ni pide confirmar. Nunca el texto crudo del SERVIDOR. */
private fun avisoDeYaLlego(r: ResultadoYaLlego, folio: String, ahora: Instant, zona: ZoneId): AvisoDeFolio {
    val titulo = TextosPorPagar.tituloFolio(folio)
    return when (r) {
        is ResultadoYaLlego.Entregar -> AvisoDeFolio(
            titulo,
            if (r.enCero) TextosPorPagar.nadaPorCobrar(r.folio) else TextosPorPagar.YA_QUEDO_PAGADO,
            boton = "Ver en «Por entregar»",
            irAPorEntregar = true,
        )
        else -> AvisoDeFolio(
            titulo,
            when (r) {
                is ResultadoYaLlego.EnEspera -> TextosPorPagar.saleSola(r.salida?.sale?.let { cuandoSale(it, ahora, zona) })
                ResultadoYaLlego.YaEntregado -> TextosPorPagar.YA_SE_ENTREGO
                ResultadoYaLlego.SeCancelo -> TextosPorPagar.SE_CANCELO
                ResultadoYaLlego.Vencido -> TextosPorPagar.VENCIO_COBRALO
                is ResultadoYaLlego.NoDisponible ->
                    if (r.productos.isEmpty()) TextosPorPagar.UNO_YA_NO_DISPONIBLE else TextosPorPagar.yaNoHay(r.productos)
                ResultadoYaLlego.NoSePuede -> TextosPorPagar.NO_SE_PUEDE_CONVERTIR
                ResultadoYaLlego.YaNoEsta -> TextosPorPagar.YA_NO_ESTA_EN_LA_LISTA
                is ResultadoYaLlego.SinPermiso -> TextosPorPagar.sinPermisoYaLlego(r.conPin)
                is ResultadoYaLlego.NoSirveElPin -> r.texto
                // Desconocido, un rechazo y lo que no debería llegar aquí: la cuenta pudo nacer, nunca se invita a otra venta.
                ResultadoYaLlego.Desconocido -> TextosPorPagar.noSeComoQuedo(folio)
                else -> TextosPorPagar.noSePudoAbrir(folio)
            },
        )
    }
}

/**
 * hz:be9ff982:D1: el aviso de cada desenlace de «Ya llegó» de uno ya pagado en línea. Ninguno invita a cobrarlo ni manda a «Por pagar»;
 * lo que no debería llegar aquí, tampoco.
 */
private fun avisoDeYaLlegoPagado(r: ResultadoYaLlego, folio: String): AvisoDeFolio {
    val titulo = TextosPorPagar.tituloFolio(folio)
    if (r is ResultadoYaLlego.Entregar) {
        return AvisoDeFolio(titulo, TextosPorPagar.YA_ESTA_PAGADO, boton = "Ver en «Por entregar»", irAPorEntregar = true)
    }
    return AvisoDeFolio(
        titulo,
        when (r) {
            ResultadoYaLlego.YaEntregado -> TextosPorPagar.YA_SE_ENTREGO
            ResultadoYaLlego.SeCancelo -> TextosPorPagar.SE_CANCELO
            ResultadoYaLlego.VencidoPagado -> TextosPorPagar.VENCIO_PAGADO
            ResultadoYaLlego.ConfirmandoPago -> TextosPorPagar.CONFIRMANDO_PAGO_ESPERA
            is ResultadoYaLlego.FaltaUnPago -> r.mensaje
            ResultadoYaLlego.YaNoEsta -> TextosPorPagar.YA_NO_ESTA_EN_LA_LISTA
            ResultadoYaLlego.SinRespuesta -> TextosPorPagar.LLEGADA_DE_PAGADO_SIN_CONFIRMAR
            is ResultadoYaLlego.SinPermiso -> TextosPorPagar.sinPermisoYaLlego(r.conPin)
            is ResultadoYaLlego.NoSirveElPin -> r.texto
            is ResultadoYaLlego.Rechazo -> TextosPorPagar.noSePudoAbrir(folio)
            else -> TextosPorPagar.noSeComoQuedoPagado(folio)
        },
    )
}
