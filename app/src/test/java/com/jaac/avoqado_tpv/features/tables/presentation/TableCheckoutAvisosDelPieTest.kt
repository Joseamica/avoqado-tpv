package com.jaac.avoqado_tpv.features.tables.presentation

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.features.tables.data.CUENTA_SE_ACTUALIZA
import com.jaac.avoqado_tpv.features.tables.data.MESA_COBRO_POR_REVISAR
import com.jaac.avoqado_tpv.features.tables.data.MESA_COBRO_SIN_SINCRONIZAR
import com.jaac.avoqado_tpv.features.tables.data.SALDO_NO_RECUPERADO
import com.jaac.avoqado_tpv.features.tables.data.SIN_CUENTA_SIN_RED
import com.jaac.avoqado_tpv.features.tables.data.SaldoSinRed
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_REGISTRANDOSE
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_SIN_REGISTRAR
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_SUBIENDOSE
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderStaffSummary
import org.junit.Test
import java.math.BigDecimal

/**
 * D17 (PAX del laboratorio, 17-nov): en «Cobrar» de una mesa, con un cobro con tarjeta de esa cuenta todavía en la cola,
 * el pie enseñaba DOS veces seguidas «Un cobro con tarjeta de esta cuenta todavía no sube al servidor…»: una como el aviso
 * (con «Reintentar») y otra como la razón de «Tarjeta no disponible». Los dos salen de `pendienteSinSubir`. Una sola razón a
 * la vez: si la de la tarjeta es la misma que el aviso, no se repite. Cuándo se bloquean los botones no cambia.
 */
class TableCheckoutAvisosDelPieTest {

    private val falta = BigDecimal("78.00")
    private val cuentaLeida = OrderDetail(id = "orden-1", total = BigDecimal("118.00"), amountLeft = falta)

    private fun conAlgoSinSubir(motivo: String) = TableCheckoutState(
        isLoading = false,
        check = cuentaLeida,
        remaining = falta,
        pendienteSinSubir = motivo,
    )

    /** hz:9a3fa1e1:D4 (N86, 23-dic): con 5200 escritos en una cuenta de $1,290, el botón cobraba $1,290 y nada decía por qué. */
    @Test
    fun D4_un_monto_mayor_a_lo_que_se_debe_dice_cuanto_falta() {
        fun aviso(monto: String, debe: BigDecimal = falta) =
            avisoDelMonto(TableCheckoutState(isLoading = false, check = cuentaLeida, remaining = debe, customAmountInput = monto))

        assertThat(aviso("5200")).isEqualTo("Sólo faltan $78.00 por cobrar")
        assertThat(aviso("78")).isNull()
        assertThat(aviso("")).isNull()
        assertThat(aviso("12.505")).isEqualTo(ESCRIBE_PESOS)
        assertThat(aviso("10", debe = BigDecimal.ZERO)).isNull() // todavía no se sabe cuánto se debe
    }

    @Test
    fun D17_con_un_cobro_con_tarjeta_subiendose_el_aviso_sale_una_sola_vez_y_con_reintentar() {
        val state = conAlgoSinSubir(TARJETA_SUBIENDOSE)

        val pie = avisosDelPie(state, cardSupportsThisSplit = true)

        assertThat(pie.aviso).isEqualTo(TARJETA_SUBIENDOSE)
        assertThat(pie.puedeReintentar).isTrue()
        assertThat(pie.razonDeLaTarjeta).isNull()
        // Los dos botones siguen apagados, igual que antes.
        assertThat(state.cardPaymentEnabled).isFalse()
        assertThat(state.efectivoBloqueadoPor).isEqualTo(TARJETA_SUBIENDOSE)
    }

    @Test
    fun D17_ningun_otro_motivo_de_algo_sin_subir_se_repite_en_el_pie() {
        listOf(TARJETA_REGISTRANDOSE, TARJETA_SIN_REGISTRAR, MESA_COBRO_SIN_SINCRONIZAR, MESA_COBRO_POR_REVISAR).forEach { motivo ->
            val state = conAlgoSinSubir(motivo)

            val pie = avisosDelPie(state, cardSupportsThisSplit = true)

            assertThat(pie.aviso).isEqualTo(motivo)
            assertThat(pie.puedeReintentar).isTrue()
            assertThat(pie.razonDeLaTarjeta).isNull()
            assertThat(state.cardPaymentEnabled).isFalse()
        }
    }

    @Test
    fun D17_con_un_descuento_en_camino_la_cuenta_se_actualiza_sale_una_sola_vez() {
        val state = TableCheckoutState(isLoading = false, check = cuentaLeida, remaining = falta, cambiosEnCamino = 1)

        val pie = avisosDelPie(state, cardSupportsThisSplit = true)

        assertThat(pie.aviso).isEqualTo(CUENTA_SE_ACTUALIZA)
        assertThat(pie.puedeReintentar).isFalse()
        assertThat(pie.razonDeLaTarjeta).isNull()
        assertThat(state.cardPaymentEnabled).isFalse()
    }

