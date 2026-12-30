package com.jaac.avoqado_tpv.features.checkout.domain

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.domain.model.ExtraDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.model.ReferidoDeLaVenta
import com.jaac.avoqado_tpv.features.checkout.domain.model.RenglonDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.model.SelectedModifier
import com.jaac.avoqado_tpv.features.checkout.domain.model.VentaLocal
import com.jaac.avoqado_tpv.features.checkout.horaFeliz
import com.jaac.avoqado_tpv.features.ordering.domain.Discount
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountScope
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountType
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierGroup
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierType
import com.jaac.avoqado_tpv.features.ordering.domain.OrderType
import com.jaac.avoqado_tpv.features.ordering.domain.Product
import com.jaac.avoqado_tpv.features.ordering.domain.ProductModifier
import org.junit.Test
import java.math.BigDecimal

/**
 * «Cobrar» sin red, C2a: el cuerpo de `POST mobile/venues/{v}/orders` (centavos) y los renglones del ticket salen del MISMO
 * carrito con las MISMAS llaves por renglón (`"<llave>:<i>"`), para que C3 compare renglón contra renglón.
 */
class PedidoParaMobileTest {

    private val llave = "ckx0000000000000000000001"
    private val catalogoViejo = "2026-10-20T10:00:00.000Z"
    private val creadaEn = 1_760_000_000_000L

    private fun cafe(catalogAt: String? = catalogoViejo) = CartItem(
        id = "i-0", type = CartItemType.ProductItem("p-1"), name = "Café", unitPriceCents = 5000, quantity = 2,
        selectedModifiers = listOf(SelectedModifier("g-1", "Extras", "m-1", "Leche de avena", 1000)),
        itemNote = "sin hielo", catalogAt = catalogAt,
    )

    private fun cortesia() = CartItem(
        id = "i-1", type = CartItemType.ProductItem("p-2"), name = "Galleta", unitPriceCents = 3000, quantity = 1,
        isCortesia = true, cortesiaReason = "Cliente VIP", catalogAt = catalogoViejo,
    )

    private fun importe() = CartItem(
        id = "i-2", type = CartItemType.CustomAmount, name = "Otro importe", unitPriceCents = 12000,
    )

    private fun productos(): Map<String, Product> = mapOf(
        "p-1" to Product(
            id = "p-1", name = "Café", sku = "CF", price = BigDecimal("50.00"), categoryId = "c", categoryName = "Bebidas",
            description = null, emoji = "☕", imageUrl = null, available = true,
            modifierGroups = listOf(
                ModifierGroup(
                    id = "g-1", name = "Extras", type = ModifierType.MULTIPLE_CHOICE,
                    modifiers = listOf(ProductModifier("m-1", "Leche de avena", BigDecimal("10.00"), ModifierType.MULTIPLE_CHOICE)),
                ),
            ),
        ),
    )

    private fun json(texto: String) = JsonParser.parseString(texto)

    @Test fun `producto con extra, cortesia e importe libre dan el JSON esperado`() {
        val cart = CartState(items = listOf(cafe(), cortesia(), importe()), selectedStaffId = "staff-1")

        val pedido = armarPedidoParaMobile(cart, llave, "staff-1", "shift-1", creadaEn, productos())

        val esperado = """
            {
              "staffId": "staff-1", "orderType": "DINE_IN", "source": "TPV", "externalId": "$llave", "paymentMethod": "CASH",
              "subtotal": 27000, "tip": 0, "total": 24000, "discount": 0,
              "isOfflineReplay": true, "createdAtLocal": 1760000000000, "shiftIdDeLaVenta": "shift-1",
              "items": [
                {"externalId": "$llave:0", "productId": "p-1", "quantity": 2, "modifierIds": ["m-1"],
                 "displayedUnitPrice": 5000, "catalogAt": "$catalogoViejo", "displayedModifierPrices": {"m-1": 1000},
                 "notes": "sin hielo"},
                {"externalId": "$llave:1", "productId": "p-2", "quantity": 1, "modifierIds": [],
                 "displayedUnitPrice": 3000, "catalogAt": "$catalogoViejo",
                 "isCortesia": true, "cortesiaReason": "Cliente VIP"},
                {"externalId": "$llave:2", "name": "Otro importe", "unitPrice": 12000, "quantity": 1, "modifierIds": []}
              ]
            }
        """.trimIndent()
        assertThat(json(pedido)).isEqualTo(json(esperado))
    }

