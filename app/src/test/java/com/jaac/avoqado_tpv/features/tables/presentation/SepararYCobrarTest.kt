package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import android.database.sqlite.SQLiteException
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.features.tables.data.CUENTA_SE_ACTUALIZA
import com.jaac.avoqado_tpv.features.tables.data.PlanoGuardado
import com.jaac.avoqado_tpv.features.tables.data.SEPARADA_POR_CONFIRMAR
import com.jaac.avoqado_tpv.features.tables.data.SEPARADA_SIN_RED
import com.jaac.avoqado_tpv.features.tables.data.SEPARAR_CON_CAMBIOS
import com.jaac.avoqado_tpv.features.tables.data.SEPARAR_CON_COBRO
import com.jaac.avoqado_tpv.features.tables.data.SEPARAR_CON_RONDA_EN_CAMINO
import com.jaac.avoqado_tpv.features.tables.data.SEPARAR_SIN_ENVIAR
import com.jaac.avoqado_tpv.features.tables.data.SEPARAR_SIN_LEER_LA_COLA
import com.jaac.avoqado_tpv.features.tables.data.SIN_CUENTA_SIN_RED
import com.jaac.avoqado_tpv.features.tables.data.SaldoSinRed
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.ADD_ITEMS
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.COMP_ORDER
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.PAY_CASH
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.SPLIT_ORDER
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailModifier
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.MESA
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.ORIGINAL
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.POZOLE
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.REFRESCO
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.TACOS
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.VENUE
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.seLleva
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.math.BigDecimal