    @Test
    fun D17_mientras_se_vuelve_a_leer_la_cuenta_el_motivo_se_sigue_viendo_una_vez() {
        // El aviso espera a que termine la lectura; mientras, la razón de la tarjeta lo dice (sin Reintentar), como hoy.
        val state = conAlgoSinSubir(TARJETA_SUBIENDOSE).copy(isLoading = true)

        val pie = avisosDelPie(state, cardSupportsThisSplit = true)

        assertThat(pie.aviso).isNull()
        assertThat(pie.razonDeLaTarjeta).isEqualTo(TARJETA_SUBIENDOSE)
    }

    @Test
    fun D17_razones_distintas_se_siguen_viendo_las_dos() {
        val state = conAlgoSinSubir(TARJETA_SUBIENDOSE).copy(isOnline = false)

        val pie = avisosDelPie(state, cardSupportsThisSplit = true)

        assertThat(pie.aviso).isEqualTo(TARJETA_SUBIENDOSE)
        assertThat(pie.razonDeLaTarjeta).isEqualTo("Necesita conexión")
    }

    @Test
    fun D17_la_tarjeta_que_no_admite_la_division_sigue_diciendo_por_que() {
        val state = TableCheckoutState(isLoading = false, check = cuentaLeida, remaining = falta)

        val pie = avisosDelPie(state, cardSupportsThisSplit = false)

        assertThat(pie.aviso).isNull()
        assertThat(pie.razonDeLaTarjeta).isEqualTo("Sólo cobra la cuenta completa")
    }

    @Test
    fun D17_tras_entregar_una_tarjeta_el_aviso_de_revisar_sale_y_la_tarjeta_no_agrega_nada() {
        val state = TableCheckoutState(
            isLoading = false,
            check = cuentaLeida,
            remaining = falta,
            saldoPorConfirmar = true,
            revisandoSaldo = false,
        )

        val pie = avisosDelPie(state, cardSupportsThisSplit = true)

        assertThat(pie.aviso).isEqualTo(state.avisoDeSaldoPorConfirmar)
        assertThat(pie.puedeReintentar).isTrue()
        assertThat(pie.razonDeLaTarjeta).isNull()
    }

    @Test
    fun D19_mesa_abierta_sin_red_cuyo_saldo_no_se_pudo_leer_ofrece_reintentar() {
        // Codex r2 #4: tras un cobro rechazado o en duda, la mesa abierta sin red recalcula su saldo de la cola; si la cola no se
        // pudo leer, quedaba en gris sin salida.
        val state = TableCheckoutState(isLoading = false, isProvisional = true, saldoSinRed = SaldoSinRed.EnGris(SALDO_NO_RECUPERADO))

        val pie = avisosDelPie(state, cardSupportsThisSplit = true)

        assertThat(pie.aviso).isEqualTo(SALDO_NO_RECUPERADO)
        assertThat(pie.puedeReintentar).isTrue()
    }

    @Test
    fun D19_mesa_abierta_sin_red_por_revisar_no_ofrece_reintentar() {
        // Releer no la arregla: la resuelve un gerente en «Acciones rechazadas».
        val state = TableCheckoutState(isLoading = false, isProvisional = true, saldoSinRed = SaldoSinRed.EnGris(MESA_COBRO_POR_REVISAR))

        assertThat(avisosDelPie(state, cardSupportsThisSplit = true).puedeReintentar).isFalse()
    }

    @Test
    fun D2b3_mientras_carga_dice_Cargando_y_no_sin_conexion() {
        assertThat(subtituloDelCobro(TableCheckoutState())).isEqualTo("Cargando…")
        // hz:9a3fa1e1:D4: por qué no hay saldo lo dice la pantalla, una sola vez.
        assertThat(subtituloDelCobro(TableCheckoutState(isLoading = false, isOnline = false))).isNull()
        assertThat(subtituloDelCobro(conAlgoSinSubir("x"))).isEqualTo("Restante $78.00")
    }

    /** hz:9a3fa1e1:D4 (N86 sin internet, 22-dic): salía dos veces, junto a una división y una propina que no servían y dos botones apagados. */
    @Test
    fun D4_sin_la_cuenta_ni_su_saldo_sale_una_sola_razon() {
        val sinInternet = sinNadaQueCobrar(TableCheckoutState(isLoading = false, isOnline = false))
        assertThat(sinInternet?.aviso).isEqualTo(SIN_CUENTA_SIN_RED)
        assertThat(sinInternet?.puedeReintentar).isTrue()

        // N86 con el SERVIDOR colgado (23-dic): ~1 min de «Cargando cuenta…» cuando la franja ya decía «Sin conexión con Avoqado».
        listOf(TableCheckoutState(servidorContesta = false), TableCheckoutState(isOnline = false)).forEach { leyendo ->
            assertThat(sinNadaQueCobrar(leyendo)?.aviso).isEqualTo(SIN_CUENTA_SIN_RED)
            assertThat(subtituloDelCobro(leyendo)).isNull()
            assertThat(sinNadaQueCobrar(leyendo.copy(pendienteSinSubir = MESA_COBRO_SIN_SINCRONIZAR))?.aviso).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        }

        val porRevisar = sinNadaQueCobrar(TableCheckoutState(isLoading = false, isProvisional = true, saldoSinRed = SaldoSinRed.EnGris(MESA_COBRO_POR_REVISAR)))
        assertThat(porRevisar?.aviso).isEqualTo(MESA_COBRO_POR_REVISAR)
        assertThat(porRevisar?.puedeReintentar).isFalse()
    }

