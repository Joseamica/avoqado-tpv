package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.ADD_ITEMS
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.APPLY_DISCOUNT
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.COMP_ORDER
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.ORIGINAL
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.POZOLE
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.REFRESCO
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.TACOS
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal

/**
 * hz:nube0000:na12cf2a: una cortesía dada sin internet lleva la lista de lo que la CAJERA veía. Sin ella, al subir regalaba también lo que
 * otra caja agregó mientras tanto.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CortesiaSinRedDeLoQueSeVeTest {

    private val m = MesaDePrueba()
    private val deLaCuenta = listOf(TACOS.id, REFRESCO.id, POZOLE.id)

    @After
    fun cerrar() = m.cerrar()

    private fun datos(tipo: String): List<JsonObject> = m.cola().filter { it.type == tipo }.map { JsonParser.parseString(it.payloadJson).asJsonObject }
    private fun JsonObject.lista(): List<String>? = getAsJsonArray("baseItemIds")?.map { it.asString }

    private fun abrirCobrar(): TableCheckoutViewModel {
        m.tocarEnElPlano()
        return m.entrarACobrar().also { c -> m.hasta("lee la cuenta") { c.state.value.check != null } }
    }

    private fun abrirVerCuenta(): TableOrderViewModel {
        m.tocarEnElPlano()
        return m.entrarAVerCuenta().also { v -> m.hasta("lee la cuenta") { v.check.value != null } }
    }

    private fun MesaDePrueba.darDescuento(cobrar: TableCheckoutViewModel, id: String = "d-1") {
        cobrar.applyDiscount(id)
        hasta("contesta") { !cobrar.isApplyingDiscount.value }
    }

    @Test
    fun `P1 el descuento encolado lleva los productos de la cuenta que se veía`() {
        val cobrar = abrirCobrar()
        m.ponerInternet(false)

        m.darDescuento(cobrar)

        assertThat(datos(APPLY_DISCOUNT).single().lista()).containsExactlyElementsIn(deLaCuenta)
    }

    @Test
    fun `P1 y la ronda propia que todavía no sube, con la llave de cada renglón`() {
        val cobrar = abrirCobrar()
        m.servidor.enCurso = { true }
        m.encolar(ADD_ITEMS, """{"orderId":"$ORIGINAL","items":[{"productId":"p-1","quantity":1,"externalId":"sync:r1:0"},{"productId":"p-2","quantity":1,"externalId":"sync:r1:1"}]}""")
        m.encolar(ADD_ITEMS, """{"orderId":"cuenta-de-al-lado","items":[{"productId":"p-1","quantity":1,"externalId":"sync:otra:0"}]}""")
        m.ponerInternet(false)

        m.darDescuento(cobrar)

        assertThat(datos(APPLY_DISCOUNT).single().lista()).containsExactlyElementsIn(deLaCuenta + listOf("sync:r1:0", "sync:r1:1"))
    }

    /** La mesa se abrió sin internet: su ronda se guardó con el id local y sin llave; al recibirla, el SERVIDOR le pone `sync:<fila>:<n>`. */
    @Test
    fun `la ronda de una mesa abierta sin internet va con la llave que le pondrá el SERVIDOR`() {
        m.session.open(tableId = MesaDePrueba.MESA, localOrderId = "local-1", tableNumber = "4")
        m.encolar(SyncIntentTypes.OPEN_TABLE, """{"tableId":"${MesaDePrueba.MESA}","localOrderId":"local-1"}""")
        val ronda = m.encolar(ADD_ITEMS, """{"localOrderId":"local-1","items":[{"productId":"p-1","quantity":1},{"productId":"p-2","quantity":1}]}""")
        m.servidor.enCurso = { it.type == ADD_ITEMS }
        m.subirLaCola()
        val cobrar = m.entrarACobrar()
        m.hasta("la mesa ya subió y se lee") { cobrar.state.value.check != null }
        m.ponerInternet(false)

        m.darDescuento(cobrar)

        assertThat(datos(APPLY_DISCOUNT).single().lista()).containsAtLeast("sync:$ronda:0", "sync:$ronda:1")
    }

    @Test
    fun `P1 la cortesía de la cuenta encolada lleva lo que se veía y la ronda recién enviada`() {
        val ver = abrirVerCuenta()
        m.ponerInternet(false)
        m.pendingCart.addSimple("p-1", "Agua", BigDecimal("30.00"))
        ver.sendRound()
        m.hasta("la ronda queda en la cola") { ADD_ITEMS in m.tiposEnLaCola() && !m.pendingCart.vaEnCamino(ORIGINAL) }
        val ronda = m.cola().single { it.type == ADD_ITEMS }.id

        ver.compWholeOrder("Reclamo del cliente")
        m.hasta("contesta") { COMP_ORDER in m.tiposEnLaCola() }

        assertThat(datos(COMP_ORDER).single().lista()).containsExactlyElementsIn(deLaCuenta + "sync:$ronda:0")
    }

    /** Ya entró, la cuenta que se ve todavía no la trae y la CAJERA la lee aparte: también se regala. */
    @Test
    fun `la ronda que ya entró y la cuenta no trae va en la lista`() {
        val ver = abrirVerCuenta()
        m.pendingCart.addSimple("p-1", "Agua", BigDecimal("30.00"))
        val ronda = m.pendingCart.apartar(ORIGINAL)!!
        m.pendingCart.terminar(ronda, enLaColaComo = ronda.intentId, yaEntro = true)
        m.ponerInternet(false)

        ver.compWholeOrder("Reclamo del cliente")
        m.hasta("contesta") { COMP_ORDER in m.tiposEnLaCola() }

        assertThat(datos(COMP_ORDER).single().lista()).contains("sync:${ronda.intentId}:0")
    }

    @Test
    fun `lo que no se ha enviado no va en la lista`() {
        val ver = abrirVerCuenta()
        m.ponerInternet(false)
        m.pendingCart.addSimple("p-1", "Agua", BigDecimal("30.00"))

        ver.compWholeOrder("Reclamo del cliente")
        m.hasta("contesta") { COMP_ORDER in m.tiposEnLaCola() }

        assertThat(datos(COMP_ORDER).single().lista()).containsExactlyElementsIn(deLaCuenta)
    }

    /** Un gesto, una llave: el segundo toque no puede salir «por revisar». */
    @Test
    fun `P1 tocar otra vez el mismo descuento mientras espera en la cola no crea otro`() {
        val cobrar = abrirCobrar()
        m.ponerInternet(false)

        m.darDescuento(cobrar)
        m.darDescuento(cobrar)
        assertThat(datos(APPLY_DISCOUNT)).hasSize(1)
        assertThat(cobrar.state.value.notice).isEqualTo("Sin conexión — descuento guardado; se sincronizará solo")

        m.darDescuento(cobrar, "d-2")
        assertThat(datos(APPLY_DISCOUNT).map { it.get("discountId").asString }).containsExactly("d-1", "d-2").inOrder()
    }

    /** Con otro motivo el SERVIDOR la rechazaría: ya no queda nada por regalar. Con una ronda nueva sí hace falta otra. */
    @Test
    fun `P1 otra cortesía de la cuenta mientras espera una que ya la cubre no crea otra, y con una ronda nueva sí`() {
        val ver = abrirVerCuenta()
        m.ponerInternet(false)
        fun regalar(motivo: String) {
            ver.compWholeOrder(motivo)
            m.hasta("contesta") { !ver.isComping.value }
        }
        regalar("Reclamo del cliente")
        regalar("Amigos y familia")
        assertThat(datos(COMP_ORDER)).hasSize(1)
        assertThat(ver.notice.value).isEqualTo("Sin conexión — cortesía guardada; se sincronizará sola")

        m.pendingCart.addSimple("p-1", "Agua", BigDecimal("30.00"))
        ver.sendRound()
        m.hasta("la ronda queda en la cola") { ADD_ITEMS in m.tiposEnLaCola() && !m.pendingCart.vaEnCamino(ORIGINAL) }
        regalar("Amigos y familia")
        assertThat(datos(COMP_ORDER)).hasSize(2)
    }

    /** Con lo que se fue en la lista, el SERVIDOR lo hallaría en la otra cuenta y rechazaría la cortesía entera. */
    @Test
    fun `P1 con una separación sin subir lleva sólo lo que quedó en esta cuenta`() {
        val lista = descuentoTrasSeparar(""","renglones":${Gson().toJson(listOf(TACOS, REFRESCO, POZOLE))}""")
        assertThat(lista).containsExactly(REFRESCO.id, POZOLE.id)
    }

    /** La versión anterior de la app no guardaba qué quedó: no se adivina, va como antes. */
    @Test
    fun `una separación que no dice qué quedó va sin lista`() {
        assertThat(descuentoTrasSeparar("")).isNull()
    }

    private fun descuentoTrasSeparar(foto: String): List<String>? {
        val cobrar = abrirCobrar()
        m.servidor.enCurso = { it.type == SyncIntentTypes.SPLIT_ORDER }
        m.encolar(SyncIntentTypes.SPLIT_ORDER, """{"orderId":"$ORIGINAL","itemRefs":["${TACOS.id}"],"newLocalOrderId":"nueva-1"$foto}""")
        m.darDescuento(cobrar)
        return datos(APPLY_DISCOUNT).single().lista()
    }
}
