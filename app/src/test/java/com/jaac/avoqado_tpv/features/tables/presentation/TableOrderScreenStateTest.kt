package com.jaac.avoqado_tpv.features.tables.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.data.SEPARAR_CON_CAMBIOS
import com.jaac.avoqado_tpv.features.tables.data.SEPARAR_CON_COBRO
import com.jaac.avoqado_tpv.features.tables.data.SepararCuenta
import com.jaac.avoqado_tpv.features.tables.data.paraSeparar
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import org.junit.Test
import java.math.BigDecimal

/**
 * Mesa M1 (`cmsds40wp000cc9ixmm8u71f4`, real, encontrado en vivo en el PAX
 * del founder): "Ver cuenta" mostraba "Todavía no hay nada en esta cuenta"
 * sobre una orden con 3 artículos y $199.00 REALES en el server — el mesero
 * no podía cobrar. La causa NO era que `TableOrderScreen` solo pintara el
 * carrito pendiente (esa hipótesis se descartó leyendo el código y
 * reproduciendo en hardware: [OrderDetail.roundsSentToKitchen] SÍ agrupa y
 * expone los items ya enviados). La causa real: [TableOrderViewModel.loadCheck]
 * fallando (blip de red, timeout, un 500) en la carga INICIAL dejaba
 * `check == null` sin ninguna señal — `resolveTableOrderBodyState` no
 * distinguía "cuenta vacía" de "no se pudo cargar" y caía siempre en la rama
 * de contenido, que con `rounds`/`pendingLines`/`queuedLines` los tres vacíos
 * pinta [EmptyOrderState].
 *
 * Estos tests cubren, en este orden, lo que pidió el enunciado:
 *  1. Una orden cargada con items + carrito pendiente vacío → SÍ se renderiza
 *     contenido (nunca la pantalla vacía ni la de "no se pudo cargar").
 *  2. El reverso: carrito pendiente con líneas, sin cheque cargado todavía →
 *     también se renderiza contenido — un load-failed NUNCA debe tapar lo
 *     que el mesero ya tecleó.
 *  3. Ambos juntos.
 *  4. La regresión real: [TableOrderViewModel.checkLoadFailed] encendido y
 *     SIN nada más que mostrar → rama dedicada `LOAD_FAILED`, nunca la misma
 *     que una cuenta genuinamente vacía.
 */
class TableOrderScreenStateTest {

    // region — D89: «Pagar · $X» dice lo que FALTA, igual que «Cobrar»

    /**
     * D89 (PAX, 16-nov): mesa de $118 con un abono de $40 en efectivo. Sin red «Pagar» decía $78 (saldo sin red, D86); con
     * red, ya subido el abono, decía $118 (el TOTAL de la cuenta). «Cobrar» decía «Restante $78». Ahora los dos: $78.
     */
    @Test
    fun D89_mesa_del_servidor_con_abono_paga_lo_que_falta_y_no_el_total() {
        val cuenta = OrderDetail(id = "o1", total = BigDecimal("118.00"), paidAmount = BigDecimal("40.00"), amountLeft = BigDecimal("78.00"))
        assertThat(montoDePagar(isProvisional = false, check = cuenta, saldoProvisional = null)).isEqualToIgnoringScale("78.00")
    }

    @Test
    fun D89_sin_amount_left_se_usa_el_total_como_en_Cobrar() {
        val cuenta = OrderDetail(id = "o1", total = BigDecimal("118.00"), amountLeft = null)
        assertThat(montoDePagar(isProvisional = false, check = cuenta, saldoProvisional = null)).isEqualToIgnoringScale("118.00")
    }

    @Test
    fun D89_mesa_abierta_sin_red_aqui_sigue_con_su_saldo_sin_red() {
        assertThat(montoDePagar(isProvisional = true, check = null, saldoProvisional = BigDecimal("78.00"))).isEqualToIgnoringScale("78.00")
        assertThat(montoDePagar(isProvisional = true, check = null, saldoProvisional = null)).isNull()
    }

