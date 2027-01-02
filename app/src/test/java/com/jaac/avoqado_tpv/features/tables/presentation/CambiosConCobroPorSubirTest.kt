package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import android.database.sqlite.SQLiteException
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_SIN_REGISTRAR
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_SUBIENDOSE
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.ADD_ITEMS
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.OPEN_TABLE
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.PAY_CASH
import com.jaac.avoqado_tpv.features.tables.domain.model.ActiveStaffMember
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.MESA
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.ORIGINAL
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.POZOLE
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.TACOS
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.VENUE
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.cuentaSeparada
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Modifier

/**
 * hz:14c40593:D17: esta terminal ya cobró la cuenta y el SERVIDOR todavía no lo sabe. Una cortesía, un descuento, un cargo u otras personas le
 * ganaban al cobro, y sobraba dinero sin venta que lo explicara.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CambiosConCobroPorSubirTest {

    private val abiertas = mutableListOf<MesaDePrueba>()

    @After
    fun cerrar() = abiertas.forEach { it.cerrar() }

    // ── Lo que no sale ──────────────────────────────────────────────────────

    @Test
    fun `P1 la cortesía de la cuenta no sale, y no se pide el PIN del gerente en balde`() = noSale(CORTESIA)

    @Test
    fun `P1 la cortesía de un producto no sale`() = noSale(CORTESIA_DE_UNO)

    @Test
    fun `P1 un descuento no sale`() = noSale(DESCUENTO)

    /** hz:3f9045b4:D3: el cupón tecleado también rebaja la cuenta. */
    @Test
    fun `P1 un cupón no sale`() = noSale(CUPON)

    /** Cobrada completa aquí, quitarlo dejaba un resto que el cliente no debe. */
    @Test
    fun `P1 quitar un descuento no sale`() = noSale(SIN_DESCUENTO)

    @Test
    fun `P1 un cargo por servicio no sale`() = noSale(CARGO)

    @Test
    fun `P1 quitar un cargo por servicio no sale`() = noSale(SIN_CARGO)

    /** Con otras personas el SERVIDOR pone o quita solo el cargo por servicio. */
    @Test
    fun `P1 cambiar las personas no sale`() = noSale(PERSONAS)

    /** Salía detrás del cobro, el SERVIDOR la rechazaba al volver, ya sin nadie enfrente, y un gerente tenía que revisarla. */
    @Test
    fun `cancelar la cuenta espera a que suba el cobro, en efectivo o con tarjeta`() {
        for (caso in listOf(EN_ESPERA, TARJETA, ILEGIBLE)) {
            val m = otraMesa()
            m.servidor.enCurso = { true }
            m.tocarEnElPlano()
            val ver = m.entrarAVerCuenta()
            m.hasta("lee la cuenta") { ver.check.value != null }
            m.yaCobro(caso)
            noCancela(m, ver, caso, COBROS.getValue(caso))
        }
    }

    private fun noCancela(m: MesaDePrueba, ver: TableOrderViewModel, caso: String, dice: String) {
        ver.cancelOrder("Se fueron")
        m.hasta("con $caso contesta") { ver.error.value != null || ver.cancelled.value }
        assertWithMessage("con $caso: lo que lee la CAJERA").that(ver.error.value).isEqualTo(dice)
        assertWithMessage("con $caso: sigue en la cuenta").that(ver.cancelled.value || ver.isCancelling.value).isFalse()
        assertWithMessage("con $caso: no se guarda").that(m.tiposEnLaCola()).doesNotContain(SyncIntentTypes.CANCEL_ORDER)
    }

    // ── Lo que sí ───────────────────────────────────────────────────────────

    @Test
    fun `sin un cobro por subir todo sale igual, también con una ronda en la cola o el cobro de otra cuenta`() {
        for (cambio in CAMBIOS) for (caso in listOf("nada", "ronda", "cobro de otra")) {
            if (cambio == CUPON && caso == "ronda") continue // espera: ver la prueba de abajo
            val m = otraMesa()
            m.servidor.enCurso = { true }
            m.tocarEnElPlano()
            val (hacer, dice) = m.abrirPara(cambio)
            if (caso == "ronda") m.encolar(ADD_ITEMS, """{"orderId":"$ORIGINAL","items":[]}""")
            if (caso == "cobro de otra") m.encolar(PAY_CASH, """{"orderId":"cuenta-de-al-lado","amountCents":5000}""")
            hacer()
            m.hasta("$cambio con $caso sale") { m.salieron() == 1 }
            assertWithMessage("$cambio con $caso").that(dice()).isNoneOf(ESPERA, REVISA, NO_SE_SABE)
        }
    }

    /** hz:3f9045b4:D3: el cupón se valida contra la cuenta del SERVIDOR, así que espera a la ronda que todavía no tiene. */
    @Test
    fun `P1 con una ronda por subir el cupón no sale y lo dice`() {
        val m = otraMesa()
        m.servidor.enCurso = { true }
        m.tocarEnElPlano()
        val (hacer, dice) = m.abrirPara(CUPON)
        m.encolar(ADD_ITEMS, """{"orderId":"$ORIGINAL","items":[]}""")
        hacer()
        m.hasta("contesta") { dice() != null || m.salieron() > 0 }
        assertThat(dice()).isEqualTo(TablesRepository.CAMBIO_POR_SINCRONIZAR)
        assertThat(m.salieron()).isEqualTo(0)
    }

    /** El nombre, mover y asignar no tocan el dinero; cancelar con un cobro POR REVISAR es la salida de una cuenta cuyo cobro nunca entró. */
    @Test
    fun `el nombre, mover, asignar y cancelar siguen saliendo con un cobro por revisar`() {
        val acciones = mapOf<String, TableOrderViewModel.() -> Unit>(
            SyncIntentTypes.UPDATE_DETAILS to { updateOrderDetails("Ana", null) },
            SyncIntentTypes.MOVE_ORDER to { moveOrder(DiningTable("mesa-9", "9")) },
            SyncIntentTypes.ASSIGN_ORDER to { assignOrder(ActiveStaffMember("staff-2", "Luis")) },
            SyncIntentTypes.CANCEL_ORDER to { cancelOrder("Se fueron") },
        )
        for ((tipo, hacer) in acciones) for (caso in listOf(POR_REVISAR, TARJETA_POR_REVISAR)) {
            val m = otraMesa()
            m.tocarEnElPlano()
            val ver = m.entrarAVerCuenta()
            m.hasta("lee la cuenta") { ver.check.value != null }
            m.servidor.enCurso = { true }
            m.yaCobro(caso)
            ver.hacer()
            m.hasta("$tipo con $caso queda en la cola") { tipo in m.tiposEnLaCola() }
        }
    }

    /** Sin internet la mesa se cobra, se ve libre y se vuelve a abrir: el cobro es de la cuenta de antes, no de la nueva. */
    @Test
    fun `sin internet, la cuenta nueva de una mesa ya cobrada sí se cancela, y la cobrada no`() {
        for (cuenta in listOf("local-2", "local-1")) {
            val m = otraMesa()
            m.servidor.enCurso = { true }
            m.ponerInternet(false)
            m.encolar(OPEN_TABLE, """{"tableId":"$MESA","localOrderId":"local-1"}""")
            m.encolar(PAY_CASH, """{"localOrderId":"local-1","amountCents":5000}""")
            m.encolar(OPEN_TABLE, """{"tableId":"$MESA","localOrderId":"local-2"}""")
            m.encolar(ADD_ITEMS, """{"localOrderId":"local-2","items":[]}""")
            m.tocarEnElPlano(cuenta)
            val ver = m.entrarAVerCuenta()
            if (cuenta == "local-1") { noCancela(m, ver, "su propio cobro", ESPERA); continue }
            ver.cancelOrder("Se fueron")
            m.hasta("la cancelación queda en la cola: ${ver.error.value}") { SyncIntentTypes.CANCEL_ORDER in m.tiposEnLaCola() }
            assertThat(ver.error.value).isNull()
        }
    }

    /** Ni una ronda por subir ni el cobro de otra cuenta la detienen. */
    @Test
    fun `sin un cobro suyo, cancelar sale igual que antes`() {
        for ((tipo, payload) in listOf(ADD_ITEMS to """{"orderId":"$ORIGINAL","items":[]}""", PAY_CASH to """{"orderId":"cuenta-de-al-lado","amountCents":5000}""")) {
            val m = otraMesa()
            m.servidor.enCurso = { true }
            m.tocarEnElPlano()
            val ver = m.entrarAVerCuenta()
            m.hasta("lee la cuenta") { ver.check.value != null }
            m.encolar(tipo, payload)
            ver.cancelOrder("Se fueron")
            m.hasta("con $tipo la cancelación queda en la cola") { SyncIntentTypes.CANCEL_ORDER in m.tiposEnLaCola() }
        }
    }

    // ── De qué cuenta es el cobro ───────────────────────────────────────────

    @Test
    fun `P1 encuentra el cobro con cualquiera de los ids que tuvo la cuenta`() {
        val aLaLlave = """{"localOrderId":"local-1","amountCents":5000}"""
        val casos = mapOf<String, MesaDePrueba.() -> Unit>(
            "se abrió sin red y la sesión se acuerda" to {
                session.start(TableSession.Active(tableId = MESA, tableNumber = "4", orderId = ORIGINAL, version = 7, localOrderId = "local-1"))
                encolar(PAY_CASH, aLaLlave)
            },
            "se abrió sin red, ya subió y se volvió a tocar en el plano" to {
                encolar(OPEN_TABLE, """{"tableId":"$MESA","localOrderId":"local-1"}""")
                subirLaCola()
                encolar(PAY_CASH, aLaLlave)
            },
            "se abrió sin red y el acuse no ha llegado" to {
                encolar(OPEN_TABLE, """{"tableId":"$MESA","localOrderId":"local-1"}""")
                encolar(PAY_CASH, aLaLlave)
            },
            "se separó de otra y se cobró con su llave" to {
                servidor.cuentas[ORIGINAL] = cuentaSeparada(TACOS, POZOLE)
                encolar(PAY_CASH, """{"localOrderId":"llave-de-otra-terminal","amountCents":5000}""")
            },
            "nació de otra cuando llegó tarde su ronda" to {
                servidor.ademas = {
                    getAsJsonObject("tarjeta").run {
                        add("origenes", JsonParser.parseString("""["cuenta-de-antes"]"""))
                        addProperty("aparatoDeOrigen", outbox.deviceId)
                    }
                }
                encolar(PAY_CASH, """{"orderId":"cuenta-de-antes","amountCents":5000}""")
            },
        )
        for (cambio in listOf(CORTESIA, DESCUENTO, PERSONAS)) for ((caso, preparar) in casos) {
            val m = otraMesa()
            m.servidor.enCurso = { it.type == PAY_CASH || (it.type == OPEN_TABLE && caso.endsWith("no ha llegado")) }
            m.preparar()
            if (m.session.current() == null) m.tocarEnElPlano()
            val (hacer, dice) = m.abrirPara(cambio)
            hacer()
            m.hasta("$cambio contesta ($caso)") { dice() != null || m.salieron() > 0 }

            assertWithMessage("$cambio, $caso").that(m.salieron()).isEqualTo(0)
            assertWithMessage("$cambio, $caso").that(dice()).isEqualTo(ESPERA)
        }
    }

    /** «Juntar cuentas» preguntaba sólo por el id del SERVIDOR: la que se abrió sin red, con su acuse en camino, se juntaba sin contar su efectivo. */
    @Test
    fun `P1 «Juntar cuentas» también ve el cobro de una cuenta cuya apertura no se ha confirmado`() {
        val m = otraMesa()
        m.servidor.cuentas["cuenta-de-al-lado"] = ServidorDeMesas.Cuenta("A-102", 3, mutableListOf(POZOLE))
        m.servidor.enCurso = { true }
        m.tocarEnElPlano(cuentas = 2)
        val ver = m.entrarAVerCuenta()
        m.hasta("lee la cuenta") { ver.check.value != null }
        m.encolar(OPEN_TABLE, """{"tableId":"$MESA","localOrderId":"local-1"}""")
        m.encolar(PAY_CASH, """{"localOrderId":"local-1","amountCents":5000}""")

        ver.mergeOrders(CuentaParaJuntar(DiningTable(MESA, "4"), OpenCheckSummary("cuenta-de-al-lado", "A-102")))
        m.hasta("contesta") { ver.error.value != null || ver.notice.value != null }
        assertThat(ver.error.value).isEqualTo(JUNTAR_CON_COBRO)
        assertThat(m.tiposEnLaCola()).containsExactly(OPEN_TABLE, PAY_CASH)
    }

    // ── Al subir ────────────────────────────────────────────────────────────

    @Test
    fun `P1 al subir el cobro, «Cobrar» se destraba solo y en el SERVIDOR quedan el pago y ningún cambio`() {
        val m = otraMesa()
        m.servidor.enCurso = { true }
        m.tocarEnElPlano()
        val cobrar = m.entrarACobrar()
        m.pagarEnEfectivo(cobrar, centavos = 5_000)
        cobrar.consumeCashReceipt()
        cobrar.applyDiscount("d-1")
        m.hasta("contesta") { cobrar.state.value.errorMessage != null || m.servidor.cambios.isNotEmpty() }
        assertThat(cobrar.state.value.errorMessage).isEqualTo(ESPERA)

        m.servidor.enCurso = { false }
        m.hasta("se quita solo") { m.pasan(1); cobrar.state.value.pendienteSinSubir == null }
        assertThat(m.servidor.cuentas.getValue(ORIGINAL).pagos).containsExactly(5_000L)
        assertThat(m.servidor.cambios).isEmpty()
        assertThat(m.tiposEnLaCola()).containsExactly(PAY_CASH)
        assertThat(cobrar.state.value.remaining.toPlainString()).isEqualTo("197.50")
    }

    /** hz:0e9fdf20:D12: una lectura que ya viajaba terminaba después del «no» y lo borraba antes de que la CAJERA lo leyera. */
    @Test
    fun `P1 una lectura que termina después del aviso no lo borra`() {
        val m = otraMesa()
        m.servidor.enCurso = { true }
        m.tocarEnElPlano()
        val cobrar = m.entrarACobrar()
        m.hasta("lee la cuenta") { cobrar.state.value.check != null }
        m.yaCobro(EN_ESPERA)
        val contesta = CompletableDeferred<Unit>()
        var viajando = false
        var leidas = 0
        m.servidor.alLeer = { viajando = true; contesta.await(); leidas++ }
        cobrar.loadCheck()
        m.hasta("la lectura va en camino") { viajando }

        cobrar.applyDiscount("d-1")
        m.hasta("contesta") { cobrar.state.value.errorMessage != null }
        contesta.complete(Unit)
        m.hasta("la lectura termina") { leidas > 0 }
        m.pasan(1)
        assertThat(cobrar.state.value.errorMessage).isEqualTo(ESPERA)

        cobrar.consumeError(ESPERA) // la pantalla ya lo enseñó
        m.pasan(6)
        assertThat(cobrar.state.value.errorMessage).isNull()
        assertThat(m.salieron()).isEqualTo(0)
    }

    // ── Una acción nueva ────────────────────────────────────────────────────

    /**
     * En la terminal cada acción llama directo a [TablesRepository]: no hay un punto por donde pasen todas. Una función nueva truena aquí hasta que
     * alguien decide si cambia el dinero de una cuenta (y entonces pregunta antes `SepararCuenta.cobroPorSubir`) o no.
     */
    @Test
    fun `toda función nueva de TablesRepository dice si cambia el dinero de una cuenta`() {
        val preguntanAntes = setOf("compOrder", "applyDiscount", "applyCoupon", "removeDiscount", "applyServiceCharge", "removeServiceCharge", "updateOrderDetails")
        val conSuPropiaGuarda = setOf("separarCuenta", "splitOrderBySeat", "mergeOrders", "cancelOrder", "payCash", "cerrarEnCero", "clearTable")
        val noTocanElDinero = setOf(
            "getTables", "getFloorElements", "getOrder", "getProducts", "getCategories", "getAvailableDiscounts", "getAvailableServiceCharges",
            "getActiveStaff", "openTable", "addItems", "moveOrder", "assignOrder", "resolverSeparacion", "esperaSuSeparacion",
        )
        val suspendidas = TablesRepository::class.java.declaredMethods
            .filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && it.parameterTypes.lastOrNull()?.simpleName == "Continuation" }
            .map { it.name.substringBefore('-').substringBefore('$') }
        assertThat(suspendidas).containsExactlyElementsIn(preguntanAntes + conSuPropiaGuarda + noTocanElDinero)
    }

    // ── Dobles ──────────────────────────────────────────────────────────────

    private fun otraMesa() = MesaDePrueba().also { abiertas += it }

    /** Con la pantalla ya abierta, el cobro queda por subir y la CAJERA confirma el [cambio]: no sale ni se guarda, y se dice por qué. */
    private fun noSale(cambio: String) {
        for ((caso, texto) in COBROS) {
            val m = otraMesa()
            m.servidor.enCurso = { true } // lo que está en la cola se queda ahí
            m.tocarEnElPlano()
            val (hacer, dice) = m.abrirPara(cambio)
            m.yaCobro(caso)
            hacer()
            m.hasta("$cambio con $caso contesta") { dice() != null || m.salieron() > 0 }
            val dijo = dice()
            m.pasan(1)

            assertWithMessage("$cambio con $caso: cuántas salieron").that(m.salieron()).isEqualTo(0)
            assertWithMessage("$cambio con $caso: lo que lee la CAJERA").that(dijo).isEqualTo(texto)
            coVerify(exactly = 0) { m.gerente.paraCortesia(any(), any(), any()) }
        }
    }

    private fun MesaDePrueba.yaCobro(caso: String) {
        when (caso) {
            EN_ESPERA -> encolar(PAY_CASH, """{"orderId":"$ORIGINAL","amountCents":5000}""")
            POR_REVISAR -> encolar(PAY_CASH, """{"orderId":"$ORIGINAL","amountCents":5000}""")
                .let { correr { outbox.applyAck(it, SyncIntentEntity.STATUS_REJECTED, "SHIFT_CLOSED") } }
            TARJETA -> coEvery { dineroDeTarjeta.motivo(VENUE, ORIGINAL) } returns TARJETA_SUBIENDOSE
            TARJETA_POR_REVISAR -> coEvery { dineroDeTarjeta.motivo(VENUE, ORIGINAL) } returns TARJETA_SIN_REGISTRAR
            ILEGIBLE -> coEvery { dao.vivasQueMencionan(any(), any()) } throws SQLiteException("no abre")
        }
    }

    /** Abre la pantalla de ese [cambio] y espera la cuenta: lo que hace la CAJERA al confirmarlo, y lo que lee después. */
    private fun MesaDePrueba.abrirPara(cambio: String): Pair<() -> Unit, () -> String?> {
        if (cambio in setOf(CORTESIA, CORTESIA_DE_UNO, PERSONAS)) {
            val ver = entrarAVerCuenta()
            hasta("lee la cuenta") { ver.check.value != null }
            val hacer = {
                when (cambio) {
                    CORTESIA -> ver.compWholeOrder("Error de cocina")
                    CORTESIA_DE_UNO -> ver.compItems(setOf(POZOLE.id), "Error de cocina")
                    else -> ver.updateOrderDetails(name = null, covers = 8)
                }
            }
            return hacer to { ver.error.value ?: ver.notice.value }
        }
        val cobrar = entrarACobrar()
        hasta("lee la cuenta") { cobrar.state.value.check != null }
        val hacer = {
            when (cambio) {
                DESCUENTO -> cobrar.applyDiscount("d-1")
                CUPON -> cobrar.applyCoupon("VERANO20")
                SIN_DESCUENTO -> cobrar.removeDiscount("d-1")
                CARGO -> cobrar.applyServiceCharge("c-1")
                else -> cobrar.removeServiceCharge("c-1")
            }
        }
        return hacer to { cobrar.state.value.run { errorMessage ?: notice } }
    }

    /** Cuántos cambios salieron: por su ruta directa o guardados en la cola. */
    private fun MesaDePrueba.salieron(): Int = servidor.cambios.size + tiposEnLaCola().count {
        it in setOf(SyncIntentTypes.COMP_ORDER, SyncIntentTypes.APPLY_DISCOUNT, SyncIntentTypes.APPLY_SERVICE_CHARGE, SyncIntentTypes.UPDATE_DETAILS)
    }

    private companion object {
        const val CORTESIA = "Cortesía de la cuenta"
        const val CORTESIA_DE_UNO = "Cortesía de un producto"
        const val DESCUENTO = "Descuento"
        const val CUPON = "Cupón"
        const val SIN_DESCUENTO = "Quitar descuento"
        const val CARGO = "Cargo"
        const val SIN_CARGO = "Quitar cargo"
        const val PERSONAS = "Personas"
        val CAMBIOS = listOf(CORTESIA, CORTESIA_DE_UNO, DESCUENTO, CUPON, SIN_DESCUENTO, CARGO, SIN_CARGO, PERSONAS)

        const val EN_ESPERA = "efectivo en espera"
        const val POR_REVISAR = "efectivo por revisar"
        const val TARJETA = "tarjeta por subir"
        const val TARJETA_POR_REVISAR = "tarjeta sin registrar"
        const val ILEGIBLE = "la cola no abre"

        const val ESPERA = "Esta cuenta tiene un cobro sin sincronizar: espera a que se sincronice para hacer este cambio."
        const val REVISA = "Esta cuenta tiene un cobro por revisar: avisa al gerente antes de hacer este cambio."
        const val NO_SE_SABE = "No se pudo revisar si esta cuenta tiene un cobro sin sincronizar. Intenta de nuevo."
        val COBROS = mapOf(EN_ESPERA to ESPERA, POR_REVISAR to REVISA, TARJETA to ESPERA, TARJETA_POR_REVISAR to REVISA, ILEGIBLE to NO_SE_SABE)
    }
}