    // hz:20bf198f:D7 (Codex r2 #2) · Sin esto, entre subir la cuenta y subir su efectivo salía en «Cuentas por cobrar» de otra terminal.
    @Test fun `la venta guardada dice que se cobro en el momento y Pagar despues dice que no`() {
        fun metodo(pagarDespues: Boolean) = json(
            armarPedidoParaMobile(CartState(items = listOf(importe())), llave, "staff-1", null, creadaEn, emptyMap(), "c-1", pagarDespues),
        ).asJsonObject["paymentMethod"].asString

        assertThat(metodo(pagarDespues = false)).isEqualTo("CASH")
        assertThat(metodo(pagarDespues = true)).isEqualTo("PAY_LATER")
    }

    // hz:0dc01bdd:D17 · Sin este código, la venta que sube después nunca dice quién recomendó. Sin referido, el cuerpo es el de siempre (arriba).
    @Test fun `el codigo del referido viaja en la venta guardada`() {
        val cart = CartState(items = listOf(importe()), referido = ReferidoDeLaVenta("ANA-2026", "Ana", 10))

        val pedido = json(armarPedidoParaMobile(cart, llave, "staff-1", null, creadaEn, emptyMap(), customerId = "c-1")).asJsonObject

        assertThat(pedido.get("referralCode").asString).isEqualTo("ANA-2026")
        assertThat(pedido.get("customerId").asString).isEqualTo("c-1")
    }

    // hz:0dc01bdd:D3 · Sin internet se guarda lo mismo que con él.
    @Test fun `el tipo elegido viaja en la venta guardada`() {
        for (tipo in OrderType.entries) {
            val raiz = json(armarPedidoParaMobile(CartState(items = listOf(cafe()), orderType = tipo), llave, "staff-1", null, creadaEn, productos()))
            assertThat(raiz.asJsonObject["orderType"].asString).isEqualTo(tipo.name)
        }
    }

    /** Sin productos la hoja dice «En el local» y no deja elegir: si se quedó «Recoger» de un producto que se quitó, no viaja. */
    @Test fun `sin productos la venta es En el local, aunque se haya elegido otro tipo antes de quitarlos`() {
        val cart = CartState(items = listOf(importe()), orderType = OrderType.PICKUP)
        assertThat(cart.tipoDelPedido).isEqualTo(OrderType.DINE_IN)
        assertThat(json(armarPedidoParaMobile(cart, llave, "staff-1", null, creadaEn, productos())).asJsonObject["orderType"].asString)
            .isEqualTo("DINE_IN")
        assertThat(cart.copy(items = listOf(importe(), cafe())).tipoDelPedido).isEqualTo(OrderType.PICKUP)
    }

    @Test fun `el descuento de cuenta y el de linea viajan como ids`() {
        val diezPorCiento = Discount(
            id = "d-cuenta", name = "10%", type = DiscountType.PERCENTAGE, value = BigDecimal("10"),
            scope = DiscountScope.ORDER, conditions = null, active = true, requiresAuthorization = false,
        )
        val conDescuentoDeLinea = cafe().copy(itemDiscountId = "d-linea")
        val cart = CartState(items = listOf(conDescuentoDeLinea), orderDiscount = diezPorCiento)

        val raiz = json(armarPedidoParaMobile(cart, llave, "staff-1", null, creadaEn, productos())).asJsonObject

        assertThat(raiz["orderDiscountId"].asString).isEqualTo("d-cuenta")
        // Con descuento de catálogo el servidor lo recalcula: el importe libre no se suma.
        assertThat(raiz["discount"].asInt).isEqualTo(0)
        assertThat(raiz["items"].asJsonArray[0].asJsonObject["discountId"].asString).isEqualTo("d-linea")
        assertThat(raiz.has("shiftIdDeLaVenta")).isFalse()
    }