    @Test
    fun D89_el_boton_Pagar_pinta_montoDePagar() {
        val pantalla = java.io.File("src/main/java/com/jaac/avoqado_tpv/features/tables/presentation/TableOrderScreen.kt").readText()
        val llamada = pantalla.substring(pantalla.indexOf("checkTotal = montoDePagar("))
        val argumentos = llamada.substring(0, llamada.indexOf("),"))
        assertThat(argumentos).contains("isProvisional = sinSubir")
        assertThat(argumentos).contains("saldoProvisional = saldoProvisional")
        // hz:80ad6cb1:D2: «Pagar» dice lo mismo que «Restante», también con efectivo de esta terminal sin confirmar.
        assertThat(argumentos).contains("porConfirmar = efectivoPorConfirmar")
    }

    // endregion

    // region — resolveTableOrderBodyState: la regresión real (Mesa M1)

    @Test
    fun cuenta_cargada_con_items_y_carrito_vacio_resuelve_CONTENT() {
        val state = resolveTableOrderBodyState(
            isLoadingCheck = false,
            check = orderWithItems(),
            checkLoadFailed = false,
            isProvisional = false,
            hasPendingOrQueuedLines = false,
        )

        assertThat(state).isEqualTo(TableOrderBodyState.CONTENT)
    }

    @Test
    fun reverso_carrito_pendiente_sin_cheque_cargado_TODAVIA_resuelve_CONTENT() {
        // check == null porque todavía no hay ÉXITO ni FALLA registrados para
        // esta orden (p.ej. sesión recién arrancada) — el carrito local ya
        // tiene algo. No debe ser tratado como "no hay nada".
        val state = resolveTableOrderBodyState(
            isLoadingCheck = false,
            check = null,
            checkLoadFailed = false,
            isProvisional = false,
            hasPendingOrQueuedLines = true,
        )

        assertThat(state).isEqualTo(TableOrderBodyState.CONTENT)
    }

    @Test
    fun reverso_load_failed_pero_HAY_carrito_pendiente_resuelve_CONTENT_nunca_LOAD_FAILED() {
        // El bug que el propio fix podía introducir si no se cubre: un
        // mesero agrega productos al carrito ANTES de que la carga inicial
        // de la cuenta falle — el carrito NUNCA debe desaparecer detrás de
        // la pantalla de "no se pudo cargar".
        val state = resolveTableOrderBodyState(
            isLoadingCheck = false,
            check = null,
            checkLoadFailed = true,
            isProvisional = false,
            hasPendingOrQueuedLines = true,
        )

        assertThat(state).isEqualTo(TableOrderBodyState.CONTENT)
    }

    @Test
    fun ambos_juntos_cheque_cargado_Y_carrito_pendiente_resuelve_CONTENT() {
        val state = resolveTableOrderBodyState(
            isLoadingCheck = false,
            check = orderWithItems(),
            checkLoadFailed = false,
            isProvisional = false,
            hasPendingOrQueuedLines = true,
        )

        assertThat(state).isEqualTo(TableOrderBodyState.CONTENT)
    }

    @Test
    fun mesa_M1_load_failed_SIN_nada_mas_que_mostrar_resuelve_LOAD_FAILED_nunca_como_cuenta_vacia() {
        val state = resolveTableOrderBodyState(
            isLoadingCheck = false,
            check = null,
            checkLoadFailed = true,
            isProvisional = false,
            hasPendingOrQueuedLines = false,
        )

        assertThat(state).isEqualTo(TableOrderBodyState.LOAD_FAILED)
    }

    @Test
    fun un_refresh_fallido_sobre_una_cuenta_YA_cargada_no_la_reemplaza_por_LOAD_FAILED() {
        // checkLoadFailed=true pero `check` YA no es null (el `if (_check.value
        // == null)` en TableOrderViewModel.loadCheck ya evita que esto pase en
        // la práctica, pero el resolver es la última línea de defensa).
        val state = resolveTableOrderBodyState(
            isLoadingCheck = false,
            check = orderWithItems(),
            checkLoadFailed = true,
            isProvisional = false,
            hasPendingOrQueuedLines = false,
        )

        assertThat(state).isEqualTo(TableOrderBodyState.CONTENT)
    }

