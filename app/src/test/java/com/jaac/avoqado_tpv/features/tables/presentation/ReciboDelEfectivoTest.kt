package com.jaac.avoqado_tpv.features.tables.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.payment.data.ImpresoraDelCobroEnEfectivo
import com.jaac.avoqado_tpv.features.payment.data.TicketDeEfectivo
import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
import com.jaac.avoqado_tpv.features.payment.domain.model.DescuentoConNombre
import com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailModifier
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDiscountLine
import com.jaac.avoqado_tpv.features.tables.domain.model.RenglonDeLaTarjeta
import com.jaac.avoqado_tpv.features.tables.domain.model.TarjetaDeLaCuenta
import com.jaac.avoqado_tpv.soltarMain
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal

/** hz:9a3fa1e1:D4 (22-dic): el ticket en papel de un cobro en EFECTIVO de una mesa; antes sólo lo imprimía la tarjeta. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReciboDelEfectivoTest {

    private val impresora = mockk<ImpresoraDelCobroEnEfectivo>()
    private val ajustes = mockk<TpvSettingsRepository> { every { getCurrentSettings() } returns TpvSettings.DEFAULT }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        coEvery { impresora.hayImpresora() } returns true
        coEvery { impresora.imprimir(any()) } returns Result.success(Unit)
    }

    @After
    fun tearDown() {
        soltarMain()
    }

    private val cafe = OrderDetailItem(
        id = "i1", productName = "Café", quantity = 2, total = BigDecimal("90.00"), notes = "sin azúcar",
        modifiers = listOf(OrderDetailModifier(id = "m1", name = "Leche de avena", price = BigDecimal("10.00"))),
    )
    private val queso = OrderDetailItem(id = "i2", productName = "Queso", unitPrice = BigDecimal("128.57"), total = BigDecimal("45.00"), weightQuantity = 0.350)
    private val pan = OrderDetailItem(id = "i3", productName = "Pan", total = BigDecimal("0.00"), isCortesia = true)

    /** $135.00 de productos, 10 % de descuento y $20.00 de descorche: $141.50. */
    private val cuenta = OrderDetail(
        id = "orden-1",
        total = BigDecimal("141.50"),
        items = listOf(cafe, queso, pan),
        tarjeta = TarjetaDeLaCuenta(
            total = BigDecimal("141.50"),
            renglones = listOf(
                RenglonDeLaTarjeta("SUBTOTAL", null, "Subtotal", BigDecimal("135.00")),
                RenglonDeLaTarjeta("DESCUENTO", "d1", "Cliente frecuente", BigDecimal("-13.50")),
                RenglonDeLaTarjeta("CARGO", "c1", "Descorche", BigDecimal("20.00")),
            ),
        ),
    )

    private fun recibo(importe: String, cuenta: OrderDetail? = this.cuenta, propina: String = "0.00", enCola: Boolean = false) = CashReceiptSummary(
        amount = BigDecimal(importe),
        tipAmount = BigDecimal(propina),
        totalAmount = BigDecimal(importe) + BigDecimal(propina),
        orderNumber = "ORD-1700000000193",
        receiptUrl = "https://example.com/r/demo".takeIf { !enCola },
        autofacturaAvailable = true,
        queued = enCola,
        isSettlingPayment = true,
        cuenta = cuenta,
    )

    @Test
    fun D4_quien_paga_la_cuenta_entera_se_lleva_sus_productos_con_su_descuento_y_su_cargo() {
        val papel = ticketDelEfectivo(recibo("141.50", propina = "12.50"))

        assertThat(papel.total).isEqualTo(BigDecimal("154.00"))
        assertThat(papel.propina).isEqualTo(BigDecimal("12.50"))
        assertThat(papel.renglones.map { "${it.cantidad} ${it.nombre} ${it.importe}" })
            .containsExactly("2 Café 90.00", "1 Queso 45.00", "1 Pan 0.00").inOrder()
        assertThat(papel.renglones.map { it.kilos to it.precioPorKilo }[1]).isEqualTo(0.350 to BigDecimal("128.57")) // hz:2d85d6fc:D1
        assertThat(papel.renglones.first().extras).containsExactly(TicketDeEfectivo.Extra("Leche de avena", BigDecimal("10.00")))
        assertThat(papel.renglones.first().nota).isEqualTo("sin azúcar")
        assertThat(papel.renglones.last().cortesia).isTrue()
        assertThat(papel.descuentos).containsExactly(DescuentoConNombre("Cliente frecuente", BigDecimal("13.50")))
        assertThat(papel.cargo).isEqualTo(BigDecimal("20.00"))

        // El papel cuadra: productos − descuento + cargo + propina = lo que se recibió.
        val suma = papel.renglones.fold(BigDecimal.ZERO) { s, r -> s + r.importe } - papel.descuentos.single().monto + papel.cargo + papel.propina
        assertThat(suma).isEqualToIgnoringScale(papel.total)
    }

    @Test
    fun D4_en_un_abono_el_papel_no_dice_que_esa_persona_pago_todos_los_productos() {
        val primero = ticketDelEfectivo(recibo("70.75"))
        val ultimo = ticketDelEfectivo(recibo("70.75", cuenta = cuenta.copy(paidAmount = BigDecimal("70.75"))))

        listOf(primero, ultimo).forEach { papel ->
            assertThat(papel.total).isEqualTo(BigDecimal("70.75"))
            assertThat(papel.renglones).isEmpty()
            assertThat(papel.descuentos).isEmpty()
            assertThat(papel.cargo).isEqualToIgnoringScale(BigDecimal.ZERO)
        }
    }

    @Test
    fun D4_sin_internet_y_sin_la_cuenta_leida_sale_el_total_y_el_papel_dice_que_esta_guardado() {
        val papel = ticketDelEfectivo(recibo("220.00", cuenta = null, enCola = true))

        assertThat(papel.total).isEqualTo(BigDecimal("220.00"))
        assertThat(papel.sinConexion).isTrue()
        assertThat(papel.url).isNull()
        assertThat(papel.renglones).isEmpty()
    }

    @Test
    fun D4_con_un_servidor_que_no_manda_la_tarjeta_el_descuento_sale_de_la_cuenta() {
        val vieja = cuenta.copy(tarjeta = null, serviceChargeAmount = BigDecimal("20.00"), discountAmount = BigDecimal("13.50"))

        assertThat(ticketDelEfectivo(recibo("141.50", vieja)).descuentos).containsExactly(DescuentoConNombre("Descuento", BigDecimal("13.50")))
        assertThat(ticketDelEfectivo(recibo("141.50", vieja)).cargo).isEqualTo(BigDecimal("20.00"))
        val conNombre = vieja.copy(orderDiscounts = listOf(OrderDiscountLine("d1", "Cliente frecuente", BigDecimal("13.50"))))
        assertThat(ticketDelEfectivo(recibo("141.50", conNombre)).descuentos).containsExactly(DescuentoConNombre("Cliente frecuente", BigDecimal("13.50")))
        assertThat(ticketDelEfectivo(recibo("141.50", vieja.copy(discountAmount = BigDecimal.ZERO))).descuentos).isEmpty()
    }

    /** hz:2eb4740a:D13: cada producto rebajado trae su «Hora feliz»; en el papel es un solo renglón con la suma. */
    @Test
    fun D13_el_papel_junta_los_descuentos_del_mismo_nombre() {
        val sinTarjeta = cuenta.copy(
            tarjeta = null, discountAmount = BigDecimal("21.00"),
            orderDiscounts = listOf(
                OrderDiscountLine("d1", "Hora feliz", BigDecimal("9.00"), itemId = "i1"),
                OrderDiscountLine("d2", "Cliente frecuente", BigDecimal("7.50")),
                OrderDiscountLine("d3", "Hora feliz", BigDecimal("4.50"), itemId = "i2"),
            ),
        )
        val conTarjeta = cuenta.copy(
            tarjeta = TarjetaDeLaCuenta(
                total = cuenta.total,
                renglones = sinTarjeta.orderDiscounts.map { RenglonDeLaTarjeta("DESCUENTO", it.id, it.name, -it.amount) },
            ),
        )

        for (una in listOf(sinTarjeta, conTarjeta)) {
            assertThat(ticketDelEfectivo(recibo("141.50", una)).descuentos).containsExactly(
                DescuentoConNombre("Hora feliz", BigDecimal("13.50")),
                DescuentoConNombre("Cliente frecuente", BigDecimal("7.50")),
            ).inOrder()
        }
    }

    @Test
    fun D4_dos_toques_a_Imprimir_sacan_un_solo_papel_y_despues_se_puede_repetir() = runTest {
        val saliendo = CompletableDeferred<Result<Unit>>()
        coEvery { impresora.imprimir(any()) } coAnswers { saliendo.await() }
        val vm = ReciboDelEfectivoViewModel(impresora, ajustes)

        vm.imprimir(recibo("141.50"))
        vm.imprimir(recibo("141.50"))

        assertThat(vm.papel.value.imprimiendo).isTrue()
        coVerify(exactly = 1) { impresora.imprimir(any()) }
        saliendo.complete(Result.success(Unit))
        assertThat(vm.papel.value).isEqualTo(EstadoDelPapel(hayImpresora = true, aviso = "Ticket impreso"))

        vm.imprimir(recibo("141.50")) // el cliente quiere otra copia
        coVerify(exactly = 2) { impresora.imprimir(any()) }
    }

    /** Auditoría r1 #5: con un papel que tarda, «Listo» y el siguiente abono llegan antes de que acabe de salir. */
    @Test
    fun D4_el_papel_que_acaba_tarde_no_le_dice_Ticket_impreso_al_cobro_siguiente() = runTest {
        val saliendo = CompletableDeferred<Result<Unit>>()
        coEvery { impresora.imprimir(any()) } coAnswers { saliendo.await() }
        val vm = ReciboDelEfectivoViewModel(impresora, ajustes)
        vm.empezar()
        vm.imprimir(recibo("70.75"))

        vm.empezar()
        saliendo.complete(Result.success(Unit))

        assertThat(vm.papel.value).isEqualTo(EstadoDelPapel(hayImpresora = true))
    }

    @Test
    fun D4_si_no_sale_el_papel_se_dice_por_que_y_el_siguiente_cobro_empieza_limpio() = runTest {
        coEvery { impresora.imprimir(any()) } returns Result.failure(Exception("La impresora no tiene papel"))
        val vm = ReciboDelEfectivoViewModel(impresora, ajustes)

        vm.imprimir(recibo("141.50"))
        assertThat(vm.papel.value.aviso).isEqualTo("La impresora no tiene papel")
        assertThat(vm.papel.value.fallo).isTrue()
        assertThat(vm.papel.value.imprimiendo).isFalse()

        vm.empezar()
        assertThat(vm.papel.value).isEqualTo(EstadoDelPapel(hayImpresora = true))

        coEvery { impresora.imprimir(any()) } returns Result.failure(Exception(""))
        vm.imprimir(recibo("141.50"))
        assertThat(vm.papel.value.aviso).isEqualTo("No se pudo imprimir el ticket")
    }

    @Test
    fun D4_con_Opciones_de_ticket_apagado_el_efectivo_tampoco_ofrece_QR_ni_papel() = runTest {
        val vm = ReciboDelEfectivoViewModel(impresora, ajustes)
        vm.empezar()
        assertThat(vm.papel.value.conTicket).isTrue()

        every { ajustes.getCurrentSettings() } returns TpvSettings.DEFAULT.copy(showReceiptScreen = false)
        vm.empezar() // el siguiente cobro
        assertThat(vm.papel.value.conTicket).isFalse()
    }

    @Test
    fun D4_en_una_terminal_sin_impresora_no_se_ofrece_imprimir() = runTest {
        coEvery { impresora.hayImpresora() } returns false

        assertThat(ReciboDelEfectivoViewModel(impresora, ajustes).papel.value.hayImpresora).isFalse()
    }

    @Test
    fun D4_una_cuenta_regalada_se_cierra_no_se_cobra() {
        assertThat(tituloDelRecibo(recibo("0.00"))).isEqualTo("Cuenta cerrada")
        assertThat(tituloDelRecibo(recibo("141.50"))).isEqualTo("Cobro registrado")
        assertThat(tituloDelRecibo(recibo("141.50", enCola = true))).isEqualTo("Cobro guardado")
    }
}
