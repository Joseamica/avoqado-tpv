package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsNode
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.data.CuentaParaSeparar
import com.jaac.avoqado_tpv.features.tables.data.RenglonDeCuenta
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailModifier
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal

/** hz:14c40593:D5: la hoja con la que el MESERO elige lo que se va a una cuenta nueva. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
class SplitOrderSheetTest {

    private val tacos = RenglonDeCuenta("tacos", "Tacos", 1, 11_880)
    private val refresco = RenglonDeCuenta("refresco", "Refresco", 1, 3_960)
    private val pozole = RenglonDeCuenta("pozole", "Pozole", 1, 8_910)
    private val mesa4 = CuentaParaSeparar(listOf(tacos, refresco, pozole), sinAjustes = false, cobrable = true)

    private val hoja = mutableStateOf(HojaDeSeparar(mesa4))
    private var separados: Set<String>? = null

    @After
    fun cerrar() = cerrarPantallas()

    private fun abrir(productos: List<OrderDetailItem> = emptyList()) =
        nodos(enVentana = true) { SplitOrderSheet(hoja.value, productos, onDismiss = {}, onConfirm = { separados = it }) }

    private fun tocar(texto: String) = laVentanaAhora().queSeTocan().single { it.dice(texto) }.tocar()
    private fun boton(texto: String): SemanticsNode = laVentanaAhora().queSeTocan().single { it.dice(texto) }

    @Test
    fun D5_el_boton_dice_que_falta_o_cuanto_se_va_a_cobrar() {
        abrir()
        assertThat(boton("Elige qué productos").apagado()).isTrue()

        tocar("1× Refresco")
        tocar("1× Pozole")
        assertThat(boton("Separar y cobrar $128.70").apagado()).isFalse()

        tocar("1× Tacos")
        assertThat(boton("Deja al menos uno en esta cuenta").apagado()).isTrue()

        tocar("1× Tacos")
        tocar("Separar y cobrar $128.70")
        assertThat(separados).containsExactly("refresco", "pozole")
    }

    @Test
    fun D5_mientras_separa_no_se_cambia_lo_elegido() {
        abrir()
        tocar("1× Refresco")
        hoja.value = hoja.value.copy(separando = true)

        assertThat(laVentanaAhora().textos()).contains("Separando la cuenta…")
        tocar("1× Pozole")
        hoja.value = hoja.value.copy(separando = false)
        assertThat(laVentanaAhora().textos()).contains("Separar y cobrar $39.60")
    }

    /** Se mandaba también el que ya no está y el SERVIDOR rechazaba todo; y sin decirlo, el importe bajaba solo. */
    @Test
    fun P1_si_otro_aparato_se_lleva_uno_elegido_lo_dice_y_manda_solo_lo_que_sigue() {
        abrir()
        tocar("1× Refresco")
        tocar("1× Pozole")

        hoja.value = HojaDeSeparar(mesa4.copy(renglones = listOf(tacos, refresco)))
        assertThat(laVentanaAhora().textos()).contains(SE_MOVIO_UN_PRODUCTO)
        tocar("Separar y cobrar $39.60")
        assertThat(separados).containsExactly("refresco")

        tocar("1× Refresco") // ya vio el aviso y siguió eligiendo
        assertThat(laVentanaAhora().textos()).doesNotContain(SE_MOVIO_UN_PRODUCTO)
    }

    @Test
    fun D5_un_combo_se_va_completo_o_se_queda_completo() {
        hoja.value = HojaDeSeparar(mesa4.copy(renglones = listOf(tacos, refresco.copy(combo = "combo-1"), pozole.copy(combo = "combo-1"))))
        abrir()

        tocar("1× Pozole")
        assertThat(laVentanaAhora().textos()).contains("Separar y cobrar $128.70")

        tocar("1× Refresco")
        assertThat(laVentanaAhora().textos()).contains("Elige qué productos")
    }

    /** Cada producto trae su parte del descuento y del servicio, no su precio del menú; y dos iguales se distinguen por sus extras. */
    @Test
    fun D5_cada_renglon_trae_lo_que_le_toca_del_total_y_sus_extras() {
        val deLaCuenta = OrderDetailItem("tacos", productName = "Tacos", total = BigDecimal("120.00"), modifiers = listOf(OrderDetailModifier(name = "Salsa verde")))
        val textos = abrir(listOf(deLaCuenta)).textos()

        assertThat(textos).containsAtLeast("$118.80", "$39.60", "$89.10", "Con descuentos y servicio incluidos.")
        assertThat(textos).doesNotContain("$120.00")
        assertThat(textos.any { "Salsa verde" in it }).isTrue()

        hoja.value = HojaDeSeparar(mesa4.copy(sinAjustes = true))
        assertThat(laVentanaAhora().textos()).doesNotContain("Con descuentos y servicio incluidos.")
    }

    /** hz:2eb4740a:D13: con sólo el descuento de un producto la cuenta es «sin ajustes», pero su importe ya no es el del menú: se explica. */
    @Test
    fun D13_si_un_producto_sale_rebajado_se_dice_por_que() {
        hoja.value = HojaDeSeparar(mesa4.copy(sinAjustes = true))
        val rebajado = OrderDetailItem("tacos", productName = "Tacos", total = BigDecimal("148.50"), chargedTotal = BigDecimal("118.80"))

        assertThat(abrir(listOf(rebajado)).textos()).containsAtLeast("$118.80", "Con descuentos y servicio incluidos.")
    }

    /** Un SERVIDOR de antes no reparte el total: se ven los precios de hoy y no se promete un importe. */
    @Test
    fun D5_si_no_se_sabe_la_parte_de_cada_uno_no_se_promete_el_importe() {
        hoja.value = HojaDeSeparar(mesa4.copy(renglones = mesa4.renglones.map { it.copy(parteCents = null) }))
        val precios = mesa4.renglones.map { OrderDetailItem(it.id, productName = it.nombre, total = BigDecimal("100.00")) }

        assertThat(abrir(precios).textos()).contains("$100.00")
        assertThat(laVentanaAhora().textos()).doesNotContain("Con descuentos y servicio incluidos.")
        tocar("1× Refresco")
        assertThat(boton("Separar y cobrar").apagado()).isFalse()
    }

    /** hz:2eb4740a:D13: sin la parte de cada uno, por lo menos el precio ya con su descuento. */
    @Test
    fun D13_sin_la_parte_de_cada_uno_sale_lo_que_se_cobra_por_el_producto() {
        hoja.value = HojaDeSeparar(mesa4.copy(renglones = mesa4.renglones.map { it.copy(parteCents = null) }))
        val rebajado = OrderDetailItem("tacos", productName = "Tacos", total = BigDecimal("120.00"), chargedTotal = BigDecimal("96.00"))

        val textos = abrir(listOf(rebajado)).textos()
        assertThat(textos).contains("$96.00")
        assertThat(textos).doesNotContain("$120.00")
    }

    @Test
    fun D5_sin_internet_dice_como_se_cobra_y_un_no_del_SERVIDOR_se_lee_en_la_hoja() {
        hoja.value = HojaDeSeparar(mesa4, sinRed = true)
        assertThat(abrir().textos()).contains(SEPARAR_SIN_RED)

        hoja.value = HojaDeSeparar(mesa4, fallo = "Uno de los productos ya no está en esta cuenta.")
        assertThat(laVentanaAhora().textos()).contains("Uno de los productos ya no está en esta cuenta.")
    }
}