    @Test fun `el descuento manual viaja en centavos y sin id`() {
        val cart = CartState(items = listOf(cafe()), manualDiscountFixedCents = 500)

        val raiz = json(armarPedidoParaMobile(cart, llave, "staff-1", null, creadaEn, productos())).asJsonObject

        assertThat(raiz["discount"].asInt).isEqualTo(500)
        assertThat(raiz.has("orderDiscountId")).isFalse()
        assertThat(raiz["total"].asInt).isEqualTo(11500)
        assertThat(raiz["subtotal"].asInt).isEqualTo(12000)
    }

    /** hz:717fda70:D1 · $120.00 con 15 %: sin red viaja el importe de ahora, no el de cuando se puso. */
    @Test fun `un descuento a mano en porcentaje viaja en centavos, sobre lo que hay en la venta`() {
        val cart = CartState(items = listOf(cafe()), manualDiscountPercent = 15)

        val raiz = json(armarPedidoParaMobile(cart, llave, "staff-1", null, creadaEn, productos())).asJsonObject

        assertThat(raiz["discount"].asInt).isEqualTo(1800)
        assertThat(raiz["total"].asInt).isEqualTo(10200)
    }

    @Test fun `el precio visto viaja solo junto con catalogAt`() {
        val sinCatalogAt = cafe(catalogAt = null)

        val linea = json(armarPedidoParaMobile(CartState(items = listOf(sinCatalogAt)), llave, "s", null, creadaEn, productos()))
            .asJsonObject["items"].asJsonArray[0].asJsonObject

        assertThat(linea.has("displayedUnitPrice")).isFalse()
        assertThat(linea.has("catalogAt")).isFalse()
        assertThat(linea.has("displayedModifierPrices")).isFalse()
    }

    @Test fun `el catalogAt y el precio son los congelados en el renglon aunque el catalogo vigente cambie`() {
        // El catálogo "vigente" (productos) ya trae otro catalogAt y otro precio: el pedido manda lo que vio el cliente.
        val vigente = productos().getValue("p-1").copy(catalogAt = "2026-10-21T09:00:00.000Z", price = BigDecimal("80.00"))

        val linea = json(
            armarPedidoParaMobile(CartState(items = listOf(cafe())), llave, "s", null, creadaEn, mapOf("p-1" to vigente)),
        ).asJsonObject["items"].asJsonArray[0].asJsonObject

        assertThat(linea["catalogAt"].asString).isEqualTo(catalogoViejo)
        assertThat(linea["displayedUnitPrice"].asInt).isEqualTo(5000)
    }

    @Test fun `un importe tecleado es linea libre con nombre y precio sin productId`() {
        val linea = json(armarPedidoParaMobile(CartState(items = listOf(importe())), llave, "s", null, creadaEn, emptyMap()))
            .asJsonObject["items"].asJsonArray[0].asJsonObject

        assertThat(linea["name"].asString).isEqualTo("Otro importe")
        assertThat(linea["unitPrice"].asInt).isEqualTo(12000)
        assertThat(linea.has("productId")).isFalse()
        assertThat(linea.has("displayedUnitPrice")).isFalse()
    }

    @Test fun `el cliente y la nota de la cuenta viajan cuando existen`() {
        val cart = CartState(items = listOf(cafe()), orderNote = "para llevar")

        val raiz = json(armarPedidoParaMobile(cart, llave, "s", null, creadaEn, productos(), customerId = "cust-1")).asJsonObject

        assertThat(raiz["customerId"].asString).isEqualTo("cust-1")
        assertThat(raiz["note"].asString).isEqualTo("para llevar")
    }