    /** hz:9a3fa1e1:D4 (N86 con el servidor colgado, 23-dic): más de 2 min de «Cargando cuenta…» encima de la ronda recién mandada. */
    @Test
    fun D4_mientras_carga_se_sigue_viendo_lo_capturado_o_lo_recien_mandado() {
        fun cargando(conAlgoDeEstaTerminal: Boolean, sinConexion: Boolean = false) = resolveTableOrderBodyState(
            isLoadingCheck = true,
            check = null,
            checkLoadFailed = false,
            isProvisional = false,
            hasPendingOrQueuedLines = conAlgoDeEstaTerminal,
            sinConexion = sinConexion,
        )

        assertThat(cargando(conAlgoDeEstaTerminal = true)).isEqualTo(TableOrderBodyState.CONTENT)
        assertThat(cargando(conAlgoDeEstaTerminal = false)).isEqualTo(TableOrderBodyState.LOADING)
        // Si ya se sabe que no hay conexión se dice desde ya, no tras ~1 min de «Cargando cuenta…».
        assertThat(cargando(conAlgoDeEstaTerminal = false, sinConexion = true)).isEqualTo(TableOrderBodyState.LOAD_FAILED)
        assertThat(cuentaSinCargar(sinConexion = true, puedeEditar = true)).startsWith("Sin conexión: esta cuenta se ve cuando vuelva.")
        assertThat(cuentaSinCargar(sinConexion = true, puedeEditar = false)).doesNotContain("agregues")
        assertThat(cuentaSinCargar(sinConexion = false, puedeEditar = true)).startsWith("No se pudo cargar la cuenta")
    }

    @Test
    fun sesion_provisional_cargando_nunca_muestra_el_spinner_de_LOADING() {
        // Mesa abierta offline: check siempre null a propósito (ver KDoc de
        // TableOrderViewModel.loadCheck) — no debe confundirse con "cargando".
        val state = resolveTableOrderBodyState(
            isLoadingCheck = true,
            check = null,
            checkLoadFailed = false,
            isProvisional = true,
            hasPendingOrQueuedLines = false,
        )

        assertThat(state).isEqualTo(TableOrderBodyState.CONTENT)
    }

    // endregion

    // region — roundsSentToKitchen(): los items YA enviados sí se agrupan (la hipótesis descartada)

    @Test
    fun orden_con_items_ya_enviados_se_agrupa_en_una_ronda_no_desaparece() {
        // Espejo exacto del payload real de Mesa M1: 3 items, los 3 con
        // sentToKitchenAt=null (server real, verificado en logcat) — deben
        // seguir siendo UNA ronda visible, nunca cero.
        val order = orderWithItems()

        val rounds = order.roundsSentToKitchen()

        assertThat(rounds).hasSize(1)
        assertThat(rounds.first().items).hasSize(3)
        assertThat(rounds.first().items.sumOf { it.total }).isEqualTo(BigDecimal("199"))
    }

    @Test
    fun items_de_rondas_distintas_se_separan_por_sentToKitchenAt() {
        val order = OrderDetail(
            id = "order-1",
            items = listOf(
                OrderDetailItem(id = "i1", productName = "Café", quantity = 1, total = BigDecimal("45"), sentToKitchenAt = "2026-08-03T10:00:00Z"),
                OrderDetailItem(id = "i2", productName = "Croissant", quantity = 1, total = BigDecimal("55"), sentToKitchenAt = "2026-08-03T11:00:00Z"),
            ),
        )

        val rounds = order.roundsSentToKitchen()

        assertThat(rounds).hasSize(2)
        // Más reciente primero.
        assertThat(rounds.first().sentAt).isEqualTo("2026-08-03T11:00:00Z")
    }

