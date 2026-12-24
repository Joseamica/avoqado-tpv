package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import android.database.sqlite.SQLiteException
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion
import com.jaac.avoqado_tpv.features.tables.data.CUENTA_SE_ACTUALIZA
import com.jaac.avoqado_tpv.features.tables.data.DESHACER_CAMBIO
import com.jaac.avoqado_tpv.features.tables.data.DESHACER_CON_CAMBIOS
import com.jaac.avoqado_tpv.features.tables.data.DESHACER_CON_COBRO
import com.jaac.avoqado_tpv.features.tables.data.DESHACER_SIN_ENVIAR
import com.jaac.avoqado_tpv.features.tables.data.DESHACER_SIN_RED
import com.jaac.avoqado_tpv.features.tables.data.PlanoGuardado
import com.jaac.avoqado_tpv.features.tables.data.SEPARAR_CON_RONDA_EN_CAMINO
import com.jaac.avoqado_tpv.features.tables.data.SEPARAR_SIN_LEER_LA_COLA
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.ADD_ITEMS
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.MERGE_ORDERS
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.PAY_CASH
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes.SPLIT_ORDER
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.MESA
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.ORIGINAL
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.POZOLE
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.REFRESCO
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.TACOS
import com.jaac.avoqado_tpv.features.tables.presentation.MesaDePrueba.Companion.VENUE
import io.mockk.coEvery
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.math.BigDecimal