/** hz:14c40593:D5 (T5): «Por producto» en «Cobrar» separa la cuenta y abre el cobro de la nueva, con y sin internet. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class SepararYCobrarTest {

    private val abiertas = mutableListOf<MesaDePrueba>()
    private val mesa by lazy { otraMesa() }
    private val servidor get() = mesa.servidor

    @After
    fun cerrar() = abiertas.forEach { it.cerrar() }

    // ── Con internet ────────────────────────────────────────────────────────

    @Test
    fun `P1 con internet abre el cobro de la cuenta nueva, con su folio y la tarjeta encendida`() {
        val nueva = mesa.separar(leida(), REFRESCO, POZOLE)
        mesa.hasta("lee la nueva") { nueva.state.value.cardPaymentEnabled }

        assertThat(mesa.session.current()?.orderId).isEqualTo("cuenta-nueva-1")
        assertThat(mesa.session.current()?.label).isEqualTo("Mesa 4 - 2")
        assertThat(nueva.debe()).isEqualTo("128.70")
        assertThat(nueva.state.value.efectivoBloqueadoPor).isNull()
        assertThat(mesa.cola().map { it.type to it.status }).containsExactly(SPLIT_ORDER to SyncIntentEntity.STATUS_ACKED)
    }

    /** Otra tablet ya se llevó el Pozole: con el importe de la pantalla de antes se le cobraban a la gente $89.10 de más. */
    @Test
    fun `P1 lo que se cobra sale de la lectura de esa cuenta, nunca de la pantalla de antes`() {
        val cobrar = leida()
        servidor.cuentas.getValue(ORIGINAL).run {
            renglones -= POZOLE
            version = 8
        }
        val respuesta = CompletableDeferred<Unit>()
        servidor.alLeer = { respuesta.await() }

        val nueva = mesa.separar(cobrar, REFRESCO)
        mesa.pasan(1)
        assertThat(nueva.debe()).isEqualTo("0")
        assertThat(nueva.state.value.efectivoBloqueadoPor).isEqualTo("Cargando la cuenta…")
        assertThat(nueva.state.value.cardPaymentEnabled).isFalse()
        respuesta.complete(Unit)
        mesa.hasta("lee la nueva") { nueva.debe() == "39.60" }

        mesa.tocarEnElPlano(ORIGINAL)
        val original = mesa.entrarACobrar()
        mesa.hasta("lee la original") { original.state.value.efectivoBloqueadoPor == null }
        assertThat(original.debe()).isEqualTo("118.80") // y no 207.90
    }

    /** Cada lectura de «Cobrar» recorría la cola entera, que nunca se borra, buscando separaciones que casi ninguna cuenta tiene. */
    @Test
    fun `leer una cuenta que no se ha separado no recorre la historia de la cola`() {
        listaParaSeparar()
        coVerify(exactly = 0) { mesa.dao.separacionesQueMencionan(any(), any()) }
    }

    @Test
    fun `P1 dos toques en Separar y cobrar guardan una sola separación`() {
        val cobrar = leida()
        mesa.abrirLaHoja(cobrar)
        cobrar.separar(setOf(POZOLE.id))
        cobrar.separar(setOf(POZOLE.id))
        mesa.hasta("se separa") { cobrar.state.value.cuentaNueva }
        cobrar.separar(setOf(POZOLE.id))
        mesa.pasan(1)

        assertThat(mesa.tiposEnLaCola()).containsExactly(SPLIT_ORDER)
    }

    @Test
    fun `P1 si el SERVIDOR no acepta, la hoja sigue abierta con su texto y no hay cobro de otra cuenta`() {
        val cobrando = "Hay un cobro con tarjeta en curso en la terminal para esta cuenta y este cambio bajaría su total: espera a que termine."
        servidor.rechaza = { cobrando }
        val cobrar = leida()
        mesa.abrirLaHoja(cobrar)
        cobrar.separar(setOf(POZOLE.id))
        mesa.hasta("contesta que no") { cobrar.state.value.separar?.fallo != null }

        assertThat(cobrar.state.value.separar?.fallo).isEqualTo(cobrando)
        assertThat(cobrar.state.value.separar?.separando).isFalse()
        assertThat(cobrar.state.value.cuentaNueva).isFalse()
        assertThat(mesa.session.current()?.orderId).isEqualTo(ORIGINAL)
        mesa.hasta("se puede cobrar la de siempre") { cobrar.state.value.cardPaymentEnabled && cobrar.debe() == "247.50" }
    }

    @Test
    fun `P1 si el MESERO ya está en otra mesa, no se le cambia de cuenta`() {
        val cobrar = leida()
        val respuesta = CompletableDeferred<Unit>()
        servidor.alRecibir = { respuesta.await() }
        mesa.abrirLaHoja(cobrar)
        cobrar.separar(setOf(POZOLE.id))
        mesa.pasan(1)
        mesa.session.start(TableSession.Active(tableId = "mesa-7", tableNumber = "7", orderId = "cuenta-de-la-7"))
        respuesta.complete(Unit)
        mesa.hasta("avisa") { cobrar.state.value.avisoDelCobro != null }

        assertThat(cobrar.state.value.avisoDelCobro).isEqualTo("Cuenta separada: «Mesa 4 - 2» está en la misma mesa.")
        assertThat(cobrar.state.value.cuentaNueva).isFalse()
        assertThat(mesa.session.current()?.orderId).isEqualTo("cuenta-de-la-7")
    }

    // ── Sin internet ────────────────────────────────────────────────────────

    @Test
    fun `P1 sin internet la nueva se cobra en efectivo y la tarjeta espera`() {
        val cobrar = leida()
        mesa.ponerInternet(false)
        val nueva = mesa.separar(cobrar, POZOLE)
        mesa.hasta("sabe cuánto debe") { nueva.debe() == "89.10" }

        assertThat(nueva.state.value.efectivoBloqueadoPor).isNull()
        assertThat(nueva.state.value.avisoSinRed).isEqualTo(SEPARADA_SIN_RED)
        assertThat(nueva.state.value.cardPaymentDisabledReason).isEqualTo("Necesita conexión")
        assertThat(mesa.session.current()?.label).isEqualTo("Mesa 4 - 2")

        assertThat(mesa.pagarEnEfectivo(nueva).queued).isTrue()
        val cobro = mesa.cobrosEnLaCola().single()
        assertThat(cobro.get("localOrderId")).isNotNull() // el SERVIDOR todavía no le pone folio
        assertThat(cobro.get("expectedBalanceBeforeCents").asLong).isEqualTo(8_910)
        assertThat(cobro.get("descripcionLocal").asString).isEqualTo("Mesa 4 - 2 · $89.10") // así sale en «Acciones rechazadas»
    }

    @Test
    fun `una cuenta sin nada separado en la cola no se cobra sin haberla leído, como hoy`() {
        mesa.ponerInternet(false)
        mesa.tocarEnElPlano()
        val cobrar = mesa.entrarACobrar()
        mesa.pasan(2)

        assertThat(cobrar.state.value.efectivoBloqueadoPor).isEqualTo(SIN_CUENTA_SIN_RED)
        assertThat(cobrar.state.value.separable).isNull()
    }

    @Test
    fun `la original también se cobra en partes con lo que dice la cola`() {
        val cobrar = leida()
        mesa.ponerInternet(false)
        mesa.separar(cobrar, POZOLE)
        mesa.tocarEnElPlano(ORIGINAL)
        val original = mesa.entrarACobrar()

        mesa.pagarEnEfectivo(original, centavos = 5_000)
        mesa.hasta("resta el abono") { original.debe() == "108.40" }
        assertThat(mesa.session.current()?.orderId).isEqualTo(ORIGINAL) // falta: la mesa sigue
        original.consumeCashReceipt()
        mesa.pagarEnEfectivo(original)

        val cobros = mesa.cobrosEnLaCola()
        assertThat(cobros.map { it.get("orderId").asString }.distinct()).containsExactly(ORIGINAL)
        assertThat(cobros.map { it.get("amountCents").asLong to it.get("expectedBalanceBeforeCents").asLong })
            .containsExactly(5_000L to 15_840L, 10_840L to 10_840L).inOrder()
    }

    // ── Sube con el cobro abierto ───────────────────────────────────────────

    /** En el POS salía directo con la llave de la terminal y el SERVIDOR no la conocía (H38). Aquí, por la cola y con la que valga al tocar. */
    @Test
    fun `P1 la separación sube con «Cobrar» abierto y se cobra en la cuenta del SERVIDOR, en efectivo o con tarjeta`() {
        for (conTarjeta in listOf(false, true)) {
            val m = otraMesa()
            val nueva = separadaSinInternet(m)
            m.ponerInternet(true)
            m.subirLaCola()
            m.hasta("se enciende la tarjeta") { nueva.state.value.cardPaymentEnabled && nueva.debe() == "89.10" }

            if (conTarjeta) {
                assertThat(m.correr { nueva.prepararCobroConTarjeta(BigDecimal("89.10")) }?.orderId).isEqualTo("cuenta-nueva-1")
            } else {
                m.pagarEnEfectivo(nueva)
                assertThat(m.servidor.cuentas.getValue("cuenta-nueva-1").pagos).containsExactly(8_910L)
            }
            assertThat(m.rechazadas()).isEmpty()
        }
    }

    @Test
    fun `P1 la separación sube después de tocar «Efectivo» y el cobro cae en la cuenta nueva, entero o en partes`() {
        for (centavos in listOf(8_910L, 5_000L)) {
            val m = otraMesa()
            val nueva = separadaSinInternet(m)
            val contesta = CompletableDeferred<Unit>()
            m.servidor.alRecibir = { contesta.await() }
            m.servidor.conRed = true
            CoroutineScope(Dispatchers.Main).launch { m.coordinador.replay(MesaDePrueba.VENUE) }
            m.hasta("la separación va en camino") { m.servidor.peticiones == 1 }

            nueva.selectSplitType(CheckoutSplitType.CUSTOMAMOUNT)
            nueva.setCustomAmountInput(BigDecimal.valueOf(centavos, 2).toPlainString())
            nueva.payCash(BigDecimal.valueOf(centavos, 2), restanteDeLaPantalla = BigDecimal("89.10"))
            m.hasta("se guarda el efectivo") { m.cobrosEnLaCola().size == 1 }
            assertThat(m.session.current()?.isProvisional).isTrue()
            contesta.complete(Unit)
            m.hasta("sale el recibo") { nueva.state.value.cashReceipt != null }

            assertThat(m.servidor.cuentas.getValue("cuenta-nueva-1").pagos).containsExactly(centavos)
            assertThat(m.rechazadas()).isEmpty()
            if (centavos == 5_000L) m.hasta("dice lo que falta") { nueva.debe() == "39.10" }
        }
    }

    /** La hoja «Calcular el cambio» se cierra porque el importe se vuelve a leer: decía «ahora falta $0.00». */
    @Test
    fun `si sube con «Calcular el cambio» abierto, dice que la cuenta se actualiza y no un importe que no es`() {
        val nueva = separadaSinInternet(mesa)
        servidor.alLeer = { awaitCancellation() }
        mesa.ponerInternet(true)
        mesa.subirLaCola()
        mesa.hasta("ya es la del SERVIDOR") { mesa.session.current()?.orderId == "cuenta-nueva-1" && !nueva.state.value.isProvisional }

        nueva.avisarSiCambioLaCuenta(BigDecimal("89.10"))

        assertThat(nueva.state.value.avisoDelCobro).isEqualTo(CUENTA_SE_ACTUALIZA)
    }

    // ── El SERVIDOR tarda ───────────────────────────────────────────────────

    @Test
    fun `P1 la original dice cuánto debe sin esperar a que el SERVIDOR conteste`() {
        val cobrar = leida()
        mesa.ponerInternet(false)
        mesa.separar(cobrar, POZOLE)
        servidor.alRecibir = { awaitCancellation() }
        mesa.ponerInternet(true)
        mesa.tocarEnElPlano(ORIGINAL)
        val original = mesa.entrarACobrar()

        mesa.hasta("dice cuánto debe") { original.debe() == "158.40" }
        assertThat(original.state.value.efectivoBloqueadoPor).isNull()
    }

    /** Contestaba «en curso», eso no cambia la cola y nadie le avisaba a la pantalla: la tarjeta se quedaba apagada. */
    @Test
    fun `P1 el SERVIDOR tarda quince segundos en separar y la tarjeta se enciende sola`() {
        servidor.tardaEnSeparar(ms = 15_000)
        val cobrar = leida()
        mesa.abrirLaHoja(cobrar)
        cobrar.separar(setOf(POZOLE.id))
        mesa.hasta("le llega al SERVIDOR") { servidor.peticiones == 1 }
        mesa.pasan(9)
        assertThat(cobrar.state.value.separar?.separando).isTrue()
        mesa.pasan(1)
        mesa.hasta("a los diez segundos ya se puede trabajar") { cobrar.state.value.cuentaNueva }

        val nueva = mesa.entrarACobrar()
        mesa.hasta("se puede cobrar en efectivo") { nueva.state.value.efectivoBloqueadoPor == null }
        assertThat(nueva.debe()).isEqualTo("89.10")
        assertThat(nueva.state.value.cardPaymentDisabledReason).isEqualTo(ESPERA_LA_SEPARACION)
        assertThat(nueva.state.value.avisoSinRed).isEqualTo(SEPARADA_POR_CONFIRMAR)
        assertThat(avisosDelPie(nueva.state.value, cardSupportsThisSplit = true).puedeReintentar).isTrue()

        mesa.pasan(8)
        mesa.hasta("se enciende la tarjeta") { nueva.state.value.cardPaymentEnabled }
        assertThat(mesa.session.current()?.orderId).isEqualTo("cuenta-nueva-1")
        assertThat(nueva.debe()).isEqualTo("89.10")
    }

    @Test
    fun `P1 deja de preguntar a las 24 veces y Reintentar vuelve a preguntar`() {
        servidor.enCurso = { it.type == SPLIT_ORDER }
        val nueva = mesa.separar(leida(), POZOLE)
        mesa.pasan(300)
        val preguntas = servidor.peticiones
        mesa.pasan(30)
        assertThat(servidor.peticiones).isEqualTo(preguntas)
        assertThat(preguntas).isIn(24..27)

        servidor.enCurso = { false }
        nueva.reintentar()
        mesa.hasta("se enciende la tarjeta") { nueva.state.value.cardPaymentEnabled }
    }

    @Test
    fun `P1 cobrar en efectivo a media pregunta no espera al SERVIDOR`() {
        servidor.enCurso = { it.type == SPLIT_ORDER }
        val cobrar = leida()
        mesa.abrirLaHoja(cobrar)
        cobrar.separar(setOf(POZOLE.id))
        mesa.hasta("se separa") { cobrar.state.value.cuentaNueva }
        servidor.alRecibir = { pedido -> if (pedido.intents.any { it.type == PAY_CASH }) throw IOException("no contestó") else awaitCancellation() }
        val nueva = mesa.entrarACobrar()

        assertThat(mesa.pagarEnEfectivo(nueva).queued).isTrue()
        assertThat(mesa.cola().map { it.type to it.status })
            .containsExactly(SPLIT_ORDER to SyncIntentEntity.STATUS_PENDING, PAY_CASH to SyncIntentEntity.STATUS_PENDING).inOrder()
    }

    @Test
    fun `P1 cobrada completa antes de confirmarse, suelta la mesa sin mandar liberarla`() {
        val nueva = separadaSinConfirmar()
        servidor.enCurso = { false }
        mesa.pagarEnEfectivo(nueva)
        mesa.hasta("suelta la mesa") { mesa.session.current() == null }
        mesa.pasan(1)

        assertThat(mesa.cola().map { it.type to it.status })
            .containsExactly(SPLIT_ORDER to SyncIntentEntity.STATUS_ACKED, PAY_CASH to SyncIntentEntity.STATUS_ACKED).inOrder()
        assertThat(servidor.vecesQueSeLibero).isEqualTo(0) // la otra parte todavía debe: lo rechazaría
    }

    @Test
    fun `P1 cobrada en parte antes de confirmarse, sigue abierta con lo que falta`() {
        val nueva = separadaSinConfirmar()
        servidor.enCurso = { false }
        mesa.pagarEnEfectivo(nueva, centavos = 2_000)
        mesa.hasta("ya es la del SERVIDOR") { nueva.state.value.check?.id == "cuenta-nueva-1" }

        assertThat(nueva.debe()).isEqualTo("69.10")
        assertThat(mesa.session.current()?.orderId).isEqualTo("cuenta-nueva-1")
        assertThat(servidor.vecesQueSeLibero).isEqualTo(0)
    }

    @Test
    fun `P1 la separación se rechaza junto con su cobro, el dinero cae en la original y no se manda liberar`() {
        val nueva = separadaSinConfirmar()
        servidor.enCurso = { false }
        servidor.rechaza = { if (it.seLleva(POZOLE)) "No se puede separar." else null }
        assertThat(mesa.pagarEnEfectivo(nueva).queued).isFalse()
        mesa.hasta("suelta la mesa") { mesa.session.current() == null }
        mesa.pasan(1)

        assertThat(servidor.cuentas.values.single().pagos).containsExactly(8_910L)
        assertThat(servidor.vecesQueSeLibero).isEqualTo(0)
        assertThat(mesa.rechazadas()).containsExactly(SPLIT_ORDER)
    }

    // ── Cuándo no se puede: gris, con su texto y sin guardar nada ───────────

    @Test
    fun `en la mesa de otro mesero no se separa, y dice de quién es`() {
        enGris("Mesa de Ana López: tu puesto no puede separar mesas de otro mesero.") {
            servidor.ademas = { add("servedBy", JsonParser.parseString("""{"id":"staff-2","firstName":"Ana","lastName":"López"}""")) }
            repository.usarElGuardado(PlanoGuardado.Plano(MesaDePrueba.VENUE, emptyList(), emptyList(), mesasPorMesero = true, colores = null), staffId = "staff-1")
        }
    }

    @Test
    fun `P1 si no se puede leer la cola no se separa`() {
        val cobrar = leida()
        mesa.hasta("se puede separar") { cobrar.state.value.separable != null && cobrar.state.value.motivoParaNoSeparar == null }
        coEvery { mesa.dao.vivasQueMencionan(any(), any()) } throws SQLiteException("no abre")

        cobrar.abrirSeparar()
        mesa.hasta("lo dice") { cobrar.state.value.motivoParaNoSeparar == SEPARAR_SIN_LEER_LA_COLA }
        assertThat(cobrar.state.value.separar).isNull()
    }

    @Test
    fun `P1 con cualquier cobro no se separa`() {
        enGris(SEPARAR_CON_COBRO, dejarSinInternet = true) { encolar(PAY_CASH, """{"orderId":"$ORIGINAL","amountCents":5000}""") }
        enGris(SEPARAR_CON_COBRO) {
            val rechazado = encolar(PAY_CASH, """{"orderId":"$ORIGINAL","amountCents":5000}""")
            correr { outbox.applyAck(rechazado, SyncIntentEntity.STATUS_REJECTED, "NO_SE_PUDO") }
        }
        enGris(SEPARAR_CON_COBRO) { coEvery { dineroDeTarjeta.motivo(any(), any()) } returns "Registrando el cobro con tarjeta…" }
        enGris(SEPARAR_CON_COBRO) { servidor.cuentas.getValue(ORIGINAL).pagos += 5_000L }
        enGris(SEPARAR_CON_COBRO) { servidor.ademas = { getAsJsonObject("tarjeta").addProperty("enCurso", 50) } }
    }

    @Test
    fun `P1 con un café sin enviar no se separa y el café sigue por enviar`() {
        val m = enGris(SEPARAR_SIN_ENVIAR) {
            pendingCart.ensureOrder(ORIGINAL)
            pendingCart.addSimple("cafe", "Café", BigDecimal("45.00"))
        }
        assertThat(m.pendingCart.porEnviar.value.map { it.name }).containsExactly("Café")

        enGris(SEPARAR_CON_RONDA_EN_CAMINO) {
            pendingCart.ensureOrder(ORIGINAL)
            pendingCart.addSimple("cafe", "Café", BigDecimal("45.00"))
            pendingCart.apartar(ORIGINAL)
        }
    }

    @Test
    fun `P1 con cualquier otro cambio de la cuenta sin subir no se separa`() {
        val otros = SyncIntentTypes.ALL - setOf(SPLIT_ORDER, PAY_CASH, SyncIntentTypes.OPEN_TABLE, SyncIntentTypes.CLEAR_TABLE)
        for (tipo in otros) enGris(SEPARAR_CON_CAMBIOS, dejarSinInternet = true, caso = tipo) { encolar(tipo, """{"orderId":"$ORIGINAL"}""") }
    }

    @Test
    fun `una cuenta que no ha subido no se vuelve a separar`() {
        val cobrar = leida()
        mesa.ponerInternet(false)
        val nueva = mesa.separar(cobrar, POZOLE, REFRESCO)
        mesa.hasta("revisa") { nueva.state.value.separable != null }

        assertThat(nueva.state.value.separable?.tieneQueSeparar).isTrue()
        assertThat(nueva.state.value.motivoParaNoSeparar).isEqualTo(SEPARAR_CON_CAMBIOS)
    }

    /**
     * #265: un lugar de barra se abre por la cola aunque haya internet. Si el SERVIDOR tarda, la cuenta se trabaja con la llave de la terminal, y con esa
     * llave no se puede separar: espera a que suban la apertura y su ronda. Desde ahí, separar y deshacer van con la cuenta del SERVIDOR.
     */
    @Test
    fun `P1 con internet y la apertura de una cuenta de barra en la cola no se separa, y en cuanto sube sí`() {
        servidor.ademas = { if (get("id").asString == ORIGINAL) addProperty("customerName", "Ana") }
        val contesta = CompletableDeferred<Unit>()
        servidor.alRecibir = { contesta.await() }
        val abrir = CoroutineScope(Dispatchers.Main).async { mesa.repository.openTable(VENUE, MESA, covers = 2, nombre = "Ana", lugarDeBarra = true) }
        mesa.hasta("le llega al SERVIDOR") { servidor.peticiones == 1 }
        mesa.pasan(10)
        mesa.hasta("a los diez segundos ya se puede trabajar") { abrir.isCompleted }
        val llave = abrir.getCompleted().getOrThrow()
        assertThat(llave.isProvisional).isTrue()
        mesa.session.open(tableId = MESA, localOrderId = llave.orderId, tableNumber = "Barra 3", nombre = "Ana")
        mesa.encolar(ADD_ITEMS, """{"localOrderId":"${llave.orderId}"}""")

        // Ni en «Cobrar» ni en «Ver cuenta», y no queda ninguna separación guardada con esa llave.
        val ver = mesa.entrarAVerCuenta()
        val cobrar = mesa.entrarACobrar()
        cobrar.abrirSeparar()
        ver.abrirSeparar()
        mesa.pasan(2)
        assertThat(cobrar.state.value.separar).isNull()
        assertThat(ver.separar.value).isNull()
        assertThat(motivosDelMenu(ver.check.value, ajenaDe = null, isProvisional = true, enviando = false, separable = ver.separable.value).separar)
            .isEqualTo(SEPARAR_CON_CAMBIOS)
        assertThat(mesa.tiposEnLaCola()).containsExactly(SyncIntentTypes.OPEN_TABLE, ADD_ITEMS).inOrder()

        // Sube la apertura y falta su ronda: la cuenta que se lee todavía no la trae.
        servidor.enCurso = { it.type == ADD_ITEMS }
        contesta.complete(Unit)
        mesa.subirLaCola()
        mesa.hasta("ya es la del SERVIDOR") { mesa.session.current()?.orderId == ORIGINAL }
        mesa.hasta("dice por qué no") { cobrar.state.value.motivoParaNoSeparar == SEPARAR_CON_CAMBIOS }

        servidor.enCurso = { false }
        mesa.subirLaCola()
        val nueva = mesa.separar(cobrar, POZOLE)
        val separacion = JsonParser.parseString(mesa.cola().single { it.type == SPLIT_ORDER }.payloadJson).asJsonObject
        assertThat(separacion.get("orderId").asString).isEqualTo(ORIGINAL)
        assertThat(mesa.session.current()?.label).isEqualTo("Barra 3 - 2")
        mesa.hasta("lee la nueva") { nueva.state.value.cardPaymentEnabled && nueva.debe() == "89.10" }

        val original = mesa.deshacer(nueva)
        mesa.hasta("lee la original") { original.state.value.cardPaymentEnabled }
        assertThat(mesa.session.current()?.orderId).isEqualTo(ORIGINAL)
        assertThat(mesa.session.current()?.label).isEqualTo("Barra 3 · Ana")
        assertThat(original.debe()).isEqualTo("247.50")
        assertThat(mesa.rechazadas()).isEmpty()
    }

    @Test
    fun `lo que el SERVIDOR no sabe repartir lo dice con su texto`() {
        enGris("Esta cuenta tiene un premio aplicado: quítalo para separarla.") {
            servidor.ademas = { addProperty("noSePuedeSeparar", "Esta cuenta tiene un premio aplicado: quítalo para separarla.") }
        }
    }

    // ── En la pantalla ──────────────────────────────────────────────────────

    /** En la N86 «Por producto» no se ofrecía: dividido ahí no se cobra ni en efectivo ni con tarjeta. Ya no divide: abre otra cuenta. */
    @Test
    @Config(qualifiers = TAMANO_DE_LA_TERMINAL)
    fun `«Por producto» abre la hoja, se apaga diciendo por qué y no sale con un solo producto`() {
        var separar = 0
        fun pantalla(state: TableCheckoutState) = nodos { Cobro(state, onSeparar = { separar++ }) }
        val lista = listaParaSeparar()

        pantalla(lista).queSeTocan().single { it.dice("Por producto") }.tocar()
        assertThat(separar).isEqualTo(1)
        cerrarPantallas()

        val gris = pantalla(lista.copy(separable = lista.separable!!.copy(motivo = SEPARAR_CON_COBRO)))
        assertThat(gris.textos()).contains("Por producto: $SEPARAR_CON_COBRO")
        assertThat(gris.queSeTocan().single { it.dice("Por producto") }.apagado()).isTrue()

        val conUno = lista.separable!!.run { copy(cuenta = cuenta.copy(renglones = listOf(TACOS))) }
        assertThat(pantalla(lista.copy(separable = conUno)).textos()).doesNotContain("Por producto")
        cerrarPantallas()
    }

    /** «Efectivo» sale donde estaba la hoja: el segundo toque de un doble toque caería ahí. */
    @Test
    @Config(qualifiers = TAMANO_DE_LA_TERMINAL)
    fun `P1 el segundo toque en la hoja de separar no cobra la cuenta nueva que sale debajo`() {
        var cobros = 0
        val separada = mutableStateOf(false)
        val lista = listaParaSeparar()
        val efectivo = nodos { Cobro(lista) }.queSeTocan().single { it.dice("Efectivo") }.boundsInRoot.center
        nodos {
            if (separada.value) Cobro(lista, onPayCash = { cobros++ })
            else SplitOrderSheet(HojaDeSeparar(lista.separable!!.cuenta), lista.check!!.items, onDismiss = {}, onConfirm = {})
        }

        tocarConElDedo(efectivo, enVentana = true)
        separada.value = true
        laPantallaQueda(alFrente = true)
        tocarConElDedo(efectivo)
        assertThat(cobros).isEqualTo(0)

        esperar()
        tocarConElDedo(efectivo)
        assertThat(cobros).isEqualTo(1)
        cerrarPantallas()
    }

    /** Picando sin parar mientras separa: contestó que no, el botón se prendió debajo del dedo y separaba otra vez sin que nadie leyera por qué no. */
    @Test
    @Config(qualifiers = TAMANO_DE_LA_TERMINAL)
    fun `P1 picar sin parar en «Separar y cobrar» no la vuelve a pedir cuando contesta que no`() {
        var pedidas = 0
        val lista = listaParaSeparar()
        val hoja = mutableStateOf(HojaDeSeparar(lista.separable!!.cuenta))
        nodos(enVentana = true) { SplitOrderSheet(hoja.value, lista.check!!.items, onDismiss = {}, onConfirm = { pedidas++ }) }
        tocarConElDedo(laVentanaAhora().queSeTocan().single { it.dice("1× Refresco") }.boundsInRoot.center, enVentana = true)
        fun boton() = laVentanaAhora(espera = false).queSeTocan().single { it.dice("Separar y cobrar $39.60") }.boundsInRoot.center
        esperar()
        tocarConElDedo(boton(), enVentana = true)
        assertThat(pedidas).isEqualTo(1)

        val donde = boton()
        hoja.value = hoja.value.copy(separando = true)
        repeat(10) { i ->
            if (i == 4) hoja.value = hoja.value.copy(separando = false, fallo = "No se pudo separar la cuenta. Intenta de nuevo.")
            tocarConElDedo(donde, enVentana = true)
            esperarMs(400)
        }
        assertThat(pedidas).isEqualTo(1)

        esperar()
        tocarConElDedo(boton(), enVentana = true)
        assertThat(pedidas).isEqualTo(2)
        cerrarPantallas()
    }

    @Test
    @Config(qualifiers = TAMANO_DE_LA_TERMINAL)
    fun `mientras se separa, los productos siguen con sus extras`() {
        val hoja = mutableStateOf(HojaDeSeparar(listaParaSeparar().separable!!.cuenta))
        val conExtra = OrderDetailItem(id = TACOS.id, productName = "Tacos", modifiers = listOf(OrderDetailModifier(id = "verde", name = "Salsa verde")))
        val productos = mutableStateOf(listOf(conExtra))
        nodos(enVentana = true) { SplitOrderSheet(hoja.value, productos.value, onDismiss = {}, onConfirm = {}) }
        assertThat(laVentanaAhora().textos().toString()).contains("Salsa verde")

        hoja.value = hoja.value.copy(separando = true)
        assertThat(laVentanaAhora().textos().toString()).contains("Salsa verde")
        productos.value = emptyList() // «Ver cuenta» ya enseña lo que dice la cola
        assertThat(laVentanaAhora().textos().toString()).contains("Salsa verde")
        cerrarPantallas()
    }

    @Test
    @Config(qualifiers = TAMANO_DE_LA_TERMINAL)
    fun `P1 si otro aparato quita un producto el toque que ya iba no elige el que queda en su lugar`() {
        val lista = listaParaSeparar()
        val cuenta = mutableStateOf(lista.separable!!.cuenta)
        nodos(enVentana = true) { SplitOrderSheet(HojaDeSeparar(cuenta.value), lista.check!!.items, onDismiss = {}, onConfirm = {}) }
        val refresco = laVentanaAhora().queSeTocan().single { it.dice("1× Refresco") }.boundsInRoot.center
        tocarConElDedo(refresco, enVentana = true)
        assertThat(laVentanaAhora().textos()).contains("Separar y cobrar $39.60")

        cuenta.value = cuenta.value.copy(renglones = cuenta.value.renglones.filter { it.nombre != "Pozole" }) // la hoja crece desde abajo: los Tacos bajan ahí
        tocarConElDedo(refresco, enVentana = true)
        assertThat(laVentanaAhora().textos()).contains("Separar y cobrar $39.60")

        tocarConElDedo(refresco, enVentana = true)
        assertThat(laVentanaAhora().textos()).contains("Deja al menos uno en esta cuenta")
        cerrarPantallas()
    }

    // ── «Ver cuenta» ────────────────────────────────────────────────────────

    @Test
    fun `P1 «Ver cuenta» pasa a la cuenta nueva sin nada de la anterior a la vista`() {
        for (conInternet in listOf(true, false)) {
            val m = otraMesa()
            m.tocarEnElPlano()
            val ver = m.entrarAVerCuenta()
            m.hasta("lee la cuenta") { ver.check.value != null && ver.separable.value != null }
            m.ponerInternet(conInternet)

            ver.abrirSeparar()
            m.hasta("se abre la hoja") { ver.separar.value != null }
            ver.separar(setOf(POZOLE.id))
            m.hasta("se separa") { ver.cuentaNueva.value }
            assertThat(m.session.current()?.orderId).isNotEqualTo(ORIGINAL)
            m.hasta("enseña la nueva") {
                assertThat(ver.check.value?.id).isNotEqualTo(ORIGINAL)
                if (conInternet) ver.check.value?.id == "cuenta-nueva-1" else ver.saldoSinRed.value is SaldoSinRed.Conocido
            }

            if (!conInternet) assertThat((ver.saldoSinRed.value as SaldoSinRed.Conocido).porPagar.toPlainString()).isEqualTo("89.10")
            assertThat(ver.separable.value?.cuenta?.renglones?.map { it.nombre } ?: listOf("Pozole")).containsExactly("Pozole")
            assertThat(ver.efectivoPorConfirmar.value.signum()).isEqualTo(0)
        }
    }

    /** La cola ya dice que el Pozole se fue y la hoja sigue abierta: sin él, avisaba «Otro aparato movió un producto que habías elegido.». */
    @Test
    fun `mientras el SERVIDOR separa, la hoja sigue con los productos que se eligieron`() {
        servidor.tardaEnSeparar(ms = 4_000)
        mesa.tocarEnElPlano()
        val ver = mesa.entrarAVerCuenta()
        mesa.hasta("lee la cuenta") { ver.check.value != null && ver.separable.value != null }
        ver.abrirSeparar()
        mesa.hasta("se abre la hoja") { ver.separar.value != null }
        ver.separar(setOf(POZOLE.id))
        mesa.hasta("le llega al SERVIDOR") { servidor.peticiones == 1 }
        ver.loadCheck()
        mesa.pasan(2)

        assertThat(ver.separar.value?.separando).isTrue()
        assertThat(ver.separar.value?.cuenta?.renglones?.map { it.nombre }).containsExactly("Tacos", "Refresco", "Pozole")
        mesa.hasta("se separa") { ver.cuentaNueva.value }
        assertThat(ver.separar.value).isNull()
    }

    @Test
    fun `P1 en «Ver cuenta», la que no se pudo separar regresa a la original y lo dice`() {
        mesa.tocarEnElPlano()
        val ver = mesa.entrarAVerCuenta()
        mesa.hasta("lee la cuenta") { ver.check.value != null && ver.separable.value != null }
        mesa.ponerInternet(false)
        ver.abrirSeparar()
        mesa.hasta("se abre la hoja") { ver.separar.value != null }
        ver.separar(setOf(POZOLE.id))
        mesa.hasta("se separa") { ver.saldoSinRed.value is SaldoSinRed.Conocido }

        servidor.rechaza = { "Ese producto ya no está en la cuenta." }
        mesa.ponerInternet(true)
        mesa.subirLaCola()
        mesa.hasta("regresa a la original") { ver.check.value?.id == ORIGINAL }

        assertThat(ver.error.value).startsWith("No se pudo separar «Mesa 4 - 2».")
        assertThat(ver.saldoSinRed.value).isNull()
        assertThat(mesa.session.current()?.orderId).isEqualTo(ORIGINAL)
    }

    /** «El total no incluye lo que está por sincronizar.» sería falso: lo que se ve ya trae la separación. */
    @Test
    fun `«Ver cuenta» no dice que al total le falte la separación, y sí una cortesía por subir`() {
        val cobrar = leida()
        mesa.ponerInternet(false)
        mesa.separar(cobrar, POZOLE)
        val nueva = mesa.entrarAVerCuenta()
        mesa.hasta("dice cuánto debe la nueva") { nueva.debe() == "89.10" }
        mesa.pasan(10) // primero pinta lo de la cola y luego vuelve a leer: tampoco entonces
        assertThat(nueva.totalPorCambiar.value).isFalse()
        mesa.tocarEnElPlano(ORIGINAL)
        val original = mesa.entrarAVerCuenta()
        mesa.hasta("dice cuánto debe la original") { original.debe() == "158.40" }
        mesa.pasan(10)
        assertThat(original.totalPorCambiar.value).isFalse()

        val otra = otraMesa()
        otra.encolar(COMP_ORDER, """{"orderId":"$ORIGINAL"}""")
        otra.servidor.enCurso = { true }
        otra.tocarEnElPlano()
        val conCortesia = otra.entrarAVerCuenta()
        otra.hasta("lee la cuenta") { conCortesia.check.value != null }
        assertThat(conCortesia.totalPorCambiar.value).isTrue()
    }

    /** Lleva descuento: lo que valga lo pedido después lo dice el SERVIDOR. Decía «Abierta sin internet» y «Sin conexión» con internet. */
    @Test
    @Config(qualifiers = TAMANO_DE_LA_TERMINAL)
    fun `«Ver cuenta» con internet y sin saber cuánto debe la separada no dice que falte conexión`() {
        servidor.ademas = { add("orderDiscounts", JsonParser.parseString("""[{"id":"d-1","name":"10 %","amount":25}]""")) }
        separadaSinConfirmar()
        val nueva = mesa.session.current()!!
        val ver = mesa.entrarAVerCuenta()
        mesa.hasta("dice cuánto debe") { ver.debe() == "89.10" }
        for (ronda in 1..2) {
            mesa.pendingCart.ensureOrder(nueva.orderId)
            mesa.pendingCart.addSimple("cafe", "Café", BigDecimal("45.00"))
            ver.sendRound()
            mesa.hasta("avisa de la ronda $ronda") { ver.notice.value != null }
            assertThat(ver.notice.value).isEqualTo("Ronda guardada: sale en cuanto suba la separación.")
            ver.consumeNotice(ver.notice.value!!)
            mesa.hasta("ya no sabe cuánto debe") { ver.saldoSinRed.value is SaldoSinRed.EnGris }
        }

        val textos = nodos {
            TableOrderScreenContent(
                session = nueva, check = null, isLoadingCheck = false, checkLoadFailed = false, isSending = false, sendTakingLong = false,
                pendingLines = emptyList(), queuedLines = emptyList(), porActualizar = false, totalPorCambiar = false, saldoSinRed = ver.saldoSinRed.value,
                readOnly = false, readOnlyForPayment = false, lockOwnerName = null, snackbarHostState = SnackbarHostState(),
                onNavigateBack = {}, onAddProducts = {}, onSendRound = {}, onRetryLoad = {}, onNavigateToCheckout = {},
            )
        }.textos()
        assertThat(textos).contains("Por sincronizar")
        assertThat(textos).doesNotContain("Abierta sin internet")
        cerrarPantallas()
    }

    /** El SERVIDOR todavía no sabe de ese efectivo y sí las juntaría: el abono se quedaría sin cuenta. */
    @Test
    fun `P1 con efectivo de esta terminal sin subir en cualquiera de las dos, «Juntar cuentas» no la ofrece ni la junta`() {
        val casos = mapOf<String, MesaDePrueba.(String) -> Unit>(
            "en espera" to { encolar(PAY_CASH, """{"orderId":"$it","amountCents":5000}""") },
            "rechazado" to {
                val efectivo = encolar(PAY_CASH, """{"orderId":"$it","amountCents":5000}""")
                correr { outbox.applyAck(efectivo, SyncIntentEntity.STATUS_REJECTED, "SHIFT_CLOSED") }
            },
            "la cola no abre" to { coEvery { dao.vivasQueMencionan(any(), any()) } throws SQLiteException("no abre") },
        )
        for ((caso, preparar) in casos) for (cobrada in listOf(OTRA, ORIGINAL)) {
            val m = otraMesa()
            m.servidor.cuentas[OTRA] = ServidorDeMesas.Cuenta("A-102", 3, mutableListOf(POZOLE))
            m.servidor.enCurso = { true } // lo que está en la cola se queda ahí
            m.tocarEnElPlano(cuentas = 2)
            val ver = m.entrarAVerCuenta()
            m.hasta("lee la cuenta") { ver.check.value != null }
            ver.loadMergeCandidates()
            m.hasta("sale la lista") { ver.mergeCandidates.value.isNotEmpty() }
            val yaEnLaLista = ver.mergeCandidates.value.single()
            assertWithMessage(caso).that(yaEnLaLista.motivo).isNull()
            m.preparar(cobrada)

            ver.mergeOrders(yaEnLaLista) // la lista ya estaba abierta
            m.hasta("dice que no ($caso, $cobrada)") { ver.error.value == JUNTAR_CON_COBRO }
            m.pasan(1)
            assertWithMessage(caso).that(m.servidor.juntadas).isEmpty()
            if (cobrada == ORIGINAL) continue

            ver.loadMergeCandidates()
            m.hasta("sale en gris ($caso)") { ver.mergeCandidates.value.singleOrNull()?.motivo == "Ya tiene un pago" }
        }
    }

    /** Cobró un abono en la nueva mientras el SERVIDOR la hacía, y no se pudo: sin decirlo, el MESERO lo cobraba otra vez. */
    @Test
    fun `P1 si no se pudo separar y ya se había cobrado algo, dice dónde quedó ese dinero`() {
        for (conAbono in listOf(true, false)) {
            val m = otraMesa()
            m.servidor.enCurso = { it.type == SPLIT_ORDER }
            m.tocarEnElPlano()
            val nueva = m.separar(m.entrarACobrar(), POZOLE)
            m.hasta("se sabe cuánto debe") { nueva.debe() == "89.10" }
            if (conAbono) m.pagarEnEfectivo(nueva, centavos = 5_000)
            m.servidor.rechaza = { fila -> "Ese producto ya no está en la cuenta.".takeIf { fila.type == SPLIT_ORDER } }
            m.servidor.enCurso = { false }
            nueva.loadCheck()
            m.hasta("lo dice") { nueva.state.value.avisoDelCobro?.startsWith("No se pudo separar") == true }

            val dondeQuedo = if (conAbono) " Lo que cobraste se quedó en la cuenta original." else ""
            assertThat(nueva.state.value.avisoDelCobro).isEqualTo("No se pudo separar «Mesa 4 - 2». Ese producto ya no está en la cuenta.$dondeQuedo")
            assertThat(m.session.current()?.orderId).isEqualTo(ORIGINAL)
        }
    }

    // ── Dobles ──────────────────────────────────────────────────────────────

    private val OTRA = "cuenta-de-al-lado"

    private fun otraMesa() = MesaDePrueba().also { abiertas += it }

    /** «Cobrar» de la «Mesa 4», leída con internet. */
    private fun leida(m: MesaDePrueba = mesa): TableCheckoutViewModel {
        m.tocarEnElPlano()
        val cobrar = m.entrarACobrar()
        m.hasta("lee la cuenta") { cobrar.state.value.check != null }
        return cobrar
    }

    /** Lo que ve «Cobrar» de la «Mesa 4» cuando ya sabe si se puede separar. */
    private fun listaParaSeparar(): TableCheckoutState {
        val cobrar = leida()
        mesa.hasta("revisa") { cobrar.state.value.separable != null }
        return cobrar.state.value
    }

    @Composable
    private fun Cobro(state: TableCheckoutState, onSeparar: () -> Unit = {}, onPayCash: () -> Unit = {}) = TableCheckoutScreenContent(
        session = mesa.session.current()!!, state = state, chargeableAmount = state.remaining,
        snackbarHostState = SnackbarHostState(), onNavigateBack = {}, onRetryLoad = {}, onSelectSplitType = {},
        onSeparar = onSeparar, onCustomAmountChanged = {}, onEqualPartsChanged = {}, onEqualPartsPayingForChanged = {}, onToggleItem = {},
        onTipChanged = {}, onPayCash = onPayCash, onPayCard = {},
    )

    /** El Pozole separado sin internet, con su «Cobrar» abierto. */
    private fun separadaSinInternet(m: MesaDePrueba): TableCheckoutViewModel {
        val cobrar = leida(m)
        m.ponerInternet(false)
        val nueva = m.separar(cobrar, POZOLE)
        m.hasta("sabe cuánto debe") { nueva.debe() == "89.10" }
        return nueva
    }

    /** Con internet, el Pozole separado y el SERVIDOR todavía haciéndolo. */
    private fun separadaSinConfirmar(): TableCheckoutViewModel {
        servidor.enCurso = { it.type == SPLIT_ORDER }
        val nueva = mesa.separar(leida(), POZOLE)
        mesa.hasta("se sabe cuánto debe") { nueva.debe() == "89.10" }
        return nueva
    }

    /** Con lo de [preparar], «Por producto» sale en gris por [motivo] y tocarlo no guarda nada. */
    private fun enGris(motivo: String, dejarSinInternet: Boolean = false, caso: String = motivo, preparar: MesaDePrueba.() -> Unit): MesaDePrueba {
        val m = otraMesa()
        m.preparar()
        m.tocarEnElPlano()
        val antes = m.cola().size
        // Lo que está en la cola se queda ahí: el SERVIDOR contesta «en curso» y las lecturas sí pasan.
        if (dejarSinInternet) m.servidor.enCurso = { true }
        val cobrar = m.entrarACobrar()
        m.hasta("revisa ($caso)") { cobrar.state.value.separable != null }

        assertWithMessage(caso).that(cobrar.state.value.motivoParaNoSeparar).isEqualTo(motivo)
        cobrar.abrirSeparar()
        m.pasan(1)
        assertWithMessage(caso).that(cobrar.state.value.separar).isNull()
        assertWithMessage(caso).that(m.cola()).hasSize(antes)
        return m
    }

    private fun TableCheckoutViewModel.debe(): String = state.value.remaining.toPlainString()
    private fun TableOrderViewModel.debe(): String? = (saldoSinRed.value as? SaldoSinRed.Conocido)?.porPagar?.toPlainString()
}
