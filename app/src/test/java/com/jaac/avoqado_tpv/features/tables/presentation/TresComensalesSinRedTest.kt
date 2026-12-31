package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.semantics.SemanticsNode
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.features.tables.data.RenglonDeCuenta
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.PAY_CASH
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.SPLIT_ORDER
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.ORIGINAL
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.POZOLE
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.REFRESCO
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.TACOS
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.seLleva
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * hz:14c40593:D5: la promesa. Tres personas de la «Mesa 4» pagan cada una lo suyo SIN INTERNET, desde «Cobrar», y al volver la conexión todo
 * cuadra, también cuando el SERVIDOR no acepta una separación: el dinero nunca se pierde ni se cobra dos veces.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class TresComensalesSinRedTest {

    private var mesa = MesaDePrueba()
    private val servidor = mesa.servidor
    private lateinit var cobrar: TableCheckoutViewModel

    @After
    fun cerrar() {
        cerrarPantallas()
        mesa.cerrar()
    }

    @Test
    fun `P1 cada quien paga lo suyo sin internet y al volver no queda nada por resolver`() {
        abrirYQuedarseSinInternet()

        separarYCobrar(POZOLE)
        volverALaOriginal()
        separarYCobrar(REFRESCO)
        volverALaOriginal()
        cobrarTodo()

        assertThat(mesa.tiposEnLaCola()).containsExactly(SPLIT_ORDER, PAY_CASH, SPLIT_ORDER, PAY_CASH, PAY_CASH).inOrder()
        assertThat(cobrado()).containsExactly(8_910L, 3_960L, 11_880L).inOrder()

        volverElInternet()
        assertThat(servidor.cuentas.values.map { it.pagos to it.debe })
            .containsExactly(listOf(11_880L) to 0L, listOf(8_910L) to 0L, listOf(3_960L) to 0L).inOrder()
        assertThat(mesa.rechazadas()).isEmpty()
    }

    @Test
    fun `P1 si no acepta la segunda separación, su efectivo se queda en la cuenta original`() {
        abrirYQuedarseSinInternet()
        separarYCobrar(POZOLE)
        volverALaOriginal()
        separarYCobrar(REFRESCO)
        volverALaOriginal()
        cobrarTodo()

        volverElInternet(rechaza = REFRESCO)

        assertThat(servidor.cuentas.getValue(ORIGINAL).pagos).containsExactly(3_960L, 11_880L).inOrder()
        assertThat(servidor.cuentas.values.map { it.debe }).containsExactly(0L, 0L)
        assertThat(mesa.rechazadas()).containsExactly(SPLIT_ORDER)
    }

    @Test
    fun `P1 si no acepta la segunda antes de cobrarla, la original vuelve a deber eso y se cobra ahí`() {
        abrirYQuedarseSinInternet()
        separarYCobrar(POZOLE)
        volverALaOriginal()
        cobrar = mesa.separar(cobrar, REFRESCO)
        val refresco = mesa.session.current()!!.orderId
        volverALaOriginal()
        cobrarTodo()
        assertThat(mesa.cuentasDelPlano()).containsExactly(refresco, "39.60")
        mesa.tocarEnElPlano(refresco, lugar = 3, cuentas = 3)
        cobrar = mesa.entrarACobrar()

        servidor.rechaza = { if (it.seLleva(REFRESCO)) "Ese producto ya no está en la cuenta." else null }
        mesa.ponerInternet(true)
        mesa.hasta("regresa a la original") { cobrar.state.value.let { it.check?.id == ORIGINAL && it.remaining.toPlainString() == "39.60" } }

        assertThat(cobrar.state.value.avisoDelCobro).isEqualTo("No se pudo separar «Mesa 4 - 3». Ese producto ya no está en la cuenta.")
        assertThat(mesa.cuentasDelPlano()).isEmpty() // desde aquí la enseña el SERVIDOR
        assertThat(servidor.vecesQueSeLibero).isEqualTo(0)

        cobrarTodo()
        assertThat(servidor.cuentas.values.map { it.debe }).containsExactly(0L, 0L)
        assertThat(mesa.rechazadas()).containsExactly(SPLIT_ORDER)
    }

    @Test
    fun `P1 si no acepta la primera, los tres efectivos pagan completa la cuenta original`() {
        abrirYQuedarseSinInternet()
        separarYCobrar(POZOLE)
        volverALaOriginal()
        separarYCobrar(REFRESCO)
        volverALaOriginal()
        cobrarTodo()

        volverElInternet(rechaza = POZOLE)

        assertThat(servidor.cuentas.values.single().pagos).containsExactly(8_910L, 3_960L, 11_880L).inOrder()
        assertThat(servidor.cuentas.values.single().debe).isEqualTo(0L)
        assertThat(mesa.rechazadas()).containsExactly(SPLIT_ORDER, SPLIT_ORDER) // la segunda tampoco: ya tenía un abono
    }

    @Test
    fun `P1 la original se cobra primero y la separación no se acepta, queda pagada exacta`() {
        abrirYQuedarseSinInternet()
        cobrar = mesa.separar(cobrar, POZOLE)
        val pozole = mesa.session.current()!!.orderId
        volverALaOriginal()
        cobrarTodo()
        mesa.tocarEnElPlano(pozole, lugar = 2, cuentas = 2)
        cobrar = mesa.entrarACobrar()
        cobrarTodo()

        volverElInternet(rechaza = POZOLE)

        assertThat(servidor.cuentas.values.single().pagos).containsExactly(15_840L, 8_910L).inOrder()
        assertThat(servidor.cuentas.values.single().debe).isEqualTo(0L)
        assertThat(mesa.rechazadas()).containsExactly(SPLIT_ORDER) // y ningún «Liberar mesa»
    }

    @Test
    fun `P1 sube sólo la primera, se vuelve a ir el internet y la original se cobra en lo que le quedó`() {
        abrirYQuedarseSinInternet()
        separarYCobrar(POZOLE)
        volverALaOriginal()
        separarYCobrar(REFRESCO)

        servidor.enCurso = { it.seLleva(REFRESCO) }
        mesa.ponerInternet(true)
        mesa.subirLaCola()
        mesa.ponerInternet(false)
        servidor.enCurso = { false }
        volverALaOriginal()
        cobrarTodo()

        assertThat(cobrado().last()).isEqualTo(11_880L)
        volverElInternet()
        assertThat(servidor.cuentas.values.map { it.debe }).containsExactly(0L, 0L, 0L)
        assertThat(mesa.rechazadas()).isEmpty()
    }

    @Test
    fun `P1 separa, deshace y separa otra cosa, todo sin internet`() {
        abrirYQuedarseSinInternet()
        mesa.separar(cobrar, POZOLE)
        val pozole = mesa.session.current()!!.orderId
        mesa.encolar("MERGE_ORDERS", """{"orderId":"$ORIGINAL","sourceLocalOrderId":"$pozole","deshacerSeparacion":true,"porCuenta":true}""")

        volverALaOriginal()
        separarYCobrar(REFRESCO)
        volverALaOriginal()
        cobrarTodo()

        assertThat(cobrado()).containsExactly(3_960L, 20_790L).inOrder()
        volverElInternet()
        assertThat(servidor.cuentas.values.map { it.debe }).containsExactly(0L, 0L, 0L)
        assertThat(servidor.cuentas.getValue(ORIGINAL).renglones).containsExactly(TACOS, POZOLE)
        assertThat(mesa.rechazadas()).isEmpty()
    }

    /** Codex código r2 #4 (hz:2eb4740a:D14): la segunda separación sale de lo guardado, que no traía los extras: dos «1× Dulce $8.00» iguales. */
    @Test
    @Config(qualifiers = TAMANO_DE_LA_TERMINAL)
    fun `D14 sin internet la segunda separación dice los extras de cada uno, también al reabrir la app`() {
        val deFresa = RenglonDeCuenta("dulce-fresa", "Dulce", cantidad = 1, parteCents = 800)
        val deNuez = RenglonDeCuenta("dulce-nuez", "Dulce", cantidad = 1, parteCents = 800)
        servidor.cuentas.getValue(ORIGINAL).renglones.run { clear(); addAll(listOf(TACOS, deFresa, deNuez)) }
        servidor.ademas = {
            getAsJsonArray("items").map { it.asJsonObject }.forEach { producto ->
                val extra = mapOf(deFresa.id to "Fresa", deNuez.id to "Nuez")[producto.get("id").asString] ?: return@forEach
                producto.add("modifiers", JsonParser.parseString("""[{"id":"$extra","name":"$extra"}]"""))
            }
        }
        abrirYQuedarseSinInternet(debe = "134.80")
        separarYCobrar(TACOS)

        volverALaOriginal()
        assertThat(enVerCuenta()).containsAtLeast("En la cuenta", "1× Dulce", "Fresa", "$8.00", "1× Dulce", "Nuez", "$8.00").inOrder()
        assertThat(laHojaDeSeparar().textos()).containsAtLeast("1× Dulce", "Fresa", "$8.00", "1× Dulce", "Nuez", "$8.00").inOrder()

        mesa = mesa.reabrir()
        volverALaOriginal()
        laHojaDeSeparar().queSeTocan().single { it.dice("Nuez") }.tocar()
        laVentanaAhora().queSeTocan().single { it.dice("Separar y cobrar $8.00") }.tocar()
        mesa.hasta("se separa") { cobrar.state.value.cuentaNueva }
        cobrar = mesa.entrarACobrar()
        cobrarTodo()

        volverElInternet()
        assertThat(servidor.cuentas.values.map { cuenta -> cuenta.renglones.map { it.id } })
            .containsExactly(listOf(deFresa.id), listOf(TACOS.id), listOf(deNuez.id)).inOrder()
        assertThat(mesa.rechazadas()).isEmpty()
    }

    /** Lo que se lee en «Ver cuenta» sin internet. */
    private fun enVerCuenta(): List<String> {
        val ver = mesa.entrarAVerCuenta()
        mesa.hasta("sabe qué trae la cuenta") { ver.separable.value != null }
        return nodos {
            TableOrderScreenContent(
                session = mesa.session.current()!!, check = null, isLoadingCheck = false, checkLoadFailed = false, isSending = false,
                sendTakingLong = false, pendingLines = emptyList(), queuedLines = emptyList(), saldoSinRed = ver.saldoSinRed.value,
                separable = ver.separable.value, readOnly = false, readOnlyForPayment = false, lockOwnerName = null,
                snackbarHostState = SnackbarHostState(), onNavigateBack = {}, onAddProducts = {}, onSendRound = {}, onRetryLoad = {},
                onNavigateToCheckout = {}, isOnline = false,
            )
        }.textos()
    }

    private fun laHojaDeSeparar(): List<SemanticsNode> {
        mesa.abrirLaHoja(cobrar)
        val pantalla = cobrar.state.value
        return nodos(enVentana = true) {
            SplitOrderSheet(pantalla.separar!!, pantalla.check?.items.orEmpty(), onDismiss = {}, onConfirm = cobrar::separar)
        }
    }

    // ── Lo que hace el MESERO ───────────────────────────────────────────────

    private fun abrirYQuedarseSinInternet(debe: String = "247.50") {
        mesa.tocarEnElPlano()
        cobrar = mesa.entrarACobrar()
        mesa.hasta("lee la cuenta") { cobrar.state.value.remaining.toPlainString() == debe && cobrar.state.value.check != null }
        mesa.ponerInternet(false)
    }

    private fun separarYCobrar(renglon: RenglonDeCuenta) {
        cobrar = mesa.separar(cobrar, renglon)
        cobrarTodo()
    }

    private fun cobrarTodo() {
        assertThat(mesa.pagarEnEfectivo(cobrar).isSettlingPayment).isTrue()
        mesa.hasta("suelta la mesa") { mesa.session.current() == null }
    }

    private fun volverALaOriginal() {
        mesa.tocarEnElPlano(ORIGINAL)
        cobrar = mesa.entrarACobrar()
    }

    private fun volverElInternet(rechaza: RenglonDeCuenta? = null) {
        servidor.rechaza = { fila -> "No se puede separar.".takeIf { rechaza != null && fila.seLleva(rechaza) } }
        mesa.ponerInternet(true)
        mesa.subirLaCola()
        assertThat(mesa.cola().count { it.status == "PENDING" }).isEqualTo(0)
    }

    private fun cobrado(): List<Long> = mesa.cobrosEnLaCola().map { it.get("amountCents").asLong }
}