    @Test
    fun D4_la_ronda_recien_guardada_sale_arriba_aunque_el_servidor_no_la_marque_todavia() {
        fun producto(id: String, pedido: String, enviado: String?) = OrderDetailItem(id = id, createdAt = pedido, sentToKitchenAt = enviado)
        val vieja = producto("vieja", "2026-12-23T08:47:10.100Z", "2026-12-23T08:47:10.180Z")
        val recien = producto("recien", "2026-12-23T09:20:07.406Z", null)
        val sinMarcarDeAntes = producto("antes", "2026-12-23T08:10:00.000Z", null)

        fun orden(vararg items: OrderDetailItem) = OrderDetail(id = "o", items = items.toList()).roundsSentToKitchen().map { it.items.first().id }
        assertThat(orden(vieja, recien)).containsExactly("recien", "vieja").inOrder()
        assertThat(orden(sinMarcarDeAntes, vieja)).containsExactly("vieja", "antes").inOrder()
    }

    /** PAX, 23-dic: sin pantalla de cocina el SERVIDOR no marca la hora de lo que manda la terminal, y todo salía junto en «Ronda 1», sin hora. */
    @Test
    fun D4_sin_pantalla_de_cocina_cada_ronda_sale_aparte_y_con_su_hora() {
        val rondas = OrderDetail(
            id = "o",
            items = listOf(
                OrderDetailItem(id = "torta", createdAt = "2026-12-23T09:00:25.343Z"),
                OrderDetailItem(id = "agua", createdAt = "2026-12-23T09:00:25.351Z"),
                OrderDetailItem(id = "café", createdAt = "2026-12-23T09:31:02.000Z"),
            ),
        ).roundsSentToKitchen()

        assertThat(rondas.map { ronda -> ronda.items.map { it.id } }).containsExactly(listOf("café"), listOf("torta", "agua")).inOrder()
        assertThat(roundLabel(rondas.last().sentAt, 1, java.time.ZoneId.of("America/Mexico_City"))).isEqualTo("Ronda 1 · 03:00")
    }

    /** Auditoría r10 #2: tres rondas mandadas sin red suben en el mismo minuto y salían como una sola. La llave con que salió cada producto dice cuál es la suya. */
    @Test
    fun D4_las_rondas_que_suben_juntas_salen_aparte_y_una_ronda_nunca_sale_partida() {
        fun producto(id: String, hora: String, llave: String?) = OrderDetailItem(id = id, createdAt = "2026-12-23T$hora", externalId = llave)
        val rondas = OrderDetail(
            id = "o",
            items = listOf(
                producto("torta", "20:40:01.100Z", "sync:r1:0"),
                producto("combo", "20:40:01.120Z", "sync:r1:1:0"),
                producto("café", "20:40:02.000Z", "sync:r2:0"),
                producto("agua", "20:40:59.990Z", "sync:r3:0"),
                producto("pan", "20:41:00.010Z", "sync:r3:1"),
                producto("sin llave", "20:40:02.500Z", null),
            ),
        ).roundsSentToKitchen()

        assertThat(rondas.map { ronda -> ronda.items.map { it.id } })
            .containsExactly(listOf("agua", "pan"), listOf("sin llave"), listOf("café"), listOf("torta", "combo")).inOrder()
    }

    // endregion

    // region — splitBySeatEnabled: paridad Android 2026-08-06 (Hallazgo #1) —
    // la TPV nunca manda `seat` al agregar items, así que una cuenta armada
    // ÍNTEGRAMENTE en esta terminal debe deshabilitar "Dividir por puesto"
    // (siempre fallaría), pero una que llegó de Android/iOS CON asientos sí
    // debe habilitarlo — ese caso SÍ funciona.

    @Test
    fun sin_ningun_item_con_asiento_dividir_por_puesto_se_deshabilita() {
        // El caso real que rompía: una cuenta armada solo en la TPV — todos
        // sus items tienen seat=null porque el cliente nunca lo manda.
        val enabled = splitBySeatEnabled(readOnly = false, hasSentItems = true, check = orderWithItems())

        assertThat(enabled).isFalse()
    }

    @Test
    fun D4_separar_por_asiento_pide_productos_de_dos_asientos() {
        // Llegó de Android/iOS, que SÍ asignan seat al agregar items. Con un solo asiento el SERVIDOR la rechaza (hz:9a3fa1e1:D4).
        fun conAsientos(vararg asientos: Int?) = orderWithItems().let { it.copy(items = it.items.mapIndexed { i, item -> item.copy(seat = asientos[i]) }) }

        assertThat(splitBySeatEnabled(readOnly = false, hasSentItems = true, check = conAsientos(1, 2, null))).isTrue()
        assertThat(splitBySeatEnabled(readOnly = false, hasSentItems = true, check = conAsientos(1, null, null))).isFalse()
        assertThat(splitBySeatEnabled(readOnly = false, hasSentItems = true, check = conAsientos(1, 1, 1))).isFalse()
    }

