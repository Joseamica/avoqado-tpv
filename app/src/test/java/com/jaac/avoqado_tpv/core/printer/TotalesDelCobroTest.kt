package com.jaac.avoqado_tpv.core.printer

import com.jaac.avoqado_tpv.features.ordering.domain.KitchenStatus
import com.jaac.avoqado_tpv.features.ordering.domain.OrderItem
import com.jaac.avoqado_tpv.features.payment.domain.PaymentState
import com.jaac.avoqado_tpv.features.payment.domain.model.DescuentoConNombre
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentReceipt
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IVA por producto, plan 7a, Tarea 6 ronda 1 (A7-R6): el papel del cobro de la PAX cuadra como el de las apps y el del servidor.
 * Antes: «Subtotal» = total − propina (ya neto), «DESC. C/IMP.» siempre (también $0.00) y TOTAL ⇒ con descuento no sumaba.
 */
class TotalesDelCobroTest {

    private fun d(v: String) = BigDecimal(v)

    private fun papel(total: String, propina: String = "0", descuento: String = "0", renglones: List<String> = listOf("90.00", "30.00")) =
        TotalesDelCobro.desdeLoCobrado(d(total), d(propina), d(descuento), renglones.map(::d))

    private fun cuadra(p: TotalesDelCobro.Papel) = (p.subtotal - p.descuento + p.propina).compareTo(p.total) == 0

    private fun texto(p: TotalesDelCobro.Papel) = TotalesDelCobro.renglonesPax(p, LeyendaIva.renglonesDelTicket(esDevolucion = false)).map { it.replace(Regex(" +"), " ") }

    @Test
    fun `PAX money at database limits keeps every digit and currency on one line`() {
        val p = TotalesDelCobro.desdeLoCobrado(d("0.01"), d("0"), d("99999999.98"), listOf(d("99999999.99")))
        val rows = TotalesDelCobro.renglonesPax(p, emptyList())
        assertEquals(listOf("Subtotal: $99,999,999.99 MXN", "Descuento: -$99,999,999.98 MXN"), rows.map { it.replace(Regex(" +"), " ") })
        assertTrue("Money would wrap on PAX: $rows", rows.all { it.length <= 32 && it.endsWith(" MXN") })
    }

    @Test
    fun `P1 venta con descuento - subtotal bruto, descuento y total suman`() {
        val p = papel(total = "100.00", descuento = "20.00")
        assertEquals(0, p.subtotal.compareTo(d("120.00")))
        assertEquals(0, p.descuento.compareTo(d("20.00")))
        assertTrue("no cuadra: $p", cuadra(p))
        assertEquals(
            listOf(
                "Subtotal: $120.00 MXN",
                "Descuento: -$20.00 MXN",
                LeyendaIva.TEXTO,
            ),
            texto(p),
        )
    }

    @Test
    fun `P1 venta con descuento y propina - el orden de las apps y cuadra`() {
        val p = papel(total = "115.00", propina = "15.00", descuento = "20.00")
        assertTrue("no cuadra: $p", cuadra(p))
        assertEquals(
            listOf(
                "Subtotal: $120.00 MXN",
                "Descuento: -$20.00 MXN",
                LeyendaIva.TEXTO,
                "Propina: $15.00 MXN",
            ),
            texto(p),
        )
    }

    @Test
    fun `P1 venta sin descuento - no hay renglon de 0 pesos`() {
        val p = papel(total = "120.00")
        assertTrue(cuadra(p))
        val t = texto(p)
        assertFalse("salió un renglón de descuento en $0.00: $t", t.any { it.startsWith("Descuento") })
        assertEquals(listOf("Subtotal: $120.00 MXN", LeyendaIva.TEXTO), t)
    }

    @Test
    fun `P1 pago parcial - no inventa un descuento ni un subtotal de la cuenta entera`() {
        // Cuenta de $120 con $20 de descuento; este cobro es de $50 (dividido). La terminal no sabe qué parte del descuento le toca.
        val p = papel(total = "50.00", descuento = "20.00")
        assertEquals(0, p.subtotal.compareTo(d("50.00")))
        assertEquals(0, p.descuento.signum())
        assertTrue(cuadra(p))
    }

