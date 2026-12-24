package com.jaac.avoqado_tpv.features.onlineorders.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.giftcards.data.CobroConSaldoRepository
import com.jaac.avoqado_tpv.features.giftcards.data.SaldoGuardado
import com.jaac.avoqado_tpv.features.onlineorders.data.DespuesDeCobrarFolio
import com.jaac.avoqado_tpv.features.onlineorders.data.FoliosRepository
import com.jaac.avoqado_tpv.features.onlineorders.data.PedidoYaCambio
import com.jaac.avoqado_tpv.features.onlineorders.data.VigiaDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.ConteoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.EstadoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.Folio
import com.jaac.avoqado_tpv.features.onlineorders.domain.FolioProducto
import com.jaac.avoqado_tpv.features.onlineorders.domain.Guardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.PaginaDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.ResultadoCancelarGuardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.ResultadoYaLlego
import com.jaac.avoqado_tpv.features.onlineorders.domain.Salida
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion
import com.jaac.avoqado_tpv.features.permissions.presentation.override.AutorizacionDeGerente
import com.jaac.avoqado_tpv.soltarMain
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.math.BigDecimal
import java.time.Instant

/**
 * Permisos 4d-2 (hz:a3cf9914:D28): en «Por pagar», «Listo», «Entregado», «Cancelar folio», «Cancelar pedido» y «Ya llegó» se ven sin el
 * permiso y, al tocarlos, un gerente pone su PIN atado a ESE folio y ESA acción. El token vive en la memoria de la pantalla: con la
 * respuesta perdida se relee el folio y el siguiente toque de la misma persona lo reusa (opción A, 16-dic). Plan v3, Task 8.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PorPagarConPinTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val estado = MutableStateFlow(EstadoDeFolios())
    private val vigia = mockk<VigiaDeFolios>(relaxed = true)
    private val folios = mockk<FoliosRepository>()
    private val permisos = mockk<PermissionsRepository>()
    private val storage = mockk<SecureStorage>(relaxed = true)
    private val cola = mockk<PendingPaymentDao> {
        coEvery { hayCobroSubiendose(any(), any()) } returns false
        coEvery { hayCobroSinRegistrar(any(), any()) } returns false
    }
    private val cobroEnCurso = PaymentStateHolder()
    private val libreta = mockk<PaymentAttemptLedger> { coEvery { hayDineroEnJuegoDeLaVenta(any()) } returns false }
    private val saldo = mockk<CobroConSaldoRepository> {
        every { saldoDe(any()) } returns SaldoGuardado.Ninguno
        every { pendientes() } returns emptyList()
    }
    private val despues = mockk<DespuesDeCobrarFolio>(relaxed = true)
    private val autorizacion = mockk<AutorizacionDeGerente>()
    private val ahora = Instant.parse("2026-12-16T16:30:00Z")
    private var persona = "s1"

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { vigia.estado } returns estado
        every { storage.getVenueId() } returns "v1"
        every { storage.getStaffId() } answers { persona }
        every { storage.getVenueTimezone() } returns "America/Mexico_City"
        VenueTimeZone.invalidateCache()
        coEvery { permisos.hasPermission(any()) } returns true
        coEvery { autorizacion.paraPermiso(any(), any(), any(), any(), any(), any()) } returns Autorizacion.ConPin("tok")
    }

    @After
    fun tearDown() {
        soltarMain()
        VenueTimeZone.invalidateCache()
    }

    private fun vm() = PorPagarViewModel(vigia, folios, permisos, storage, cola, cobroEnCurso, libreta, saldo, despues, autorizacion)

    private fun folio(id: String, numero: String, estadoDelFolio: String = "ACCEPTED", falta: String = "0.00") = Folio(
        orderId = id, onlineOrderId = "oo-$id", folio = numero, estado = estadoDelFolio, nombre = "Ana", telefono = null, nota = null,
        creadoEn = ahora.minusSeconds(600), venceEn = null, total = BigDecimal("84.00"), falta = BigDecimal(falta),
        estadoDePago = if (falta == "0.00") "PAID" else "PENDING", necesitaImprimir = false, productos = emptyList(),
    )

    private val sofi = folio("k9p", "WK9P2")
    private val ana = folio("a", "W7K3P", estadoDelFolio = "PENDING_ACCEPTANCE", falta = "84.00")
    private val g = Guardado(
        guardadoId = "g1", folio = "W4K7", nombre = null, total = BigDecimal("84.00"),
        productos = listOf(FolioProducto("Latte", 1, null, emptyList())), valeHasta = null, abrimos = null, creadoEn = null, desenlace = null,
    )

    private fun cargado(sinConexion: Boolean = false) {
        estado.value = EstadoDeFolios(
            showTile = true, counts = ConteoDeFolios(1, 1, alLlegar = 1), porPagar = listOf(ana), porEntregar = listOf(sofi),
            alLlegar = listOf(g), sinConexion = sinConexion, actualizadoEnMs = 1_000L,
        )
    }

    private fun sinPermiso(vararg nombres: String) = nombres.forEach { coEvery { permisos.hasPermission(it) } returns false }

    private fun pidioPin(motivo: String, llave: String, permiso: String, forzar: Boolean = false, veces: Int = 1) =
        coVerify(exactly = veces) { autorizacion.paraPermiso("v1", permiso, permiso, motivo, llave, forzar) }

    private val perdida = Result.failure<Unit>(IOException("sin respuesta"))

    // region — se ven y piden el PIN con su llave

    @Test
    fun `los botones se ven sin el permiso`() {
        assertThat(muestraListoYEntregado(sinConexion = false)).isTrue()
        assertThat(muestraBotonListo(sofi, sinConexion = false)).isTrue()
        assertThat(muestraCancelarFolio(ana, sinConexion = false)).isTrue()
        assertThat(muestraListoYEntregado(sinConexion = true)).isFalse()
    }

    @Test
    fun `Listo sin el permiso pide el PIN atado al folio y manda el token`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.listo("v1", "k9p", "tok") } returns Result.success(Unit)
        val vm = vm()

        vm.listo(sofi)

        pidioPin("Marcar listo el folio WK9P2", "pedido-en-linea:listo:k9p", "orders:update")
        coVerify { folios.listo("v1", "k9p", "tok") }
        assertThat(vm.ui.value.toast).isEqualTo("WK9P2 listo para Ana")
    }

    @Test
    fun `con el permiso no pide PIN ni manda autorizacion`() = runTest {
        cargado()
        coEvery { folios.entregado("v1", "k9p", null) } returns Result.success(Unit)
        vm().entregado(sofi)
        coVerify(exactly = 0) { autorizacion.paraPermiso(any(), any(), any(), any(), any(), any()) }
        coVerify { folios.entregado("v1", "k9p", null) }
    }

    @Test
    fun `Entregado y Cancelar folio piden su propio PIN`() = runTest {
        cargado()
        sinPermiso("orders:update", "orders:cancel-unpaid")
        coEvery { folios.entregado("v1", "k9p", "tok") } returns Result.success(Unit)
        coEvery { folios.cancelar("v1", "a", "tok") } returns Result.success(Unit)
        val vm = vm()

        vm.entregado(sofi)
        vm.cancelar(ana)

        pidioPin("Marcar entregado el folio WK9P2", "pedido-en-linea:entregado:k9p", "orders:update")
        pidioPin("Cancelar el folio W7K3P", "pedido-en-linea:cancelar:a", "orders:cancel-unpaid")
        coVerify { folios.cancelar("v1", "a", "tok") }
    }

    @Test
    fun `PIN cancelado no manda nada y PIN negado dice su texto`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { autorizacion.paraPermiso(any(), any(), any(), any(), any(), any()) } returns Autorizacion.Cancelada
        val vm = vm()
        vm.listo(sofi)
        coVerify(exactly = 0) { folios.listo(any(), any(), any()) }
        assertThat(vm.ui.value.ocupados).isEmpty()

        coEvery { autorizacion.paraPermiso(any(), any(), any(), any(), any(), any()) } returns Autorizacion.Negada("Pídeselo a un gerente")
        vm.listo(sofi)
        coVerify(exactly = 0) { folios.listo(any(), any(), any()) }
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Pídeselo a un gerente")
    }

    @Test
    fun `si la red se cae antes del PIN no se abre el dialogo`() = runTest {
        cargado()
        sinPermiso("orders:update")
        val vm = vm()
        // La pantalla ya leyó sus permisos al abrir; la red se cae justo cuando el toque pregunta el permiso.
        coEvery { permisos.hasPermission("orders:update") } coAnswers {
            estado.value = estado.value.copy(sinConexion = true)
            false
        }
        vm.listo(sofi)
        coVerify(exactly = 0) { autorizacion.paraPermiso(any(), any(), any(), any(), any(), any()) }
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Necesitas conexión para pedir autorización")
    }

    // endregion

    // region — respuesta perdida: relee el folio, el token se queda en memoria

    @Test
    fun `respuesta perdida relee el folio y si ya quedo lo dice sin pedir otro PIN`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.listo("v1", "k9p", "tok") } returns perdida
        val lectura = CompletableDeferred<Result<Folio>>()
        coEvery { folios.leerPedido("v1", "k9p") } coAnswers { lectura.await() }
        val vm = vm()

        vm.listo(sofi)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("No se pudo confirmar. Actualizando pedido…")
        lectura.complete(Result.success(sofi.copy(estado = "READY")))

        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("El folio WK9P2 quedó listo")
        verify(atLeast = 1) { vigia.sondearYa() }
    }

    @Test
    fun `respuesta perdida sin poder releer dice que no se sabe y el siguiente toque reusa el token`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.listo("v1", "k9p", "tok") } returnsMany listOf(perdida, Result.success(Unit))
        coEvery { folios.leerPedido("v1", "k9p") } returns Result.failure(IOException("sin red"))
        val vm = vm()

        vm.listo(sofi)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Sin conexión. Estado sin confirmar.")
        vm.cerrarAviso()
        vm.listo(sofi)

        pidioPin("Marcar listo el folio WK9P2", "pedido-en-linea:listo:k9p", "orders:update", veces = 1)
        coVerify(exactly = 2) { folios.listo("v1", "k9p", "tok") }
        assertThat(vm.ui.value.toast).isEqualTo("WK9P2 listo para Ana")
    }

    @Test
    fun `un 5xx es respuesta perdida y si el folio sigue igual el siguiente toque reusa el token`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.entregado("v1", "k9p", "tok") } returnsMany listOf(
            Result.failure(BackendHttpException(statusCode = 503, message = "x", errorCode = null)),
            Result.success(Unit),
        )
        coEvery { folios.leerPedido("v1", "k9p") } returns Result.success(sofi)
        val vm = vm()

        vm.entregado(sofi)
        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("No se pudo marcar «Entregado»")
        vm.cerrarAviso()
        vm.entregado(sofi)

        pidioPin("Marcar entregado el folio WK9P2", "pedido-en-linea:entregado:k9p", "orders:update", veces = 1)
        coVerify(exactly = 2) { folios.entregado("v1", "k9p", "tok") }
    }

    @Test
    fun `respuesta perdida de Entregado y de Cancelar folio confirmadas por la relectura`() = runTest {
        cargado()
        sinPermiso("orders:update", "orders:cancel-unpaid")
        coEvery { folios.entregado("v1", "k9p", "tok") } returns perdida
        coEvery { folios.cancelar("v1", "a", "tok") } returns perdida
        coEvery { folios.leerPedido("v1", "k9p") } returns Result.success(sofi.copy(estado = "COMPLETED"))
        coEvery { folios.leerPedido("v1", "a") } returns Result.success(ana.copy(estado = "CANCELLED_BY_STAFF"))
        val vm = vm()

        vm.entregado(sofi)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("El folio WK9P2 quedó entregado")
        vm.cerrarAviso()
        vm.cancelar(ana)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("El folio W7K3P quedó cancelado")
    }

    /** Codex plan r3 (R1 #7): ganó el permiso entre el envío perdido y el siguiente toque: manda el token igual. */
    @Test
    fun `con un token en memoria lo manda aunque ya tenga el permiso`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.listo("v1", "k9p", "tok") } returnsMany listOf(perdida, Result.success(Unit))
        coEvery { folios.leerPedido("v1", "k9p") } returns Result.failure(IOException("sin red"))
        val vm = vm()
        vm.listo(sofi)

        coEvery { permisos.hasPermission("orders:update") } returns true
        vm.listo(sofi)

        coVerify(exactly = 2) { folios.listo("v1", "k9p", "tok") }
        coVerify(exactly = 0) { folios.listo("v1", "k9p", null) }
    }

    @Test
    fun `cambiar de usuario olvida los tokens`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.listo("v1", "k9p", "tok") } returns perdida
        coEvery { folios.leerPedido("v1", "k9p") } returns Result.failure(IOException("sin red"))
        val vm = vm()
        vm.listo(sofi)

        persona = "s2"
        vm.listo(sofi)

        pidioPin("Marcar listo el folio WK9P2", "pedido-en-linea:listo:k9p", "orders:update", veces = 2)
    }

    // endregion

    // region — respuestas definitivas: se olvida el token

    @Test
    fun `una respuesta definitiva olvida el token`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.listo("v1", "k9p", "tok") } returns Result.failure(PedidoYaCambio("READY", null, "Ya cambió"))
        val vm = vm()
        vm.listo(sofi)
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.YA_CAMBIO)
        vm.cerrarAviso()
        vm.listo(sofi)
        pidioPin("Marcar listo el folio WK9P2", "pedido-en-linea:listo:k9p", "orders:update", veces = 2)
    }

    @Test
    fun `un PIN que ya no sirve dice el texto del servidor y olvida el token`() = runTest {
        cargado()
        sinPermiso("orders:update")
        val texto = "El gerente que autorizó ya no puede autorizar esto. Pide el PIN a otro."
        coEvery { folios.listo("v1", "k9p", "tok") } returns
            Result.failure(BackendHttpException(statusCode = 403, message = texto, errorCode = "AUTORIZACION_NO_SIRVE"))
        val vm = vm()
        vm.listo(sofi)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(texto)
        vm.cerrarAviso()
        vm.listo(sofi)
        pidioPin("Marcar listo el folio WK9P2", "pedido-en-linea:listo:k9p", "orders:update", veces = 2)
    }

    @Test
    fun `un 403 de permiso hace que el siguiente toque pida el PIN aunque el aparato diga que puede`() = runTest {
        cargado()
        coEvery { folios.listo("v1", "k9p", null) } returns
            Result.failure(BackendHttpException(statusCode = 403, message = "Permission 'orders:update' required", errorCode = null))
        coEvery { folios.listo("v1", "k9p", "tok") } returns Result.success(Unit)
        val vm = vm()
        vm.listo(sofi)
        vm.cerrarAviso()
        vm.listo(sofi)
        pidioPin("Marcar listo el folio WK9P2", "pedido-en-linea:listo:k9p", "orders:update", forzar = true)
        coVerify { folios.listo("v1", "k9p", "tok") }
    }

    /** Codex plan r3 nuevo #3: el reenvío que encuentra el pedido devuelto dice «No lo entregues», nunca el éxito viejo. */
    @Test
    fun `el reenvio que encuentra el pedido cerrado sin entregarse lo dice y olvida el token`() = runTest {
        cargado()
        sinPermiso("orders:update")
        val cerrado = "Este pedido ya se cerró (se devolvió o no lo recogieron). No lo entregues."
        coEvery { folios.entregado("v1", "k9p", "tok") } returnsMany listOf(
            perdida,
            Result.failure(PedidoYaCambio("COMPLETED", null, cerrado, cerradoSinEntregar = true)),
        )
        coEvery { folios.leerPedido("v1", "k9p") } returns Result.failure(IOException("sin red"))
        val vm = vm()
        vm.entregado(sofi)
        vm.cerrarAviso()
        vm.entregado(sofi)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(cerrado)
        vm.cerrarAviso()
        vm.entregado(sofi)
        pidioPin("Marcar entregado el folio WK9P2", "pedido-en-linea:entregado:k9p", "orders:update", veces = 2)
    }

    // endregion

    // region — «Ya llegó» y «Cancelar pedido»

    @Test
    fun `Ya llego sin cobrar pide el PIN y deja la cuenta en Por pagar sin abrir el cobro`() = runTest {
        cargado()
        sinPermiso("payments:create")
        coEvery { folios.yaLlego("v1", "g1", null, null, "tok") } returns ResultadoYaLlego.Cobrar("o1", "W4K7")
        coEvery { folios.listar("v1", false) } returns Result.success(
            PaginaDeFolios(
                horaDelServidor = ahora, showTile = true, pollSeconds = 30, conteo = ConteoDeFolios(1, 0),
                porPagar = listOf(folio("o1", "W4K7", "PENDING_ACCEPTANCE", "84.00")), porEntregar = emptyList(), siguientes = emptyMap(),
            ),
        )
        val vm = vm()
        var abrio = false

        val apertura = vm.yaLlego(g) { abrio = true; true }

        pidioPin("Ya llegó el pedido W4K7 · hasta $84.00", "pedido-guardado:ya-llego:g1:t-:q-", "payments:create")
        assertThat(apertura).isNull()
        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Ya está en Por pagar: lo cobra quien tenga permiso de cobrar")
    }

    @Test
    fun `Ya llego con el total nuevo ata el PIN al total y a lo que se quita`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.yaLlego("v1", "g1", null, null, "tok") } returns
            ResultadoYaLlego.CambioDeTotal("84.00", "90.00", listOf("PUNTOS", "CUPON"), fichaInactiva = false)
        coEvery { folios.yaLlego("v1", "g1", "90.00", listOf("PUNTOS", "CUPON"), "tok") } returns ResultadoYaLlego.SeCancelo
        val vm = vm()
        vm.yaLlego(g)
        val cambio = vm.ui.value.cambioDeTotal!!

        vm.cobrarConElTotalNuevo(cambio)

        pidioPin("Ya llegó el pedido W4K7 · hasta $84.00", "pedido-guardado:ya-llego:g1:t-:q-", "orders:update")
        pidioPin("Ya llegó el pedido W4K7 · hasta $90.00 · sin cupón / puntos", "pedido-guardado:ya-llego:g1:t9000:qCUPON+PUNTOS", "orders:update")
    }

    @Test
    fun `Ya llego sin respuesta conserva el token y un PIN que no sirve lo olvida`() = runTest {
        cargado()
        sinPermiso("orders:update")
        val texto = "La autorización ya no sirve para este pedido. Pide el PIN otra vez."
        coEvery { folios.yaLlego("v1", "g1", null, null, "tok") } returnsMany listOf(
            ResultadoYaLlego.SinRespuesta,
            ResultadoYaLlego.NoSirveElPin(texto),
        )
        val vm = vm()
        vm.yaLlego(g)
        vm.cerrarAviso()
        vm.yaLlego(g)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(texto)
        pidioPin("Ya llegó el pedido W4K7 · hasta $84.00", "pedido-guardado:ya-llego:g1:t-:q-", "orders:update", veces = 1)
    }

    /** hz:be9ff982:D1: el que ya pagó en línea. «Ya llegó» sólo pide `orders:update`: nadie va a cobrar nada. */
    private val pagado = g.copy(guardadoId = null, orderId = "o1", pagado = true)
    private val yaPagado = ResultadoYaLlego.Entregar("o1", "W4K7", enCero = false)

    @Test
    fun `Ya llego de un pagado no pide PIN a quien atiende pedidos y no puede cobrar`() = runTest {
        cargado()
        sinPermiso("payments:create")
        coEvery { folios.yaLlegoPagado("v1", "o1", null) } returns yaPagado
        val vm = vm()

        vm.yaLlego(pagado)

        coVerify(exactly = 1) { folios.yaLlegoPagado("v1", "o1", null) }
        coVerify(exactly = 0) { autorizacion.paraPermiso(any(), any(), any(), any(), any(), any()) }
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Ya está pagado: entrégalo")
    }

    @Test
    fun `Ya llego de un pagado sin atender pedidos pide el PIN por ese permiso y con su llave`() = runTest {
        cargado()
        sinPermiso("orders:update", "payments:create")
        coEvery { folios.yaLlegoPagado("v1", "o1", "tok") } returnsMany listOf(ResultadoYaLlego.SinRespuesta, yaPagado)
        val vm = vm()

        vm.yaLlego(pagado)
        vm.cerrarAviso()
        // La respuesta se perdió: el siguiente toque manda el MISMO PIN, sin volver a pedirlo.
        vm.yaLlego(pagado)

        pidioPin("Ya llegó el pedido W4K7", "pedido-en-linea:ya-llego:o1", "orders:update")
        coVerify(exactly = 1) { autorizacion.paraPermiso(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 2) { folios.yaLlegoPagado("v1", "o1", "tok") }
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Ya está pagado: entrégalo")
    }

    @Test
    fun `Confirmando el pago conserva el PIN y si ya no sirve se vuelve a pedir`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { autorizacion.paraPermiso(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf(Autorizacion.ConPin("tok"), Autorizacion.ConPin("tok2"))
        val vencio = "La autorización ya venció. Pide el PIN otra vez."
        coEvery { folios.yaLlegoPagado("v1", "o1", "tok") } returnsMany
            listOf(ResultadoYaLlego.ConfirmandoPago, ResultadoYaLlego.NoSirveElPin(vencio))
        coEvery { folios.yaLlegoPagado("v1", "o1", "tok2") } returns yaPagado
        val vm = vm()
        fun pidio(veces: Int) = pidioPin("Ya llegó el pedido W4K7", "pedido-en-linea:ya-llego:o1", "orders:update", veces = veces)

        vm.yaLlego(pagado)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Confirmando el pago: espera unos segundos y vuelve a tocar «Ya llegó». No lo cobres.")
        // El SERVIDOR no gastó el PIN: el siguiente toque manda el mismo.
        vm.yaLlego(pagado)
        pidio(veces = 1)
        coVerify(exactly = 2) { folios.yaLlegoPagado("v1", "o1", "tok") }

        // Mientras contestaba el banco, el PIN caducó.
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(vencio)
        vm.yaLlego(pagado)
        pidio(veces = 2)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Ya está pagado: entrégalo")
    }

    @Test
    fun `Ya llego de un pagado que el SERVIDOR niega pide el PIN en el siguiente toque, tambien si puede cobrar`() = runTest {
        cargado()
        coEvery { folios.yaLlegoPagado("v1", "o1", null) } returns ResultadoYaLlego.SinPermiso(conPin = true)
        coEvery { folios.yaLlegoPagado("v1", "o1", "tok") } returns yaPagado
        val vm = vm()

        vm.yaLlego(pagado)
        assertThat(vm.ui.value.aviso!!.cuerpo)
            .isEqualTo("Tu puesto ya no puede recibir pedidos en línea: toca «Ya llegó» otra vez y un gerente pone su PIN")
        vm.yaLlego(pagado)

        pidioPin("Ya llegó el pedido W4K7", "pedido-en-linea:ya-llego:o1", "orders:update", forzar = true)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Ya está pagado: entrégalo")
    }

    /** hz:be9ff982:D1 (recorrido en la N86): con el PIN de gerente apagado, prometerlo manda a tocar otra vez para nada. */
    @Test
    fun `sin permiso solo promete el PIN de un gerente si el negocio lo tiene prendido`() = runTest {
        cargado()
        suspend fun aviso(tocar: suspend (PorPagarViewModel) -> Unit): String {
            val vm = vm()
            tocar(vm)
            return vm.ui.value.aviso!!.cuerpo
        }
        for (conPin in listOf(true, false)) {
            fun texto(corto: String, tocar: String) = if (conPin) "$corto: $tocar otra vez y un gerente pone su PIN" else corto
            coEvery { folios.yaLlegoPagado("v1", "o1", null) } returns ResultadoYaLlego.SinPermiso(conPin)
            coEvery { folios.yaLlego("v1", "g1", null, null, null) } returns ResultadoYaLlego.SinPermiso(conPin)
            coEvery { folios.cancelarGuardado("v1", "g1", null) } returns ResultadoCancelarGuardado.SIN_PERMISO(conPin)
            coEvery { folios.listo("v1", "k9p", null) } returns
                Result.failure(BackendHttpException(statusCode = 403, message = "x", overridable = conPin))

            val yaLlego = texto("Tu puesto ya no puede recibir pedidos en línea", "toca «Ya llegó»")
            assertThat(aviso { it.yaLlego(pagado) }).isEqualTo(yaLlego)
            assertThat(aviso { it.yaLlego(g) }).isEqualTo(yaLlego)
            assertThat(aviso { it.cancelarGuardado(g) }).isEqualTo(texto("Tu puesto ya no puede cancelar pedidos", "toca «Cancelar pedido»"))
            assertThat(aviso { it.listo(sofi) }).isEqualTo(texto("Tu puesto ya no tiene este permiso", "tócalo"))
        }
    }

    /** Codex plan r3 nuevo #2: «Cancelar pedido» con PIN que llega tarde (otra caja ya lo convirtió) nunca abre un cobro. */
    @Test
    fun `Cancelar pedido con PIN que ya llego no abre ningun cobro`() = runTest {
        cargado()
        sinPermiso("orders:cancel-unpaid")
        coEvery { folios.cancelarGuardado("v1", "g1", "tok") } returns ResultadoCancelarGuardado.YA_LLEGO
        var abrio = false
        val vm = vm()

        vm.cancelarGuardado(g) { abrio = true; true }

        pidioPin("Cancelar el pedido W4K7", "pedido-guardado:cancelar:g1", "orders:cancel-unpaid")
        coVerify(exactly = 0) { folios.yaLlego(any(), any(), any(), any(), any()) }
        assertThat(abrio).isFalse()
        // Codex código r1 #3: puede que ya se pagara en otra caja: nunca «cóbralo desde ahí»; dónde quedó lo dice la lista.
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Este pedido ya llegó a caja como folio W4K7: búscalo en la lista")
    }

    @Test
    fun `Cancelar pedido con un PIN que no sirve lo dice y lo olvida`() = runTest {
        cargado()
        sinPermiso("orders:cancel-unpaid")
        val texto = "El gerente que autorizó ya no puede autorizar esto. Pide el PIN a otro."
        coEvery { folios.cancelarGuardado("v1", "g1", "tok") } returns ResultadoCancelarGuardado.NoSirveElPin(texto)
        val vm = vm()
        vm.cancelarGuardado(g)
        // Codex código r1 #5: el texto del SERVIDOR, no el genérico.
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(texto)
        vm.cerrarAviso()
        vm.cancelarGuardado(g)
        pidioPin("Cancelar el pedido W4K7", "pedido-guardado:cancelar:g1", "orders:cancel-unpaid", veces = 2)
    }


    /** Codex código r1 #1: la lista del aparato aún dice «Cobrar», pero el SERVIDOR (que la leyó ahora) dice que ya no: no se abre. */
    @Test
    fun `Ya llego con PIN no abre el cobro si el servidor dice que la sesion ya no puede cobrar`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.yaLlego("v1", "g1", null, null, "tok") } returns ResultadoYaLlego.Cobrar("o1", "W4K7", puedeCobrar = false)
        every { permisos.ultimaListaGuardada() } returns setOf("payments:create")
        coEvery { permisos.getPermissions(true) } returns Result.success(emptySet())
        coEvery { folios.listar("v1", false) } returns Result.success(
            PaginaDeFolios(
                horaDelServidor = ahora, showTile = true, pollSeconds = 30, conteo = ConteoDeFolios(1, 0),
                porPagar = listOf(folio("o1", "W4K7", "PENDING_ACCEPTANCE", "84.00")), porEntregar = emptyList(), siguientes = emptyMap(),
            ),
        )
        mockkObject(PermissionsRepository.Companion)
        every { PermissionsRepository.invalidarListaTrasRechazo(any(), any(), any()) } returns Unit
        try {
            val vm = vm()
            var abrio = false

            val apertura = vm.yaLlego(g) { abrio = true; true }

            assertThat(apertura).isNull()
            assertThat(abrio).isFalse()
            assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Ya está en Por pagar: lo cobra quien tenga permiso de cobrar")
            // Codex código r2 #1 y recorrido (red lenta): la lista guardada dice que sí: se baja la de hoy antes de seguir; no se tira
            // (sin lista, «Caja» y el cobro fallaban con «Debes abrir la caja antes de cobrar»).
            coVerify(exactly = 1) { permisos.getPermissions(forceRefresh = true) }
            verify(exactly = 0) { PermissionsRepository.invalidarListaTrasRechazo(any(), any(), any()) }
        } finally {
            unmockkObject(PermissionsRepository.Companion)
        }
    }

    /** Codex código r2 #2: el primer rechazo marcó los dos permisos; con el PIN, el SERVIDOR dice que sí puede cobrar: manda él. */
    @Test
    fun `Ya llego con PIN abre el cobro si el servidor dice que si puede cobrar aunque el rechazo negara los dos`() = runTest {
        cargado()
        coEvery { folios.yaLlego("v1", "g1", null, null, null) } returns ResultadoYaLlego.SinPermiso(conPin = true)
        coEvery { folios.yaLlego("v1", "g1", null, null, "tok") } returns ResultadoYaLlego.Cobrar("o1", "W4K7", puedeCobrar = true)
        var lista = emptySet<String>()
        every { permisos.ultimaListaGuardada() } answers { lista }
        coEvery { permisos.getPermissions(true) } answers { lista = setOf("payments:create"); Result.success(lista) }
        coEvery { folios.listar("v1", false) } returns Result.success(
            PaginaDeFolios(
                horaDelServidor = ahora, showTile = true, pollSeconds = 30, conteo = ConteoDeFolios(1, 0),
                porPagar = listOf(folio("o1", "W4K7", "PENDING_ACCEPTANCE", "84.00")), porEntregar = emptyList(), siguientes = emptyMap(),
            ),
        )
        mockkObject(PermissionsRepository.Companion)
        every { PermissionsRepository.invalidarListaTrasRechazo(any(), any(), any()) } returns Unit
        try {
            val vm = vm()
            vm.yaLlego(g)
            vm.cerrarAviso()
            var abrio = false

            val apertura = vm.yaLlego(g) { abrio = true; true }

            assertThat(apertura!!.orderId).isEqualTo("o1")
            assertThat(abrio).isTrue()
            // Codex código r3 #2: también con «sí»: «Forma de pago» no debe seguir con la lista vieja que dice que no: se baja la de hoy.
            coVerify(exactly = 1) { permisos.getPermissions(forceRefresh = true) }
            verify(exactly = 0) { PermissionsRepository.invalidarListaTrasRechazo(any(), any(), any()) }
        } finally {
            unmockkObject(PermissionsRepository.Companion)
        }
    }

    /** Recorrido (red lenta): si la lista guardada ya dice lo mismo que el SERVIDOR, no se baja ni se tira nada; el cobro abre igual. */
    @Test
    fun `Ya llego con PIN y la lista que ya coincide no baja ni tira la lista`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.yaLlego("v1", "g1", null, null, "tok") } returns ResultadoYaLlego.Cobrar("o1", "W4K7", puedeCobrar = true)
        every { permisos.ultimaListaGuardada() } returns setOf("payments:create")
        coEvery { folios.listar("v1", false) } returns Result.success(
            PaginaDeFolios(
                horaDelServidor = ahora, showTile = true, pollSeconds = 30, conteo = ConteoDeFolios(1, 0),
                porPagar = listOf(folio("o1", "W4K7", "PENDING_ACCEPTANCE", "84.00")), porEntregar = emptyList(), siguientes = emptyMap(),
            ),
        )
        mockkObject(PermissionsRepository.Companion)
        every { PermissionsRepository.invalidarListaTrasRechazo(any(), any(), any()) } returns Unit
        try {
            val apertura = vm().yaLlego(g) { true }

            assertThat(apertura!!.orderId).isEqualTo("o1")
            coVerify(exactly = 0) { permisos.getPermissions(true) }
            verify(exactly = 0) { PermissionsRepository.invalidarListaTrasRechazo(any(), any(), any()) }
        } finally {
            unmockkObject(PermissionsRepository.Companion)
        }
    }

    /**
     * Codex código r5 #1: el SERVIDOR dijo que no y la lista de hoy no se pudo bajar: la guardada se conserva. Es la misma lista vieja de
     * cualquier folio (Parada r3, regla D8); tirarla dejaba a «Caja» sin lista (recorrido en la N86, 16-dic).
     */
    @Test
    fun `Ya llego con PIN que dice que no y sin poder bajar la lista la conserva`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.yaLlego("v1", "g1", null, null, "tok") } returns ResultadoYaLlego.Cobrar("o1", "W4K7", puedeCobrar = false)
        every { permisos.ultimaListaGuardada() } returns setOf("payments:create")
        coEvery { permisos.getPermissions(true) } returns Result.failure(IOException("sin red"))
        coEvery { folios.listar("v1", false) } returns Result.success(
            PaginaDeFolios(
                horaDelServidor = ahora, showTile = true, pollSeconds = 30, conteo = ConteoDeFolios(1, 0),
                porPagar = listOf(folio("o1", "W4K7", "PENDING_ACCEPTANCE", "84.00")), porEntregar = emptyList(), siguientes = emptyMap(),
            ),
        )
        mockkObject(PermissionsRepository.Companion)
        every { PermissionsRepository.invalidarListaTrasRechazo(any(), any(), any()) } returns Unit
        try {
            assertThat(vm().yaLlego(g) { true }).isNull()

            verify(exactly = 0) { PermissionsRepository.invalidarListaTrasRechazo(any(), any(), any()) }
        } finally {
            unmockkObject(PermissionsRepository.Companion)
        }
    }

    /**
     * Codex código r5 #2 y r6: si la descarga de la lista se cuelga, «Abriendo…» no espera más que su tope; con la lista guardada que
     * todavía no dice «Cobrar», el cobro no abre (la guarda de «Caja» la lee y diría «Debes abrir la caja»): se queda en «Por pagar».
     */
    @Test
    fun `Ya llego con PIN y la descarga de permisos colgada deja el folio en Por pagar al tope`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.yaLlego("v1", "g1", null, null, "tok") } returns ResultadoYaLlego.Cobrar("o1", "W4K7", puedeCobrar = true)
        every { permisos.ultimaListaGuardada() } returns emptySet()
        coEvery { permisos.getPermissions(true) } coAnswers { awaitCancellation() }
        coEvery { folios.listar("v1", false) } returns Result.success(
            PaginaDeFolios(
                horaDelServidor = ahora, showTile = true, pollSeconds = 30, conteo = ConteoDeFolios(1, 0),
                porPagar = listOf(folio("o1", "W4K7", "PENDING_ACCEPTANCE", "84.00")), porEntregar = emptyList(), siguientes = emptyMap(),
            ),
        )
        mockkObject(PermissionsRepository.Companion)
        every { PermissionsRepository.invalidarListaTrasRechazo(any(), any(), any()) } returns Unit
        try {
            var abrio = false

            val vm = vm()
            val apertura = withTimeout(10_000) { vm.yaLlego(g) { abrio = true; true } }

            assertThat(apertura).isNull()
            assertThat(abrio).isFalse()
            assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Ya está en Por pagar: lo cobra quien tenga permiso de cobrar")
            verify(exactly = 0) { PermissionsRepository.invalidarListaTrasRechazo(any(), any(), any()) }
        } finally {
            unmockkObject(PermissionsRepository.Companion)
        }
    }

    /** Codex código r5 #1 y r6: sin red la descarga devuelve la lista vieja como éxito; si no dice «Cobrar», el cobro no abre. */
    @Test
    fun `Ya llego con PIN que dice que si y la lista vieja sin cobrar deja el folio en Por pagar`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.yaLlego("v1", "g1", null, null, "tok") } returns ResultadoYaLlego.Cobrar("o1", "W4K7", puedeCobrar = true)
        every { permisos.ultimaListaGuardada() } returns setOf("orders:read")
        coEvery { permisos.getPermissions(true) } returns Result.success(setOf("orders:read"))
        coEvery { folios.listar("v1", false) } returns Result.success(
            PaginaDeFolios(
                horaDelServidor = ahora, showTile = true, pollSeconds = 30, conteo = ConteoDeFolios(1, 0),
                porPagar = listOf(folio("o1", "W4K7", "PENDING_ACCEPTANCE", "84.00")), porEntregar = emptyList(), siguientes = emptyMap(),
            ),
        )
        var abrio = false
        val vm = vm()

        assertThat(vm.yaLlego(g) { abrio = true; true }).isNull()

        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Ya está en Por pagar: lo cobra quien tenga permiso de cobrar")
        coVerify(exactly = 1) { permisos.getPermissions(forceRefresh = true) }
    }

    /** Codex código r2 #4: «Cobrar» de un folio normal no consulta los permisos (la pantalla de pago decide); sólo «Ya llegó». */
    @Test
    fun `Cobrar de un folio no consulta los permisos antes de abrir`() = runTest {
        cargado()
        coEvery { folios.listar("v1", false) } returns Result.success(
            PaginaDeFolios(
                horaDelServidor = ahora, showTile = true, pollSeconds = 30, conteo = ConteoDeFolios(1, 0),
                porPagar = listOf(ana), porEntregar = emptyList(), siguientes = emptyMap(),
            ),
        )
        val vm = vm()

        assertThat(vm.cobrar(ana)!!.orderId).isEqualTo("a")
        coVerify(exactly = 0) { permisos.hasPermission("payments:create") }
    }

    /**
     * Codex código r1 #4 y r2 #3: el «Cobrar $90.00» confirmado con PIN y sin respuesta: el siguiente «Ya llegó» vuelve a enseñar ESE
     * diálogo (lo que la caja ve es lo que se manda) y, al confirmarlo, reusa su PIN.
     */
    @Test
    fun `Ya llego con el total nuevo sin respuesta el siguiente toque reusa el total y su PIN`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.yaLlego("v1", "g1", null, null, "tok") } returns
            ResultadoYaLlego.CambioDeTotal("84.00", "90.00", listOf("PUNTOS"), fichaInactiva = false)
        coEvery { folios.yaLlego("v1", "g1", "90.00", listOf("PUNTOS"), "tok") } returnsMany listOf(
            ResultadoYaLlego.SinRespuesta,
            ResultadoYaLlego.SeCancelo,
        )
        val vm = vm()
        vm.yaLlego(g)
        vm.cobrarConElTotalNuevo(vm.ui.value.cambioDeTotal!!)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(TextosPorPagar.NO_SE_PUDO_CONFIRMAR_LLEGADA)
        vm.cerrarAviso()

        vm.yaLlego(g)
        coVerify(exactly = 1) { folios.yaLlego("v1", "g1", "90.00", listOf("PUNTOS"), "tok") }
        assertThat(vm.ui.value.cambioDeTotal!!.cambio.ahora).isEqualTo("90.00")
        vm.cobrarConElTotalNuevo(vm.ui.value.cambioDeTotal!!)

        coVerify(exactly = 1) { folios.yaLlego("v1", "g1", null, null, any()) }
        coVerify(exactly = 2) { folios.yaLlego("v1", "g1", "90.00", listOf("PUNTOS"), "tok") }
        pidioPin("Ya llegó el pedido W4K7 · hasta $90.00 · sin puntos", "pedido-guardado:ya-llego:g1:t9000:qPUNTOS", "orders:update", veces = 1)
    }

    /** Codex código r1 #4: lo confirmado es de quien lo confirmó: otra persona en la caja no lo hereda. */
    @Test
    fun `el total confirmado no pasa a otra persona`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.yaLlego("v1", "g1", null, null, "tok") } returns
            ResultadoYaLlego.CambioDeTotal("84.00", "90.00", emptyList(), fichaInactiva = false)
        coEvery { folios.yaLlego("v1", "g1", "90.00", emptyList(), "tok") } returns ResultadoYaLlego.SinRespuesta
        val vm = vm()
        vm.yaLlego(g)
        vm.cobrarConElTotalNuevo(vm.ui.value.cambioDeTotal!!)
        vm.cerrarAviso()

        persona = "s2"
        vm.yaLlego(g)

        coVerify(exactly = 2) { folios.yaLlego("v1", "g1", null, null, "tok") }
    }

    /** Codex código r1 #2: la relectura encuentra el folio en READY pero devolviéndose: no «quedó listo», ya cambió. */
    @Test
    fun `respuesta perdida de Listo con el folio devolviendose dice que ya cambio`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.listo("v1", "k9p", "tok") } returns perdida
        coEvery { folios.leerPedido("v1", "k9p") } returns
            Result.success(sofi.copy(estado = "READY", marca = com.jaac.avoqado_tpv.features.onlineorders.domain.MarcaDeCierre.DEVOLVIENDO))
        val vm = vm()

        vm.listo(sofi)

        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.YA_CAMBIO)
        vm.cerrarAviso()
        vm.listo(sofi)
        // Ya cambió es definitivo: el siguiente toque pide otro PIN.
        pidioPin("Marcar listo el folio WK9P2", "pedido-en-linea:listo:k9p", "orders:update", veces = 2)
    }

    /** Codex código r1 #2: la relectura encuentra que otra caja ya lo entregó: tampoco «quedó listo». */
    @Test
    fun `respuesta perdida de Listo con el folio ya entregado dice que ya cambio`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.listo("v1", "k9p", "tok") } returns perdida
        coEvery { folios.leerPedido("v1", "k9p") } returns Result.success(sofi.copy(estado = "COMPLETED"))
        val vm = vm()

        vm.listo(sofi)

        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.YA_CAMBIO)
    }

    // endregion

    // region — hz:a5bfc2b4:D1: «Preparar ya», con su propia llave

    private val esperando = sofi.copy(
        esDeSalida = true, salida = Salida(Instant.parse("2026-12-17T15:00:00Z"), "Yoga", sale = Instant.parse("2026-12-17T14:45:00Z")),
    )

    @Test
    fun `Preparar ya pide SU PIN y no sirve para otra accion ni para la comanda`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.prepararYa("v1", "k9p", "tok") } returns Result.success(Unit)
        coEvery { folios.entregado("v1", "k9p", "tok") } returns Result.success(Unit)
        val vm = vm()

        vm.prepararYa(esperando)

        assertThat(vm.ui.value.toast).isEqualTo("WK9P2 se está preparando")
        vm.entregado(sofi)
        pidioPin("Preparar ya el folio WK9P2", "pedido-en-linea:preparar:k9p", "orders:update")
        pidioPin("Marcar entregado el folio WK9P2", "pedido-en-linea:entregado:k9p", "orders:update")
        coVerify(exactly = 0) { folios.reclamarImpresion(any(), any()) }
    }

    @Test
    fun `Preparar ya con la respuesta perdida reusa el PIN en el siguiente toque`() = runTest {
        cargado()
        sinPermiso("orders:update")
        coEvery { folios.prepararYa("v1", "k9p", "tok") } returnsMany listOf(perdida, Result.success(Unit))
        coEvery { folios.leerPedido("v1", "k9p") } returns Result.failure(IOException("sin red"))
        val vm = vm()

        vm.prepararYa(esperando)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Sin conexión. Estado sin confirmar.")
        vm.cerrarAviso()
        vm.prepararYa(esperando)

        assertThat(vm.ui.value.toast).isEqualTo("WK9P2 se está preparando")
        pidioPin("Preparar ya el folio WK9P2", "pedido-en-linea:preparar:k9p", "orders:update")
        coVerify(exactly = 2) { folios.prepararYa("v1", "k9p", "tok") }
    }

    // endregion
}