/** hz:14c40593:D5 (T6): «Deshacer separación» en «Cobrar · Mesa 4 - 2», con y sin internet. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class DeshacerSeparacionTest {

    private val abiertas = mutableListOf<MesaDePrueba>()
    private val mesa by lazy { otraMesa() }
    private val servidor get() = mesa.servidor

    @After
    fun cerrar() = abiertas.forEach { it.cerrar() }

    // ── Se deshace ──────────────────────────────────────────────────────────

    @Test
    fun `P1 con internet se abre el cobro de la original con todo otra vez`() {
        val original = mesa.deshacer(separada())
        mesa.hasta("lee la original") { original.state.value.cardPaymentEnabled }

        assertThat(mesa.session.current()?.orderId).isEqualTo(ORIGINAL)
        assertThat(mesa.session.current()?.label).isEqualTo("Mesa 4")
        assertThat(original.debe()).isEqualTo("247.50")
        assertThat(original.state.value.notice).isEqualTo("Separación deshecha")
        val (pedido, pin) = servidor.juntadas.single()
        assertThat(pedido.sourceOrderId).isEqualTo("cuenta-nueva-1")
        assertThat(pedido.deshacerSeparacion).isTrue()
        assertThat(pedido.porCuenta).isTrue()
        assertThat(pin).isNull()
        assertThat(mesa.tiposEnLaCola()).containsExactly(SPLIT_ORDER)
    }

    @Test
    fun `P1 sin internet va detrás de su separación y la original se cobra completa`() {
        val nueva = separadaSinInternet()
        val llave = mesa.session.current()!!.orderId
        val original = mesa.deshacer(nueva)
        mesa.hasta("sabe cuánto debe") { original.debe() == "247.50" && original.state.value.efectivoBloqueadoPor == null }

        assertThat(original.state.value.notice).isEqualTo("Se aplicará al sincronizar")
        assertThat(mesa.tiposEnLaCola()).containsExactly(SPLIT_ORDER, MERGE_ORDERS).inOrder()
        val fila = mesa.filaDeshacer()
        assertThat(fila.get("orderId").asString).isEqualTo(ORIGINAL)
        assertThat(fila.get("sourceLocalOrderId").asString).isEqualTo(llave)
        assertThat(fila.has("sourceOrderId")).isFalse()
        assertThat(fila.get("deshacerSeparacion").asBoolean).isTrue()
        assertThat(fila.get("porCuenta").asBoolean).isTrue()
        assertThat(fila.get("descripcionLocal").asString).isEqualTo("Deshacer separación · Mesa 4")

        mesa.pagarEnEfectivo(original)
        mesa.ponerInternet(true)
        mesa.subirLaCola()
        assertThat(mesa.rechazadas()).isEmpty()
        assertThat(servidor.cuentas.values.map { it.debe }).containsExactly(0L, 0L)
        assertThat(servidor.cuentas.getValue(ORIGINAL).pagos).containsExactly(24_750L)
    }

    @Test
    fun `P1 con la separación todavía en camino espera a que el SERVIDOR conteste las dos`() {
        val nueva = separadaSinConfirmar()
        servidor.enCurso = { false }
        val original = mesa.deshacer(nueva)
        mesa.hasta("lee la original") { original.state.value.cardPaymentEnabled }

        assertThat(original.debe()).isEqualTo("247.50")
        assertThat(original.state.value.notice).isEqualTo("Separación deshecha")
        assertThat(mesa.cola().map { it.type to it.status })
            .containsExactly(SPLIT_ORDER to SyncIntentEntity.STATUS_ACKED, MERGE_ORDERS to SyncIntentEntity.STATUS_ACKED).inOrder()
    }

    /** El SERVIDOR pudo decir que no y aquí no se sabe: ni $247.50 ni $158.40 hasta que suba. */
    @Test
    fun `P1 si la respuesta se pierde la original espera en gris y sube con la misma llave`() {
        val nueva = separada()
        servidor.alContestarJuntar = { servidor.conRed = false; throw IOException("se perdió la respuesta") }
        val original = mesa.deshacer(nueva)
        mesa.pasan(1)

        assertThat(original.state.value.notice).isEqualTo("Se aplicará al sincronizar")
        assertThat(original.state.value.efectivoBloqueadoPor).isNotNull()
        assertThat(original.state.value.cardPaymentEnabled).isFalse()
        val fila = mesa.cola().single { it.type == MERGE_ORDERS }
        assertThat(fila.id).isEqualTo(servidor.juntadas.single().first.httpOperation!!.id)
        assertThat(mesa.filaDeshacer().get("sourceOrderId").asString).isEqualTo("cuenta-nueva-1")

        mesa.ponerInternet(true)
        mesa.hasta("lee la original") { original.state.value.cardPaymentEnabled && original.debe() == "247.50" }
        assertThat(mesa.rechazadas()).isEmpty()
        assertThat(servidor.juntadas).hasSize(1)
    }

    /** La original no se puede releer hasta que vuelva la red: decía «Mesa 4» y no cómo se llama. */
    @Test
    fun `P1 sin internet la original regresa con el nombre que tenía`() {
        servidor.ademas = { if (get("id").asString == ORIGINAL) addProperty("customerName", "Ana") }
        val nueva = separadaSinInternet()
        assertThat(mesa.session.current()?.label).isEqualTo("Mesa 4 - 2")
        mesa.deshacer(nueva)

        assertThat(mesa.session.current()?.orderId).isEqualTo(ORIGINAL)
        assertThat(mesa.session.current()?.label).isEqualTo("Mesa 4 · Ana")
    }

    @Test
    fun `P1 en otra terminal se deshace con lo que dice el SERVIDOR`() {
        servidor.cuentas["cuenta-nueva-1"] =
            MesaDePrueba.cuentaSeparada(POZOLE).also { servidor.cuentas.getValue(ORIGINAL).renglones -= POZOLE }
        mesa.tocarEnElPlano("cuenta-nueva-1", lugar = 2, cuentas = 2)
        val original = mesa.deshacer(mesa.entrarACobrar())
        mesa.hasta("lee la original") { original.debe() == "247.50" }

        assertThat(mesa.session.current()?.label).isEqualTo("Mesa 4")
        assertThat(mesa.cola()).isEmpty()
    }

    /** Se separó y ésa se movió a la 7: al deshacer, la pantalla decía «Mesa 7» y al terminar de cobrar se liberaba la 7. */
    @Test
    fun `P1 si la separada estaba en otra mesa, al deshacer se sigue en la mesa de la original`() {
        servidor.ademas = {
            val esLaOriginal = get("id").asString == ORIGINAL
            addProperty("tableId", if (esLaOriginal) MESA else "mesa-7")
            addProperty("tableName", if (esLaOriginal) "Ana" else "Mesa 7") // en la barra es el nombre de la cuenta
        }
        val nueva = separada()
        assertThat(mesa.session.current()?.tableId).isEqualTo("mesa-7")
        assertThat(mesa.session.current()?.tableNumber).isEqualTo("7")

        val original = mesa.deshacer(nueva)
        mesa.hasta("lee la original") { original.debe() == "247.50" }
        assertThat(mesa.session.current()?.tableId).isEqualTo(MESA) // con la que se libera al cobrarla
        mesa.hasta("con su número del plano") { mesa.session.current()?.tableNumber == "4" }
    }

    @Test
    fun `P1 dos toques mandan un solo deshacer y mientras tanto no se cobra`() {
        val nueva = separada()
        val respuesta = CompletableDeferred<Unit>()
        servidor.alContestarJuntar = { respuesta.await() }
        nueva.deshacer()
        nueva.deshacer()
        mesa.hasta("sale") { servidor.juntadas.isNotEmpty() }
        nueva.deshacer()

        assertThat(nueva.state.value.deshaciendo).isTrue()
        assertThat(nueva.state.value.efectivoBloqueadoPor).isNotNull()
        assertThat(nueva.state.value.cardPaymentEnabled).isFalse()
        respuesta.complete(Unit)
        mesa.hasta("se deshace") { nueva.state.value.cuentaNueva }
        nueva.deshacer()
        mesa.pasan(1)
        assertThat(servidor.juntadas).hasSize(1)
    }

    /** Su efectivo sale de la cola y no mira los cambios en camino: se cobraba una cuenta que ya se estaba juntando con la otra. */
    @Test
    fun `P1 mientras se deshace una sin confirmar tampoco se cobra`() {
        val nueva = separadaSinConfirmar()
        assertThat(nueva.state.value.efectivoBloqueadoPor).isNull()
        nueva.deshacer()
        assertThat(nueva.state.value.efectivoBloqueadoPor).isEqualTo(CUENTA_SE_ACTUALIZA)
        servidor.enCurso = { false }
        mesa.hasta("se deshace") { nueva.state.value.cuentaNueva }
        assertThat(nueva.state.value.efectivoBloqueadoPor).isEqualTo(CUENTA_SE_ACTUALIZA)
    }

    @Test
    fun `P1 si el MESERO ya está en otra mesa, no se le cambia de cuenta`() {
        val nueva = separada()
        val respuesta = CompletableDeferred<Unit>()
        servidor.alContestarJuntar = { respuesta.await() }
        nueva.deshacer()
        mesa.hasta("sale") { servidor.juntadas.isNotEmpty() }
        mesa.session.start(TableSession.Active(tableId = "mesa-7", tableNumber = "7", orderId = "cuenta-de-la-7"))
        respuesta.complete(Unit)
        mesa.hasta("termina") { !nueva.state.value.deshaciendo }

        assertThat(mesa.session.current()?.orderId).isEqualTo("cuenta-de-la-7")
        assertThat(nueva.state.value.cuentaNueva).isFalse()
    }

    // ── El SERVIDOR dice que no ─────────────────────────────────────────────

    @Test
    fun `P1 si la cuenta cambió dice que no, se queda donde estaba y ofrece juntarlas con los importes de ahora`() {
        servidor.noJunta = { deshacer -> CAMBIO.takeIf { deshacer } }
        val nueva = separada()
        servidor.ademas = { getAsJsonObject("separadaDe")?.addProperty("noSePuedeDeshacer", "Ya no se puede.") }
        nueva.deshacer()
        mesa.hasta("contesta que no") { nueva.state.value.noSePudoDeshacer != null }

        assertThat(nueva.state.value.noSePudoDeshacer?.motivo)
            .isEqualTo("La cuenta cambió después de separar. Para unirlas usa «Juntar cuentas»: se quedan los importes de ahora.")
        assertThat(nueva.state.value.noSePudoDeshacer?.sePuedeJuntar).isTrue()
        assertThat(mesa.session.current()?.orderId).isEqualTo("cuenta-nueva-1")
        assertThat(mesa.tiposEnLaCola()).containsExactly(SPLIT_ORDER)
        mesa.hasta("se puede seguir cobrando la de siempre") { nueva.state.value.cardPaymentEnabled && nueva.debe() == "89.10" }
        mesa.hasta("ya no se puede deshacer") { nueva.state.value.motivoParaNoDeshacer == "Ya no se puede." }

        nueva.juntarConLaOriginal()
        mesa.hasta("se juntan") { nueva.state.value.cuentaNueva }
        val original = mesa.entrarACobrar()
        mesa.hasta("lee la original") { original.debe() == "247.50" }
        assertThat(original.state.value.notice).isEqualTo("Las cuentas se juntaron")
        val (deshacer, juntar) = servidor.juntadas.map { it.first }
        assertThat(juntar.deshacerSeparacion).isNull()
        assertThat(juntar.sourceOrderId).isEqualTo("cuenta-nueva-1")
        assertThat(juntar.httpOperation!!.id).isNotEqualTo(deshacer.httpOperation!!.id)
    }

    @Test
    fun `juntarlas desde ahí pide el PIN del gerente, y si lo cierra no pasa nada`() {
        servidor.noJunta = { deshacer -> CAMBIO.takeIf { deshacer } }
        val nueva = separada()
        nueva.deshacer()
        mesa.hasta("contesta que no") { nueva.state.value.noSePudoDeshacer != null }

        coEvery { mesa.gerente.paraPermiso(VENUE, "orders:merge", "orders:merge", any(), any(), any()) } returns Autorizacion.Cancelada
        nueva.juntarConLaOriginal()
        mesa.hasta("termina") { !nueva.state.value.deshaciendo }
        assertThat(servidor.juntadas).hasSize(1)
        assertThat(mesa.session.current()?.orderId).isEqualTo("cuenta-nueva-1")

        nueva.deshacer()
        mesa.hasta("contesta que no") { nueva.state.value.noSePudoDeshacer != null }
        coEvery { mesa.gerente.paraPermiso(VENUE, "orders:merge", "orders:merge", any(), any(), any()) } returns Autorizacion.ConPin("pase")
        nueva.juntarConLaOriginal()
        mesa.hasta("se juntan") { nueva.state.value.cuentaNueva }
        assertThat(servidor.juntadas.last().second).isEqualTo("pase")
    }

    @Test
    fun `los otros no del SERVIDOR salen con su texto y sin ofrecer juntarlas`() {
        for (codigo in listOf("SEPARACION_COBRADA", "SEPARACION_NO_ES_ESTA_PAREJA", "SEPARACION_YA_DESHECHA", "ORDER_MOVED")) {
            val m = otraMesa()
            val nueva = separada(m)
            m.servidor.noJunta = { codigo to "Lo que dice $codigo." }
            nueva.deshacer()
            m.hasta("contesta que no ($codigo)") { nueva.state.value.noSePudoDeshacer != null }

            assertThat(nueva.state.value.noSePudoDeshacer?.motivo).isEqualTo("Lo que dice $codigo.")
            assertThat(nueva.state.value.noSePudoDeshacer?.sePuedeJuntar).isFalse()
            assertThat(m.session.current()?.orderId).isEqualTo("cuenta-nueva-1")
            nueva.cerrarNoSePudoDeshacer()
            assertThat(nueva.state.value.noSePudoDeshacer).isNull()
        }
    }

    /** El MESERO ya lo leyó en la ventana: en «Acciones rechazadas» no hay nada que resolver. */
    @Test
    fun `P1 si el no llega por la cola también sale en la ventana y no queda en Acciones rechazadas`() {
        servidor.noJunta = { deshacer -> CAMBIO.takeIf { deshacer } }
        val nueva = separadaSinConfirmar()
        servidor.enCurso = { false }
        nueva.deshacer()
        mesa.hasta("contesta que no") { nueva.state.value.noSePudoDeshacer != null }

        assertThat(nueva.state.value.noSePudoDeshacer?.sePuedeJuntar).isTrue()
        assertThat(mesa.cola().single { it.type == MERGE_ORDERS }.status).isEqualTo(SyncIntentEntity.STATUS_DISMISSED)
        mesa.hasta("sigue en la suya, ya confirmada") { nueva.state.value.cardPaymentEnabled && nueva.debe() == "89.10" }
        assertThat(mesa.session.current()?.orderId).isEqualTo("cuenta-nueva-1")
        nueva.juntarConLaOriginal()
        mesa.hasta("se juntan") { nueva.state.value.cuentaNueva }
    }

    @Test
    fun `P1 si lo que no se pudo fue separar, regresa a la original y dice eso`() {
        val nueva = separadaSinConfirmar()
        servidor.enCurso = { false }
        servidor.rechaza = { "Ese producto ya no está en la cuenta.".takeIf { _ -> it.type == SPLIT_ORDER } }
        nueva.deshacer()
        mesa.hasta("regresa") { mesa.session.current()?.orderId == ORIGINAL && nueva.debe() == "247.50" }

        assertThat(nueva.state.value.avisoDelCobro).startsWith("No se pudo separar «Mesa 4 - 2».")
        assertThat(nueva.state.value.noSePudoDeshacer).isNull()
    }

    // ── En gris, con su motivo y sin mandar nada ────────────────────────────

    @Test
    fun `P1 con otra separación, una ronda o un cobro después ya no se deshace`() {
        enGris(DESHACER_CON_CAMBIOS, "separó otra cosa") {
            tocarEnElPlano(ORIGINAL)
            separar(entrarACobrar(), REFRESCO)
        }
        enGris(DESHACER_CON_CAMBIOS, "ronda a la original") { encolar(ADD_ITEMS, """{"orderId":"$ORIGINAL"}""") }
        enGris(DESHACER_CON_CAMBIOS, "ronda a la nueva") { encolar(ADD_ITEMS, """{"localOrderId":"$it"}""") }
        enGris(DESHACER_CON_COBRO, "cobró la original") {
            tocarEnElPlano(ORIGINAL)
            assertThat(pagarEnEfectivo(entrarACobrar()).amount.toPlainString()).isEqualTo("158.40")
        }
        enGris(DESHACER_CON_COBRO, "cobró parte de la nueva") {
            tocarEnElPlano(it, lugar = 2, cuentas = 2)
            pagarEnEfectivo(entrarACobrar(), centavos = 5_000)
        }
    }

    /** «Liberar mesa» no cambia ninguna de las dos cuentas. */
    @Test
    fun `una mesa por liberar no frena deshacer`() {
        val m = otraMesa()
        separadaSinInternet(m)
        m.encolar("CLEAR_TABLE", """{"tableId":"${MesaDePrueba.MESA}","orderId":"$ORIGINAL"}""")
        val cobrar = m.entrarACobrar()
        m.hasta("revisa") { cobrar.state.value.deshacer != null }
        assertThat(cobrar.state.value.motivoParaNoDeshacer).isNull()
    }

    @Test
    fun `P1 la que ya subió necesita internet, y algo suyo por subir también la frena`() {
        val nueva = separada()
        mesa.ponerInternet(false)
        assertThat(nueva.state.value.motivoParaNoDeshacer).isEqualTo(DESHACER_SIN_RED)
        nueva.deshacer()
        mesa.pasan(1)
        assertThat(mesa.tiposEnLaCola()).containsExactly(SPLIT_ORDER)

        mesa.ponerInternet(true)
        servidor.enCurso = { true }
        mesa.encolar(ADD_ITEMS, """{"orderId":"$ORIGINAL"}""")
        val otraVez = mesa.entrarACobrar()
        mesa.hasta("revisa") { otraVez.state.value.deshacer != null }
        assertThat(otraVez.state.value.motivoParaNoDeshacer).isEqualTo(DESHACER_CON_CAMBIOS)
    }

    @Test
    fun `P1 el efectivo que el SERVIDOR no aceptó ya está en el cajón y también frena, hasta marcarlo resuelto`() {
        for (deLaOriginal in listOf(true, false)) {
            var rechazado = ""
            val m = enGris(DESHACER_CON_COBRO, "efectivo rechazado, de la original: $deLaOriginal") {
                val cuenta = if (deLaOriginal) """"orderId":"$ORIGINAL"""" else """"localOrderId":"$it""""
                rechazado = encolar(PAY_CASH, """{$cuenta,"amountCents":5000}""")
                correr { outbox.applyAck(rechazado, SyncIntentEntity.STATUS_REJECTED, "NO_SE_PUDO") }
            }
            m.correr { m.outbox.dismissRejected(VENUE, rechazado) }
            val cobrar = m.entrarACobrar()
            m.hasta("revisa") { cobrar.state.value.deshacer != null }
            assertThat(cobrar.state.value.motivoParaNoDeshacer).isNull()
        }
        enGris(null, "una cortesía que no se aceptó") {
            val id = encolar("COMP_ORDER", """{"orderId":"$ORIGINAL"}""")
            correr { outbox.applyAck(id, SyncIntentEntity.STATUS_REJECTED, "NO_SE_PUDO") }
        }
    }

    @Test
    fun `P1 una tarjeta aprobada que falta registrar, de cualquiera de las dos, o que no se puede leer, la frena`() {
        enGris(DESHACER_CON_COBRO, "de la nueva") { coEvery { dineroDeTarjeta.motivo(VENUE, "cuenta-nueva-1") } returns "Registrando…" }
        enGris(DESHACER_CON_COBRO, "de la original") { coEvery { dineroDeTarjeta.motivo(VENUE, ORIGINAL) } returns "Registrando…" }
        enGris(DESHACER_CON_COBRO, "ilegible") { coEvery { dineroDeTarjeta.motivo(any(), any()) } throws SQLiteException("no abre") }
        enGris(DESHACER_CON_COBRO, "en curso", conInternet = true) { servidor.ademas = { getAsJsonObject("tarjeta").addProperty("enCurso", 50) } }
    }

    @Test
    fun `P1 con la ventana abierta entra un cobro con tarjeta y «Juntar cuentas» no manda nada`() {
        servidor.noJunta = { deshacer -> CAMBIO.takeIf { deshacer } }
        val nueva = separada()
        nueva.deshacer()
        mesa.hasta("contesta que no") { nueva.state.value.noSePudoDeshacer != null }
        coEvery { mesa.dineroDeTarjeta.motivo(VENUE, ORIGINAL) } returns "Registrando el cobro con tarjeta…"
        nueva.juntarConLaOriginal()
        mesa.hasta("dice por qué") { nueva.state.value.noSePudoDeshacer?.motivo == DESHACER_CON_COBRO }

        assertThat(nueva.state.value.noSePudoDeshacer?.sePuedeJuntar).isFalse()
        assertThat(servidor.juntadas).hasSize(1)
    }

    @Test
    fun `P1 con un café sin enviar no se deshace y el café sigue por enviar`() {
        val m = enGris(DESHACER_SIN_ENVIAR, "sin enviar") { cafeEn(it) }
        assertThat(m.pendingCart.porEnviar.value.map { it.name }).containsExactly("Café")
        enGris(SEPARAR_CON_RONDA_EN_CAMINO, "ronda en camino") {
            cafeEn(it)
            pendingCart.apartar(it)
        }
    }

    @Test
    fun `P1 sin poder leer la cola, o en la mesa de otro mesero, no se deshace`() {
        val nueva = separada()
        coEvery { mesa.dao.vivasQueMencionan(any(), any()) } throws SQLiteException("no abre")
        nueva.deshacer()
        mesa.hasta("lo dice") { nueva.state.value.noSePudoDeshacer?.motivo == SEPARAR_SIN_LEER_LA_COLA }
        assertThat(servidor.juntadas).isEmpty()

        enGris("Mesa de Ana López: tu puesto no puede separar mesas de otro mesero.", "de otro", conInternet = true) {
            servidor.ademas = { add("servedBy", JsonParser.parseString("""{"id":"staff-2","firstName":"Ana","lastName":"López"}""")) }
            repository.usarElGuardado(PlanoGuardado.Plano(VENUE, emptyList(), emptyList(), mesasPorMesero = true, colores = null), staffId = "staff-1")
        }
    }

    @Test
    fun `lo que el SERVIDOR sabe que ya no se puede sale en gris con su texto`() {
        enGris("La otra cuenta ya se cobró.", "noSePuedeDeshacer", conInternet = true) {
            servidor.ademas = { getAsJsonObject("separadaDe")?.addProperty("noSePuedeDeshacer", "La otra cuenta ya se cobró.") }
        }
    }

    // ── En la pantalla ──────────────────────────────────────────────────────

    @Test
    @Config(qualifiers = TAMANO_DE_LA_TERMINAL)
    fun `«Deshacer separación» sale sólo en la cuenta separada y en gris dice por qué`() {
        val nueva = separada()
        mesa.hasta("revisa") { nueva.state.value.deshacer != null }
        val estado = nueva.state.value
        var toques = 0
        fun boton(state: TableCheckoutState) = pantalla(state, onDeshacer = { toques++ }).queSeTocan().singleOrNull { it.dice("Deshacer separación") }

        boton(estado)!!.tocar()
        assertThat(toques).isEqualTo(1)
        cerrarPantallas()

        val sinRed = estado.copy(isOnline = false)
        assertThat(boton(sinRed)!!.apagado()).isTrue()
        assertThat(laPantallaAhora().textos()).contains(DESHACER_SIN_RED)
        cerrarPantallas()

        assertThat(boton(estado.copy(deshacer = null))).isNull()
        cerrarPantallas()
        assertThat(pantalla(estado.copy(deshaciendo = true)).textos()).contains("Deshaciendo…")
        cerrarPantallas()
    }

    @Test
    @Config(qualifiers = TAMANO_DE_LA_TERMINAL)
    fun `la ventana ofrece «Juntar cuentas» sólo cuando la cuenta cambió`() {
        var juntar = 0
        var cerrar = 0
        fun ventana(sePuede: Boolean) = nodos(enVentana = true) {
            NoSePuedeDeshacer(DESHACER_CAMBIO, sePuedeJuntar = sePuede, onCerrar = { cerrar++ }, onJuntar = { juntar++ })
        }

        val conJuntar = ventana(true)
        assertThat(conJuntar.textos()).containsAtLeast("No se puede deshacer", DESHACER_CAMBIO)
        conJuntar.queSeTocan().single { it.dice("Juntar cuentas") }.tocar()
        conJuntar.queSeTocan().single { it.dice("Cerrar") }.tocar()
        assertThat(juntar to cerrar).isEqualTo(1 to 1)
        cerrarPantallas()

        assertThat(ventana(false).textos()).doesNotContain("Juntar cuentas")
        cerrarPantallas()
    }

    /** Sale hasta que se sabe de dónde vino la cuenta, y mueve dinero con un solo toque: el que ya venía picando no la deshace. */
    @Test
    @Config(qualifiers = TAMANO_DE_LA_TERMINAL)
    fun `P1 picar sin parar donde sale «Deshacer separación» no la toca, y con una pausa sí`() {
        val nueva = separada()
        val estado = nueva.state.value
        var deshacer = 0
        val boton = pantalla(estado).queSeTocan().single { it.dice("Deshacer separación") }.boundsInRoot.center
        val state = mutableStateOf(estado.copy(deshacer = null))
        nodos { Cobro(state.value, onDeshacer = { deshacer++ }) }
        picar(boton, enVentana = false) { state.value = estado }
        assertThat(deshacer).isEqualTo(0)
        esperar()
        tocarConElDedo(boton)
        assertThat(deshacer).isEqualTo(1)
        cerrarPantallas()
    }

    /** La ventana sale cuando el SERVIDOR contesta, a media espera del MESERO. */
    @Test
    @Config(qualifiers = TAMANO_DE_LA_TERMINAL)
    fun `P1 picar sin parar donde sale «Juntar cuentas» no las junta, y con una pausa sí`() {
        var juntar = 0
        val sale = mutableStateOf(true)
        nodos(enVentana = true) {
            Box(Modifier.sinDobleToque().fillMaxSize())
            if (sale.value) NoSePuedeDeshacer(DESHACER_CAMBIO, sePuedeJuntar = true, onCerrar = {}, onJuntar = { juntar++ })
        }
        val enLaVentana = laVentanaAhora().queSeTocan().single { it.dice("Juntar cuentas") }.boundsInRoot.center
        sale.value = false
        esperar()
        picar(enLaVentana, enVentana = true) {
            sale.value = true
            esperarMs(30)
            laVentanaAhora(espera = false)
        }
        assertThat(juntar).isEqualTo(0)
        esperar()
        tocarConElDedo(enLaVentana, enVentana = true)
        assertThat(juntar).isEqualTo(1)
        cerrarPantallas()
    }

    // ── Dobles ──────────────────────────────────────────────────────────────

    /** Un toque cada medio segundo en [donde]; a los cuatro, [sale] lo que se va a tocar (en su ventana, con [enVentana]). */
    private fun picar(donde: Offset, enVentana: Boolean, sale: () -> Unit) = repeat(12) { i ->
        if (i == 4) sale()
        tocarConElDedo(donde, enVentana = enVentana && i >= 4)
        esperarMs(400)
    }

    /** Tal como lo contesta el SERVIDOR (`exigirQueNadaCambioEnTx`): con el nombre que esa opción tiene en otras pantallas. */
    private val CAMBIO = "SEPARACION_CAMBIO" to
        "La cuenta cambió después de separar. Para unirlas usa «Fusionar cuentas»: se quedan los importes de ahora."

    private fun otraMesa() = MesaDePrueba().also { abiertas += it }

    private fun leida(m: MesaDePrueba = mesa): TableCheckoutViewModel {
        m.tocarEnElPlano()
        val cobrar = m.entrarACobrar()
        m.hasta("lee la cuenta") { cobrar.state.value.check != null }
        return cobrar
    }

    /** El Pozole separado con internet, con su «Cobrar» ya leído. */
    private fun separada(m: MesaDePrueba = mesa): TableCheckoutViewModel {
        val nueva = m.separar(leida(m), POZOLE)
        m.hasta("lee la nueva") { nueva.state.value.cardPaymentEnabled && nueva.state.value.deshacer != null }
        return nueva
    }

    private fun separadaSinInternet(m: MesaDePrueba = mesa): TableCheckoutViewModel {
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
        mesa.hasta("se sabe cuánto debe") { nueva.debe() == "89.10" && nueva.state.value.deshacer != null }
        return nueva
    }

    /**
     * El Pozole separado y, con lo de [preparar] (recibe la cuenta nueva), «Deshacer separación» sale por [motivo] (`null` = se puede). En gris,
     * tocarlo no manda ni guarda nada. Con internet la nueva ya es la del SERVIDOR; sin él, todo sigue en la cola.
     */
    private fun enGris(motivo: String?, caso: String, conInternet: Boolean = "cuenta-nueva-1" in caso, preparar: MesaDePrueba.(String) -> Unit): MesaDePrueba {
        val m = otraMesa()
        val yaSubio = conInternet || motivo == DESHACER_CON_COBRO && caso in listOf("de la nueva", "de la original", "ilegible")
        if (yaSubio) separada(m) else separadaSinInternet(m)
        val nueva = m.session.current()!!
        m.preparar(nueva.orderId)
        m.session.start(nueva)
        val cobrar = m.entrarACobrar()
        m.hasta("revisa ($caso)") { cobrar.state.value.deshacer != null }
        assertWithMessage(caso).that(cobrar.state.value.motivoParaNoDeshacer).isEqualTo(motivo)
        if (motivo == null) return m

        val antes = m.cola().size
        cobrar.deshacer()
        m.pasan(1)
        assertWithMessage(caso).that(m.cola()).hasSize(antes)
        assertWithMessage(caso).that(m.servidor.juntadas).isEmpty()
        assertWithMessage(caso).that(m.session.current()?.orderId).isEqualTo(nueva.orderId)
        return m
    }

    private fun MesaDePrueba.cafeEn(cuenta: String) {
        pendingCart.ensureOrder(cuenta)
        pendingCart.addSimple("cafe", "Café", BigDecimal("45.00"))
    }

    private fun MesaDePrueba.filaDeshacer(): JsonObject =
        JsonParser.parseString(cola().single { it.type == MERGE_ORDERS }.payloadJson).asJsonObject

    private fun pantalla(state: TableCheckoutState, onDeshacer: () -> Unit = {}) = nodos { Cobro(state, onDeshacer) }

    @Composable
    private fun Cobro(state: TableCheckoutState, onDeshacer: () -> Unit) = TableCheckoutScreenContent(
        session = mesa.session.current()!!, state = state, chargeableAmount = state.remaining,
        snackbarHostState = SnackbarHostState(), onNavigateBack = {}, onRetryLoad = {}, onSelectSplitType = {}, onDeshacer = onDeshacer,
        onCustomAmountChanged = {}, onEqualPartsChanged = {}, onEqualPartsPayingForChanged = {}, onToggleItem = {}, onTipChanged = {},
        onPayCash = {}, onPayCard = {},
    )

    private fun TableCheckoutViewModel.debe(): String = state.value.remaining.toPlainString()
}