    @Test
    fun readOnly_deshabilita_incluso_con_asientos() {
        val order = orderWithItems().copy(
            items = orderWithItems().items.mapIndexed { index, item -> item.copy(seat = index + 1) },
        )

        val enabled = splitBySeatEnabled(readOnly = true, hasSentItems = true, check = order)

        assertThat(enabled).isFalse()
    }

    @Test
    fun sin_items_enviados_se_deshabilita_aunque_check_sea_null() {
        val enabled = splitBySeatEnabled(readOnly = false, hasSentItems = false, check = null)

        assertThat(enabled).isFalse()
    }

    // endregion

    // region — hz:9a3fa1e1:D4 (22-dic): ⋮ dice por qué algo está apagado, y el pie qué sigue

    private fun motivos(
        check: OrderDetail? = orderWithItems(),
        ajenaDe: String? = null,
        isProvisional: Boolean = false,
        enviando: Boolean = false,
        noSeSepara: String? = null,
    ) = motivosDelMenu(
        check, ajenaDe, isProvisional, enviando,
        separable = check?.takeIf { it.items.isNotEmpty() }?.let { SepararCuenta.Revisada(it.paraSeparar(cobrable = true), noSeSepara) },
    )

    @Test
    fun D4_en_una_cuenta_normal_todo_se_puede() {
        assertThat(motivos()).isEqualTo(MotivosDelMenu(cambiar = null, separar = null, cortesia = null, juntar = null, cancelar = null))
    }

    @Test
    fun D4_en_la_cuenta_de_otro_mesero_se_dice_de_quien_es() {
        val m = motivos(ajenaDe = "María")
        assertThat(listOf(m.cambiar, m.separar, m.cortesia, m.juntar, m.cancelar).distinct()).containsExactly("Cuenta de María")
    }

    @Test
    fun D4_sin_nada_enviado_separar_y_cortesia_esperan_la_ronda() {
        val vacia = motivos(check = orderWithItems().copy(items = emptyList()))
        assertThat(vacia.separar).isEqualTo("Primero envía la ronda a cocina")
        assertThat(vacia.cortesia).isEqualTo("Primero envía la ronda a cocina")
        assertThat(vacia.cambiar).isNull()
        assertThat(vacia.cancelar).isNull()
        assertThat(motivos(check = null).separar).isEqualTo("La cuenta todavía no carga")
    }

    @Test
    fun D4_con_un_solo_producto_no_hay_que_separar_y_lo_ya_regalado_no_se_regala_otra_vez() {
        val uno = orderWithItems().let { it.copy(items = it.items.take(1)) }
        assertThat(motivos(check = uno).separar).isEqualTo("Necesita dos productos o más")
        assertThat(motivos(check = uno).cortesia).isNull()
        val regalada = orderWithItems().let { it.copy(items = it.items.map { i -> i.copy(isCortesia = true) }) }
        assertThat(motivos(check = regalada).cortesia).isEqualTo("Ya todo es cortesía")
    }

    /** hz:14c40593:D5: antes se elegía todo en la hoja y el rechazo salía al final. */
    @Test
    fun D5_separar_dice_por_que_no_se_puede_antes_de_abrir_la_hoja() {
        assertThat(motivos(noSeSepara = "Esta cuenta tiene un premio aplicado: quítalo para separarla.").separar)
            .isEqualTo("Esta cuenta tiene un premio aplicado: quítalo para separarla.")
        // Los dos productos de un combo se van juntos: es como tener uno solo.
        val combo = orderWithItems().let { it.copy(items = it.items.take(2).map { i -> i.copy(orderPromotionId = "combo-1") }) }
        assertThat(motivos(check = combo).separar).isEqualTo("Necesita dos productos o más")
    }