    @Test
    fun `P1 descuento sin renglones - subtotal es lo cobrado, sin renglon de descuento`() {
        val p = papel(total = "100.00", descuento = "20.00", renglones = emptyList())
        assertEquals(0, p.subtotal.compareTo(d("100.00")))
        assertEquals(0, p.descuento.signum())
        assertTrue(cuadra(p))
    }

    @Test
    fun `P1 cuenta con cargo o IVA aparte que la terminal no ve - renglon unico, no un descuento falso`() {
        // Renglones $100, descuento $10, pero se cobró $105 (la cuenta sumaba $15 de cargo): 100 − 10 ≠ 105 ⇒ sin desglose.
        val p = papel(total = "105.00", descuento = "10.00", renglones = listOf("100.00"))
        assertEquals(0, p.subtotal.compareTo(d("105.00")))
        assertEquals(0, p.descuento.signum())
        assertTrue(cuadra(p))
    }

    /** El código de PrinterManager SIN comentarios. */
    private val codigo = File("src/main/java/com/jaac/avoqado_tpv/core/printer/PrinterManager.kt").readLines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("/*") }
        .joinToString("\n")

    @Test
    fun `P1 la PAX imprime estos totales y ya no el renglon DESC C-IMP`() {
        assertTrue("PrinterManager no arma los totales con TotalesDelCobro", codigo.contains("TotalesDelCobro.desdeLoCobrado("))
        assertTrue("PrinterManager no imprime TotalesDelCobro.renglonesPax", codigo.contains("TotalesDelCobro.renglonesPax("))
        assertFalse("PrinterManager volvió a imprimir «DESC. C/IMP.»", codigo.contains("DESC. C/IMP."))
    }

    @Test
    fun `T11 cargo explicito se separa sin cambiar total`() {
        val p = TotalesDelCobro.desdeLoCobrado(d("115"), d("0"), d("0"), listOf(d("100")), cargo = d("15"))
        assertEquals(0, p.subtotal.compareTo(d("100")))
        assertEquals(0, p.cargo.compareTo(d("15")))
        assertEquals(0, (p.subtotal - p.descuento + p.cargo + p.propina).compareTo(p.total))
        assertEquals(listOf("Subtotal: $100.00 MXN", "Cargo: $15.00 MXN", LeyendaIva.TEXTO), texto(p))
    }

    @Test
    fun `T11 cargo descuento y propina conservan cifras originales`() {
        val p = TotalesDelCobro.desdeLoCobrado(d("120"), d("5"), d("20"), listOf(d("120")), cargo = d("15"))
        assertEquals(0, p.subtotal.compareTo(d("120")))
        assertEquals(0, p.descuento.compareTo(d("20")))
        assertEquals(0, p.propina.compareTo(d("5")))
        assertEquals(0, (p.subtotal - p.descuento + p.cargo + p.propina).compareTo(p.total))
        assertEquals(listOf("Subtotal: $120.00 MXN", "Descuento: -$20.00 MXN", "Cargo: $15.00 MXN", LeyendaIva.TEXTO, "Propina: $5.00 MXN"), texto(p))
    }

    @Test
    fun `T11 sin articulos no inventa descuento y cargo igual total admite base cero`() {
        for ((total, expectedBase) in listOf("115" to "100", "15" to "0")) {
            val p = TotalesDelCobro.desdeLoCobrado(d(total), d("0"), d("20"), emptyList(), cargo = d("15"))
            assertEquals(0, p.subtotal.compareTo(d(expectedBase)))
            assertEquals(0, p.descuento.signum())
            assertEquals(0, p.cargo.compareTo(d("15")))
            assertEquals(0, (p.subtotal - p.descuento + p.cargo + p.propina).compareTo(p.total))
        }
    }

    @Test
    fun `T11 cargo cero conserva legado parcial sin repartir descuento`() {
        val legacy = papel("50", descuento = "20")
        val explicitZero = TotalesDelCobro.desdeLoCobrado(d("50"), d("0"), d("20"), listOf(d("90"), d("30")), cargo = d("0"))
        assertEquals(legacy, explicitZero)
        assertEquals(texto(legacy), texto(explicitZero))
        assertEquals(0, explicitZero.subtotal.compareTo(d("50")))
        assertEquals(0, explicitZero.descuento.signum())
        assertFalse(texto(explicitZero).any { it.startsWith("Cargo") })
    }

    @Test
    fun `T11 cargo invalido no produce papel`() {
        for (cargo in listOf("-1", "115.01", "0.001")) {
            val failure = runCatching { TotalesDelCobro.desdeLoCobrado(d("120"), d("5"), d("0"), emptyList(), cargo = d(cargo)) }.exceptionOrNull()
            assertTrue("cargo invalido aceptado: $cargo", failure is IllegalArgumentException || failure is ArithmeticException)
        }
    }

    // hz:eee2741e:D3
    private fun nombres(vararg n: Pair<String, String>) =
        n.map { (nombre, monto) -> com.jaac.avoqado_tpv.features.payment.domain.model.DescuentoConNombre(nombre, d(monto)) }

    private fun conNombres(vararg n: Pair<String, String>) =
        TotalesDelCobro.renglonesPax(papel(total = "85.00", descuento = "35.00"), emptyList(), nombres(*n)).drop(1)

    @Test
    fun `D3 cada descuento sale con su nombre y su importe`() {
        assertEquals(
            listOf("Martes 2x1: -$15.00 MXN", "Cortesía: -$20.00 MXN"),
            conNombres("Martes 2x1" to "15", "Cortesía" to "20").map { it.replace(Regex(" +"), " ") },
        )
    }

    @Test
    fun `D3 un nombre largo sale completo y el importe abajo, dentro del papel`() {
        val renglones = conNombres("Descuento de empleados del corporativo" to "35")
        assertEquals("Descuento de empleados del corporativo:", renglones.dropLast(1).joinToString(" "))
        assertEquals("-$35.00 MXN", renglones.last().trim())
        assertTrue("$renglones", renglones.all { it.length <= 32 })
    }

    @Test
    fun `D3 si los nombres no suman lo que rebaja el papel o no se leen, dice Descuento`() {
        for (n in listOf(nombres("Martes 2x1" to "15"), nombres("🎉" to "35"), nombres("A" to "45", "B" to "-10"), emptyList(), null)) {
            val renglones = TotalesDelCobro.renglonesPax(papel(total = "85.00", descuento = "35.00"), emptyList(), n)
            assertEquals("$n", listOf("Subtotal: $120.00 MXN", "Descuento: -$35.00 MXN"), renglones.map { it.replace(Regex(" +"), " ") })
        }
    }

    @Test
    fun `D3 un cobro parcial sigue sin renglon de descuento aunque vengan nombres`() {
        assertEquals(1, TotalesDelCobro.renglonesPax(papel(total = "50.00", descuento = "35.00"), emptyList(), nombres("Martes 2x1" to "35")).size)
    }

    @Test
    fun `el nombre largo de un paquete sigue abajo y uno corto sale igual que antes`() {
        assertEquals(
            listOf("1     Paquete Desayuno   $150.00", "      Familiar"),
            TotalesDelCobro.renglonesDelProducto("1", "Paquete Desayuno Familiar", "$150.00"),
        )
        val nota = TotalesDelCobro.renglonesDeNota("1x Hamburguesa con queso, 1x Papas grandes, 1x Refresco (Cortesía)")
        assertEquals("(1x Hamburguesa con queso, 1x Papas grandes, 1x Refresco (Cortesía))", nota.joinToString(" ") { it.trim() })
        assertEquals(true, nota.all { it.length <= TextosDelPie.ANCHO })
        assertEquals(
            listOf("1     Maquinaria     \$1000000.00", "      pesada"),
            TotalesDelCobro.renglonesDelProducto("1", "Maquinaria pesada", "\$1000000.00"),
        )
        // hz:d5513640:D4: con la coma quedaba un solo espacio y la Nexgo juntaba nombre e importe.
        assertEquals(listOf("1     Corte de         \$1,250.00", "      cabello"), TotalesDelCobro.renglonesDelProducto("1", "Corte de cabello", "\$1,250.00"))
        // Codex r5: un renglón vacío tumba el ticket entero en la Nexgo, y un emoji no se parte a la mitad.
        assertEquals(listOf("Sin cebolla", "Bien cocido"), TextosDelPie.partirComoVino("Sin cebolla\n\n  \nBien cocido\n", 28))
        assertEquals(listOf(" "), TextosDelPie.partirComoVino(" \n", 28))
        assertEquals(listOf("a".repeat(27), "🍋b"), TextosDelPie.partirComoVino("a".repeat(27) + "🍋b", 28))
        // Como lo manda el POS nuevo: cada pieza en su renglón; y «—» sigue como lo escribió el negocio.
        assertEquals(
            listOf("      (1x Hamburguesa", "      2x Papas — chicas)"),
            TotalesDelCobro.renglonesDeNota("1x Hamburguesa\n       2x Papas — chicas"),
        )
        assertEquals(listOf("2     Pizza              $360.00"), TotalesDelCobro.renglonesDelProducto("2", "Pizza", "$360.00"))
    }

    /** hz:2eb4740a:D13 (Codex código r2 #2 y #3): lo que resta «Ver detalles de la venta», que enseña la cortesía en $0.00. */
    @Test
    fun `el detalle de la venta resta lo que el papel, sin la cortesia que ya va en cero`() {
        fun producto(total: String, cortesia: Boolean = false) = OrderItem(
            id = total, orderId = "o", productId = "p", productName = "Café", productSku = null, quantity = 1, unitPrice = d(total), totalPrice = d(total),
            notes = null, isCortesia = cortesia, kitchenStatus = KitchenStatus.PENDING, createdAt = Instant.EPOCH, sentToKitchenAt = null,
        )
        fun detalle(cobrado: String, descuento: String?, renglones: List<OrderItem>, delRecibo: List<DescuentoConNombre>? = null, propina: String? = null, cargo: String? = null) =
            TotalesDelCobro.debajoDelDetalle(
                PaymentState.Success(
                    authCode = "EFECTIVO", amount = cobrado, tipAmount = propina, orderItems = renglones, discountAmount = descuento,
                    receipt = delRecibo?.let { PaymentReceipt("p", "", "", d(cobrado), BigDecimal.ZERO, descuentos = it, cargo = cargo?.let(::d)) },
                ),
            ).map { (nombre, importe) -> "$nombre ${importe.toPlainString()}" }
        val feliz = DescuentoConNombre("Hora feliz", d("20.00"))
        val conCortesia = listOf(producto("100.00"), producto("50.00", cortesia = true))

        // «Cobrar»: $100 con 20 % y otro de $50 regalado. Restaba también los $50 y daba $30 de $80 cobrados.
        assertEquals(listOf("Hora feliz -20.00"), detalle("80.00", "70.00", conCortesia, listOf(DescuentoConNombre("Cortesía", d("50.00")), feliz)))
        assertEquals(emptyList<String>(), detalle("100.00", "50.00", conCortesia, listOf(DescuentoConNombre("Cortesía", d("50.00")))))
        // Sin recibo todavía: el importe, sin su nombre. La propina y el cargo también se dicen: todo suma lo cobrado (r3 #1).
        assertEquals(listOf("Descuento -20.00", "Propina 10.00"), detalle("90.00", "20.00", listOf(producto("100.00")), propina = "10.00"))
        assertEquals(listOf("Hora feliz -20.00", "Cargo 8.00"), detalle("88.00", "20.00", listOf(producto("100.00")), listOf(feliz), cargo = "8.00"))
        // Mesas: la cortesía se guarda en $0 y no viene en el descuento.
        assertEquals(listOf("Hora feliz -20.00"), detalle("80.00", "20.00", listOf(producto("100.00"), producto("0.00", cortesia = true)), listOf(feliz)))
        // Un abono, o una venta sin descuento: sólo los productos.
        assertEquals(emptyList<String>(), detalle("40.00", "20.00", listOf(producto("100.00")), listOf(feliz)))
        assertEquals(emptyList<String>(), detalle("100.00", null, listOf(producto("100.00"))))
    }
}