    /** Auditoría r2 #1: sólo decía «No se pudo cargar la cuenta», y el MESERO podía pedirle el dinero otra vez al cliente. */
    @Test
    fun D4_sin_la_cuenta_y_con_un_cobro_propio_sin_subir_la_razon_es_ese_cobro() {
        listOf(TARJETA_SUBIENDOSE, TARJETA_SIN_REGISTRAR, MESA_COBRO_SIN_SINCRONIZAR, MESA_COBRO_POR_REVISAR).forEach { motivo ->
            listOf(true, false).forEach { conRed ->
                val pie = sinNadaQueCobrar(TableCheckoutState(isLoading = false, isOnline = conRed, pendienteSinSubir = motivo))
                assertThat(pie?.aviso).isEqualTo(motivo)
                assertThat(pie?.puedeReintentar).isTrue()
            }
        }
    }

    @Test
    fun D4_con_la_cuenta_o_su_saldo_la_pantalla_de_cobrar_sale_completa() {
        val sinInternet = TableCheckoutState(isLoading = false, isOnline = false)
        val abiertaAqui = TableCheckoutState(isLoading = false, isOnline = false, isProvisional = true)
        listOf(
            "cargando" to TableCheckoutState(),
            "con la cuenta leída" to sinInternet.copy(check = cuentaLeida, remaining = falta),
            "abierta aquí, calculando su saldo" to abiertaAqui,
            "abierta aquí, con su saldo" to abiertaAqui.copy(saldoSinRed = SaldoSinRed.Conocido(rondas = falta, cobrado = BigDecimal.ZERO), remaining = falta),
            // Esperan un «Entendido», que está en el pie.
            "con un aviso del cobro" to sinInternet.copy(avisoDelCobro = "No se confirmó el cobro"),
            "con un descuento sin conexión" to sinInternet.copy(descuentoSinConexion = "El descuento necesita internet"),
        ).forEach { (caso, state) -> assertWithMessage(caso).that(sinNadaQueCobrar(state)).isNull() }
    }

    @Test
    fun D2b3_la_mesa_de_otro_mesero_se_dice_una_sola_vez() {
        val deOtro = TableCheckoutState(
            isLoading = false,
            check = cuentaLeida.copy(servedBy = OrderStaffSummary(id = "ana", firstName = "Ana")),
            remaining = falta,
            propiedad = TablesRepository.TableOwnership(enforced = true, canManageAll = false, staffId = "yo"),
        )
        val motivo = "Mesa de Ana: tu puesto no puede cobrar mesas de otro mesero."
        val pie = avisosDelPie(deOtro, cardSupportsThisSplit = true)

        assertThat(pie.aviso).isEqualTo(motivo)
        // Codex r3 #2: se la pueden regresar; sin «Reintentar» había que salir y volver a entrar.
        assertThat(pie.puedeReintentar).isTrue()
        assertThat(pie.razonDeLaTarjeta).isNull()
        assertThat(avisoDelCobroVisible(deOtro.copy(avisoDelCobro = motivo))).isNull()
        assertThat(avisoDelCobroVisible(deOtro.copy(avisoDelCobro = "Otro aviso"))).isEqualTo("Otro aviso")
    }

    @Test
    fun D2b3_si_otra_caja_la_cobro_o_la_cancelo_el_pie_dice_por_que_ya_no_se_cobra() {
        val cobrada = TableCheckoutState(isLoading = false, check = cuentaLeida.copy(paymentStatus = "PAID"), remaining = BigDecimal.ZERO)
        val pie = avisosDelPie(cobrada, cardSupportsThisSplit = true)
        assertThat(pie.aviso).isEqualTo("Esta cuenta ya está cobrada.")
        assertThat(pie.puedeReintentar).isFalse()
        assertThat(avisosDelPie(cobrada.copy(check = cuentaLeida.copy(status = "CANCELLED")), true).aviso).isEqualTo("Esta cuenta se canceló.")

        // Con el aviso del toque ya puesto, o si la cobró esta misma pantalla (sale el recibo), no se repite.
        assertThat(avisosDelPie(cobrada.copy(avisoDelCobro = CUENTA_COBRADA_EN_OTRO_APARATO), true).aviso).isNull()
        assertThat(avisosDelPie(cobrada.copy(tableReleased = true), true).aviso).isNull()
        assertThat(avisosDelPie(cobrada.copy(check = cuentaLeida, remaining = falta), true).aviso).isNull()
    }
}