    /** El SERVIDOR rechaza las cuatro con un abono; antes se elegía todo y el rechazo salía al final. */
    @Test
    fun D4_con_un_abono_ni_separar_ni_cortesia_ni_juntar_ni_cancelar() {
        val conTarjeta = orderWithItems().copy(tarjeta = com.jaac.avoqado_tpv.features.tables.domain.model.TarjetaDeLaCuenta(pagado = BigDecimal("50.00")))
        listOf(orderWithItems().copy(paidAmount = BigDecimal("50.00")), conTarjeta).forEach { cuenta ->
            assertThat(motivos(check = cuenta).separar).isEqualTo("Ya tiene un pago")
            assertThat(motivos(check = cuenta).cortesia).isEqualTo("Ya tiene un pago")
            assertThat(motivos(check = cuenta).juntar).isEqualTo("Ya tiene un pago")
            assertThat(motivos(check = cuenta).cancelar).isEqualTo("Ya tiene un pago")
            assertThat(motivos(check = cuenta).cambiar).isNull()
        }
    }

    @Test
    fun D5_con_un_cobro_de_esta_terminal_que_no_ha_subido_tampoco_se_junta() {
        assertThat(motivos(noSeSepara = SEPARAR_CON_COBRO).juntar).isEqualTo("Ya tiene un pago")
        assertThat(motivos(noSeSepara = "Esta cuenta tiene un premio aplicado: quítalo para separarla.").juntar).isNull()
    }

    /** hz:14c40593:D17: la cortesía le ganaba al cobro. Cancelar sigue: con uno por revisar es la salida de esa cuenta. */
    @Test
    fun D17_con_un_cobro_de_esta_terminal_que_no_ha_subido_tampoco_hay_cortesia() {
        val m = motivos(noSeSepara = SEPARAR_CON_COBRO)
        assertThat(m.cortesia).isEqualTo("Ya tiene un pago")
        assertThat(m.cancelar).isNull()
        assertThat(m.cambiar).isNull()
    }

    @Test
    fun D4_abierta_sin_internet_o_con_la_ronda_en_camino() {
        val sinInternet = motivos(check = null, isProvisional = true)
        // La de barra se abre por la cola también con internet: ninguno dice que falta.
        assertThat(sinInternet.separar).isEqualTo(SEPARAR_CON_CAMBIOS)
        assertThat(sinInternet.juntar).isEqualTo("Espera a que la mesa se sincronice")
        assertThat(sinInternet.cortesia).isEqualTo("Espera a que la mesa se sincronice")
        assertThat(sinInternet.cambiar).isNull()
        val enCamino = motivos(enviando = true)
        assertThat(enCamino.juntar).isEqualTo("La ronda se está enviando")
        assertThat(enCamino.cancelar).isEqualTo("La ronda se está enviando")
        assertThat(enCamino.separar).isNull()
        // Ya entró: decir que se está enviando invita a esperarla o a mandarla otra vez.
        val yaEntro = motivosDelMenu(orderWithItems(), ajenaDe = null, isProvisional = false, enviando = false, actualizando = true)
        assertThat(yaEntro.juntar).isEqualTo("La cuenta se está actualizando")
        assertThat(yaEntro.cancelar).isEqualTo("La cuenta se está actualizando")
    }

    @Test
    fun D4_el_pie_dice_un_solo_paso_a_la_vez() {
        fun pie(hayPorEnviar: Boolean = false, enviando: Boolean = false, tarda: Boolean = false, puedeEditar: Boolean = true, sePuedeCobrar: Boolean = true, motivo: String? = null) =
            avisoDelPie(hayPorEnviar, enviando, tarda, puedeEditar, sePuedeCobrar, motivo)

        assertThat(pie()).isNull()
        assertThat(pie(hayPorEnviar = true)).isEqualTo("Para cobrar, primero envía o quita lo nuevo.")
        assertThat(pie(hayPorEnviar = true, puedeEditar = false)).isEqualTo("Otro mesero dejó productos sin enviar: todavía no se puede cobrar.")
        assertThat(pie(hayPorEnviar = true, enviando = true)).isNull()
        assertThat(pie(hayPorEnviar = true, enviando = true, tarda = true)).isEqualTo("Sigue enviando la ronda… no vuelvas a tocar")
        assertThat(pie(sePuedeCobrar = false, motivo = "No se pudo leer el saldo")).isEqualTo("No se pudo leer el saldo")
    }

