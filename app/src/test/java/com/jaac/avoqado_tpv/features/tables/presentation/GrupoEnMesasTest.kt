package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.ADD_ITEMS
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuProduct
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.ORIGINAL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.math.BigDecimal

/**
 * hz:2eb4740a:D14 (DINERO) · En Mesas la terminal no elige cliente: respeta el que puso la tablet. Reglas de la tabla compartida: 30 % para el
 * grupo A, 15 % para el B y 10 % para todos.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class GrupoEnMesasTest {

    private val mesa = MesaDePrueba()
    private val servidor get() = mesa.servidor
    private val cafe = MenuProduct(id = "cafe", name = "Café", price = BigDecimal("50.00"), categoryId = "bebidas")
    private val te = cafe.copy(id = "te", name = "Té")

    @Before
    fun preparar() = VenueTimeZone.invalidateCache()

    @After
    fun cerrar() {
        mesa.cerrar()
        VenueTimeZone.invalidateCache()
    }

    /** El cliente que la tablet le puso a la cuenta; `null` = sin cliente, o sin grupo. */
    private fun laTabletPone(grupo: String?) {
        val suyo = grupo?.let { JsonParser.parseString("""{"id":"$it","name":"Grupo $it"}""") } ?: JsonNull.INSTANCE
        servidor.ademas = { add("customerGroup", suyo) }
    }

    private fun entrar(): TableOrderViewModel {
        mesa.tocarEnElPlano()
        return mesa.entrarAVerCuenta().also { ver -> mesa.hasta("se lee la cuenta") { ver.check.value != null } }
    }

    /** Vuelve a leer la cuenta y espera a que esa lectura termine. */
    private fun TableOrderViewModel.releer() {
        var leida = false
        servidor.alLeer = { leida = true }
        actualizarCuenta()
        mesa.hasta("se vuelve a leer") { leida && !isLoadingCheck.value }
    }

    private fun capturado() = mesa.pendingCart.lines.value.map { it.automatico?.id to it.lineTotal.toPlainString() }

    @Test
    fun `un producto nuevo sale con el del grupo del cliente que puso la tablet, tambien con extras`() {
        laTabletPone("A")
        entrar()

        val menu = mesa.entrarAlMenu()
        menu.addSimple(cafe)
        menu.addWithModifiers(cafe, 2, listOf(PendingRoundCart.Modifier("m", "Avena", BigDecimal("10.00"))), menu.automaticoDe(cafe))

        assertThat(capturado()).containsExactly("A30" to "35.00", "A30" to "84.00").inOrder()
        assertThat(mesa.pendingCart.lines.value.map { it.agregadoEn }.distinct()).containsExactly(AHORA)
    }

    @Test
    fun `la tablet lo quita o lo cambia y lo capturado se decide otra vez, menos la ronda en camino`() {
        laTabletPone("A")
        val ver = entrar()
        val menu = mesa.entrarAlMenu()
        menu.addSimple(cafe)
        val llega = CompletableDeferred<Unit>()
        servidor.alAgregar = { llega.await() }
        ver.sendRound()
        menu.addSimple(te)
        assertThat(capturado()).containsExactly("A30" to "35.00")

        laTabletPone(null)
        ver.releer()
        assertThat(capturado()).containsExactly("G10" to "45.00")
        assertThat(mesa.pendingCart.enCamino.value.map { it.automatico?.id }).containsExactly("A30")

        laTabletPone("B")
        ver.releer()
        assertThat(capturado()).containsExactly("B15" to "42.50")
        llega.complete(Unit)
    }

    /** Con el mismo grupo no se vuelve a decidir: ni aunque sea otra persona, ni el que el mesero ya había quitado. */
    @Test
    fun `leer otra vez la misma cuenta no regresa el que se quito a mano`() {
        laTabletPone("A")
        val ver = entrar()
        mesa.entrarAlMenu().run { addSimple(cafe); addSimple(te) }
        ver.quitarAutomatico(mesa.pendingCart.lines.value.first().lineId, quitar = true)
        val antes = mesa.pendingCart.lines.value
        assertThat(antes.map { it.lineTotal.toPlainString() }).containsExactly("50.00", "35.00").inOrder()

        ver.releer()

        assertThat(mesa.pendingCart.lines.value).isEqualTo(antes)
    }

    @Test
    fun `que el grupo no venga no es sin grupo, y que venga vacio si`() {
        laTabletPone("A")
        val ver = entrar()
        val menu = mesa.entrarAlMenu()
        menu.addSimple(cafe)
        servidor.alLeer = { throw IOException("sin respuesta") } // sólo contesta «Enviar ronda», que no lo dice
        ver.sendRound()
        mesa.hasta("entra la ronda") { servidor.rondas.size == 1 && mesa.pendingCart.enCamino.value.isEmpty() }
        mesa.pasan(1)
        menu.addSimple(cafe)
        assertThat(capturado()).containsExactly("A30" to "35.00")

        servidor.ademas = {} // un SERVIDOR anterior
        ver.releer()
        assertThat(capturado()).containsExactly("A30" to "35.00")

        laTabletPone(null)
        ver.releer()
        assertThat(capturado()).containsExactly("G10" to "45.00")
    }

    @Test
    fun `sin internet vale el de la ultima lectura, tambien al salir y volver a entrar`() {
        laTabletPone("A")
        entrar()
        mesa.ponerInternet(false)

        mesa.tocarEnElPlano()
        mesa.entrarAlMenu().addSimple(cafe)

        assertThat(capturado()).containsExactly("A30" to "35.00")
    }

    /** «Agregar productos» en el plano: «Ver cuenta» queda debajo sin abrirse, y al abrirse manda la ronda antes de leer nada. */
    @Test
    fun `del plano directo al menu, la ronda sale con el del grupo sin pasar por Ver cuenta`() {
        laTabletPone("A")
        mesa.tocarEnElPlano()
        val menu = mesa.entrarAlMenu()
        mesa.hasta("se sabe de quién es la cuenta") { mesa.pendingCart.grupo.value == "A" }
        menu.addSimple(cafe)

        servidor.alLeer = { awaitCancellation() } // con red lenta, la lectura de «Ver cuenta» llega después
        mesa.entrarAVerCuenta().enviarDesdeElMenu()
        mesa.hasta("sale la ronda") { servidor.rondas.size == 1 }

        assertThat(servidor.rondas.single().getAsJsonArray("items").single().asJsonObject["autoDiscount"]?.toString())
            .isEqualTo("""{"firma":"firma-A30","addedAt":"$AHORA"}""")
    }

    @Test
    fun `abrir otra mesa despues de la de un cliente de grupo no hereda nada`() {
        laTabletPone("A")
        entrar()
        mesa.entrarAlMenu().addSimple(cafe)
        servidor.cuentas["cuenta-2"] = ServidorDeMesas.Cuenta("A-102", 3, mutableListOf(MesaDePrueba.TACOS))
        servidor.alLeer = { awaitCancellation() } // la segunda todavía no se lee: tampoco vale lo de la primera

        mesa.tocarEnElPlano("cuenta-2")
        mesa.entrarAlMenu().addSimple(cafe)

        assertThat(mesa.pendingCart.grupo.value).isNull()
        assertThat(capturado()).containsExactly("G10" to "45.00")
    }

    @Test
    fun `lo capturado antes de leer la cuenta se decide al leerla, con la hora en que se agrego`() {
        laTabletPone("A")
        val llega = CompletableDeferred<Unit>()
        servidor.alLeer = { llega.await() }
        mesa.tocarEnElPlano()
        mesa.entrarAlMenu().addSimple(cafe)
        assertThat(capturado()).containsExactly("G10" to "45.00")

        val ver = mesa.entrarAVerCuenta()
        llega.complete(Unit)
        mesa.hasta("se lee la cuenta") { ver.check.value != null }

        assertThat(capturado()).containsExactly("A30" to "35.00")
        assertThat(mesa.pendingCart.lines.value.single().automatico?.agregadoEn).isEqualTo(AHORA)
    }

    @Test
    fun `la ronda dice cuando se agrego cada producto y lo que se le quito, con y sin internet`() {
        for (hayInternet in listOf(true, false)) {
            servidor.rondas.clear()
            laTabletPone("A")
            val ver = entrar()
            mesa.entrarAlMenu().run { addSimple(cafe); addSimple(te) }
            ver.quitarAutomatico(mesa.pendingCart.lines.value.first().lineId, quitar = true)
            laTabletPone(null)
            ver.releer()
            assertThat(capturado()).containsExactly(null to "50.00", "G10" to "45.00").inOrder()

            mesa.ponerInternet(hayInternet)
            ver.sendRound()
            mesa.hasta("termina el envío") { mesa.pendingCart.enCamino.value.isEmpty() }

            val renglones = (if (hayInternet) servidor.rondas.single() else enLaCola()).getAsJsonArray("items")
            val (sinNada, conLaDeTodos) = renglones.map { it.asJsonObject }
            assertThat(renglones.map { it.asJsonObject["addedAt"]?.asString }.distinct()).containsExactly(AHORA)
            assertThat(sinNada["removedAutoDiscounts"]?.toString()).isEqualTo("[\"A30\"]")
            assertThat(sinNada.has("autoDiscount")).isFalse()
            assertThat(conLaDeTodos.has("removedAutoDiscounts")).isFalse()
            assertThat(conLaDeTodos["autoDiscount"]?.toString()).isEqualTo("""{"firma":"firma-G10","addedAt":"$AHORA"}""")
        }
    }

    private fun enLaCola(): JsonObject =
        JsonParser.parseString(mesa.cola().single { it.type == ADD_ITEMS && it.status == SyncIntentEntity.STATUS_PENDING }.payloadJson).asJsonObject

    @Test
    fun `una ronda que se quedo en la cola con la version anterior sube igual`() {
        val renglon = """{"productId":"cafe","quantity":1,"displayedUnitPrice":5000,"externalId":"sync:r1:0","autoDiscount":{"firma":"f","addedAt":"$AHORA"}}"""
        val llegaron = JsonArray()
        servidor.alRecibir = { pedido -> pedido.intents.filter { it.type == ADD_ITEMS }.forEach { llegaron.addAll(it.payload.getAsJsonArray("items")) } }
        mesa.encolar(ADD_ITEMS, """{"orderId":"$ORIGINAL","items":[$renglon]}""")

        mesa.subirLaCola()

        assertThat(llegaron.single()).isEqualTo(JsonParser.parseString(renglon))
        assertThat(mesa.rechazadas()).isEmpty()
    }

    private companion object {
        const val AHORA = "2026-12-30T18:00:00Z"
    }
}
