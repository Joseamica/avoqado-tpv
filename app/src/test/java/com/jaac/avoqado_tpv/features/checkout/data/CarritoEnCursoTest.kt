package com.jaac.avoqado_tpv.features.checkout.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.gson.annotations.SerializedName
import com.jaac.avoqado_tpv.features.checkout.diezMenos
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.domain.model.ReferidoDeLaVenta
import com.jaac.avoqado_tpv.features.checkout.domain.model.RenglonDeTicket
import com.jaac.avoqado_tpv.features.checkout.domain.model.SelectedModifier
import com.jaac.avoqado_tpv.features.checkout.horaFeliz
import com.jaac.avoqado_tpv.features.ordering.domain.CustomerGroup
import com.jaac.avoqado_tpv.features.ordering.domain.DescuentoDelCliente
import com.jaac.avoqado_tpv.features.ordering.domain.Discount
import com.jaac.avoqado_tpv.features.ordering.domain.comoDescuento
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountConditions
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountScope
import com.jaac.avoqado_tpv.features.ordering.domain.DiscountType
import com.jaac.avoqado_tpv.features.ordering.domain.OrderType
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Modifier
import java.math.BigDecimal

/**
 * «Cobrar» sin red, C2a: el carrito y SU llave sobreviven a que el sistema mate el proceso. El almacenamiento es SharedPreferences
 * con un DTO propio (CartItemType es sellado: nada de Gson directo sobre él).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CarritoEnCursoTest {

    private val contexto get() = ApplicationProvider.getApplicationContext<Application>()
    private val llave = "ckx0000000000000000000001"

    @Before @After fun limpiar() {
        disco().edit().clear().commit()
    }

    private fun carritoCompleto() = CartState(
        items = listOf(
            CartItem(
                id = "i-0", type = CartItemType.ProductItem("p-1"), name = "Café", subtitle = "Bebidas", unitPriceCents = 5000, quantity = 2,
                imageUrl = "https://x/y.png", colorHex = "#112233", categoryId = "c-1",
                selectedModifiers = listOf(SelectedModifier("g-1", "Extras", "m-1", "Leche", 1000)),
                itemNote = "sin hielo", itemDiscountId = "d-linea", catalogAt = "2026-10-20T10:00:00.000Z",
            ),
            CartItem(
                id = "i-1", type = CartItemType.ProductItem("p-2"), name = "Galleta", unitPriceCents = 3000,
                isCortesia = true, cortesiaReason = "Cliente VIP", catalogAt = null,
            ),
            CartItem(id = "i-2", type = CartItemType.CustomAmount, name = "Otro importe", unitPriceCents = 12000, priceAdjustmentCents = 11000),
        ),
        orderDiscount = Discount(
            id = "d-cuenta", name = "Cupón X", type = DiscountType.PERCENTAGE, value = BigDecimal("10"),
            scope = DiscountScope.ORDER, conditions = DiscountConditions(BigDecimal("50"), null, null, "14:00", "18:00"),
            active = true, requiresAuthorization = false,
        ),
        manualDiscountFixedCents = 0, orderNote = "para llevar", selectedStaffId = "staff-1", selectedStaffName = "María",
        orderType = OrderType.PICKUP, referido = ReferidoDeLaVenta("ANA-2026", "Ana", 10),
    )

    @Test fun `guardar y leer devuelve la misma llave y el mismo carrito`() = runTest {
        val carrito = carritoCompleto()
        assertThat(CarritoEnCurso(contexto).guardar("venue-1", llave, carrito)).isTrue()

        val (llaveLeida, leido) = CarritoEnCurso(contexto).leer("venue-1")!!

        assertThat(llaveLeida).isEqualTo(llave)
        assertThat(leido).isEqualTo(carrito)
        assertThat(leido.items[0].catalogAt).isEqualTo("2026-10-20T10:00:00.000Z")
        assertThat(leido.totalCents).isEqualTo(carrito.totalCents)
    }

    @Test fun `tras guardar, otra instancia lee la MISMA llave (la durabilidad la da commit)`() = runTest {
        CarritoEnCurso(contexto).guardar("venue-1", llave, carritoCompleto())
        // Otra instancia lee lo que quedó en SharedPreferences. Lo que garantiza que sobreviva a la muerte real del proceso es
        // `commit()` (síncrono); esta prueba sólo verifica que la llave se lee de lo escrito, no que simule matar el proceso.
        val trasLaMuerte = CarritoEnCurso(contexto)

        assertThat(trasLaMuerte.leer("venue-1")!!.first).isEqualTo(llave)
    }

    @Test fun `guardar otra vez reemplaza el carrito y conserva la llave que se le pasa`() = runTest {
        val carritos = CarritoEnCurso(contexto)
        carritos.guardar("venue-1", llave, carritoCompleto())
        carritos.guardar("venue-1", llave, CartState(items = listOf(carritoCompleto().items[2])))

        val (l, c) = carritos.leer("venue-1")!!
        assertThat(l).isEqualTo(llave)
        assertThat(c.items).hasSize(1)
    }

    @Test fun `cada negocio tiene su carrito`() = runTest {
        val carritos = CarritoEnCurso(contexto)
        carritos.guardar("venue-1", llave, carritoCompleto())

        assertThat(carritos.leer("venue-2")).isNull()
    }

    @Test fun `borrar deja sin carrito`() = runTest {
        val carritos = CarritoEnCurso(contexto)
        carritos.guardar("venue-1", llave, carritoCompleto())
        carritos.borrar("venue-1", llave)

        assertThat(carritos.leer("venue-1")).isNull()
        assertThat(CarritoEnCurso(contexto).leer("venue-1")).isNull()
    }

    @Test fun `P1 borrar una venta no toca la que llegó mientras tanto`() = runTest {
        val carritos = CarritoEnCurso(contexto)
        carritos.guardar("venue-1", "otra", carritoCompleto())
        carritos.borrar("venue-1", llave)
        carritos.borrar("venue-1", null)
        assertThat(carritos.leer("venue-1")?.first).isEqualTo("otra")

        // La que no se puede leer no es de nadie: vaciar sigue quitándola, o Cobrar se quedaría cerrado.
        disco().edit().putString("carrito_venue-1", "{").commit()
        carritos.borrar("venue-1", null)
        assertThat(disco().contains("carrito_venue-1")).isFalse()
    }

    @Test fun `P1 si el disco no acepta el carrito, en la memoria sigue el de antes`() = runTest {
        CarritoEnCurso(contexto).guardar("venue-1", "antes", carritoCompleto())
        assertThat(CarritoEnCurso(DiscoLleno(contexto)).guardar("venue-1", llave, carritoCompleto())).isFalse()
        assertThat(CarritoEnCurso(contexto).leer("venue-1")?.first).isEqualTo("antes")
    }

    private fun disco() = contexto.getSharedPreferences(CarritoEnCurso.PREFS_NAME, android.content.Context.MODE_PRIVATE)

    @Test fun `guarda cuándo se guardó y lo mínimo del cliente para volver a mostrarlo`() = runTest {
        val cliente = com.jaac.avoqado_tpv.features.ordering.domain.Customer(
            id = "c-1", firstName = "Ana", lastName = "López", email = "ana@x.mx", phone = "5551234567", loyaltyPoints = 120,
            totalVisits = 4, totalSpent = BigDecimal("900"), customerGroup = null,
        )
        CarritoEnCurso(contexto).guardar("venue-1", llave, carritoCompleto(), cliente = cliente, guardadoEn = 1_760_000_000_000L)

        val guardado = CarritoEnCurso(contexto).leerGuardado("venue-1")!!

        assertThat(guardado.llave).isEqualTo(llave)
        assertThat(guardado.cart).isEqualTo(carritoCompleto())
        assertThat(guardado.guardadoEn).isEqualTo(1_760_000_000_000L)
        assertThat(guardado.cliente?.id).isEqualTo("c-1")
        assertThat(guardado.cliente?.displayName).isEqualTo("Ana López")
        assertThat(guardado.cliente?.email).isEqualTo("ana@x.mx")
    }

    // hz:0dc01bdd:D3 · La actualización puede llegar con una venta a medias de la versión anterior, y un regreso de versión al revés.
    @Test fun `un carrito guardado sin tipo, o con uno que esta version no conoce, vuelve En el local`() = runTest {
        for (tipo in listOf("", ""","orderType":null""", ""","orderType":"DRIVE_THRU"""")) {
            contexto.getSharedPreferences("avoqado_carrito_en_curso", android.content.Context.MODE_PRIVATE).edit()
                .putString("carrito_venue-1", """{"version":1,"llave":"$llave","items":[],"manualDiscountCents":0,"selectedStaffId":"s","selectedStaffName":"S"$tipo}""")
                .commit()

            assertThat(CarritoEnCurso(contexto).leer("venue-1")!!.second.orderType).isEqualTo(OrderType.DINE_IN)
        }
    }

    @Test fun `un carrito guardado sin hora se lee con la hora vacía`() = runTest {
        contexto.getSharedPreferences("avoqado_carrito_en_curso", android.content.Context.MODE_PRIVATE).edit()
            .putString(
                "carrito_venue-1",
                """{"version":1,"llave":"$llave","items":[],"manualDiscountCents":0,"selectedStaffId":"s","selectedStaffName":"S"}""",
            ).commit()

        val guardado = CarritoEnCurso(contexto).leerGuardado("venue-1")!!

        assertThat(guardado.guardadoEn).isNull()
        assertThat(guardado.cliente).isNull()
    }

    @Test fun `un contenido ilegible se conserva y avisa en lugar de darlo por ausente`() = runTest {
        contexto.getSharedPreferences("avoqado_carrito_en_curso", android.content.Context.MODE_PRIVATE)
            .edit().putString("carrito_venue-1", "{no es json").commit()

        var fallo: Throwable? = null
        try { CarritoEnCurso(contexto).leer("venue-1") } catch (e: Exception) { fallo = e }
        assertThat(fallo).isNotNull()
        assertThat(contexto.getSharedPreferences("avoqado_carrito_en_curso", android.content.Context.MODE_PRIVATE)
            .getString("carrito_venue-1", null)).isEqualTo("{no es json")
    }

    @Test fun `el descuento del cliente y las marcas del carrito vuelven iguales`() = runTest {
        val descuento = DescuentoDelCliente("d-1", "Socio", DiscountType.FIXED, 50.0, 30.0)
        val cliente = com.jaac.avoqado_tpv.features.ordering.domain.Customer(
            id = "c-1", firstName = "Ana", lastName = null, email = null, phone = null,
            loyaltyPoints = 0, totalVisits = 0, totalSpent = BigDecimal.ZERO, customerGroup = null, descuentoDelCliente = descuento,
        )
        val carrito = carritoCompleto().copy(
            orderDiscount = descuento.comoDescuento(),
            descuentoEsDelCliente = true, descuentosDelClienteQuitados = setOf("c-1", "c-2"), autorizacionDelDescuento = "tok-123",
        )
        CarritoEnCurso(contexto).guardar("venue-1", llave, carrito, cliente = cliente)

        val guardado = CarritoEnCurso(contexto).leerGuardado("venue-1")!!

        assertThat(guardado.cart).isEqualTo(carrito)
        assertThat(guardado.cliente?.descuentoDelCliente).isEqualTo(descuento)
    }

    @Test fun `un carrito guardado por la version de hoy se lee con los valores por omisión`() = runTest {
        val viejo = """{"version":1,"llave":"$llave","items":[],"manualDiscountCents":0,"selectedStaffId":"s","selectedStaffName":"S",""" +
            """"guardadoEn":1,"cliente":{"id":"c-1","firstName":"Ana"}}"""
        contexto.getSharedPreferences("avoqado_carrito_en_curso", android.content.Context.MODE_PRIVATE)
            .edit().putString("carrito_venue-1", viejo).commit()

        val guardado = CarritoEnCurso(contexto).leerGuardado("venue-1")!!

        assertThat(guardado.cart.descuentoEsDelCliente).isFalse()
        assertThat(guardado.cart.descuentosDelClienteQuitados).isEmpty()
        assertThat(guardado.cart.autorizacionDelDescuento).isNull()
        assertThat(guardado.cliente?.descuentoDelCliente).isNull()
        assertThat(guardado.cliente?.customerGroup).isNull()
    }

    /** hz:717fda70:D1 */
    @Test fun `el descuento a mano en porcentaje vuelve como porcentaje`() = runTest {
        val carrito = carritoCompleto().copy(orderDiscount = null, manualDiscountPercent = 15, manualDiscountReason = "Vecina")
        CarritoEnCurso(contexto).guardar("venue-1", llave, carrito)

        assertThat(CarritoEnCurso(contexto).leer("venue-1")!!.second).isEqualTo(carrito)
    }

    /** hz:717fda70:D1 · La versión anterior sólo guardaba pesos: la venta vuelve con lo que la cajera ya había visto. */
    @Test fun `el descuento guardado en pesos por la version anterior vuelve igual`() = runTest {
        // Escrito a mano como lo dejaba la 2.25.x, sin pasar por el DTO de ahora: si alguien renombra el campo, esto se pone rojo.
        val viejo = """{"version":1,"llave":"$llave","items":[{"id":"r-1","productId":"p-1","name":"Papas",""" +
            """"unitPriceCents":4900,"quantity":1,"modifiers":[],"isCortesia":false}],"manualDiscountCents":735,""" +
            """"manualDiscountReason":"Vecina","selectedStaffId":"s","selectedStaffName":"S","guardadoEn":1,"descuentoEsDelCliente":false}"""
        contexto.getSharedPreferences("avoqado_carrito_en_curso", android.content.Context.MODE_PRIVATE)
            .edit().putString("carrito_venue-1", viejo).commit()

        val vuelto = CarritoEnCurso(contexto).leer("venue-1")!!.second

        assertThat(vuelto.manualDiscountPercent).isNull()
        assertThat(vuelto.discountCents).isEqualTo(735)
        assertThat(vuelto.totalCents).isEqualTo(4165)
        assertThat(vuelto.items.single().automatico).isNull()
        assertThat(vuelto.items.single().automaticoQuitado).isFalse()
        assertThat(vuelto.copy(manualDiscountSource = "REFERRAL_NEW_CUSTOMER").descuentoDelReferidoPuesto).isFalse()
    }

    @Test fun `la marca booleana de quitar de una version de prueba se lee como null y el carrito vuelve`() = runTest {
        val viejo = """{"version":1,"llave":"$llave","items":[],"manualDiscountCents":0,"selectedStaffId":"s","selectedStaffName":"S",""" +
            """"guardadoEn":1,"descuentoEsDelCliente":false,"descuentoDelClienteQuitado":true}"""
        contexto.getSharedPreferences("avoqado_carrito_en_curso", android.content.Context.MODE_PRIVATE)
            .edit().putString("carrito_venue-1", viejo).commit()

        val guardado = CarritoEnCurso(contexto).leerGuardado("venue-1")!!

        assertThat(guardado.cart.descuentosDelClienteQuitados).isEmpty()
    }

    @Test fun `el campo de un solo cliente de una version de prueba se pierde y el carrito vuelve`() = runTest {
        val viejo = """{"version":1,"llave":"$llave","items":[],"manualDiscountCents":0,"selectedStaffId":"s","selectedStaffName":"S",""" +
            """"guardadoEn":1,"descuentoDelClienteQuitadoDe":"c-1"}"""
        contexto.getSharedPreferences("avoqado_carrito_en_curso", android.content.Context.MODE_PRIVATE)
            .edit().putString("carrito_venue-1", viejo).commit()

        val guardado = CarritoEnCurso(contexto).leerGuardado("venue-1")!!

        assertThat(guardado.cart.descuentosDelClienteQuitados).isEmpty()
    }

    /** hz:2eb4740a:D13 */
    @Test fun `el descuento que se puso solo vuelve igual, puesto o quitado`() = runTest {
        val renglon = carritoCompleto().items[1].copy(isCortesia = false, cortesiaReason = null, automatico = horaFeliz)
        val carrito = carritoCompleto().copy(items = listOf(renglon, renglon.copy(id = "i-9", automaticoQuitado = true)))
        CarritoEnCurso(contexto).guardar("venue-1", llave, carrito)

        assertThat(CarritoEnCurso(contexto).leer("venue-1")!!.second).isEqualTo(carrito)
    }

    /** hz:2eb4740a:D14 · Si el monto se perdiera al morir la app, el carrito volvería a precio completo. */
    @Test fun `un descuento en pesos vuelve con sus mismos centavos`() = runTest {
        val renglon = carritoCompleto().items[1].copy(isCortesia = false, cortesiaReason = null, unitPriceCents = 5000, quantity = 3, automatico = diezMenos)
        val carrito = carritoCompleto().copy(items = listOf(renglon))
        CarritoEnCurso(contexto).guardar("venue-1", llave, carrito)

        val vuelto = CarritoEnCurso(contexto).leer("venue-1")!!.second
        assertThat(vuelto).isEqualTo(carrito)
        assertThat(vuelto.items.single().rebajaAutomaticaCents).isEqualTo(3000)
    }

    /** Escrito a mano, como lo dejó la versión anterior: sin `montoCents`. */
    @Test fun `un porcentaje guardado por la version anterior se lee igual`() = runTest {
        val viejo = """{"version":1,"llave":"$llave","items":[{"id":"i-1","productId":"p-1","name":"Café","unitPriceCents":5000,"quantity":2,""" +
            """"modifiers":[],"isCortesia":false,"automatico":{"id":"r-1","nombre":"Hora feliz","porcentaje":20.0,"firma":"v1.firma",""" +
            """"agregadoEn":"2026-12-29T18:00:00.000Z"},"automaticoQuitado":false}],"manualDiscountCents":0,"selectedStaffId":"s","selectedStaffName":"S","guardadoEn":1}"""
        contexto.getSharedPreferences("avoqado_carrito_en_curso", android.content.Context.MODE_PRIVATE)
            .edit().putString("carrito_venue-1", viejo).commit()

        val renglon = CarritoEnCurso(contexto).leerGuardado("venue-1")!!.cart.items.single()

        assertThat(renglon.automatico).isEqualTo(horaFeliz)
        assertThat(renglon.totalPriceCents).isEqualTo(8000)
        assertThat(renglon.agregadoEn).isNull()
        assertThat(renglon.automaticosQuitados).isEmpty()
    }

    /** hz:2eb4740a:D14 · De ahí sale la huella de la venta: si algo se perdiera, el reintento sería otra venta. */
    @Test fun `el grupo del cliente, la hora de cada producto y lo que se le quito vuelven iguales`() = runTest {
        val lupita = com.jaac.avoqado_tpv.features.ordering.domain.Customer(
            id = "c-1", firstName = "Lupita", lastName = null, email = null, phone = null, loyaltyPoints = 0, totalVisits = 0,
            totalSpent = BigDecimal.ZERO, customerGroup = CustomerGroup("g-1", "Vecinos", null),
        )
        val renglon = carritoCompleto().items[0].copy(
            itemDiscountId = null, automatico = horaFeliz.copy(grupoId = "g-1"), agregadoEn = "2026-12-29T18:00:00Z",
            automaticosQuitados = setOf("r-9", "r-2"),
        )
        val carrito = carritoCompleto().copy(items = listOf(renglon))
        CarritoEnCurso(contexto).guardar("venue-1", llave, carrito, cliente = lupita)

        val guardado = CarritoEnCurso(contexto).leerGuardado("venue-1")!!
        assertThat(guardado.cart).isEqualTo(carrito)
        assertThat(guardado.cart.items.single().automaticosQuitados).containsExactly("r-9", "r-2").inOrder()
        assertThat(guardado.cliente).isEqualTo(lupita)
    }

    /** El APK de producción renombra lo que no lleva su nombre escrito: el carrito de hoy no lo leería la versión de mañana. */
    @Test fun `lo guardado del descuento automatico lleva su nombre escrito`() {
        for (clase in listOf(AutomaticoDto::class.java, ItemDto::class.java, ClienteDto::class.java, RenglonDeTicket::class.java)) {
            val sinNombre = clase.declaredFields
                .filter { !Modifier.isStatic(it.modifiers) }
                .filter { clase == AutomaticoDto::class.java || "utomatico" in it.name || it.name == "agregadoEn" || "grupo" in it.name }
                .also { assertThat(it).isNotEmpty() }
                .filter { it.getAnnotation(SerializedName::class.java) == null }
            assertThat(sinNombre).isEmpty()
        }
    }
}