    @Test
    fun D4_la_mesa_de_otro_dice_que_si_se_puede_hacer() {
        assertThat(textoDeMesaAjena("María", sePuedeCobrar = true)).isEqualTo("Cuenta de María. Puedes cobrarla, no cambiarla.")
        assertThat(textoDeMesaAjena(null, sePuedeCobrar = false)).isEqualTo("Cuenta de otro mesero. Sólo puedes verla.")
    }

    @Test
    fun D4_debajo_de_la_mesa_va_lo_que_se_sepa_de_la_cuenta() {
        // PAX, 23-dic: con el nombre abajo salía «Comida de Luis · 3 personas · Atien…».
        val mesa = com.jaac.avoqado_tpv.features.tables.data.TableSession.Active(tableId = "1", tableNumber = "M10", areaName = "Terraza", orderId = "o")
        assertThat(mesa.titulo("Comida de Luis ")).isEqualTo("Mesa M10 · Comida de Luis")
        assertThat(mesa.titulo(" ")).isEqualTo("Mesa M10 · Terraza")
        val completa = orderWithItems().copy(
            customerName = "Cumpleaños de Ana", covers = 4,
            servedBy = com.jaac.avoqado_tpv.features.tables.domain.model.OrderStaffSummary(id = "s", firstName = "María", lastName = "López"),
        )
        assertThat(subtituloDeLaCuenta(completa, isProvisional = false)).isEqualTo("4 personas · Atiende María\u00A0L.")
        assertThat(subtituloDeLaCuenta(orderWithItems().copy(covers = 1), isProvisional = false)).isEqualTo("1 persona")
        assertThat(subtituloDeLaCuenta(null, isProvisional = false)).isNull()
        assertThat(subtituloDeLaCuenta(null, isProvisional = true)).isEqualTo("Abierta sin internet")
    }

    /** hz:d5513640:D2: sin internet «Nombre y personas» salía vacío y «Guardar» le borraba el nombre a la cuenta. */
    @Test
    fun D2_mientras_la_cuenta_no_carga_se_llama_como_se_escribio_al_abrirla() {
        val sesion = com.jaac.avoqado_tpv.features.tables.data.TableSession.Active(tableId = "b7", orderId = "local-1", nombre = "Juan")
        assertThat(nombreDeLaCuenta(null, sesion)).isEqualTo("Juan")
        assertThat(nombreDeLaCuenta(orderWithItems().copy(customerName = "Ana"), sesion)).isEqualTo("Ana")
        assertThat(nombreDeLaCuenta(orderWithItems().copy(customerName = null), sesion)).isNull() // se lo quitaron en la caja
    }

    // endregion

    private fun orderWithItems(): OrderDetail = OrderDetail(
        id = "cmsds40wp000cc9ixmm8u71f4",
        orderNumber = "ORD-1785794792856",
        total = BigDecimal("199"),
        items = listOf(
            OrderDetailItem(id = "i1", productName = "Coca-Cola 600ml", quantity = 1, total = BigDecimal("25"), sentToKitchenAt = null),
            OrderDetailItem(id = "i2", productName = "Alitas Buffalo", quantity = 1, total = BigDecimal("129"), sentToKitchenAt = null),
            OrderDetailItem(id = "i3", productName = "Cerveza Corona", quantity = 1, total = BigDecimal("45"), sentToKitchenAt = null),
        ),
    )
    // D10 (3-nov, N86): la ronda decía «11:21» cuando eran las 05:21: se pintaba el desfase que trae el servidor.
    @Test fun `la hora de la ronda sale en la hora del negocio`() {
        val mexico = com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO
        assertThat(roundLabel("2026-11-03T11:21:00.000Z", 2, mexico)).isEqualTo("Ronda 2 · 05:21")
        assertThat(roundLabel("2026-11-03T11:21:00+00:00", 2, mexico)).isEqualTo("Ronda 2 · 05:21")
        assertThat(roundLabel("2026-11-03T11:21:00Z", 1, java.time.ZoneOffset.ofHours(-7))).isEqualTo("Ronda 1 · 04:21")
    }

