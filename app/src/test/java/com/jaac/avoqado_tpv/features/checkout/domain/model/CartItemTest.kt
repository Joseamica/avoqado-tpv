package com.jaac.avoqado_tpv.features.checkout.domain.model

import com.jaac.avoqado_tpv.core.domain.automaticos.EN_HORA_FELIZ
import com.jaac.avoqado_tpv.core.domain.automaticos.ponDeLaTabla
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.checkout.horaFeliz
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** hz:2eb4740a:D13 · El descuento que se pone solo, en un renglón de Cobrar. */
class CartItemTest {

    private fun cafe(porcentaje: Double = 20.0, centavos: Int = 5000, extra: Int = 0, cantidad: Int = 1) = CartItem(
        type = CartItemType.ProductItem("p-1"), name = "Café", unitPriceCents = centavos, quantity = cantidad,
        selectedModifiers = if (extra == 0) emptyList() else listOf(SelectedModifier("g-1", "Leche", "m-1", "Avena", extra)),
        automatico = horaFeliz.copy(porcentaje = porcentaje),
    )

    @Test
    fun `el renglon vale menos y su bruto no cambia`() {
        assertEquals(listOf(5000, 1000, 4000), cafe().run { listOf(grossLineCents(), rebajaAutomaticaCents, totalPriceCents) })
        assertEquals(8000, cafe(cantidad = 2).totalPriceCents)
    }

    @Test
    fun `duerme con una cortesia, un descuento del renglon o un precio a mano, y al quitarlos vuelve`() {
        for ((tapado, total) in listOf(
            cafe().copy(isCortesia = true, cortesiaReason = "VIP") to 0,
            cafe().copy(itemDiscountId = "d-1") to 5000,
            cafe().copy(priceAdjustmentCents = 3000) to 3000,
        )) {
            assertNull(tapado.automaticoVigente)
            assertEquals(total, tapado.totalPriceCents)
            val destapado = tapado.copy(isCortesia = false, cortesiaReason = null, itemDiscountId = null, priceAdjustmentCents = null)
            assertEquals(4000, destapado.totalPriceCents)
        }
    }

    @Test
    fun `quitado no rebaja y uno que rebaja cero centavos no cuenta`() {
        assertEquals(5000, cafe().copy(automaticoQuitado = true).totalPriceCents)
        assertNull(cafe().copy(automaticoQuitado = true).automaticoVigente)
        assertNull(cafe(porcentaje = 0.01, centavos = 1000).automaticoVigente)
    }

    private fun comprobar(porcentaje: Double, item: CartItem, bruto: Int, rebaja: Int) =
        assertEquals("$porcentaje % de $bruto", Triple(bruto, rebaja, bruto - rebaja), Triple(item.grossLineCents(), item.rebajaAutomaticaCents, item.totalPriceCents))

    /** Las cuentas que el SERVIDOR aceptó de verdad (`automaticoEnLaTerminal.integration.test.ts`). */
    @Test
    fun `los centavos del renglon son los que cobra el SERVIDOR`() {
        comprobar(12.5, cafe(12.5, 3333), 3333, 417)
        comprobar(15.0, cafe(15.0, 3335, cantidad = 3), 10005, 1501)
        comprobar(99.5, cafe(99.5, 100), 100, 100)
        comprobar(0.01, cafe(0.01, 1000), 1000, 0)
        comprobar(15.0, cafe(15.0, 5000, extra = 777), 5777, 867)
        comprobar(12.5, cafe(12.5, 1999, cantidad = 7), 13993, 1749)
        comprobar(5.1, cafe(5.1, 1500), 1500, 76) // en punto flotante: 76.5 queda un pelo abajo
    }

    /** La tabla de `calculateDiscountCents`, con el redondeo de medio centavo. */
    @Test
    fun `los centavos son los de calculateDiscountCents`() = listOf(
        Triple(18270, 15.0, 2741), Triple(2135, 10.0, 214), Triple(375, 9.2, 34), Triple(3333, 33.33, 1111), Triple(20000, 12.5, 2500),
        Triple(105, 50.0, 53), Triple(5, 10.0, 1), Triple(4, 10.0, 0),
    ).forEach { (base, porcentaje, rebaja) -> comprobar(porcentaje, cafe(porcentaje, base), base, rebaja) }

    // --- hz:2eb4740a:D14: al elegir, quitar o cambiar al cliente

    private val feliz = cafe().copy(agregadoEn = EN_HORA_FELIZ, automatico = horaFeliz.copy(id = "HF", agregadoEn = EN_HORA_FELIZ))

    @Before @After fun limpiar() = VenueTimeZone.invalidateCache()

    /** Lo tapado no se ve, pero es lo que vuelve al deshacer la cortesía o el precio a mano: ya tiene que ser el de este cliente. */
    @Test
    fun `al cambiar de cliente tambien se decide por debajo de una cortesia, un descuento del renglon o un precio a mano`() {
        for ((tapado, total) in listOf(
            feliz.copy(isCortesia = true, cortesiaReason = "VIP") to 0,
            feliz.copy(itemDiscountId = "d-1") to 5000,
            feliz.copy(priceAdjustmentCents = 9000) to 9000, // sobre 9000 ganaría el 20 %; al deshacerlo vuelve a costar 5000
        )) {
            val conCliente = tapado.alCambiarDeCliente(ponDeLaTabla(), "C")
            assertEquals("C12" to "C", conCliente.automatico?.id to conCliente.automatico?.grupoId)
            assertEquals(total, conCliente.totalPriceCents)
        }
    }

    @Test
    fun `al cambiar de cliente cuenta el renglon completo, y recuerda lo que se le quito`() {
        val conExtra = feliz.copy(selectedModifiers = cafe(extra = 2000).selectedModifiers)
        assertEquals(conExtra, conExtra.alCambiarDeCliente(ponDeLaTabla(), "C")) // 20 % de $70 contra $12
        assertEquals(15000 - 3600, feliz.copy(quantity = 3).alCambiarDeCliente(ponDeLaTabla(), "C").totalPriceCents)

        val quitado = feliz.copy(automaticoQuitado = true).alCambiarDeCliente(ponDeLaTabla(), "A")
        assertEquals(Triple("A30", false, setOf("HF")), Triple(quitado.automatico?.id, quitado.automaticoQuitado, quitado.automaticosQuitados))
        assertEquals(3500, quitado.totalPriceCents)
    }

    @Test
    fun `un importe libre no cambia con el cliente`() {
        val libre = CartItem(type = CartItemType.CustomAmount, name = "Importe", unitPriceCents = 5000)
        assertEquals(libre, libre.alCambiarDeCliente(ponDeLaTabla(), "A"))
    }
}