    @Test fun `los renglones del ticket llevan las mismas llaves que el pedido y el bruto de la cortesia no es cero`() {
        val cart = CartState(items = listOf(cafe(), cortesia(), importe()))

        val renglones = renglonesDeTicket(cart, llave, productos())
        val llavesDelPedido = json(armarPedidoParaMobile(cart, llave, "s", null, creadaEn, productos()))
            .asJsonObject["items"].asJsonArray.map { it.asJsonObject["externalId"].asString }

        assertThat(renglones.map { it.externalId }).containsExactlyElementsIn(llavesDelPedido).inOrder()
        assertThat(renglones[0]).isEqualTo(
            RenglonDeTicket(
                externalId = "$llave:0", nombre = "Café", cantidad = 2, totalCents = 12000, brutoCents = 12000,
                extras = listOf(ExtraDeTicket("m-1", "Leche de avena", 1000, "MULTIPLE_CHOICE")), nota = "sin hielo",
            ),
        )
        assertThat(renglones[1].totalCents).isEqualTo(0)
        assertThat(renglones[1].brutoCents).isEqualTo(3000)
        assertThat(renglones[2].extras).isEmpty()
        assertThat(renglones[2].nota).isNull()
    }

    @Test fun `ida y vuelta de VentaLocal con extras conserva id, nombre, precio y tipo`() {
        val cart = CartState(items = listOf(cafe(), importe()))
        val venta = VentaLocal(
            llave = llave, venueId = "venue-1", staffId = "staff-1", shiftId = "shift-1", createdAtLocal = creadaEn,
            totalCents = cart.totalCents,
            pedidoJson = armarPedidoParaMobile(cart, llave, "staff-1", "shift-1", creadaEn, productos()),
            renglones = renglonesDeTicket(cart, llave, productos()),
        )

        val vuelta = Gson().fromJson(Gson().toJson(venta), VentaLocal::class.java)

        assertThat(vuelta).isEqualTo(venta)
        assertThat(vuelta.renglones[0].extras.single()).isEqualTo(ExtraDeTicket("m-1", "Leche de avena", 1000, "MULTIPLE_CHOICE"))
    }

    // hz:5fad4f26:D9: «Avena ×2» es el extra dos veces en la lista. Viaja con el id repetido (como ANDROID) y el SERVIDOR lo cobra
    // cada vez; el precio visto es por unidad. El ticket lleva un renglón de extra por vez y el importe cuadra.
    @Test fun `extra repetido viaja dos veces, se cobra dos veces y sale dos veces en el ticket`() {
        val avena = SelectedModifier("g-1", "Extras", "m-1", "Leche de avena", 1000)
        val cafeConDosAvenas = cafe().copy(quantity = 1, selectedModifiers = listOf(avena, avena))
        val cart = CartState(items = listOf(cafeConDosAvenas))

        val linea = json(armarPedidoParaMobile(cart, llave, "staff-1", null, creadaEn, productos())).asJsonObject
        val renglon = renglonesDeTicket(cart, llave, productos()).single()

        assertThat(linea["subtotal"].asInt).isEqualTo(5000 + 2 * 1000)
        assertThat(linea["total"].asInt).isEqualTo(7000)
        val item = linea["items"].asJsonArray[0].asJsonObject
        assertThat(item["modifierIds"].asJsonArray.map { it.asString }).containsExactly("m-1", "m-1")
        assertThat(item["displayedModifierPrices"].asJsonObject["m-1"].asInt).isEqualTo(1000)
        assertThat(renglon.extras.map { it.precioCents }).containsExactly(1000, 1000)
        assertThat(renglon.totalCents).isEqualTo(7000)
    }

    /** hz:2eb4740a:D13 */
    @Test fun `el renglon del ticket guarda el descuento que se puso solo, y el quitado o tapado no`() {
        val renglon = cafe().copy(automatico = horaFeliz)
        val cart = CartState(items = listOf(renglon, renglon.copy(automaticoQuitado = true), renglon.copy(isCortesia = true)))

        val ticket = renglonesDeTicket(cart, llave, emptyMap())

        assertThat(ticket.map { it.descuentoAutomatico to it.descuentoAutomaticoCents })
            .containsExactly("Hora feliz" to 2400, null to null, null to null).inOrder()
        assertThat(ticket.map { it.totalCents to it.brutoCents }).containsExactly(9600 to 12000, 12000 to 12000, 0 to 12000).inOrder()
    }
}