    @Test fun `una ronda sin hora legible sigue diciendo su numero`() {
        val mexico = com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO
        assertThat(roundLabel(null, 3, mexico)).isEqualTo("Ronda 3")
        assertThat(roundLabel("ayer", 3, mexico)).isEqualTo("Ronda 3")
    }
    // Codex r1 (D10): «Acciones por revisar» usaba la zona del aparato, y una N86 o una PAX traen reglas viejas.
    @Test fun `la hora de una accion por revisar tambien sale en la hora del negocio`() {
        val instante = java.time.Instant.parse("2026-11-03T11:21:00Z").toEpochMilli()
        assertThat(formatQuarantineTime(instante, com.jaac.avoqado_tpv.core.util.VenueTimeZone.MEXICO)).endsWith("05:21")
        assertThat(formatQuarantineTime(instante, java.time.ZoneOffset.ofHours(-7))).endsWith("04:21")
    }

    /**
     * D4 (N86, 10-nov): la hoja de cortesía se cierra con el contador del ViewModel, no con la bajada de `isComping`
     * (que Compose no ve si la cortesía termina dentro del mismo toque). Prueba estática, como
     * `CheckoutScreenErrorConLaHojaTest`: el repo no corre `createComposeRule` en las pruebas de JVM.
     */
    @Test
    fun D4_la_hoja_de_cortesia_se_cierra_con_el_contador_y_no_con_isComping() {
        val pantalla = java.io.File("src/main/java/com/jaac/avoqado_tpv/features/tables/presentation/TableOrderScreen.kt").readText()
        assertThat(pantalla).doesNotContain("LaunchedEffect(isComping)")
        val i = pantalla.indexOf("LaunchedEffect(compTerminadas) {")
        assertThat(i).isAtLeast(0)
        val efecto = pantalla.substring(i, pantalla.indexOf("\n    }", i))
        assertThat(efecto).contains("showCompSheet = false")
    }

    /** hz:9a3fa1e1:D4: con algo por sincronizar el total no es el de verdad, y el botón lo prometía. */
    @Test
    fun D4_el_boton_de_la_cuenta_solo_promete_un_importe_si_ya_esta_todo() {
        assertThat(textoDeCobrarLaCuenta(BigDecimal("1119.00"), faltaPorSubir = false)).isEqualTo("Cobrar $1,119.00")
        assertThat(textoDeCobrarLaCuenta(BigDecimal("1119.00"), faltaPorSubir = true)).isEqualTo("Cobrar")
        assertThat(textoDeCobrarLaCuenta(BigDecimal.ZERO, faltaPorSubir = false)).isEqualTo("Cerrar cuenta")
    }

    /**
     * D4 (Codex r1 y r2): el aviso de error también se vuelve a mostrar cuando termina una cortesía, para que la 2.ª
     * negada con el mismo texto (el 1.er aviso aún en pantalla) salga completa. Se sigue vaciando DESPUÉS de mostrarse:
     * vaciarlo antes lo perdía si la pantalla se recreaba (Codex r2).
     */
    @Test
    fun D4_el_aviso_de_error_tambien_se_repite_al_terminar_la_cortesia_y_se_vacia_despues_de_mostrarse() {
        val pantalla = java.io.File("src/main/java/com/jaac/avoqado_tpv/features/tables/presentation/TableOrderScreen.kt").readText()
        assertThat(pantalla).contains("val cortesias = compTerminadas")
        val i = pantalla.indexOf("LaunchedEffect(error, cortesias) {")
        assertThat(i).isAtLeast(0)
        val efecto = pantalla.substring(i, pantalla.indexOf("\n    }", i))
        val avisar = efecto.indexOf("snackbarHostState.avisar(it)")
        val vaciar = efecto.indexOf("viewModel.consumeError(it, cortesias)")
        assertThat(avisar).isAtLeast(0)
        assertThat(vaciar).isGreaterThan(avisar)
    }
}
