package com.jaac.avoqado_tpv.features.onlineorders.presentation

import com.jaac.avoqado_tpv.soltarMain
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.giftcards.data.CobroConSaldoRepository
import com.jaac.avoqado_tpv.features.giftcards.data.DesenlaceDeSaldo
import com.jaac.avoqado_tpv.features.giftcards.data.SaldoGuardado
import com.jaac.avoqado_tpv.features.onlineorders.data.DespuesDeCobrarFolio
import com.jaac.avoqado_tpv.features.onlineorders.data.FoliosRepository
import com.jaac.avoqado_tpv.features.onlineorders.data.PedidoYaCambio
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio
import com.jaac.avoqado_tpv.features.onlineorders.domain.BeneficioDeFolio
import com.jaac.avoqado_tpv.features.onlineorders.data.VigiaDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.ConteoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.EstadoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.Folio
import com.jaac.avoqado_tpv.features.onlineorders.domain.FolioModificador
import com.jaac.avoqado_tpv.features.onlineorders.domain.FolioProducto
import com.jaac.avoqado_tpv.features.onlineorders.domain.Guardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.ResultadoCancelarGuardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.ResultadoYaLlego
import com.jaac.avoqado_tpv.features.onlineorders.domain.MarcaDeCierre
import com.jaac.avoqado_tpv.features.onlineorders.domain.PaginaDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.Salida
import com.jaac.avoqado_tpv.features.onlineorders.domain.SeccionDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.TarjetaPorAbrir
import com.jaac.avoqado_tpv.features.onlineorders.domain.marcaDeCierre
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder
import com.jaac.avoqado_tpv.features.payment.domain.model.SplitType
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion
import com.jaac.avoqado_tpv.features.permissions.presentation.override.AutorizacionDeGerente
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset

/**
 * «Pedidos por pagar» en la TPV (P3, tienda híbrida etapa 1): la lista, la pantalla del folio y la entrada al cobro.
 * Textos de los mockups v2 §2 y de las reglas de UX (`ux-critica-v2.md`), que ganan sobre el plan.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PorPagarViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val estado = MutableStateFlow(EstadoDeFolios())
    private val vigia = mockk<VigiaDeFolios>(relaxed = true)
    private val folios = mockk<FoliosRepository>()
    private val permisos = mockk<PermissionsRepository>()
    private val storage = mockk<SecureStorage>(relaxed = true)
    // R78: la cola de cobros del aparato. Por defecto no hay ningún cobro subiéndose.
    private val cola = mockk<PendingPaymentDao> {
        coEvery { hayCobroSubiendose(any(), any()) } returns false
        coEvery { hayCobroSinRegistrar(any(), any()) } returns false
    }
    // R83 (I3): el cobro con tarjeta que esta terminal todavía está cobrando o registrando. Real: dos banderas atómicas.
    private val cobroEnCurso = PaymentStateHolder()
    // R89 (c): la libreta de cobros con tarjeta. Por defecto no tiene dinero en juego de ninguna venta.
    private val libreta = mockk<PaymentAttemptLedger> { coEvery { hayDineroEnJuegoDeLaVenta(any()) } returns false }

    // 10:30 en la Ciudad de México (UTC-6).
    private val ahora = Instant.parse("2026-11-06T16:30:00Z")
    private val mexico = ZoneOffset.ofHours(-6)

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { vigia.estado } returns estado
        every { storage.getVenueId() } returns "v1"
        every { storage.getVenueTimezone() } returns "America/Mexico_City"
        VenueTimeZone.invalidateCache()
        coEvery { permisos.hasPermission(any()) } returns true
    }

    @After
    fun tearDown() {
        soltarMain()
        VenueTimeZone.invalidateCache()
    }

    // P2 (parte 2): el cobro con saldo guardado en el aparato. Por defecto no hay ninguno pendiente.
    private val saldo = mockk<CobroConSaldoRepository> {
        every { saldoDe(any()) } returns SaldoGuardado.Ninguno
        every { pendientes() } returns emptyList()
    }
    private val despues = mockk<DespuesDeCobrarFolio>(relaxed = true)
    // Permisos 4d-2: el PIN de un gerente. Por defecto la persona tiene todo y no se pide; si se pide, se cancela (el detalle va en
    // `PorPagarConPinTest`).
    private val autorizacion = mockk<AutorizacionDeGerente> {
        coEvery { paraPermiso(any(), any(), any(), any(), any(), any()) } returns Autorizacion.Cancelada
    }

    private fun vm() = PorPagarViewModel(vigia, folios, permisos, storage, cola, cobroEnCurso, libreta, saldo, despues, autorizacion)

    private fun folio(
        id: String,
        folio: String = "W${id.uppercase()}",
        nombre: String? = "Ana",
        total: String = "134.00",
        falta: String = total,
        venceEn: Instant? = ahora.plusSeconds(22 * 60),
        pagadoEn: Instant? = null,
        estado: String = "PENDING_ACCEPTANCE",
    ) = Folio(
        orderId = id, onlineOrderId = "oo-$id", folio = folio, estado = estado, nombre = nombre, telefono = null,
        nota = "sin azúcar, por favor", creadoEn = ahora.minusSeconds(8 * 60), venceEn = venceEn, pagadoEn = pagadoEn,
        total = BigDecimal(total), falta = BigDecimal(falta), estadoDePago = if (falta == total) "PENDING" else "PARTIAL",
        necesitaImprimir = false,
        productos = listOf(FolioProducto("Latte", 1, null, listOf(FolioModificador("Leche de almendra", 1)))),
    )

    private fun cargado(porPagar: List<Folio> = emptyList(), porEntregar: List<Folio> = emptyList(), sinConexion: Boolean = false) {
        estado.value = EstadoDeFolios(
            showTile = true,
            counts = ConteoDeFolios(porPagar.size, porEntregar.size, enEspera = porEntregar.count { it.esperaSuHora }),
            porPagar = porPagar, porEntregar = porEntregar,
            sinConexion = sinConexion, actualizadoEnMs = 1_000L,
        )
    }

    private fun pagina(porPagar: List<Folio> = emptyList(), porEntregar: List<Folio> = emptyList()) = PaginaDeFolios(
        horaDelServidor = ahora, showTile = true, pollSeconds = 30, conteo = ConteoDeFolios(porPagar.size, porEntregar.size),
        porPagar = porPagar, porEntregar = porEntregar, siguientes = emptyMap(),
    )

    private fun http(codigo: String) = BackendHttpException(statusCode = 409, message = "x", errorCode = codigo)

    // region — «Por entregar»: Listo y Entregado

    @Test
    fun `Por entregar lista los folios pagados y Entregado o Listo los sacan`() = runTest {
        val leo = folio("m2c", folio = "W8M2C", nombre = "Leo", total = "69.00", falta = "0.00", estado = "ACCEPTED")
        val sofi = folio("k9p", folio = "WK9P2", nombre = "Sofía", falta = "0.00", estado = "ACCEPTED")
        cargado(porEntregar = listOf(leo, sofi))
        coEvery { folios.entregado("v1", "m2c") } returns Result.success(Unit)
        coEvery { folios.listo("v1", "k9p") } returns Result.success(Unit)
        val vm = vm()
        assertThat(vm.ui.value.porEntregar.map { it.folio }).containsExactly("W8M2C", "WK9P2").inOrder()

        vm.entregado(leo)
        assertThat(vm.ui.value.porEntregar.map { it.folio }).containsExactly("WK9P2")
        assertThat(vm.ui.value.toast).isEqualTo("W8M2C entregado a Leo")

        vm.listo(sofi)
        assertThat(vm.ui.value.porEntregar).isEmpty()
        coVerify { folios.entregado("v1", "m2c") }
        coVerify { folios.listo("v1", "k9p") }
        verify(atLeast = 2) { vigia.sondearYa() }
    }

    @Test
    fun `sin orders update Listo y Entregado se ven (piden PIN) y Abrir y cobrar no`() = runTest {
        coEvery { permisos.hasPermission("orders:update") } returns false
        val vm = vm()
        assertThat(vm.ui.value.puedeEntregar).isFalse()
        assertThat(muestraListoYEntregado(sinConexion = false)).isTrue()
    }

    @Test
    fun `sin red Listo y Entregado vuelven con la conexion`() {
        assertThat(muestraListoYEntregado(sinConexion = true)).isFalse()
        assertThat(muestraListoYEntregado(sinConexion = false)).isTrue()
        assertThat(TextosPorPagar.ENTREGA_SIN_RED).isEqualTo("«Listo» y «Entregado» vuelven con la conexión")
    }

    @Test
    fun `Por entregar dice a que hora se pago`() {
        val leo = folio("m2c", falta = "0.00", pagadoEn = Instant.parse("2026-11-06T16:05:00Z"))
        val eseDia = Instant.parse("2026-11-06T18:00:00Z")
        assertThat(textoDePago(leo, eseDia, mexico)).isEqualTo("Pagado a las 10:05")
        // hz:24d26862:D3: uno que nadie recogió ayer no parece de hoy.
        assertThat(textoDePago(leo, Instant.parse("2026-11-07T18:00:00Z"), mexico)).isEqualTo("Pagado el 6 nov a las 10:05")
        assertThat(textoDePago(leo.copy(pagadoEn = null), eseDia, mexico)).isNull()
    }

    // endregion

    // region — buscar

    @Test
    fun `buscar filtra por folio sin la W y por nombre sin acentos`() = runTest {
        val ana = folio("a", folio = "W7K3P", nombre = "Ana")
        val sofia = folio("b", folio = "W4R9T", nombre = "Sofía")
        val leo = folio("c", folio = "W8M2C", nombre = "Leo", falta = "0.00")
        cargado(porPagar = listOf(ana, sofia), porEntregar = listOf(leo))
        val vm = vm()

        vm.buscar("7k3")
        assertThat(vm.ui.value.porPagar).containsExactly(ana)
        assertThat(vm.ui.value.porEntregar).isEmpty()

        vm.buscar("sofia")
        assertThat(vm.ui.value.porPagar).containsExactly(sofia)

        vm.buscar("w8m-2")
        assertThat(vm.ui.value.porEntregar).containsExactly(leo)

        // Con menos de 3 caracteres no filtra.
        vm.buscar("W7")
        assertThat(vm.ui.value.porPagar).containsExactly(ana, sofia).inOrder()
    }

    @Test
    fun `sin resultado y lista vacia dicen que hacer`() {
        assertThat(TextosPorPagar.sinResultados("W7K3P")).isEqualTo("No encontramos «W7K3P»")
        assertThat(TextosPorPagar.SIN_RESULTADOS_AYUDA)
            .isEqualTo("Revisa que esté bien escrito. Si ya se pagó, búscalo en «Por entregar».")
        // Rumbo A (Codex r3 #1): la búsqueda puede ser vieja: nunca invita a cobrarlo como venta normal.
        assertThat(TextosPorPagar.SIN_RESULTADOS_AYUDA).doesNotContain("venta normal")
        assertThat(TextosPorPagar.VACIO).isEqualTo("No hay pedidos por pagar")
        assertThat(TextosPorPagar.VACIO_AYUDA).isEqualTo("Cuando alguien pida por el QR, aparece aquí con su folio y su nombre.")
        assertThat(TextosPorPagar.SIN_CONEXION_TITULO).isEqualTo("Pedidos por pagar · Sin conexión:")
        // D661 · W1: sin red no se ven los pagados en línea; cobrarlos en caja haría un segundo cobro al abrirlos después.
        // Codex r2 #3: sin red nunca se invita a cobrar como venta normal (la lista pudo quedarse vieja).
        assertThat(TextosPorPagar.SIN_CONEXION_CUERPO).isEqualTo(
            "los pedidos nuevos no se ven. Si ya pagó en línea, no lo cobres: ábrelo cuando vuelva la conexión.",
        )
    }

    // endregion

    // region — cobrar: relee el folio

    @Test
    fun `cobrar un folio vencido no abre el cobro y dice que ya vencio`() = runTest {
        val ana = folio("a", venceEn = ahora.plusSeconds(60))
        cargado(porPagar = listOf(ana))
        // Al releer, el servidor ya lo venció: no está en ninguna lista y su hora pasó.
        coEvery { folios.listar("v1", false) } returns Result.success(pagina().copy(horaDelServidor = ahora.plusSeconds(120)))
        val vm = vm()

        assertThat(vm.cobrar(ana)).isNull()
        // Codex r4 #1: fuera de las listas pudo entregarse (pagado) justo antes de vencer: nunca «cóbralo como venta normal».
        val aviso = vm.ui.value.aviso!!
        assertThat(aviso.titulo).isEqualTo("Este folio ya no está por pagar")
        assertThat(aviso.cuerpo).doesNotContain("venta normal")
    }

    @Test
    fun `cobrar uno que sigue en la lista pero ya paso su hora tampoco abre el cobro`() = runTest {
        val ana = folio("a", venceEn = ahora.minusSeconds(10))
        cargado(porPagar = listOf(ana))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(ana)))
        val vm = vm()

        assertThat(vm.cobrar(ana)).isNull()
        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("Este pedido ya venció")
    }

    @Test
    fun `cobrar un folio ya pagado no abre el cobro y dice cuando lo cobro otra caja`() = runTest {
        val ana = folio("a")
        cargado(porPagar = listOf(ana))
        val pagado = ana.copy(falta = BigDecimal("0.00"), estado = "ACCEPTED", pagadoEn = Instant.parse("2026-11-06T16:21:00Z"))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porEntregar = listOf(pagado)))
        val vm = vm()

        assertThat(vm.cobrar(ana)).isNull()
        val aviso = vm.ui.value.aviso!!
        assertThat(aviso.titulo).isEqualTo("Este folio ya se pagó")
        assertThat(aviso.cuerpo).isEqualTo("Lo cobró otra caja a las 10:21. Ya está en «Por entregar».")
        assertThat(aviso.boton).isEqualTo("Ver en «Por entregar»")
        assertThat(aviso.irAPorEntregar).isTrue()
    }

    @Test
    fun `cobrar abre con el saldo y no con el total`() = runTest {
        val sofia = folio("b", folio = "W4R9T", nombre = "Sofía", total = "185.00", falta = "85.00")
        cargado(porPagar = listOf(sofia))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(sofia)))
        val vm = vm()

        val apertura = vm.cobrar(sofia)!!
        assertThat(apertura.initialAmount).isEqualTo("85.00")
        assertThat(apertura.orderId).isEqualTo("b")
        assertThat(apertura.orderNumber).isEqualTo("W4R9T")
        // Nexgo no cobra en partes: el folio con abono se cobra por TODO lo que falta, como pago completo.
        assertThat(apertura.splitType).isEqualTo(SplitType.FULLPAYMENT.value)
        assertThat(apertura.folio.orderId).isEqualTo("b")
        assertThat(apertura.folio.orderNumber).isEqualTo("W4R9T")
        assertThat(apertura.folio.nombre).isEqualTo("Sofía")
        assertThat(apertura.folio.renglones.single().extras.single().nombre).isEqualTo("Leche de almendra")
        assertThat(vm.ui.value.aviso).isNull()
    }

    @Test
    fun `R78 con un cobro de ese folio en la cola del aparato no deja cobrar otra vez`() = runTest {
        // La TPV cobró el folio y su registro no ha subido: el SERVIDOR lo sigue viendo «por pagar» y la relectura dejaría
        // cobrarlo OTRA VEZ. Mientras la cola traiga ese cobro, no se abre ninguno.
        val sofia = folio("b", folio = "W4R9T", nombre = "Sofía", total = "185.00", falta = "85.00")
        cargado(porPagar = listOf(sofia))
        coEvery { cola.hayCobroSubiendose("v1", "b") } returns true
        val vm = vm()
        var abrio = false

        val apertura = vm.cobrar(sofia) { abrio = true }

        assertThat(apertura).isNull()
        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.COBRO_SUBIENDOSE)
        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("Hay un cobro de este folio subiéndose")
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Espera a que suba.")
        assertThat(vm.ui.value.ocupados).isEmpty()
        coVerify(exactly = 0) { folios.listar(any(), any()) }
    }

    @Test
    fun `R83 con un cobro de ese folio sin registrar y sin revisar en la terminal no deja cobrarlo otra vez`() = runTest {
        // Un 4xx permanente o los reintentos agotados dejan la fila FAILED: el dinero está en la caja y el SERVIDOR sigue viendo
        // el folio «por pagar». Hasta que una persona la revise, cobrarlo otra vez sería cobrarle dos veces a la clienta.
        val sofia = folio("b", total = "185.00", falta = "85.00")
        cargado(porPagar = listOf(sofia))
        coEvery { cola.hayCobroSinRegistrar("v1", "b") } returns true
        val vm = vm()
        var abrio = false

        assertThat(vm.cobrar(sofia) { abrio = true }).isNull()

        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.COBRO_SIN_REGISTRAR)
        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("Este folio tiene un cobro sin registrar en esta terminal")
        assertThat(vm.ui.value.aviso!!.cuerpo)
            .isEqualTo("Pídele a un gerente que lo revise en «Caja» › «Cerrar caja» antes de volver a cobrarlo.")
        coVerify(exactly = 0) { folios.listar(any(), any()) }
    }

    @Test
    fun `R83 un cobro sin registrar que ya se reviso deja abrir el folio`() = runTest {
        // La consulta sólo cuenta lo NO revisado (`acknowledged = 0`), igual que el cierre de caja: revisado ⇒ false.
        val sofia = folio("b", total = "185.00", falta = "85.00")
        cargado(porPagar = listOf(sofia))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(sofia)))
        val vm = vm()

        assertThat(vm.cobrar(sofia)).isNotNull()
        coVerify(exactly = 1) { cola.hayCobroSinRegistrar("v1", "b") }
    }

    @Test
    fun `R83 con un cobro en curso en esta terminal no abre otro`() = runTest {
        // La tarjeta no tiene fila en la cola mientras registra (sólo el efectivo se guarda antes del POST): la bandera del cobro
        // en curso es lo que la terminal sabe en esos segundos.
        val sofia = folio("b", total = "185.00", falta = "85.00")
        cargado(porPagar = listOf(sofia))
        cobroEnCurso.setCharging(true)
        val vm = vm()
        var abrio = false

        assertThat(vm.cobrar(sofia) { abrio = true }).isNull()

        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.COBRO_EN_CURSO)
        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("Hay un cobro en curso en esta terminal")
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Espera a que termine.")
        coVerify(exactly = 0) { folios.listar(any(), any()) }
    }

    @Test
    fun `R89 con un cobro con tarjeta de ese folio sin registrar en la libreta no deja cobrarlo otra vez`() = runTest {
        // La cajera salió del éxito y el registro falló: no hay fila en la cola y la bandera ya bajó, pero la libreta (PAX y Nexgo)
        // sigue teniendo el cobro aprobado sin registrar hasta que la recuperación lo suba.
        val sofia = folio("b", total = "185.00", falta = "85.00")
        cargado(porPagar = listOf(sofia))
        coEvery { libreta.hayDineroEnJuegoDeLaVenta("b") } returns true
        val vm = vm()
        var abrio = false

        assertThat(vm.cobrar(sofia) { abrio = true }).isNull()

        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.COBRO_CON_TARJETA_SIN_REGISTRAR)
        // R91: honesto; en el aparato no hay camino para que un gerente lo «revise».
        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("La tarjeta de este folio ya se aprobó")
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("La terminal lo está registrando. No lo cobres otra vez.")
        coVerify(exactly = 0) { folios.listar(any(), any()) }
    }

    @Test
    fun `R89 si no se puede leer la libreta tampoco abre el cobro`() = runTest {
        val sofia = folio("b", total = "185.00", falta = "85.00")
        cargado(porPagar = listOf(sofia))
        coEvery { libreta.hayDineroEnJuegoDeLaVenta("b") } throws IllegalStateException("database is locked")
        val vm = vm()

        assertThat(vm.cobrar(sofia)).isNull()

        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("No se pudo revisar el folio")
        coVerify(exactly = 0) { folios.listar(any(), any()) }
    }

    @Test
    fun `R89 sin dinero sin confirmar en ninguna de las tres fuentes el folio abre`() = runTest {
        val sofia = folio("b", total = "185.00", falta = "85.00")
        cargado(porPagar = listOf(sofia))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(sofia)))
        val vm = vm()

        assertThat(vm.cobrar(sofia)).isNotNull()

        coVerify(exactly = 1) { cola.hayCobroSinRegistrar("v1", "b") }
        coVerify(exactly = 1) { cola.hayCobroSubiendose("v1", "b") }
        coVerify(exactly = 1) { libreta.hayDineroEnJuegoDeLaVenta("b") }
    }

    @Test
    fun `si no se puede leer la cola de la terminal no abre el cobro`() = runTest {
        // Falla cerrado: sin saber si ya hay un cobro de este folio en la terminal, no se arriesga uno segundo.
        val sofia = folio("b", total = "185.00", falta = "85.00")
        cargado(porPagar = listOf(sofia))
        coEvery { cola.hayCobroSinRegistrar("v1", "b") } throws IllegalStateException("database is locked")
        val vm = vm()

        assertThat(vm.cobrar(sofia)).isNull()

        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("No se pudo revisar el folio")
        assertThat(vm.ui.value.ocupados).isEmpty()
        coVerify(exactly = 0) { folios.listar(any(), any()) }
    }

    @Test
    fun `R78 en cuanto el cobro sube, el folio ya se puede releer`() = runTest {
        val sofia = folio("b", total = "185.00", falta = "85.00")
        cargado(porPagar = listOf(sofia))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(sofia)))
        val vm = vm()

        assertThat(vm.cobrar(sofia)).isNotNull()
        coVerify(exactly = 1) { cola.hayCobroSubiendose("v1", "b") }
    }

    @Test
    fun `Cobrar sigue ocupado hasta que se abre el cobro (lector listo)`() = runTest {
        val sofia = folio("b", total = "185.00", falta = "85.00")
        cargado(porPagar = listOf(sofia))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(sofia)))
        val vm = vm()
        var ocupadoAlAbrir = false

        val apertura = vm.cobrar(sofia) { ocupadoAlAbrir = "b" in vm.ui.value.ocupados }

        assertThat(apertura!!.initialAmount).isEqualTo("85.00")
        assertThat(ocupadoAlAbrir).isTrue()
        assertThat(vm.ui.value.ocupados).isEmpty()
    }

    @Test
    fun `cada vez que la pantalla vuelve a verse pide la lista otra vez`() = runTest {
        val vm = vm()
        vm.pantallaVisible()
        vm.pantallaVisible()
        verify(exactly = 2) { vigia.sondearYa() }
    }

    @Test
    fun `el cobro de un folio dice de que folio es bajo el monto`() {
        assertThat(TextosPorPagar.folioDelCobro("W7K3P", "Ana")).isEqualTo("Folio W7K3P · Ana")
        assertThat(TextosPorPagar.folioDelCobro("W7K3P", null)).isEqualTo("Folio W7K3P")
    }

    @Test
    fun `si otra caja abono mientras estaba abierto, cobra lo que falta ahora`() = runTest {
        val ana = folio("a", total = "134.00")
        cargado(porPagar = listOf(ana))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(ana.copy(falta = BigDecimal("34.00")))))
        val vm = vm()

        assertThat(vm.cobrar(ana)!!.initialAmount).isEqualTo("34.00")
    }

    @Test
    fun `un folio que ya no esta y no ha vencido no se cobra`() = runTest {
        val ana = folio("a")
        cargado(porPagar = listOf(ana))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina())
        val vm = vm()

        assertThat(vm.cobrar(ana)).isNull()
        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("Este folio ya no está por pagar")
        // Codex r3 #1: pudo entregarse (pagado): nunca «cóbralo como venta normal».
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Venció, se canceló o ya se entregó: revísalo en «Por entregar» antes de volver a cobrar.")
    }

    @Test
    fun `si no se puede releer, no abre el cobro`() = runTest {
        val ana = folio("a")
        cargado(porPagar = listOf(ana))
        coEvery { folios.listar("v1", false) } returns Result.failure(IOException("sin red"))
        val vm = vm()

        assertThat(vm.cobrar(ana)).isNull()
        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("No se pudo revisar el folio")
    }

    @Test
    fun `sin red no deja cobrar folios`() = runTest {
        val ana = folio("a")
        cargado(porPagar = listOf(ana), sinConexion = true)
        val vm = vm()

        assertThat(vm.cobrar(ana)).isNull()
        coVerify(exactly = 0) { folios.listar(any(), any()) }
    }

    // endregion

    // region — Cancelar folio

    @Test
    fun `Cancelar folio solo aparece sin dinero y con red (sin el permiso pide PIN)`() = runTest {
        val ana = folio("a")
        val conAbono = folio("b", total = "185.00", falta = "85.00")
        assertThat(muestraCancelarFolio(ana, sinConexion = false)).isTrue()
        assertThat(muestraCancelarFolio(conAbono, sinConexion = false)).isFalse()
        assertThat(muestraCancelarFolio(ana, sinConexion = true)).isFalse()
    }

    @Test
    fun `Cancelar folio pregunta antes con el folio y el nombre`() {
        assertThat(TextosPorPagar.cancelarTitulo("W7K3P")).isEqualTo("¿Cancelar el folio W7K3P?")
        assertThat(TextosPorPagar.cancelarCuerpo("Ana"))
            .isEqualTo("Ana lo verá cancelado en su celular. Úsalo para un pedido falso o si ya no lo quiere.")
        // Sin «ella» (el mockup lo trae): el folio puede ser de Leo. Igual que ANDROID.
        assertThat(TextosPorPagar.NO).isEqualTo("No")
        assertThat(TextosPorPagar.SI_CANCELAR).isEqualTo("Sí, cancelar")
    }

    @Test
    fun `cancelar quita el folio de la lista y cierra su pantalla`() = runTest {
        val ana = folio("a")
        cargado(porPagar = listOf(ana))
        coEvery { folios.cancelar("v1", "a") } returns Result.success(Unit)
        val vm = vm()
        vm.abrir(ana)

        vm.cancelar(ana)
        assertThat(vm.ui.value.porPagar).isEmpty()
        assertThat(vm.ui.value.seleccionado).isNull()
        verify { vigia.sondearYa() }
    }

    @Test
    fun `cancelar con dinero muestra el texto de ORDER_HAS_PAYMENTS`() = runTest {
        val ana = folio("a")
        cargado(porPagar = listOf(ana))
        coEvery { folios.cancelar("v1", "a") } returns Result.failure(http("ORDER_HAS_PAYMENTS"))
        val vm = vm()
        vm.abrir(ana)

        vm.cancelar(ana)
        val aviso = vm.ui.value.aviso!!
        assertThat(aviso.titulo).isEqualTo("No se puede cancelar")
        assertThat(aviso.cuerpo).isEqualTo("Este folio ya tiene un cobro, o uno en curso en la terminal. Si ya se cobró, primero se reembolsa.")
        // El folio sigue: no se quita ni se cierra su pantalla.
        assertThat(vm.ui.value.porPagar).containsExactly(ana)
        assertThat(vm.ui.value.seleccionado).isEqualTo(ana)
    }

    // endregion

    // region — la pantalla y su tiempo

    @Test
    fun `la pantalla del folio no ofrece imprimir la comanda antes de cobrar`() {
        listOf("PorPagarScreen.kt", "PorPagarViewModel.kt").forEach { archivo ->
            val fuente = File("src/main/java/com/jaac/avoqado_tpv/features/onlineorders/presentation/$archivo").readText()
            // Ningún texto de la pantalla habla de imprimir (el campo `necesitaImprimir` del folio no es un texto).
            assertThat(Regex("\"[^\"\n]*[Ii]mprim[^\"\n]*\"").containsMatchIn(fuente)).isFalse()
            assertThat(fuente.contains("PrinterManager")).isFalse()
            assertThat(fuente.contains("printKitchenTicket")).isFalse()
        }
    }

    @Test
    fun `vence en N min, ambar con 5 o menos, hora fija sin red y vencido sin color`() {
        val en22 = folio("a", venceEn = ahora.plusSeconds(22 * 60))
        assertThat(vencimiento(en22, ahora, sinConexion = false, zona = mexico)).isEqualTo(Vencimiento("Vence en 22 min", pronto = false))
        val en3 = folio("b", venceEn = ahora.plusSeconds(2 * 60 + 5))
        assertThat(vencimiento(en3, ahora, sinConexion = false, zona = mexico)).isEqualTo(Vencimiento("Vence en 3 min", pronto = true))
        assertThat(vencimiento(en22, ahora, sinConexion = true, zona = mexico)).isEqualTo(Vencimiento("Vence a las 10:52", pronto = false))
        val vencido = folio("c", venceEn = ahora.minusSeconds(60))
        assertThat(vencimiento(vencido, ahora, sinConexion = false, zona = mexico)).isEqualTo(Vencimiento("Venció a las 10:29", pronto = false))
        // Con abono no vence solo: no se le pone reloj.
        assertThat(vencimiento(folio("d", total = "185.00", falta = "85.00"), ahora, false, mexico)).isNull()
    }

    @Test
    fun `sin red la lista dice de hace cuanto es`() {
        assertThat(deHace(actualizadoEnMs = 0L, ahoraMs = 2 * 60_000L + 5_000L)).isEqualTo("(de hace 2 min)")
        assertThat(deHace(actualizadoEnMs = 0L, ahoraMs = 20_000L)).isEqualTo("(de hace un momento)")
    }

    @Test
    fun `con abono dice cuanto falta de cuanto y cuanto ya pago`() {
        val sofia = folio("b", total = "185.00", falta = "85.00")
        assertThat(sofia.abono).isEqualTo(BigDecimal("100.00"))
        assertThat(TextosPorPagar.faltaDe("$85.00", "$185.00")).isEqualTo("Falta $85.00 de $185.00")
        assertThat(TextosPorPagar.yaPago("$100.00")).isEqualTo("Ya pagó $100.00")
    }

    // endregion

    // region — «Cargar más»

    @Test
    fun `con 101 por entregar, Cargar mas trae el 101`() = runTest {
        val cien = (1..100).map { folio("e$it", falta = "0.00", estado = "ACCEPTED") }
        estado.value = EstadoDeFolios(
            showTile = true, counts = ConteoDeFolios(0, 101), porEntregar = cien,
            nextCursors = mapOf(SeccionDeFolios.POR_ENTREGAR to "cursor-100"), actualizadoEnMs = 1_000L,
        )
        coEvery { vigia.cargarMas(SeccionDeFolios.POR_ENTREGAR) } coAnswers {
            estado.value = estado.value.copy(porEntregar = cien + folio("e101", falta = "0.00", estado = "ACCEPTED"), nextCursors = emptyMap())
            true
        }
        val vm = vm()
        assertThat(vm.ui.value.porEntregar).hasSize(100)

        vm.cargarMas(SeccionDeFolios.POR_ENTREGAR)
        assertThat(vm.ui.value.porEntregar).hasSize(101)
        assertThat(vm.ui.value.porEntregar.last().orderId).isEqualTo("e101")
    }

    // endregion

    // region — R92 (revisión de P5): I1, M2 y M3

    @Test
    fun `R92 I1 el encabezado es el numero del servidor aunque la lista cargada traiga mas`() = runTest {
        // 52 por pagar, la cajera cargó la página 2 (52 en pantalla) y otra caja cobró uno: el SERVIDOR ya dice 51.
        val cargados = (1..52).map { folio("p$it") }
        estado.value = EstadoDeFolios(
            showTile = true, counts = ConteoDeFolios(51, 0), porPagar = cargados, actualizadoEnMs = 1_000L,
        )
        val vm = vm()
        assertThat(vm.ui.value.numeroPorPagar).isEqualTo(51)

        // Con más páginas por traer tampoco se toma el mayor de los dos.
        estado.value = estado.value.copy(nextCursors = mapOf(SeccionDeFolios.POR_PAGAR to "c2"), actualizadoEnMs = 2_000L)
        assertThat(vm.ui.value.numeroPorPagar).isEqualTo(51)
    }

    @Test
    fun `R92 I1 lo que esta caja saco se resta del numero solo hasta que el servidor lo cuenta`() = runTest {
        val ana = folio("a")
        val beto = folio("b", nombre = "Beto")
        estado.value = EstadoDeFolios(showTile = true, counts = ConteoDeFolios(2, 0), porPagar = listOf(ana, beto), actualizadoEnMs = 1_000L)
        coEvery { folios.cancelar("v1", "b") } returns Result.success(Unit)
        val vm = vm()

        vm.cancelar(beto)
        assertThat(vm.ui.value.numeroPorPagar).isEqualTo(1) // misma lista: el servidor todavía lo cuenta

        // La vuelta siguiente ya lo trae descontado (1), aunque su página todavía no se relea: no se resta dos veces.
        estado.value = estado.value.copy(counts = ConteoDeFolios(1, 0), actualizadoEnMs = 2_000L)
        assertThat(vm.ui.value.numeroPorPagar).isEqualTo(1)
    }

    @Test
    fun `R92 M2 un folio entregado desde la pagina 2 no regresa con sus botones hasta que el servidor lo confirma`() = runTest {
        val leo = folio("m2c", folio = "W8M2C", nombre = "Leo", falta = "0.00", estado = "ACCEPTED")
        val sofi = folio("k9p", folio = "WK9P2", nombre = "Sofía", falta = "0.00", estado = "ACCEPTED")
        estado.value = EstadoDeFolios(showTile = true, counts = ConteoDeFolios(0, 2), porEntregar = listOf(leo, sofi), actualizadoEnMs = 1_000L)
        coEvery { folios.entregado("v1", "k9p") } returns Result.success(Unit)
        coEvery { folios.listo("v1", "m2c") } returns Result.success(Unit)
        val vm = vm()

        vm.entregado(sofi)
        vm.listo(leo)
        assertThat(vm.ui.value.porEntregar).isEmpty()

        // Otra vuelta (hora nueva) con su página todavía sin releer: los dos siguen ahí, viejos. No regresan.
        estado.value = estado.value.copy(counts = ConteoDeFolios(0, 0), actualizadoEnMs = 2_000L)
        assertThat(vm.ui.value.porEntregar).isEmpty()

        // La relectura confirma: Sofía ya no viene y Leo viene «Listo» ⇒ Leo se ve otra vez, con su estado nuevo.
        estado.value = estado.value.copy(porEntregar = listOf(leo.copy(estado = "READY")), actualizadoEnMs = 3_000L)
        assertThat(vm.ui.value.porEntregar.map { it.orderId to it.estado }).containsExactly("m2c" to "READY")
    }

    @Test
    fun `R92 M3 al cerrarse la pantalla el vigia suelta las paginas extra de ESTA lista`() = runTest {
        every { vigia.abrirLista() } returns 7L
        val vm = vm()
        PorPagarViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(vm)
        verify(exactly = 1) { vigia.soltarExtras(7L) }
    }

    // endregion

    // region — R94: lo escondido aquí sale en cuanto el SERVIDOR lo trae distinto (sección o estado)

    @Test
    fun `R94 cancelado aqui que revive por dinero tardio aparece en Por entregar con sus botones y en el numero`() = runTest {
        val ana = folio("a")
        estado.value = EstadoDeFolios(showTile = true, counts = ConteoDeFolios(1, 0), porPagar = listOf(ana), actualizadoEnMs = 1_000L)
        coEvery { folios.cancelar("v1", "a") } returns Result.success(Unit)
        val vm = vm()

        vm.cancelar(ana)
        assertThat(vm.ui.value.porPagar).isEmpty()

        // Llegó dinero de la cola de otro aparato: el SERVIDOR lo revive y lo manda en «Por entregar» como ACCEPTED.
        val revivido = ana.copy(estado = "ACCEPTED", falta = BigDecimal("0.00"), estadoDePago = "PAID")
        estado.value = estado.value.copy(counts = ConteoDeFolios(0, 1), porPagar = emptyList(), porEntregar = listOf(revivido), actualizadoEnMs = 2_000L)

        assertThat(vm.ui.value.porEntregar.map { it.orderId }).containsExactly("a")
        assertThat(vm.ui.value.numeroPorEntregar).isEqualTo(1)
        assertThat(muestraListoYEntregado(vm.ui.value.folios.sinConexion)).isTrue()
    }

    @Test
    fun `R94 una relectura vieja que lo trae igual que cuando se escondio lo deja escondido`() = runTest {
        val ana = folio("a")
        estado.value = EstadoDeFolios(showTile = true, counts = ConteoDeFolios(2, 0), porPagar = listOf(folio("b"), ana), actualizadoEnMs = 1_000L)
        coEvery { folios.cancelar("v1", "a") } returns Result.success(Unit)
        val vm = vm()
        vm.cancelar(ana)

        // Vuelta nueva cuya página extra todavía trae a «a» tal cual (misma sección, mismo estado).
        estado.value = estado.value.copy(counts = ConteoDeFolios(1, 0), actualizadoEnMs = 2_000L)
        assertThat(vm.ui.value.porPagar.map { it.orderId }).containsExactly("b")
        assertThat(vm.ui.value.numeroPorPagar).isEqualTo(1)
    }

    @Test
    fun `R94 cuando el folio sale de todas las listas se olvida lo escondido`() = runTest {
        val ana = folio("a")
        estado.value = EstadoDeFolios(showTile = true, counts = ConteoDeFolios(1, 0), porPagar = listOf(ana), actualizadoEnMs = 1_000L)
        coEvery { folios.cancelar("v1", "a") } returns Result.success(Unit)
        val vm = vm()
        vm.cancelar(ana)

        estado.value = estado.value.copy(counts = ConteoDeFolios(0, 0), porPagar = emptyList(), actualizadoEnMs = 2_000L) // el SERVIDOR lo confirmó
        // Ya no queda nada escondido: si el SERVIDOR lo vuelve a mandar (igual), se ve.
        estado.value = estado.value.copy(counts = ConteoDeFolios(1, 0), porPagar = listOf(ana), actualizadoEnMs = 3_000L)
        assertThat(vm.ui.value.porPagar.map { it.orderId }).containsExactly("a")
    }

    // endregion

    // region — R96: un abono tardío también lo regresa (misma sección y estado, otro saldo)

    @Test
    fun `R96 cancelado aqui que revive con un abono tardio regresa a Por pagar con Cobrar por lo que falta`() = runTest {
        val ana = folio("a", total = "134.00")
        estado.value = EstadoDeFolios(showTile = true, counts = ConteoDeFolios(1, 0), porPagar = listOf(ana), actualizadoEnMs = 1_000L)
        coEvery { folios.cancelar("v1", "a") } returns Result.success(Unit)
        val vm = vm()

        vm.cancelar(ana)
        assertThat(vm.ui.value.porPagar).isEmpty()

        // El efectivo encolado de otro aparato pagó una parte: el SERVIDOR lo revive en «Por pagar», PENDING_ACCEPTANCE, falta menos.
        val conAbono = ana.copy(falta = BigDecimal("50.00"), estadoDePago = "PARTIAL")
        estado.value = estado.value.copy(counts = ConteoDeFolios(1, 0), porPagar = listOf(conAbono), actualizadoEnMs = 2_000L)

        assertThat(vm.ui.value.porPagar.map { it.orderId to it.falta }).containsExactly("a" to BigDecimal("50.00"))
        assertThat(vm.ui.value.numeroPorPagar).isEqualTo(1)
        assertThat(vm.ui.value.folios.sinConexion).isFalse() // con red, la pantalla del folio ofrece «Cobrar»

        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(conAbono)))
        assertThat(vm.cobrar(conAbono)?.initialAmount).isEqualTo("50.00")
    }

    // endregion

    // region — R97: la huella es la de ANTES de la acción

    @Test
    fun `R97 si una vuelta trae el folio READY mientras viaja Listo, al responder se ve con Entregado`() = runTest {
        val leo = folio("m2c", folio = "W8M2C", nombre = "Leo", falta = "0.00", estado = "ACCEPTED")
        estado.value = EstadoDeFolios(showTile = true, counts = ConteoDeFolios(0, 1), porEntregar = listOf(leo), actualizadoEnMs = 1_000L)
        coEvery { folios.listo("v1", "m2c") } coAnswers {
            // El SERVIDOR ya lo procesó y una vuelta de la página 1 llega antes que la respuesta de «Listo».
            estado.value = estado.value.copy(porEntregar = listOf(leo.copy(estado = "READY")), actualizadoEnMs = 2_000L)
            Result.success(Unit)
        }
        val vm = vm()

        vm.listo(leo)

        assertThat(vm.ui.value.porEntregar.map { it.orderId to it.estado }).containsExactly("m2c" to "READY")
        assertThat(muestraListoYEntregado(vm.ui.value.folios.sinConexion)).isTrue()
    }

    // endregion

    // region — P6 (R98): «Por entregar» = pagado y sin entregar = ACCEPTED + READY

    @Test
    fun `P6 un folio READY del servidor lleva la marca Listo y solo ofrece Entregado`() = runTest {
        val leo = folio("m2c", folio = "W8M2C", nombre = "Leo", falta = "0.00", estado = "READY")
        val sofi = folio("k9p", folio = "WK9P2", nombre = "Sofía", falta = "0.00", estado = "ACCEPTED")
        estado.value = EstadoDeFolios(showTile = true, counts = ConteoDeFolios(0, 2), porEntregar = listOf(sofi, leo), actualizadoEnMs = 1_000L)
        val vm = vm()

        assertThat(vm.ui.value.porEntregar.map { it.orderId }).containsExactly("k9p", "m2c").inOrder()
        assertThat(vm.ui.value.numeroPorEntregar).isEqualTo(2) // el número del SERVIDOR ya cuenta los READY
        val ui = vm.ui.value
        // READY: marca «Listo», sólo «Entregado» (sin «Listo» ni «Cancelar»).
        assertThat(estaListo(leo)).isTrue()
        assertThat(muestraBotonListo(leo, ui.folios.sinConexion)).isFalse()
        assertThat(muestraListoYEntregado(ui.folios.sinConexion)).isTrue()
        assertThat(muestraCancelarFolio(leo, ui.folios.sinConexion)).isFalse()
        // ACCEPTED: los dos botones, como hoy.
        assertThat(estaListo(sofi)).isFalse()
        assertThat(muestraBotonListo(sofi, ui.folios.sinConexion)).isTrue()
        // La pantalla usa esas reglas en la tarjeta y en el folio.
        val fuente = File("src/main/java/com/jaac/avoqado_tpv/features/onlineorders/presentation/PorPagarScreen.kt").readText()
        assertThat(fuente).contains("if (muestraBotonListo(folio, sinConexion))")
        assertThat(Regex("if \\(estaListo\\(folio\\)\\) MarcaListo\\(").findAll(fuente).count()).isEqualTo(2)
    }

    @Test
    fun `P6 Listo deja el folio visible como READY en Por entregar`() = runTest {
        val leo = folio("m2c", folio = "W8M2C", nombre = "Leo", falta = "0.00", estado = "ACCEPTED")
        estado.value = EstadoDeFolios(showTile = true, counts = ConteoDeFolios(0, 1), porEntregar = listOf(leo), actualizadoEnMs = 1_000L)
        coEvery { folios.listo("v1", "m2c") } returns Result.success(Unit)
        val vm = vm()

        vm.listo(leo)
        // La vuelta que sigue (el SERVIDOR nuevo) lo trae en «Por entregar» como READY: se ve, sólo con «Entregado».
        estado.value = estado.value.copy(porEntregar = listOf(leo.copy(estado = "READY")), actualizadoEnMs = 2_000L)

        val visto = vm.ui.value.porEntregar.single()
        assertThat(visto.estado).isEqualTo("READY")
        assertThat(muestraBotonListo(visto, false)).isFalse()
        assertThat(vm.ui.value.numeroPorEntregar).isEqualTo(1)
    }

    @Test
    fun `P6 Entregado en un folio READY lo saca de la lista`() = runTest {
        val leo = folio("m2c", folio = "W8M2C", nombre = "Leo", falta = "0.00", estado = "READY")
        estado.value = EstadoDeFolios(showTile = true, counts = ConteoDeFolios(0, 1), porEntregar = listOf(leo), actualizadoEnMs = 1_000L)
        coEvery { folios.entregado("v1", "m2c") } returns Result.success(Unit)
        val vm = vm()

        vm.entregado(leo)
        assertThat(vm.ui.value.porEntregar).isEmpty()
        assertThat(vm.ui.value.numeroPorEntregar).isEqualTo(0)
        assertThat(vm.ui.value.toast).isEqualTo("W8M2C entregado a Leo")

        estado.value = estado.value.copy(counts = ConteoDeFolios(0, 0), porEntregar = emptyList(), actualizadoEnMs = 2_000L)
        assertThat(vm.ui.value.porEntregar).isEmpty()
    }

    // endregion

    // region — P2 (parte 2): saldo o tarjeta de regalo, y la cuenta de la clienta

    @Test
    fun `P2 Saldo o tarjeta de regalo solo con giftCards redeem`() = runTest {
        coEvery { permisos.hasPermission("giftCards:redeem") } returns false
        assertThat(vm().ui.value.puedeUsarSaldo).isFalse()

        coEvery { permisos.hasPermission("giftCards:redeem") } returns true
        assertThat(vm().ui.value.puedeUsarSaldo).isTrue()
    }

    @Test
    fun `P2 sin red el boton de saldo sale en gris con Necesita conexion`() {
        assertThat(botonDeSaldo(puedeUsarSaldo = true, sinConexion = true, pagado = false))
            .isEqualTo(BotonDeSaldo(activo = false, nota = "Necesita conexión"))
        assertThat(botonDeSaldo(puedeUsarSaldo = true, sinConexion = false, pagado = false)).isEqualTo(BotonDeSaldo(activo = true, nota = null))
        assertThat(botonDeSaldo(puedeUsarSaldo = false, sinConexion = false, pagado = false)).isNull()
        assertThat(botonDeSaldo(puedeUsarSaldo = true, sinConexion = false, pagado = true)).isNull()
        assertThat(TextosPorPagar.SALDO_O_TARJETA).isEqualTo("Saldo o tarjeta de regalo")
    }

    @Test
    fun `P2 reabrir con una solicitud pendiente comprueba el cobro con saldo antes de dejar cobrar`() = runTest {
        val ana = folio("a1")
        cargado(porPagar = listOf(ana))
        every { saldo.saldoDe("a1") } returns SaldoGuardado.EnDuda(mockk())
        val respuesta = CompletableDeferred<DesenlaceDeSaldo?>()
        coEvery { saldo.resolver("a1") } coAnswers { respuesta.await() }
        val vm = vm()

        vm.abrir(ana)
        assertThat(vm.ui.value.comprobandoSaldo).containsExactly("a1")
        assertThat(TextosPorPagar.COMPROBANDO_SALDO).isEqualTo("Comprobando el cobro con saldo…")
        var abrio = false
        assertThat(vm.cobrar(ana) { abrio = true }).isNull()
        assertThat(abrio).isFalse()

        respuesta.complete(DesenlaceDeSaldo.Incierto)

        assertThat(vm.ui.value.comprobandoSaldo).isEmpty()
        assertThat(vm.ui.value.saldoSinConfirmar).containsExactly("a1")
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.SALDO_SIN_CONFIRMAR)
        // «Cancelar folio» no se ofrece con un cobro con saldo sin confirmar.
        assertThat(muestraCancelarFolio(ana, sinConexion = false, saldoEnDuda = true)).isFalse()
        coVerify(exactly = 0) { folios.listar(any(), any()) }
    }

    @Test
    fun `P2 con el cobro con saldo en duda, Cobrar vuelve a comprobar y no abre ningun cobro`() = runTest {
        val ana = folio("a1")
        cargado(porPagar = listOf(ana))
        every { saldo.saldoDe("a1") } returns SaldoGuardado.EnDuda(mockk())
        coEvery { saldo.resolver("a1") } returns DesenlaceDeSaldo.Incierto
        val vm = vm()
        var abrio = false

        assertThat(vm.cobrar(ana) { abrio = true }).isNull()

        assertThat(abrio).isFalse()
        coVerify(exactly = 1) { saldo.resolver("a1") }
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.SALDO_SIN_CONFIRMAR)
        coVerify(exactly = 0) { folios.listar(any(), any()) }
    }

    @Test
    fun `P2 si al comprobar el saldo cubrio todo, confirma el folio una vez y lo manda a Por entregar`() = runTest {
        val ana = folio("a1", folio = "W7K3P")
        cargado(porPagar = listOf(ana))
        every { saldo.saldoDe("a1") } returns SaldoGuardado.EnDuda(mockk())
        coEvery { saldo.resolver("a1") } returns DesenlaceDeSaldo.Cobrado(0, 13400, "HB7T", 21600)
        val vm = vm()

        vm.abrir(ana)

        verify(exactly = 1) { despues.alConfirmarse(match { it.orderId == "a1" && it.orderNumber == "W7K3P" }) }
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.pagadoConSaldo("W7K3P"))
        assertThat(vm.ui.value.aviso!!.irAPorEntregar).isTrue()
        verify { vigia.sondearYa() }
    }

    @Test
    fun `P2 si al comprobar quedo saldo por cobrar, dice cuanto falta y no abre el cobro solo`() = runTest {
        val ana = folio("a1")
        cargado(porPagar = listOf(ana))
        every { saldo.saldoDe("a1") } returns SaldoGuardado.EnDuda(mockk())
        coEvery { saldo.resolver("a1") } returns DesenlaceDeSaldo.Cobrado(8400, 5000, "HB7T", 0)
        val vm = vm()
        var abrio = false

        assertThat(vm.cobrar(ana) { abrio = true }).isNull()

        assertThat(abrio).isFalse()
        verify(exactly = 0) { despues.alConfirmarse(any()) }
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.saldoConfirmado("$84.00"))
    }

    @Test
    fun `Codex r1 4 un abono con saldo recuperado al comprobar tambien sale bajo el monto al cobrar lo que falta`() = runTest {
        val ana = folio("a1", folio = "W7K3P", total = "134.00")
        cargado(porPagar = listOf(ana))
        every { saldo.saldoDe("a1") } returns SaldoGuardado.EnDuda(mockk())
        coEvery { saldo.resolver("a1") } returns DesenlaceDeSaldo.Cobrado(8400, 5000, "HB7T", 0)
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(ana.copy(falta = BigDecimal("84.00")))))
        val vm = vm()
        assertThat(vm.cobrar(ana)).isNull()
        every { saldo.saldoDe("a1") } returns SaldoGuardado.Ninguno

        val apertura = vm.cobrar(ana)!!

        assertThat(apertura.initialAmount).isEqualTo("84.00")
        assertThat(apertura.folio.pagadoConSaldo).isEqualTo(BigDecimal("50.00"))
    }

    @Test
    fun `Codex r5 F2 tras morir la app, el cobro de lo que falta dice cuanto ya pago segun el SERVIDOR`() = runTest {
        val ana = folio("a1", folio = "W7K3P", total = "134.00", falta = "84.00")
        cargado(porPagar = listOf(ana))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(ana)))
        // Un ViewModel nuevo: no sabe nada del saldo que se cobró antes de morir.
        val apertura = vm().cobrar(ana)!!

        assertThat(apertura.folio.pagadoConSaldo).isNull()
        assertThat(apertura.folio.yaPago).isEqualTo(BigDecimal("50.00"))
        assertThat(TextosPorPagar.folioDelCobro("W7K3P", "Ana", null, BigDecimal("50.00"))).isEqualTo("Folio W7K3P · Ana · ya pagó $50.00")
        assertThat(TextosPorPagar.folioDelCobro("W7K3P", "Ana", BigDecimal("50.00"), BigDecimal("50.00")))
            .isEqualTo("Folio W7K3P · Ana · ya pagó $50.00 con saldo")
        assertThat(TextosPorPagar.folioDelCobro("W7K3P", "Ana", BigDecimal("50.00"), BigDecimal("80.00")))
            .isEqualTo("Folio W7K3P · Ana · ya pagó $80.00 ($50.00 con saldo)")
    }

    @Test
    fun `P2 2e-3 lo que falta despues del saldo abre el cobro de siempre con lo que falta ahora`() = runTest {
        val ana = folio("a1", folio = "W7K3P", total = "134.00")
        cargado(porPagar = listOf(ana))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(ana.copy(falta = BigDecimal("84.00")))))
        val vm = vm()
        vm.abrir(ana)
        var abierta: AperturaDeCobro? = null

        val apertura = vm.cobrarResto(5000) { abierta = it }!!

        assertThat(abierta).isEqualTo(apertura)
        assertThat(apertura.initialAmount).isEqualTo("84.00")
        assertThat(apertura.splitType).isEqualTo(SplitType.FULLPAYMENT.value)
        assertThat(apertura.folio.pagadoConSaldo).isEqualTo(BigDecimal("50.00"))
        assertThat(TextosPorPagar.folioDelCobro("W7K3P", "Ana", BigDecimal("50.00"))).isEqualTo("Folio W7K3P · Ana · ya pagó $50.00 con saldo")
    }

    @Test
    fun `H2 sin red, un folio con un cobro con saldo sin confirmar no dice cobralo como venta normal y sale marcado`() = runTest {
        val ana = folio("a1")
        cargado(porPagar = listOf(ana), sinConexion = true)
        // La app se reabrió sin red: la solicitud está guardada; nadie la ha comprobado todavía.
        every { saldo.pendientes() } returns listOf(mockk<com.jaac.avoqado_tpv.features.giftcards.data.SolicitudDeSaldo> { every { orderId } returns "a1" })

        val vm = vm()

        assertThat(vm.ui.value.saldoSinConfirmar).containsExactly("a1")
        assertThat(textoDelFolioSinRed(saldoEnDuda = true)).isEqualTo(TextosPorPagar.SALDO_EN_DUDA_SIN_RED)
        assertThat(textoDelFolioSinRed(saldoEnDuda = true)).contains("No cobres este folio otra vez")
        assertThat(textoDelFolioSinRed(saldoEnDuda = false)).isEqualTo(TextosPorPagar.FOLIO_SIN_RED)
    }

    @Test
    fun `H5 Falta arriba del monto cuando la cuenta ya tiene un abono`() {
        val sin = com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio("a1", "W7K3P", "Ana", null, emptyList())
        assertThat(muestraFalta(sin)).isFalse()
        assertThat(muestraFalta(sin.copy(yaPago = BigDecimal("50.00")))).isTrue()
        assertThat(muestraFalta(sin.copy(pagadoConSaldo = BigDecimal("50.00")))).isTrue()
        assertThat(TextosPorPagar.FALTA).isEqualTo("Falta")
    }

    @Test
    fun `P2 la tarjeta del folio dice Con cuenta y sus beneficios cuando vienen`() {
        val conCuenta = folio("a1").copy(cliente = "Ana", beneficios = listOf(BeneficioDeFolio("Premio", BigDecimal("45.00"))), beneficiosTotal = 1)
        assertThat(lineaDeLaCuenta(conCuenta)).isEqualTo("Con cuenta: Ana · Premio −$45.00")
        // Sin los campos (un SERVIDOR viejo o un folio sin cuenta): como hoy, nada.
        assertThat(lineaDeLaCuenta(folio("a2"))).isNull()
        // Nunca recorta en silencio.
        val conMas = conCuenta.copy(beneficiosTotal = 3)
        assertThat(lineaDeLaCuenta(conMas)).isEqualTo("Con cuenta: Ana · Premio −$45.00 · y 2 más")
    }

    // endregion

    // region D12 r3 — el almacén de los cobros con saldo no se deja leer: «no se sabe», nunca «no hay»

    @Test
    fun `D12r3 la lista con el almacen ilegible pone en duda todos los folios con su marca y no ofrece cancelarlos`() = runTest {
        val ana = folio("a1")
        cargado(porPagar = listOf(ana))
        every { saldo.pendientes() } returns null

        val vm = vm()

        assertThat(vm.ui.value.saldoIlegible).isTrue()
        assertThat(vm.ui.value.saldoEnDuda("a1")).isTrue()
        assertThat(marcaDeSaldo(vm.ui.value, "a1")).isEqualTo(TextosPorPagar.SALDO_ILEGIBLE_MARCA)
        assertThat(textoDelFolioSinRed(saldoEnDuda = true, ilegible = true)).isEqualTo(TextosPorPagar.SALDO_ILEGIBLE_SIN_RED)
        assertThat(muestraCancelarFolio(ana, sinConexion = false, saldoEnDuda = vm.ui.value.saldoEnDuda("a1"))).isFalse()
    }

    @Test
    fun `D12r3 abrir y cobrar un folio con el almacen ilegible avisa y no abre ningun cobro`() = runTest {
        val ana = folio("a1")
        cargado(porPagar = listOf(ana))
        every { saldo.saldoDe("a1") } returns SaldoGuardado.Ilegible
        coEvery { saldo.resolver("a1") } returns DesenlaceDeSaldo.Ilegible
        val vm = vm()

        vm.abrir(ana)
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.SALDO_ILEGIBLE)
        assertThat(vm.ui.value.saldoEnDuda("a1")).isTrue()
        vm.cerrarAviso()
        var abrio = false
        assertThat(vm.cobrar(ana) { abrio = true }).isNull()

        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.SALDO_ILEGIBLE)
        coVerify(exactly = 0) { folios.listar(any(), any()) }
    }

    // endregion

    // region D12 r4 — «Cancelar folio» se revisa otra vez justo antes de mandar (Codex r3 #2)

    @Test
    fun `D12r4 cancelar no manda nada si el almacen es ilegible`() = runTest {
        val ana = folio("a1")
        cargado(porPagar = listOf(ana))
        val vm = vm()
        // El diálogo se abrió con el folio libre; al confirmar, el almacén ya no se lee.
        every { saldo.saldoDe("a1") } returns SaldoGuardado.Ilegible

        vm.cancelar(ana)

        coVerify(exactly = 0) { folios.cancelar(any(), any()) }
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.SALDO_NO_CANCELA)
    }

    @Test
    fun `D12r4 cancelar no manda nada con un cobro con saldo en duda`() = runTest {
        val ana = folio("a1")
        cargado(porPagar = listOf(ana))
        val vm = vm()
        every { saldo.saldoDe("a1") } returns SaldoGuardado.EnDuda(mockk())

        vm.cancelar(ana)

        coVerify(exactly = 0) { folios.cancelar(any(), any()) }
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.SALDO_NO_CANCELA)
    }

    @Test
    fun `D12r4 cancelar tampoco manda si la pantalla ya lo tiene en duda`() = runTest {
        val ana = folio("a1")
        cargado(porPagar = listOf(ana))
        every { saldo.pendientes() } returns null
        val vm = vm()
        assertThat(vm.ui.value.saldoEnDuda("a1")).isTrue()

        vm.cancelar(ana)

        coVerify(exactly = 0) { folios.cancelar(any(), any()) }
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.SALDO_NO_CANCELA)
    }

    @Test
    fun `D12r4 sin duda cancelar sigue mandando`() = runTest {
        val ana = folio("a1")
        cargado(porPagar = listOf(ana))
        coEvery { folios.cancelar("v1", "a1") } returns Result.success(Unit)
        val vm = vm()

        vm.cancelar(ana)

        coVerify(exactly = 1) { folios.cancelar("v1", "a1") }
    }

    // endregion

    // region — D661 (Task 12): pagados con tarjeta en línea en «No, entran solos». Abrir = cobrar (lo cobra el SERVIDOR)

    private fun tarjeta(id: String, folio: String = "W${id.uppercase()}", cobrando: Boolean = false) =
        TarjetaPorAbrir(id, folio, "Ana", BigDecimal("250.50"), ahora.minusSeconds(120), cobrando)

    private fun conTarjetas(vararg tarjetas: TarjetaPorAbrir, sinConexion: Boolean = false, actualizadoEnMs: Long = 1_000L) {
        estado.value = EstadoDeFolios(
            showTile = true, tarjetasPorAbrir = tarjetas.toList(), sinConexion = sinConexion, actualizadoEnMs = actualizadoEnMs,
        )
    }

    @Test
    // El nombre del brief lleva «;» después de «aceptar»: la JVM no lo acepta en el nombre de un método («Name contains illegal characters»).
    fun `solo el boton Abrir y cobrar de ese pedido llama aceptar - entrar, filtrar o paginar no`() = runTest {
        val t1 = tarjeta("t1", folio = "W7K3P")
        val t2 = tarjeta("t2", folio = "W4R9T")
        conTarjetas(t1, t2)
        coEvery { folios.aceptar("v1", "t1", true) } returns Result.success(Unit)
        val vm = vm()

        vm.pantallaVisible()
        vm.buscar("ana")
        vm.buscar("")
        vm.cargarMas(SeccionDeFolios.POR_ENTREGAR)
        vm.cargarMas(SeccionDeFolios.POR_PAGAR)
        assertThat(vm.ui.value.tarjetasPorAbrir.map { it.orderId }).containsExactly("t1", "t2").inOrder()
        coVerify(exactly = 0) { folios.aceptar(any(), any(), any()) }

        vm.abrirYCobrar(t1)

        coVerify(exactly = 1) { folios.aceptar("v1", "t1", true) }
        coVerify(exactly = 0) { folios.aceptar("v1", "t2", any()) }
    }

    @Test
    fun `abrir manda abrirPagadoEnLinea true`() = runTest {
        val t1 = tarjeta("t1", folio = "W7K3P")
        conTarjetas(t1)
        coEvery { folios.aceptar(any(), any(), any()) } returns Result.success(Unit)
        val vm = vm()

        vm.abrirYCobrar(t1)

        coVerify(exactly = 1) { folios.aceptar("v1", "t1", abrirPagadoEnLinea = true) }
        // Lo dice, deja de ofrecerlo y el vigía lee ya: el sonido para y la comanda sale de esa lectura (no de esta respuesta).
        assertThat(vm.ui.value.toast).isEqualTo("El pedido W7K3P ya está en «Por entregar».")
        assertThat(vm.ui.value.tarjetasPorAbrir).isEmpty()
        verify(atLeast = 1) { vigia.sondearYa() }
    }

    @Test
    fun `si otra caja ya lo abrio muestra que ya esta en Por entregar`() = runTest {
        val t1 = tarjeta("t1", folio = "W7K3P")
        conTarjetas(t1)
        val yaCambio = "El pedido ya cambió de estado (otro aparato, el cliente, la caja o el tiempo). Actualiza la bandeja."
        coEvery { folios.aceptar("v1", "t1", true) } returns Result.failure(PedidoYaCambio("ACCEPTED", null, yaCambio))
        val vm = vm()

        vm.abrirYCobrar(t1)

        val aviso = vm.ui.value.aviso!!
        assertThat(aviso.cuerpo).isEqualTo("El pedido W7K3P ya está en «Por entregar».")
        assertThat(aviso.boton).isEqualTo("Ver en «Por entregar»")
        assertThat(aviso.irAPorEntregar).isTrue()
        verify(atLeast = 1) { vigia.sondearYa() }

        // «Listo» también está en «Por entregar»; ya cerrado no hay nada que abrir; liberado o vencido ya no está.
        vm.cerrarAviso()
        coEvery { folios.aceptar("v1", "t1", true) } returns Result.failure(PedidoYaCambio("READY", null, yaCambio))
        vm.abrirYCobrar(t1)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("El pedido W7K3P ya está en «Por entregar».")
        vm.cerrarAviso()
        coEvery { folios.aceptar("v1", "t1", true) } returns Result.failure(PedidoYaCambio("COMPLETED", null, yaCambio))
        vm.abrirYCobrar(t1)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("El pedido W7K3P ya está cerrado: no hay nada que abrir.")
        vm.cerrarAviso()
        coEvery { folios.aceptar("v1", "t1", true) } returns Result.failure(PedidoYaCambio("EXPIRED", null, yaCambio))
        vm.abrirYCobrar(t1)
        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("Ese pedido ya no está disponible")
    }

    @Test
    fun `abrir sin red no manda nada y el boton dice que necesita conexion`() = runTest {
        val t1 = tarjeta("t1", folio = "W7K3P")
        conTarjetas(t1, sinConexion = true)
        val vm = vm()

        assertThat(botonDeAbrir(t1, vm.ui.value)).isEqualTo(BotonDeAbrir(false, "Abrir y cobrar necesita conexión"))
        vm.abrirYCobrar(t1)
        coVerify(exactly = 0) { folios.aceptar(any(), any(), any()) }

        // Con red, pero la petición se pierde: no se encola ni se reintenta; se dice que no se pudo confirmar.
        conTarjetas(t1)
        assertThat(botonDeAbrir(t1, vm.ui.value)).isEqualTo(BotonDeAbrir(true, "Abrir y cobrar"))
        coEvery { folios.aceptar("v1", "t1", true) } returns Result.failure(IOException("sin red"))
        vm.abrirYCobrar(t1)
        assertThat(vm.ui.value.aviso!!.cuerpo)
            .isEqualTo("Sin conexión: no se pudo confirmar. Al volver la conexión la lista dice dónde quedó; nunca se cobra dos veces.")
        coVerify(exactly = 1) { folios.aceptar("v1", "t1", true) }
    }

    @Test
    fun `sin orders update no hay boton de abrir y se dice a quien pedirselo`() = runTest {
        coEvery { permisos.hasPermission("orders:update") } returns false
        val t1 = tarjeta("t1")
        conTarjetas(t1)
        val vm = vm()

        assertThat(botonDeAbrir(t1, vm.ui.value)).isNull()
        assertThat(TextosPorPagar.PAGADOS_EN_LINEA_SIN_PERMISO).isEqualTo("Pide a quien pueda atender pedidos que lo abra.")
        vm.abrirYCobrar(t1)
        coVerify(exactly = 0) { folios.aceptar(any(), any(), any()) }
    }

    @Test
    fun `otra caja lo esta cobrando - no se ofrece abrirlo`() = runTest {
        val t1 = tarjeta("t1", cobrando = true)
        conTarjetas(t1)
        val vm = vm()

        assertThat(botonDeAbrir(t1, vm.ui.value)).isEqualTo(BotonDeAbrir(false, "Cobrándose en otra caja…"))
        vm.abrirYCobrar(t1)
        coVerify(exactly = 0) { folios.aceptar(any(), any(), any()) }
    }

    @Test
    fun `tras Confirmando y una relectura fallida el pedido sigue esperando hasta una lectura buena`() = runTest {
        val t1 = tarjeta("t1")
        conTarjetas(t1, actualizadoEnMs = 1_000L)
        coEvery { folios.aceptar("v1", "t1", true) } returns Result.failure(
            BackendHttpException(409, "Confirmando el pago con el banco. Espera unos segundos.", errorCode = "ONLINE_ORDER_CONFIRMING_PAYMENT"),
        )
        val vm = vm()

        vm.abrirYCobrar(t1)
        assertThat(vm.ui.value.cobrandoEnOtraCaja).containsExactly("t1")
        assertThat(botonDeAbrir(t1, vm.ui.value)).isEqualTo(BotonDeAbrir(false, "Cobrándose en otra caja…"))

        // La relectura falla (sin red o 5xx): la lista vieja todavía lo trae sin «cobrando», y el botón NO regresa.
        estado.value = estado.value.copy(sinConexion = true)
        assertThat(vm.ui.value.cobrandoEnOtraCaja).containsExactly("t1")
        vm.abrirYCobrar(t1)
        coVerify(exactly = 1) { folios.aceptar(any(), any(), any()) }

        // Una lectura buena posterior dice dónde quedó: se suelta.
        estado.value = estado.value.copy(sinConexion = false, actualizadoEnMs = 2_000L)
        assertThat(vm.ui.value.cobrandoEnOtraCaja).isEmpty()
    }

    @Test
    fun `Ruling 45 la pantalla nunca manda la cabecera de aviso de tarjetas al releer`() = runTest {
        val sofia = folio("b", folio = "W4R9T", nombre = "Sofía", total = "185.00", falta = "85.00")
        cargado(porPagar = listOf(sofia))
        coEvery { folios.listar("v1", false, false) } returns Result.success(pagina(porPagar = listOf(sofia)))
        val vm = vm()

        assertThat(vm.cobrar(sofia)).isNotNull()

        coVerify(exactly = 1) { folios.listar("v1", false, false) }
        coVerify(exactly = 0) { folios.listar(any(), any(), true) }
    }

    @Test
    fun `Ruling 36 un pedido devolviendose dice Devolviendo y no ofrece Entregado`() {
        val f = folio("m2c", falta = "0.00", estado = "ACCEPTED").copy(marca = MarcaDeCierre.DEVOLVIENDO)
        assertThat(f.marca!!.texto).isEqualTo("Reembolsando…")
        assertThat(sePuedeEntregar(f)).isFalse()
        assertThat(marcaDeCierre(noLoRecogio = false, devolviendo = true, devuelto = false)).isEqualTo(MarcaDeCierre.DEVOLVIENDO)
    }

    @Test
    fun `Ruling 36 un pedido devuelto dice Devuelto por encima de Devolviendo y de No lo recogio`() {
        assertThat(marcaDeCierre(noLoRecogio = true, devolviendo = true, devuelto = true)).isEqualTo(MarcaDeCierre.DEVUELTO)
        assertThat(marcaDeCierre(noLoRecogio = false, devolviendo = true, devuelto = true)).isEqualTo(MarcaDeCierre.DEVUELTO)
        assertThat(marcaDeCierre(noLoRecogio = true, devolviendo = true, devuelto = false)).isEqualTo(MarcaDeCierre.DEVOLVIENDO)
        assertThat(MarcaDeCierre.DEVUELTO.texto).isEqualTo("Reembolsado")
        assertThat(sePuedeEntregar(folio("x", falta = "0.00").copy(marca = MarcaDeCierre.DEVUELTO))).isFalse()
    }

    @Test
    fun `Ruling 36 un pedido cerrado al terminar el dia dice No lo recogio`() {
        assertThat(marcaDeCierre(noLoRecogio = true, devolviendo = false, devuelto = false)).isEqualTo(MarcaDeCierre.NO_LO_RECOGIO)
        assertThat(MarcaDeCierre.NO_LO_RECOGIO.texto).isEqualTo("No lo recogió")
        assertThat(sePuedeEntregar(folio("x", falta = "0.00").copy(marca = MarcaDeCierre.NO_LO_RECOGIO))).isFalse()
    }

    @Test
    fun `Ruling 36 sin marcas nada cambia`() {
        assertThat(marcaDeCierre(noLoRecogio = false, devolviendo = false, devuelto = false)).isNull()
        assertThat(sePuedeEntregar(folio("x", falta = "0.00", estado = "ACCEPTED"))).isTrue()
    }

    @Test
    fun `Ruling 36 Entregado rechazado porque se cerro o se devuelve no es Hecho - dice lo del servidor y relee`() = runTest {
        val leo = folio("m2c", folio = "W8M2C", nombre = "Leo", falta = "0.00", estado = "ACCEPTED")
        cargado(porEntregar = listOf(leo))
        val texto = "Este pedido se cerró como «No lo recogió» al terminar el día: no se marca entregado. No se aplicó nada."
        coEvery { folios.entregado("v1", "m2c") } returns Result.failure(PedidoYaCambio("COMPLETED", MarcaDeCierre.NO_LO_RECOGIO, texto))
        val vm = vm()

        vm.entregado(leo)

        assertThat(vm.ui.value.toast).isNull()
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(texto)
        assertThat(vm.ui.value.porEntregar.map { it.orderId }).containsExactly("m2c") // no se esconde: lo dice la relectura
        verify(atLeast = 1) { vigia.sondearYa() }
    }

    @Test
    fun `Ruling 36 un 409 COMPLETED sin marcas sigue como hoy`() = runTest {
        val leo = folio("m2c", folio = "W8M2C", nombre = "Leo", falta = "0.00", estado = "ACCEPTED")
        cargado(porEntregar = listOf(leo))
        coEvery { folios.entregado("v1", "m2c") } returns Result.failure(
            PedidoYaCambio("COMPLETED", null, "El pedido ya cambió de estado (otro aparato, el cliente, la caja o el tiempo). Actualiza la bandeja."),
        )
        val vm = vm()

        vm.entregado(leo)

        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.YA_CAMBIO)
    }

    @Test
    fun `mientras esta caja lo abre dice Abriendo aunque la lista ya lo traiga cobrandose`() {
        val t1 = tarjeta("t1", cobrando = true)
        val abriendo = PorPagarUi(puedeEntregar = true, ocupados = setOf("t1"))
        assertThat(botonDeAbrir(t1, abriendo)).isEqualTo(BotonDeAbrir(false, "Abriendo…"))
        assertThat(botonDeAbrir(tarjeta("t1"), abriendo.copy(cobrandoEnOtraCaja = setOf("t1")))).isEqualTo(BotonDeAbrir(false, "Abriendo…"))
        // Sin su toque en curso, es otra caja.
        assertThat(botonDeAbrir(t1, abriendo.copy(ocupados = emptySet()))).isEqualTo(BotonDeAbrir(false, "Cobrándose en otra caja…"))
    }

    @Test
    fun `Ruling 69 el vigia sabe que esta caja lo abrio ANTES de mandarlo - tambien si la respuesta se pierde, es un 5xx o se confirma`() =
        runTest {
            val desenlaces = listOf<Result<Unit>>(
                Result.success(Unit),
                Result.failure(IOException("sin red")),
                Result.failure(BackendHttpException(503, "Servicio no disponible")),
                Result.failure(
                    BackendHttpException(409, "Confirmando el pago con el banco.", errorCode = "ONLINE_ORDER_CONFIRMING_PAYMENT"),
                ),
            )
            for (desenlace in desenlaces) {
                clearMocks(vigia, folios, answers = false)
                val t1 = tarjeta("t1", folio = "T-0042")
                conTarjetas(t1)
                coEvery { folios.aceptar("v1", "t1", true) } returns desenlace
                val vm = vm()

                vm.abrirYCobrar(t1)

                // Antes de mandarlo: el aviso sólo sale si después el SERVIDOR lista su comanda (un pedido que no se abrió, nunca).
                coVerifyOrder {
                    vigia.abiertoAqui("t1", "T-0042")
                    folios.aceptar("v1", "t1", true)
                }
            }
        }

    @Test
    fun `Ruling 69 sin permiso no se manda ni se anota`() = runTest {
        val t1 = tarjeta("t1", folio = "T-0042")
        conTarjetas(t1)
        coEvery { permisos.hasPermission("orders:update") } returns false
        vm().abrirYCobrar(t1)

        verify(exactly = 0) { vigia.abiertoAqui(any(), any()) }
    }

    @Test
    fun `Ruling 70 el pedido abierto que ya no viene en la lista se relee y mientras no ofrece Listo ni Entregado`() = runTest {
        val leo = folio("m2c", folio = "W8M2C", nombre = "Leo", falta = "0.00", estado = "ACCEPTED")
        cargado(porEntregar = listOf(leo))
        val relectura = CompletableDeferred<Result<Folio>>()
        coEvery { folios.leerPedido("v1", "m2c") } coAnswers { relectura.await() }
        val vm = vm()
        vm.abrir(leo)
        assertThat(vm.ui.value.seleccionadoActualizando).isFalse()

        // Lo devolvieron desde el panel: la lista buena siguiente ya no lo trae. En esa MISMA pasada se apagan «Listo» y «Entregado».
        estado.value = estado.value.copy(porEntregar = emptyList(), counts = ConteoDeFolios(0, 0), actualizadoEnMs = 2_000L)
        assertThat(vm.ui.value.seleccionado?.orderId).isEqualTo("m2c")
        assertThat(vm.ui.value.seleccionadoActualizando).isTrue()
        coVerify(exactly = 1) { folios.leerPedido("v1", "m2c") }

        // La relectura contesta: se ve su marca y no se ofrece entregarlo.
        relectura.complete(Result.success(leo.copy(estado = "COMPLETED", marca = MarcaDeCierre.DEVUELTO)))
        assertThat(vm.ui.value.seleccionadoActualizando).isFalse()
        assertThat(vm.ui.value.seleccionado?.marca).isEqualTo(MarcaDeCierre.DEVUELTO)
        assertThat(sePuedeEntregar(vm.ui.value.seleccionado!!)).isFalse()
    }

    @Test
    fun `Ruling 70 sin red no se relee ni se apaga nada`() = runTest {
        val leo = folio("m2c", folio = "W8M2C", nombre = "Leo", falta = "0.00", estado = "ACCEPTED")
        cargado(porEntregar = listOf(leo))
        val vm = vm()
        vm.abrir(leo)

        estado.value = estado.value.copy(porEntregar = emptyList(), sinConexion = true)

        assertThat(vm.ui.value.seleccionadoActualizando).isFalse()
        coVerify(exactly = 0) { folios.leerPedido(any(), any()) }
    }

    @Test
    fun `Ruling 71 ORDER_CLOSED_NOT_DELIVERED no es Hecho aunque no traiga marca - dice lo del servidor, deja la fila y relee`() = runTest {
        val leo = folio("m2c", folio = "W8M2C", nombre = "Leo", falta = "0.00", estado = "ACCEPTED")
        cargado(porEntregar = listOf(leo))
        val texto = "Este pedido se devolvió: no se marca entregado. No se aplicó nada."
        coEvery { folios.entregado("v1", "m2c") } returns Result.failure(PedidoYaCambio("COMPLETED", null, texto, cerradoSinEntregar = true))
        val vm = vm()

        vm.entregado(leo)

        assertThat(vm.ui.value.toast).isNull()
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(texto)
        assertThat(vm.ui.value.porEntregar.map { it.orderId }).containsExactly("m2c")
        verify(atLeast = 1) { vigia.sondearYa() }
    }

    // endregion

    // region — «Se prepara al llegar» (pedir sin caja prendida): «Ya llegó», cambio de total, «Revisar», cancelar y búsqueda

    private fun guardado(id: String = "g1", folio: String = "W4K7", nombre: String? = null) = Guardado(
        guardadoId = id, folio = folio, nombre = nombre, total = BigDecimal("84.00"),
        productos = listOf(FolioProducto("Latte", 1, null, emptyList())), valeHasta = null, abrimos = null, creadoEn = null, desenlace = null,
    )

    /** La lista de ahora con [guardados] en «Se prepara al llegar» (y lo de [porPagar]). */
    private fun conGuardados(vararg guardados: Guardado, porPagar: List<Folio> = emptyList(), sinConexion: Boolean = false) {
        estado.value = EstadoDeFolios(
            counts = ConteoDeFolios(porPagar.size, 0, alLlegar = guardados.size), porPagar = porPagar, alLlegar = guardados.toList(),
            sinConexion = sinConexion, actualizadoEnMs = 1_000L,
        )
    }

    /** La cuenta que nació del guardado (W4K7, sin nombre). */
    private fun cuenta(falta: String = "84.00") = folio("o1", folio = "W4K7", nombre = null, total = "84.00", falta = falta)

    private fun paginaAlLlegar(guardados: List<Guardado>, siguiente: String? = null, coincidencias: Int? = null) = PaginaDeFolios(
        horaDelServidor = ahora, showTile = false, pollSeconds = 600,
        conteo = ConteoDeFolios(alLlegar = guardados.size, alLlegarCoincidencias = coincidencias),
        porPagar = emptyList(), porEntregar = emptyList(), siguientes = emptyMap(), alLlegar = guardados, siguienteAlLlegar = siguiente,
    )

    private val cobrar = ResultadoYaLlego.Cobrar("o1", "W4K7")

    /** Rumbo A (founder, 5-dic): el aviso de toda salida de «Ya llegó» que no sabe cómo quedó. Igual en ANDROID. */
    private val sinConfirmar = "No se pudo confirmar si ya llegó: vuelve a tocar «Ya llegó» o búscalo en «Por pagar»"

    @Test
    fun yaLlegoOkAbreElCobroDelFolio() = runTest {
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta())))
        val vm = vm()
        var abierta: AperturaDeCobro? = null

        val apertura = vm.yaLlego(g) { abierta = it; true }

        assertThat(apertura!!.orderId).isEqualTo("o1")
        assertThat(apertura.orderNumber).isEqualTo("W4K7")
        assertThat(apertura.initialAmount).isEqualTo("84.00")
        assertThat(abierta).isEqualTo(apertura)
        // El folio mínimo de la cuenta: la relectura de «Cobrar» de hoy lo busca, nunca se lee el pedido aparte.
        coVerify(exactly = 0) { folios.leerPedido(any(), any()) }
        assertThat(vm.ui.value.ocupados).isEmpty()
        assertThat(vm.ui.value.aviso).isNull()
    }

    @Test
    fun yaLlegoDeOtraCajaAbreElMismoFolio() = runTest {
        // Otra caja ya tocó «Ya llegó» (y le abonó): el SERVIDOR contesta la MISMA cuenta y se cobra lo que falta AHORA.
        val g = guardado()
        conGuardados(g, porPagar = listOf(cuenta(falta = "50.00")))
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta(falta = "50.00"))))
        val vm = vm()

        val apertura = vm.yaLlego(g)!!

        assertThat(apertura.orderId).isEqualTo("o1")
        assertThat(apertura.initialAmount).isEqualTo("50.00")
        assertThat(apertura.folio.yaPago).isEqualTo(BigDecimal("34.00"))
    }

    @Test
    fun dobleToqueUnaSolaPeticion() = runTest {
        val g = guardado()
        conGuardados(g)
        val respuesta = CompletableDeferred<ResultadoYaLlego>()
        coEvery { folios.yaLlego("v1", "g1", null, null) } coAnswers { respuesta.await() }
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta())))
        val vm = vm()

        val primero = launch(dispatcher) { vm.yaLlego(g) }
        assertThat(vm.ui.value.ocupados).contains(LLAVE_YA_LLEGO)
        assertThat(textoDeYaLlego(g, vm.ui.value)).isEqualTo("Abriendo…")
        assertThat(vm.yaLlego(g)).isNull()
        coVerify(exactly = 1) { folios.yaLlego(any(), any(), any(), any()) }

        respuesta.complete(cobrar)
        primero.join()
        assertThat(vm.ui.value.ocupados).isEmpty()
        assertThat(textoDeYaLlego(g, vm.ui.value)).isEqualTo("Ya llegó")
    }

    @Test
    fun abriendoDuraHastaAbrirElCobro() = runTest {
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        val relectura = CompletableDeferred<Result<PaginaDeFolios>>()
        coEvery { folios.listar("v1", false) } coAnswers { relectura.await() }
        val vm = vm()

        val primero = launch(dispatcher) { vm.yaLlego(g) }
        // El POST ya contestó, pero la relectura sigue: el botón sigue en «Abriendo…» y otro toque no manda nada.
        assertThat(vm.ui.value.ocupados).contains(LLAVE_YA_LLEGO)
        assertThat(vm.yaLlego(g)).isNull()
        coVerify(exactly = 1) { folios.yaLlego(any(), any(), any(), any()) }

        relectura.complete(Result.success(pagina(porPagar = listOf(cuenta()))))
        primero.join()
        assertThat(vm.ui.value.ocupados).isEmpty()
    }

    @Test
    fun llaveTomadaMientrasElLectorSePrepara() = runTest {
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta())))
        val vm = vm()
        val lectorListo = CompletableDeferred<Unit>()

        // `abrir` = navegar al cobro y esperar el lector («Preparando sistema de pagos»).
        val primero = launch(dispatcher) { vm.yaLlego(g) { lectorListo.await(); true } }
        assertThat(vm.ui.value.ocupados).containsAtLeast(LLAVE_YA_LLEGO, "o1")
        assertThat(vm.yaLlego(g)).isNull()
        coVerify(exactly = 1) { folios.yaLlego(any(), any(), any(), any()) }

        lectorListo.complete(Unit)
        primero.join()
        assertThat(vm.ui.value.ocupados).isEmpty()
    }

    @Test
    fun topeSoloEnLaRelectura() = runTest {
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        coEvery { folios.listar("v1", false) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        val vm = vm()
        var abrio = false

        val inicio = currentTime
        assertThat(vm.yaLlego(g) { abrio = true; true }).isNull()

        assertThat(currentTime - inicio).isEqualTo(TOPE_RELECTURA_MS)
        assertThat(abrio).isFalse()
        // Rumbo A: la relectura que no contestó a tiempo da el aviso de sin confirmar, con «Entendido» (sin «Revisar»).
        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("Folio W4K7")
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(sinConfirmar)
        assertThat(vm.ui.value.aviso!!.boton).isEqualTo("Entendido")
        assertThat(vm.ui.value.ocupados).isEmpty()

        // Con un cobro con saldo de esa cuenta guardado en el aparato, su comprobación corre como hoy, FUERA del tope, y su aviso manda.
        vm.cerrarAviso()
        every { saldo.saldoDe("o1") } returns SaldoGuardado.EnDuda(mockk())
        coEvery { saldo.resolver("o1") } coAnswers { kotlinx.coroutines.delay(TOPE_RELECTURA_MS * 2); DesenlaceDeSaldo.Incierto }
        assertThat(vm.yaLlego(g) { abrio = true; true }).isNull()
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.SALDO_SIN_CONFIRMAR)
        assertThat(abrio).isFalse()
        coVerify(exactly = 1) { folios.listar(any(), any()) }
    }

    @Test
    fun folioEnLaPaginaDosAbreElCobro() = runTest {
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        coEvery { folios.listar("v1", false) } returns
            Result.success(pagina(porPagar = listOf(folio("x"))).copy(siguientes = mapOf(SeccionDeFolios.POR_PAGAR to "c2")))
        coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c2") } returns Result.success(pagina(porPagar = listOf(cuenta())))
        val vm = vm()

        assertThat(vm.yaLlego(g)!!.orderId).isEqualTo("o1")
    }

    @Test
    fun sinConexionNoLlamaYaLlego() = runTest {
        val g = guardado()
        conGuardados(g, sinConexion = true)
        val vm = vm()

        assertThat(vm.yaLlego(g)).isNull()
        assertThat(textoDeYaLlego(g, vm.ui.value)).isEqualTo("Necesita conexión")
        coVerify(exactly = 0) { folios.yaLlego(any(), any(), any(), any()) }
    }

    @Test
    fun sinPermisoYaLlegoPidePinYCanceladoNoManda() = runTest {
        // Permisos 4d-2: el botón se ve; sin `payments:create` el toque pide el PIN de un gerente, y si lo cancelan no sale nada.
        coEvery { permisos.hasPermission("payments:create") } returns false
        val g = guardado()
        conGuardados(g)
        val vm = vm()

        assertThat(vm.yaLlego(g)).isNull()
        coVerify(exactly = 1) { autorizacion.paraPermiso("v1", "payments:create", "payments:create", any(), any(), false) }
        coVerify(exactly = 0) { folios.yaLlego(any(), any(), any(), any(), any()) }
        assertThat(vm.ui.value.ocupados).isEmpty()
    }

    @Test
    fun sinPermisoDelServidorPideElPinEnElSiguienteToque() = runTest {
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns ResultadoYaLlego.SinPermiso(conPin = true)
        val vm = vm()

        assertThat(vm.yaLlego(g)).isNull()
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Tu puesto ya no puede recibir pedidos en línea: toca «Ya llegó» otra vez y un gerente pone su PIN")

        // Permisos 4d-2: el botón sigue; el siguiente toque pide el PIN aunque el aparato diga que sí puede (forzar).
        assertThat(vm.yaLlego(g)).isNull()
        coVerify(exactly = 1) { autorizacion.paraPermiso("v1", "orders:update", "orders:update", any(), any(), true) }
        coVerify(exactly = 1) { folios.yaLlego(any(), any(), any(), any(), any()) }
        // Al volver a verse la pantalla se intenta otra vez sin PIN (el rol pudo cambiar de nuevo).
        vm.pantallaVisible()
        assertThat(vm.yaLlego(g)).isNull()
        coVerify(exactly = 2) { folios.yaLlego("v1", "g1", null, null, null) }
    }

    @Test
    fun cambioDeTotalPideConfirmarYReenvia() = runTest {
        val g = guardado()
        conGuardados(g)
        val cambio = ResultadoYaLlego.CambioDeTotal(antes = "84.00", ahora = "90.00", quitar = listOf("PUNTOS"), fichaInactiva = false)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cambio
        coEvery { folios.yaLlego("v1", "g1", "90.00", listOf("PUNTOS")) } returns cobrar
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta(falta = "90.00"))))
        val vm = vm()
        var abrio = false

        assertThat(vm.yaLlego(g) { abrio = true; true }).isNull()
        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.cambioDeTotal).isEqualTo(CambioPendiente(g, cambio))
        assertThat(textoDeCambioDeTotal(cambio))
            .isEqualTo("Cambió desde la noche: ahora \$90.00 (era \$84.00; sus puntos ya se usaron en otra compra). ¿Cobrar \$90.00?")

        val apertura = vm.cobrarConElTotalNuevo(vm.ui.value.cambioDeTotal!!) { abrio = true; true }

        assertThat(apertura!!.initialAmount).isEqualTo("90.00")
        assertThat(abrio).isTrue()
        assertThat(vm.ui.value.cambioDeTotal).isNull()
        coVerify(exactly = 1) { folios.yaLlego("v1", "g1", "90.00", listOf("PUNTOS")) }

        // Los demás textos del diálogo.
        assertThat(textoDeCambioDeTotal(cambio.copy(quitar = listOf("PREMIO", "CUPON"))))
            .isEqualTo("Cambió desde la noche: ahora \$90.00 (era \$84.00; su premio ya se usó y su cupón ya no aplica). ¿Cobrar \$90.00?")
        assertThat(textoDeCambioDeTotal(cambio.copy(quitar = emptyList())))
            .isEqualTo("Cambió desde la noche: ahora \$90.00 (era \$84.00; cambió un precio). ¿Cobrar \$90.00?")
        assertThat(textoDeCambioDeTotal(cambio.copy(fichaInactiva = true)))
            .isEqualTo("Su cuenta de cliente ya no está activa: ahora \$90.00 sin sus puntos. ¿Cobrar \$90.00?")
        assertThat(TextosPorPagar.cobrar(pesosDelServidor("90.00"))).isEqualTo("Cobrar \$90.00")
        assertThat(TextosPorPagar.NO_COBRAR).isEqualTo("No cobrar")
    }

    @Test
    fun permisoQuitadoConElCambioDeTotalAbiertoPideElPin() = runTest {
        // Permisos 4d-2 (antes: se cerraba): el diálogo «Cobrar $90.00» abierto y le quitan el permiso: se pide el PIN atado a ESE total.
        val g = guardado()
        conGuardados(g)
        var puedeCobrar = true
        coEvery { permisos.hasPermission("payments:create") } answers { puedeCobrar }
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns
            ResultadoYaLlego.CambioDeTotal(antes = "84.00", ahora = "90.00", quitar = listOf("PUNTOS"), fichaInactiva = false)
        val vm = vm()
        vm.yaLlego(g)
        val dialogo = vm.ui.value.cambioDeTotal!!

        puedeCobrar = false
        vm.pantallaVisible()
        var abrio = false

        assertThat(vm.cobrarConElTotalNuevo(dialogo) { abrio = true; true }).isNull()
        coVerify(exactly = 1) {
            autorizacion.paraPermiso(
                "v1", "payments:create", "payments:create", "Ya llegó el pedido W4K7 · hasta \$90.00 · sin puntos",
                "pedido-guardado:ya-llego:g1:t9000:qPUNTOS", false,
            )
        }
        // Lo cancelaron: el diálogo sigue para volver a intentarlo o «No cobrar».
        assertThat(vm.ui.value.cambioDeTotal).isEqualTo(dialogo)
        assertThat(abrio).isFalse()
        coVerify(exactly = 0) { folios.yaLlego("v1", "g1", "90.00", any(), any()) }
    }

    @Test
    fun cambioDeTotalSinRedApagaCobrar() = runTest {
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns
            ResultadoYaLlego.CambioDeTotal(antes = "84.00", ahora = "90.00", quitar = emptyList(), fichaInactiva = false)
        val vm = vm()
        vm.yaLlego(g)

        estado.value = estado.value.copy(sinConexion = true)

        assertThat(vm.cobrarConElTotalNuevo(vm.ui.value.cambioDeTotal!!)).isNull()
        assertThat(vm.ui.value.cambioDeTotal).isNotNull() // el diálogo sigue; su «Cobrar» se pinta en gris
        coVerify(exactly = 1) { folios.yaLlego(any(), any(), any(), any()) }
        vm.noCobrarElTotalNuevo()
        assertThat(vm.ui.value.cambioDeTotal).isNull()
    }

    @Test
    fun sinRespuestaYLaTarjetaYaNoEstaSeCobraDesdePorPagar() = runTest {
        // Rumbo A: la respuesta se perdió y la cuenta sí nació (la tarjeta ya no viene, su folio ya está en «Por pagar»). Sin «Revisar»:
        // el aviso dice dónde buscarlo y se cobra con el «Cobrar» de ese folio.
        val g = guardado()
        cargado(porPagar = listOf(cuenta()))
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns ResultadoYaLlego.SinRespuesta
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta())))
        val vm = vm()

        assertThat(vm.yaLlego(g)).isNull()
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(sinConfirmar)
        vm.cerrarAviso()
        assertThat(vm.cobrar(cuenta())!!.orderId).isEqualTo("o1")

        // Quedó pagada en $0 mientras: otro «Ya llegó» (sin cuerpo) lo dice.
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns ResultadoYaLlego.Entregar("o1", "W4K7", enCero = true)
        assertThat(vm.yaLlego(g)).isNull()
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Folio W4K7: no hay nada por cobrar")
        assertThat(vm.ui.value.aviso!!.irAPorEntregar).isTrue()
        coVerify(exactly = 2) { folios.yaLlego("v1", "g1", null, null) }
        coVerify(exactly = 2) { folios.yaLlego(any(), any(), any(), any()) }
    }

    @Test
    fun desconocidoPideRevisarConElGerente() = runTest {
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns ResultadoYaLlego.Desconocido
        val vm = vm()

        assertThat(vm.yaLlego(g)).isNull()

        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("No sé cómo quedó el pedido W4K7: revisa con el gerente antes de cobrar")
        verify(atLeast = 1) { vigia.sondearYa() }
    }

    @Test
    fun enCeroAvisaSinNadaPorCobrar() = runTest {
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns ResultadoYaLlego.Entregar("o1", "W4K7", enCero = true)
        val vm = vm()

        assertThat(vm.yaLlego(g)).isNull()

        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Folio W4K7: no hay nada por cobrar")
        assertThat(vm.ui.value.aviso!!.irAPorEntregar).isTrue()
        coVerify(exactly = 0) { folios.listar(any(), any()) }
    }

    @Test
    fun desenlacesDicenSuTextoFijo() = runTest {
        val g = guardado()
        conGuardados(g)
        val vm = vm()
        val casos = listOf(
            ResultadoYaLlego.Entregar("o1", "W4K7", enCero = false) to "Ya quedó pagado: entrégalo",
            ResultadoYaLlego.YaEntregado to "Este pedido ya se entregó",
            ResultadoYaLlego.SeCancelo to "Este pedido se canceló",
            ResultadoYaLlego.Vencido to "Este pedido venció: cóbralo como venta nueva",
            ResultadoYaLlego.NoDisponible(listOf("Café americano", "Pan")) to "Ya no hay Café americano, Pan: cóbralo como venta nueva",
            ResultadoYaLlego.NoDisponible(emptyList()) to "Uno de los productos ya no está disponible",
            ResultadoYaLlego.NoSePuede to "No se puede pasar a cuenta: cóbralo como venta nueva",
            ResultadoYaLlego.YaNoEsta to "Este pedido ya no está en la lista",
            // Nunca el texto crudo del SERVIDOR.
            ResultadoYaLlego.Rechazo("Error interno xyz") to "No se pudo abrir el pedido W4K7: intenta de nuevo",
        )
        for ((r, texto) in casos) {
            coEvery { folios.yaLlego("v1", "g1", null, null) } returns r
            assertThat(vm.yaLlego(g)).isNull()
            assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(texto)
            vm.cerrarAviso()
        }
        coVerify(exactly = 0) { folios.listar(any(), any()) }
    }

    @Test
    fun yaLlegoConElFolioCobrandoseAquiLoDice() = runTest {
        val g = guardado()
        conGuardados(g, porPagar = listOf(cuenta()))
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        val relectura = CompletableDeferred<Result<PaginaDeFolios>>()
        coEvery { folios.listar("v1", false) } coAnswers { relectura.await() }
        val vm = vm()
        // «Cobrar» de la cuenta o1 en «Por pagar» ya está en curso en esta caja.
        val cobro = launch(dispatcher) { vm.cobrar(cuenta()) }

        assertThat(vm.yaLlego(g)).isNull()

        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("El folio W4K7 ya está en «Por pagar»: cóbralo desde ahí")
        relectura.complete(Result.success(pagina(porPagar = listOf(cuenta()))))
        cobro.join()
    }

    @Test
    fun cancelarGuardadoReleeYAvisa() = runTest {
        val g = guardado()
        conGuardados(g)
        assertThat(TextosPorPagar.cancelarGuardadoPregunta("W4K7", "Mamá")).isEqualTo("¿Cancelar el pedido W4K7 de Mamá? No se le cobra nada.")
        assertThat(TextosPorPagar.cancelarGuardadoPregunta("W4K7", null)).isEqualTo("¿Cancelar el pedido W4K7? No se le cobra nada.")

        // Cancelado: se dice y se relee.
        coEvery { folios.cancelarGuardado("v1", "g1") } returns ResultadoCancelarGuardado.CANCELADO
        var vm = vm()
        vm.cancelarGuardado(g)
        assertThat(vm.ui.value.toast).isEqualTo("Folio W4K7 cancelado")
        assertThat(vm.ui.value.ocupados).isEmpty()
        verify(atLeast = 1) { vigia.sondearYa() }

        // Ya había llegado a caja y esta caja puede cobrar: el «Ya llegó» del MISMO guardado sigue su fila (aquí, a cobrar).
        coEvery { folios.cancelarGuardado("v1", "g1") } returns ResultadoCancelarGuardado.YA_LLEGO
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta())))
        var abierta: AperturaDeCobro? = null
        vm.cancelarGuardado(g) { abierta = it; true }
        assertThat(abierta!!.orderId).isEqualTo("o1")
        // … o ya está pagada (fuera de la página 1 o ya entregada): dice dónde quedó.
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns ResultadoYaLlego.YaEntregado
        vm.cancelarGuardado(g)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Este pedido ya se entregó")
        vm.cerrarAviso()
        coVerify(exactly = 2) { folios.yaLlego("v1", "g1", null, null) }

        // Sin permisos de cobro: se dice el folio y a quién pedírselo (sin mandar «Ya llegó»).
        coEvery { permisos.hasPermission("payments:create") } returns false
        vm = vm()
        vm.cancelarGuardado(g)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Este pedido ya llegó a caja como folio W4K7. Pide a un gerente que lo revise.")
        coVerify(exactly = 2) { folios.yaLlego("v1", "g1", null, null) }

        // Con permisos pero sin red al saberlo: el aviso de sin confirmar, como un «Ya llegó» sin respuesta (sin «Revisar»).
        coEvery { permisos.hasPermission("payments:create") } returns true
        vm = vm()
        coEvery { folios.cancelarGuardado("v1", "g1") } coAnswers {
            estado.value = estado.value.copy(sinConexion = true)
            ResultadoCancelarGuardado.YA_LLEGO
        }
        vm.cancelarGuardado(g)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(sinConfirmar)
        assertThat(vm.ui.value.aviso!!.boton).isEqualTo("Entendido")
        estado.value = estado.value.copy(sinConexion = false)

        // Los demás desenlaces.
        val casos = listOf(
            ResultadoCancelarGuardado.CANCELADO_POR_CLIENTA to "El cliente ya lo había cancelado",
            ResultadoCancelarGuardado.VENCIDO to "Este pedido ya venció",
            ResultadoCancelarGuardado.YA_NO_ESTA to "Este pedido ya no está en la lista",
            ResultadoCancelarGuardado.SIN_RESPUESTA to "No se pudo confirmar si se canceló",
            ResultadoCancelarGuardado.RECHAZO to "No se pudo cancelar el pedido",
            ResultadoCancelarGuardado.SIN_PERMISO(conPin = true) to "Tu puesto ya no puede cancelar pedidos: toca «Cancelar pedido» otra vez y un gerente pone su PIN",
        )
        for ((r, texto) in casos) {
            coEvery { folios.cancelarGuardado("v1", "g1") } returns r
            vm.cerrarAviso()
            vm.cancelarGuardado(g)
            assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(texto)
        }
        // Permisos 4d-2: tras el SIN_PERMISO el botón sigue y el siguiente toque pide el PIN (forzar); al volver a verse, sin PIN.
        vm.cancelarGuardado(g)
        coVerify(exactly = 1) {
            autorizacion.paraPermiso("v1", "orders:cancel-unpaid", "orders:cancel-unpaid", "Cancelar el pedido W4K7", "pedido-guardado:cancelar:g1", true)
        }
        vm.pantallaVisible()
        vm.cancelarGuardado(g)
        coVerify(exactly = 1) { autorizacion.paraPermiso(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun busquedaVaSiempreAlServidor() = runTest {
        val g = guardado()
        conGuardados(g)
        coEvery { folios.cargarMasAlLlegar("v1", null, "W4K") } returns
            Result.success(paginaAlLlegar(listOf(guardado("g9", folio = "W4K9")), siguiente = "s2", coincidencias = 3))
        val vm = vm()

        // Lo cargado ya coincide, y aun así va al SERVIDOR (puede haber más fuera de la página 1).
        vm.buscar("W4K")
        advanceTimeBy(301)

        coVerify(exactly = 1) { folios.cargarMasAlLlegar("v1", null, "W4K") }
        assertThat(vm.ui.value.alLlegar.map { it.guardadoId }).containsExactly("g1", "g9").inOrder()
        assertThat(vm.ui.value.coincidenciasAlLlegar).isEqualTo(3)
        assertThat(vm.ui.value.hayMasAlLlegar).isTrue()

        // «Cargar más» sigue con la MISMA q y su cursor, sin repetir guardados.
        coEvery { folios.cargarMasAlLlegar("v1", "s2", "W4K") } returns
            Result.success(paginaAlLlegar(listOf(guardado("g9", folio = "W4K9"), guardado("g8", folio = "W4K8"))))
        vm.cargarMasAlLlegar()
        assertThat(vm.ui.value.alLlegar.map { it.guardadoId }).containsExactly("g1", "g9", "g8").inOrder()
        assertThat(vm.ui.value.hayMasAlLlegar).isFalse()

        // Tras «Ya llegó», otra vez el SERVIDOR con la misma búsqueda (un guardado hallado sólo así no se queda vivo).
        coEvery { folios.yaLlego("v1", "g9", null, null) } returns ResultadoYaLlego.YaNoEsta
        vm.yaLlego(guardado("g9", folio = "W4K9"))
        advanceTimeBy(301)
        coVerify(exactly = 2) { folios.cargarMasAlLlegar("v1", null, "W4K") }

        // Otra búsqueda borra lo de la anterior, aunque la nueva no conteste.
        coEvery { folios.cargarMasAlLlegar("v1", null, "W4Z") } returns Result.failure(IOException("sin red"))
        vm.buscar("W4Z")
        assertThat(vm.ui.value.alLlegar).isEmpty()
        assertThat(vm.ui.value.coincidenciasAlLlegar).isNull()

        // Con menos de 3 letras no se busca en el SERVIDOR.
        vm.buscar("W4")
        advanceTimeBy(301)
        coVerify(exactly = 0) { folios.cargarMasAlLlegar("v1", null, "W4") }
        assertThat(vm.ui.value.alLlegar.map { it.guardadoId }).containsExactly("g1")

        // Sin la sección a la vista, tampoco.
        cargado()
        vm.buscar("W4Q")
        advanceTimeBy(301)
        coVerify(exactly = 0) { folios.cargarMasAlLlegar("v1", null, "W4Q") }
    }

    @Test
    fun busquedaConTildeNoBorraLoLocal() = runTest {
        val g = guardado(nombre = "Mamá")
        conGuardados(g)
        coEvery { folios.cargarMasAlLlegar("v1", null, "mama") } returns Result.success(paginaAlLlegar(emptyList(), coincidencias = 0))
        val vm = vm()

        vm.buscar("mama")
        advanceTimeBy(301)

        assertThat(vm.ui.value.alLlegar.map { it.guardadoId }).containsExactly("g1")
        coEvery { folios.cargarMasAlLlegar("v1", null, "mamá") } returns Result.failure(IOException("sin red"))
        vm.buscar("mamá")
        advanceTimeBy(301)
        assertThat(vm.ui.value.alLlegar.map { it.guardadoId }).containsExactly("g1")
    }

    @Test
    fun busquedaLargaSeCortaA60() = runTest {
        conGuardados(guardado())
        val q = io.mockk.slot<String>()
        coEvery { folios.cargarMasAlLlegar("v1", null, capture(q)) } returns Result.success(paginaAlLlegar(emptyList()))
        val vm = vm()

        vm.buscar("   " + "a".repeat(80) + "   ")
        advanceTimeBy(301)

        assertThat(q.captured).isEqualTo("a".repeat(60))
    }

    @Test
    fun muestraVacioConSoloGuardados() = runTest {
        conGuardados(guardado())
        val vm = vm()
        assertThat(vm.ui.value.seccionAlLlegar).isTrue()
        assertThat(vm.ui.value.numeroAlLlegar).isEqualTo(1)
        assertThat(muestraVacio(vm.ui.value)).isFalse()

        // Sólo el conteo (los guardados en otra página): la sección sigue.
        estado.value = EstadoDeFolios(counts = ConteoDeFolios(alLlegar = 4), actualizadoEnMs = 1_000L)
        assertThat(muestraVacio(vm.ui.value)).isFalse()
        assertThat(TextosPorPagar.seccionAlLlegar(4)).isEqualTo("Se prepara al llegar · 4")

        cargado()
        assertThat(muestraVacio(vm.ui.value)).isTrue()
    }

    @Test
    fun sinListaSinRedDiceNoSePuedeVer() = runTest {
        estado.value = EstadoDeFolios(sinConexion = true, actualizadoEnMs = null)
        val vm = vm()

        assertThat(vm.ui.value.alLlegarSinLista).isTrue()
        assertThat(TextosPorPagar.SIN_CONEXION_NO_SE_PUEDE_VER).isEqualTo("Sin conexión: no se puede ver")

        estado.value = EstadoDeFolios(sinConexion = true, actualizadoEnMs = 1_000L)
        assertThat(vm.ui.value.alLlegarSinLista).isFalse()
    }

    // region — Fix r1 de la revisión de la Task 7

    @Test
    fun yaLlegoQueSeQuedaSinRedAntesDeCobrarAvisaSinConfirmar() = runTest {
        // I1: el POST contestó «Cobrar», pero la red se cayó antes de releer: nunca se calla. Con la red de vuelta, otro «Ya llegó» (sin
        // cuerpo) abre la MISMA cuenta.
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } coAnswers {
            estado.value = estado.value.copy(sinConexion = true)
            cobrar
        }
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta())))
        val vm = vm()
        var abrio = false

        assertThat(vm.yaLlego(g) { abrio = true; true }).isNull()

        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(sinConfirmar)
        coVerify(exactly = 0) { folios.listar(any(), any()) }
        estado.value = estado.value.copy(sinConexion = false)
        vm.cerrarAviso()
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        assertThat(vm.yaLlego(g) { abrio = true; true }!!.orderId).isEqualTo("o1")
        assertThat(abrio).isTrue()
        coVerify(exactly = 2) { folios.yaLlego("v1", "g1", null, null) }
    }

    @Test
    fun busquedaEsperaQueDejenDeTeclear() = runTest {
        // M1: 300 ms sin teclear antes de ir al SERVIDOR; tres letras seguidas = una sola petición, con el texto final.
        conGuardados(guardado())
        coEvery { folios.cargarMasAlLlegar("v1", null, any()) } returns Result.success(paginaAlLlegar(emptyList()))
        val vm = vm()

        vm.buscar("W4K")
        advanceTimeBy(100)
        vm.buscar("W4K7")
        advanceTimeBy(100)
        vm.buscar("W4K7A")
        coVerify(exactly = 0) { folios.cargarMasAlLlegar(any(), any(), any()) }
        advanceTimeBy(301)
        coVerify(exactly = 1) { folios.cargarMasAlLlegar(any(), any(), any()) }
        coVerify(exactly = 1) { folios.cargarMasAlLlegar("v1", null, "W4K7A") }

        // Sin red no se pregunta.
        estado.value = estado.value.copy(sinConexion = true)
        vm.buscar("W4Q")
        advanceTimeBy(1_000)
        coVerify(exactly = 0) { folios.cargarMasAlLlegar("v1", null, "W4Q") }
    }

    @Test
    fun cancelarGuardadoSinRedNoLlamaAlServidor() = runTest {
        // M5
        val g = guardado()
        conGuardados(g, sinConexion = true)
        val vm = vm()

        vm.cancelarGuardado(g)

        coVerify(exactly = 0) { folios.cancelarGuardado(any(), any()) }
        assertThat(vm.ui.value.ocupados).isEmpty()
    }

    // endregion

    // endregion

    // region — Fix Codex r1 (codex-cajas-tpv-r1.md)

    @Test
    fun cuentaQueDesapareceAvisaSinConfirmarNuncaVentaNormal() = runTest {
        // #3: la cuenta recién nacida no viene en ninguna lista (u otra caja la entregó, o «venció»): el aviso de sin confirmar, nunca
        // «venta normal».
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        coEvery { folios.listar("v1", false) } returns Result.success(pagina())
        val vm = vm()
        var abrio = false

        assertThat(vm.yaLlego(g) { abrio = true; true }).isNull()
        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("Folio W4K7")
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(sinConfirmar)

        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta().copy(venceEn = ahora.minusSeconds(60)))))
        vm.cerrarAviso()
        vm.yaLlego(g)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(sinConfirmar)

        // Ya pagada en «Por entregar» es una respuesta: se dice dónde quedó.
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porEntregar = listOf(cuenta(falta = "0.00"))))
        vm.cerrarAviso()
        vm.yaLlego(g)
        assertThat(vm.ui.value.aviso!!.irAPorEntregar).isTrue()

        // La pantalla sin ninguna lista y sin red no invita a cobrar como venta normal.
        assertThat(cuerpoSinConexion(PorPagarUi(alLlegarSinLista = true))).doesNotContain("venta normal")
        assertThat(cuerpoSinConexion(PorPagarUi())).isEqualTo(TextosPorPagar.SIN_CONEXION_CUERPO)
    }

    @Test
    fun lectorQueNoAbreAvisaSinConfirmar() = runTest {
        // #4: el lector no se inicializó («Sistema de pagos no inicializado…»): el cobro no se abrió; otro «Ya llegó» abre la misma cuenta.
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta())))
        val vm = vm()

        assertThat(vm.yaLlego(g) { false }).isNull()

        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(sinConfirmar)
        assertThat(vm.ui.value.ocupados).isEmpty()
        vm.cerrarAviso()
        assertThat(vm.yaLlego(g) { true }!!.orderId).isEqualTo("o1")
        coVerify(exactly = 2) { folios.yaLlego("v1", "g1", null, null) }
    }

    @Test
    fun yaLlegoEnVueloApagaCobrarDelMismoFolio() = runTest {
        // #6: mientras «Ya llegó» espera, el sondeo puede enseñar la cuenta nueva en «Por pagar»: su «Cobrar» manual queda en gris.
        val g = guardado()
        conGuardados(g, porPagar = listOf(cuenta()))
        val respuesta = CompletableDeferred<ResultadoYaLlego>()
        coEvery { folios.yaLlego("v1", "g1", null, null) } coAnswers { respuesta.await() }
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta())))
        val vm = vm()

        val primero = launch(dispatcher) { vm.yaLlego(g) }
        assertThat(folioOcupado(cuenta(), vm.ui.value)).isTrue()
        assertThat(vm.cobrar(cuenta())).isNull()
        coVerify(exactly = 0) { folios.listar(any(), any()) }

        respuesta.complete(cobrar)
        primero.join()
        assertThat(folioOcupado(cuenta(), vm.ui.value)).isFalse()
        coVerify(exactly = 1) { folios.listar(any(), any()) }
    }

    @Test
    fun busquedaSeRepiteConCadaLecturaBuena() = runTest {
        // #7: con una búsqueda en el SERVIDOR, cada lectura buena la vuelve a pedir: un guardado ya convertido sale del resultado.
        conGuardados(guardado())
        coEvery { folios.cargarMasAlLlegar("v1", null, "W4K") } returnsMany listOf(
            Result.success(paginaAlLlegar(listOf(guardado("g9", folio = "W4K9")))),
            Result.success(paginaAlLlegar(emptyList())),
        )
        val vm = vm()
        vm.buscar("W4K")
        advanceTimeBy(301)
        assertThat(vm.ui.value.alLlegar.map { it.guardadoId }).containsExactly("g1", "g9")

        estado.value = estado.value.copy(actualizadoEnMs = 2_000L)
        advanceTimeBy(301)
        coVerify(exactly = 2) { folios.cargarMasAlLlegar("v1", null, "W4K") }
        assertThat(vm.ui.value.alLlegar.map { it.guardadoId }).containsExactly("g1")

        // Una lectura sin red no la repite.
        estado.value = estado.value.copy(sinConexion = true, actualizadoEnMs = 3_000L)
        advanceTimeBy(301)
        coVerify(exactly = 2) { folios.cargarMasAlLlegar("v1", null, "W4K") }
    }

    @Test
    fun saldoQueLiquidaAlLlegarImprimeConRenglones() = runTest {
        // #8: el cobro con saldo guardado liquida la cuenta en el camino de «Ya llegó»: la comanda sale con sus renglones (se relee).
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        every { saldo.saldoDe("o1") } returns SaldoGuardado.EnDuda(mockk())
        coEvery { saldo.resolver("o1") } returns DesenlaceDeSaldo.Cobrado(0, 8400, "HB7T", 0)
        coEvery { folios.leerPedido("v1", "o1") } returns Result.success(cuenta())
        val vm = vm()

        assertThat(vm.yaLlego(g)).isNull()

        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.pagadoConSaldo("W4K7"))
        val comanda = io.mockk.slot<ComandaDeFolio>()
        verify(exactly = 1) { despues.alConfirmarse(capture(comanda)) }
        assertThat(comanda.captured.renglones).isNotEmpty()
    }

    @Test
    fun soloGuardadosNoDiceNoEncontramos() {
        // #9
        assertThat(muestraSinResultados(PorPagarUi(buscando = true, alLlegar = listOf(guardado())))).isFalse()
        assertThat(muestraSinResultados(PorPagarUi(buscando = true))).isTrue()
        assertThat(muestraSinResultados(PorPagarUi(buscando = false))).isFalse()
    }

    // endregion
    // region — hz:be9ff982:D1: en «Se prepara al llegar», los que la clienta ya pagó con tarjeta en línea. Ninguno llega al cobro.

    private fun pagado(orderId: String = "o1", folio: String = "W4K7", confirmado: Boolean = true) =
        guardado(folio = folio).copy(guardadoId = null, orderId = orderId, pagado = confirmado)

    private val yaPagado = ResultadoYaLlego.Entregar("o1", "W4K7", enCero = false)

    @Test
    fun `Ya llego de un pagado manda a entregarlo sin abrir el cobro`() = runTest {
        conGuardados(pagado())
        coEvery { folios.yaLlegoPagado("v1", "o1", null) } returns yaPagado
        val vm = vm()
        var abrio = false

        assertThat(vm.yaLlego(pagado()) { abrio = true; true }).isNull()

        assertThat(vm.ui.value.aviso).isEqualTo(
            AvisoDeFolio("Folio W4K7", "Ya está pagado: entrégalo", boton = "Ver en «Por entregar»", irAPorEntregar = true),
        )
        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.ocupados).isEmpty()
        // Ni la relectura de «Cobrar» ni el «Ya llegó» de un guardado, que es el que puede abrir el cobro.
        coVerify(exactly = 0) { folios.listar(any(), any()) }
        coVerify(exactly = 0) { folios.yaLlego(any(), any(), any(), any(), any()) }
        // Si su comanda no sale en esta terminal, se avisa aquí: se apunta ANTES de mandarlo (la respuesta se puede perder).
        coVerifyOrder {
            vigia.abiertoAqui("o1", "W4K7")
            folios.yaLlegoPagado("v1", "o1", null)
            vigia.quedoRegistrada("o1")
            vigia.sondearYa()
        }
    }

    @Test
    fun `cada desenlace de un pagado dice lo suyo y ninguno invita a cobrar`() = runTest {
        val falta = "La cuenta de este pedido cambió y le falta un pago. Pídele al gerente que la revise en el panel."
        val textos = mapOf(
            ResultadoYaLlego.YaEntregado to "Este pedido ya se entregó",
            ResultadoYaLlego.SeCancelo to "Este pedido se canceló",
            ResultadoYaLlego.VencidoPagado to "Venció: el dueño lo devuelve o lo marca entregado desde el panel. No lo cobres.",
            ResultadoYaLlego.ConfirmandoPago to "Confirmando el pago: espera unos segundos y vuelve a tocar «Ya llegó». No lo cobres.",
            ResultadoYaLlego.FaltaUnPago(falta) to falta,
            ResultadoYaLlego.YaNoEsta to "Este pedido ya no está en la lista",
            ResultadoYaLlego.SinRespuesta to "No se pudo confirmar si ya llegó: vuelve a tocar «Ya llegó» o búscalo en «Por entregar»",
            ResultadoYaLlego.NoSirveElPin("Pide el PIN a otro.") to "Pide el PIN a otro.",
            ResultadoYaLlego.Rechazo("Cuerpo inválido") to "No se pudo abrir el pedido W4K7: intenta de nuevo",
            ResultadoYaLlego.Desconocido to "No sé cómo quedó el pedido W4K7: no lo cobres y revisa con el gerente",
            // Nunca debería llegar; si llega, tampoco se cobra.
            cobrar to "No sé cómo quedó el pedido W4K7: no lo cobres y revisa con el gerente",
        )
        conGuardados(pagado())
        val vm = vm()
        for ((resultado, texto) in textos) {
            coEvery { folios.yaLlegoPagado("v1", "o1", null) } returns resultado
            var abrio = false
            assertThat(vm.yaLlego(pagado()) { abrio = true; true }).isNull()
            assertWithMessage(resultado.toString()).that(vm.ui.value.aviso).isEqualTo(AvisoDeFolio("Folio W4K7", texto))
            assertThat(abrio).isFalse()
            vm.cerrarAviso()
        }
        // Uno que no se pudo (confirmando el pago, sin respuesta) se puede volver a tocar: nada quedó tomado.
        assertThat(vm.ui.value.ocupados).isEmpty()
        coVerify(exactly = textos.size) { folios.yaLlegoPagado("v1", "o1", null) }
        // Ninguno consta como llegado: no se avisa de una comanda que tal vez nadie pidió.
        verify(exactly = 0) { vigia.quedoRegistrada(any()) }
        coVerify(exactly = 0) { folios.listar(any(), any()) }
    }

    @Test
    fun `sin red Ya llego de un pagado no manda nada y dice que necesita internet`() = runTest {
        conGuardados(pagado(), sinConexion = true)
        val vm = vm()

        assertThat(vm.yaLlego(pagado())).isNull()

        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Sin conexión: «Ya llegó» necesita internet")
        coVerify(exactly = 0) { folios.yaLlegoPagado(any(), any(), any()) }
    }

    @Test
    fun `un pagado en vuelo solo ocupa su renglon y dos toques mandan una sola peticion`() = runTest {
        val otro = guardado("g2", folio = "W5M2")
        val ana = folio("o2", folio = "X9P2", nombre = null, total = "50.00")
        conGuardados(pagado(), otro, porPagar = listOf(ana))
        val respuesta = CompletableDeferred<ResultadoYaLlego>()
        coEvery { folios.yaLlegoPagado("v1", "o1", null) } coAnswers { respuesta.await() }
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(ana)))
        val vm = vm()

        val pantalla = launch(dispatcher) { vm.yaLlego(pagado()) }
        assertThat(textoDeYaLlego(pagado(), vm.ui.value)).isEqualTo("Avisando…")
        assertThat(guardadoOcupado(pagado(), vm.ui.value)).isTrue()
        vm.yaLlego(pagado())
        coVerify(exactly = 1) { folios.yaLlegoPagado(any(), any(), any()) }

        // Lo demás sigue: aquí no nace nada por cobrar.
        assertThat(guardadoOcupado(otro, vm.ui.value)).isFalse()
        assertThat(folioOcupado(ana, vm.ui.value)).isFalse()
        assertThat(vm.cobrar(ana)!!.orderId).isEqualTo("o2")

        // Abrir ese cobro quita la pantalla: la petición del pagado no se corta y su aviso queda para cuando se vuelva.
        pantalla.cancel()
        respuesta.complete(yaPagado)
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Ya está pagado: entrégalo")
        assertThat(vm.ui.value.ocupados).isEmpty()
        assertThat(textoDeYaLlego(pagado(), vm.ui.value)).isEqualTo("Ya llegó")
    }

    @Test
    fun `dos pagados distintos a la vez llevan cada uno su peticion, su renglon y su aviso`() = runTest {
        val leo = pagado("o2", folio = "W5M2")
        conGuardados(pagado(), leo)
        val respuestas = listOf("o1", "o2").associateWith { CompletableDeferred<ResultadoYaLlego>() }
        for ((orderId, r) in respuestas) coEvery { folios.yaLlegoPagado("v1", orderId, null) } coAnswers { r.await() }
        val vm = vm()

        vm.yaLlego(pagado())
        vm.yaLlego(leo)
        for (orderId in respuestas.keys) coVerify(exactly = 1) { folios.yaLlegoPagado("v1", orderId, null) }
        assertThat(vm.ui.value.ocupados).containsExactly("o1", "o2")

        // Contesta primero el segundo: sólo se suelta su renglón.
        respuestas.getValue("o2").complete(ResultadoYaLlego.SinRespuesta)
        assertThat(vm.ui.value.ocupados).containsExactly("o1")
        assertThat(textoDeYaLlego(leo, vm.ui.value)).isEqualTo("Ya llegó")
        assertThat(textoDeYaLlego(pagado(), vm.ui.value)).isEqualTo("Avisando…")
        respuestas.getValue("o1").complete(yaPagado)
        assertThat(vm.ui.value.ocupados).isEmpty()

        // Uno por uno: el que llega después no borra el que se está leyendo.
        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("Folio W5M2")
        vm.cerrarAviso()
        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("Folio W4K7")
        vm.cerrarAviso()
        assertThat(vm.ui.value.aviso).isNull()
    }

    @Test
    fun `el aviso de un pagado no sale encima del folio de otra persona ni se lo cierra`() = runTest {
        val ana = folio("o2", folio = "X9P2", nombre = null, total = "50.00")
        conGuardados(pagado(), porPagar = listOf(ana))
        val respuesta = CompletableDeferred<ResultadoYaLlego>()
        coEvery { folios.yaLlegoPagado("v1", "o1", null) } coAnswers { respuesta.await() }
        coEvery { folios.listar("v1", false) } returns Result.failure(java.io.IOException("sin respuesta"))
        val vm = vm()

        vm.yaLlego(pagado())
        vm.abrir(ana)
        respuesta.complete(yaPagado)
        assertThat(vm.ui.value.aviso).isNull()

        // Lo que se avise del folio abierto va primero, y cerrarlo no se lleva el que espera.
        vm.cobrar(ana)
        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("No se pudo revisar el folio")
        assertThat(vm.ui.value.avisoDePagado).isFalse()
        vm.cerrarAviso()
        assertThat(vm.ui.value.seleccionado!!.orderId).isEqualTo("o2")
        assertThat(vm.ui.value.aviso).isNull()

        vm.cerrarFolio()
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Ya está pagado: entrégalo")
        assertThat(vm.ui.value.avisoDePagado).isTrue()
    }

    @Test
    fun `Ver en Por entregar deja la lista en ese folio y Entendido la deja como estaba`() = runTest {
        conGuardados(pagado())
        coEvery { folios.yaLlegoPagado("v1", "o1", null) } returns yaPagado
        val vm = vm()
        vm.buscar("W4")

        // La lectura nueva todavía no lo trae: la lista completa, nunca «No encontramos «W4K7»».
        vm.yaLlego(pagado())
        vm.cerrarAviso()
        assertThat(vm.ui.value.busqueda).isEmpty()

        fun porEntregar(orderId: String, numero: String) = folio(orderId, folio = numero, falta = "0.00", estado = "ACCEPTED")
        estado.value = estado.value.copy(porEntregar = listOf(porEntregar("o8", "W8M2"), porEntregar("o1", "W4K7")))
        vm.yaLlego(pagado())
        vm.cerrarAviso()
        assertThat(vm.ui.value.busqueda).isEqualTo("W4K7")
        assertThat(vm.ui.value.porEntregar.map { it.orderId }).containsExactly("o1")

        vm.buscar("W4")
        vm.yaLlego(pagado())
        vm.cerrarAviso(ver = false)
        assertThat(vm.ui.value.aviso).isNull()
        assertThat(vm.ui.value.busqueda).isEqualTo("W4")
    }

    @Test
    fun `la busqueda que puso Ver en Por entregar se quita al salir ese folio y la que ella tecleo no`() = runTest {
        val mio = folio("o1", folio = "W4K7", falta = "0.00", estado = "ACCEPTED")
        val otro = folio("o8", folio = "W8M2", falta = "0.00", estado = "ACCEPTED")
        coEvery { folios.yaLlegoPagado("v1", "o1", null) } returns yaPagado
        coEvery { folios.entregado("v1", "o1") } returns Result.success(Unit)
        coEvery { folios.cargarMasAlLlegar(any(), any(), any()) } returns Result.failure(java.io.IOException("sin respuesta"))
        suspend fun trasVer(): PorPagarViewModel {
            conGuardados(pagado())
            estado.value = estado.value.copy(porEntregar = listOf(otro, mio))
            val vm = vm()
            vm.yaLlego(pagado())
            vm.cerrarAviso()
            assertThat(vm.ui.value.busqueda).isEqualTo("W4K7")
            return vm
        }
        fun PorPagarViewModel.enLista() = ui.value.porEntregar.map { it.orderId }

        // Entregado aquí: en cuanto contesta, sin esperar la lectura que sigue.
        val aqui = trasVer()
        aqui.entregado(mio)
        assertThat(aqui.ui.value.busqueda).isEmpty()
        assertThat(aqui.enLista()).containsExactly("o8")

        // Que salga otro no la toca; entregado en otra caja, sí.
        val enOtraCaja = trasVer()
        estado.value = estado.value.copy(porEntregar = listOf(mio), actualizadoEnMs = 2_000L)
        assertThat(enOtraCaja.ui.value.busqueda).isEqualTo("W4K7")
        estado.value = estado.value.copy(porEntregar = listOf(otro), actualizadoEnMs = 3_000L)
        assertThat(enOtraCaja.ui.value.busqueda).isEmpty()
        assertThat(enOtraCaja.enLista()).containsExactly("o8")

        // La que ella tecleó es suya, aunque sea el mismo folio.
        val suya = trasVer()
        suya.buscar("W4K")
        suya.buscar("W4K7")
        suya.entregado(mio)
        estado.value = estado.value.copy(porEntregar = listOf(otro), actualizadoEnMs = 4_000L)
        assertThat(suya.ui.value.busqueda).isEqualTo("W4K7")
    }

    @Test
    fun `mientras sale el Ya llego de un guardado el de un pagado espera`() = runTest {
        val g = guardado()
        conGuardados(g, pagado("o2", folio = "W5M2"))
        val respuesta = CompletableDeferred<ResultadoYaLlego>()
        coEvery { folios.yaLlego("v1", "g1", null, null) } coAnswers { respuesta.await() }
        val vm = vm()

        val primero = launch(dispatcher) { vm.yaLlego(g) }
        assertThat(guardadoOcupado(pagado("o2"), vm.ui.value)).isTrue()
        vm.yaLlego(pagado("o2"))
        coVerify(exactly = 0) { folios.yaLlegoPagado(any(), any(), any()) }

        respuesta.complete(ResultadoYaLlego.SinRespuesta)
        primero.join()
        assertThat(guardadoOcupado(pagado("o2"), vm.ui.value)).isFalse()
    }

    @Test
    fun `un pagado no se cancela en caja`() = runTest {
        conGuardados(pagado())
        val vm = vm()
        vm.cancelarGuardado(pagado())
        coVerify(exactly = 0) { folios.cancelarGuardado(any(), any(), any()) }
        assertThat(vm.ui.value.ocupados).isEmpty()
    }

    @Test
    fun `dos renglones con el mismo folio no se tapan ni en la lista ni al buscar ni al cargar mas`() = runTest {
        val guardado = guardado()
        conGuardados(guardado, pagado("o1"))
        coEvery { folios.cargarMasAlLlegar("v1", null, "W4K") } returns
            Result.success(paginaAlLlegar(listOf(pagado("o1"), pagado("o2")), siguiente = "s2", coincidencias = 4))
        coEvery { folios.cargarMasAlLlegar("v1", "s2", "W4K") } returns
            Result.success(paginaAlLlegar(listOf(pagado("o2"), pagado("o3")), coincidencias = 4))
        val vm = vm()
        fun claves() = vm.ui.value.alLlegar.map { it.clave }
        assertThat(claves()).containsExactly("g:g1", "p:o1").inOrder()

        vm.buscar("W4K")
        advanceTimeBy(301)
        assertThat(claves()).containsExactly("g:g1", "p:o1", "p:o2").inOrder()
        vm.cargarMasAlLlegar()
        assertThat(claves()).containsExactly("g:g1", "p:o1", "p:o2", "p:o3").inOrder()

        // La búsqueda que se repite y no contesta: de lo hallado sólo se queda lo que la lista buena todavía trae.
        coEvery { folios.cargarMasAlLlegar("v1", null, "W4K") } returns Result.failure(java.io.IOException("sin respuesta"))
        estado.value = estado.value.copy(actualizadoEnMs = 2_000L)
        advanceTimeBy(301)
        assertThat(claves()).containsExactly("g:g1", "p:o1").inOrder()
    }

    @Test
    fun `el pagado que ya paso a Por entregar sale de la seccion por su cuenta y no por su folio`() = runTest {
        // Otra cuenta con el mismo folio no lo esconde: seguiría pagado y nadie lo vería.
        conGuardados(pagado("o1"), pagado("o2"))
        estado.value = estado.value.copy(porEntregar = listOf(folio("o1", folio = "W4K7", falta = "0.00", estado = "ACCEPTED")))
        val vm = vm()

        assertThat(vm.ui.value.alLlegar.map { it.clave }).containsExactly("p:o2")
    }

    // endregion
    // region — Fix Codex r2 (preventivo, gemelos de codex-cajas-android-r2.md)

    @Test
    fun dosYaLlegoALaVezSoloSaleUno() = runTest {
        // A: un solo «Ya llegó» en vuelo por pantalla. Mientras sale el de A: los demás «Ya llegó» y «Cancelar pedido» no mandan nada.
        val a = guardado("gA", folio = "A111")
        val b = guardado("gB", folio = "B222")
        conGuardados(a, b)
        val respuesta = CompletableDeferred<ResultadoYaLlego>()
        coEvery { folios.yaLlego("v1", "gA", null, null) } coAnswers { respuesta.await() }
        coEvery { folios.yaLlego("v1", "gB", null, null) } returns ResultadoYaLlego.SinRespuesta
        coEvery { folios.cancelarGuardado(any(), any()) } returns ResultadoCancelarGuardado.CANCELADO
        coEvery { folios.listar("v1", false) } returns
            Result.success(pagina(porPagar = listOf(folio("oA", folio = "A111", nombre = null, total = "84.00"))))
        val vm = vm()

        val primero = launch(dispatcher) { vm.yaLlego(a) }
        assertThat(textoDeYaLlego(a, vm.ui.value)).isEqualTo("Abriendo…")
        assertThat(textoDeYaLlego(b, vm.ui.value)).isEqualTo("Ya llegó") // sólo la tarjeta activa dice «Abriendo…»
        assertThat(vm.yaLlego(b)).isNull()
        vm.cancelarGuardado(b)
        coVerify(exactly = 0) { folios.yaLlego("v1", "gB", any(), any()) }
        coVerify(exactly = 0) { folios.cancelarGuardado(any(), any()) }

        respuesta.complete(ResultadoYaLlego.Cobrar("oA", "A111"))
        primero.join()
        assertThat(vm.ui.value.ocupados).isEmpty()
        coVerify(exactly = 1) { folios.yaLlego(any(), any(), any(), any()) }
    }

    @Test
    fun cobrarManualApagadoMientrasYaLlego() = runTest {
        // A: el «Cobrar» manual de CUALQUIER folio queda en gris mientras un «Ya llegó» sale (no sólo el del mismo código).
        val g = guardado()
        val otro = folio("o2", folio = "X9P2", nombre = null, total = "50.00")
        conGuardados(g, porPagar = listOf(otro))
        val respuesta = CompletableDeferred<ResultadoYaLlego>()
        coEvery { folios.yaLlego("v1", "g1", null, null) } coAnswers { respuesta.await() }
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(otro, cuenta())))
        val vm = vm()

        val primero = launch(dispatcher) { vm.yaLlego(g) }
        assertThat(folioOcupado(otro, vm.ui.value)).isTrue()
        assertThat(vm.cobrar(otro)).isNull()
        coVerify(exactly = 0) { folios.listar(any(), any()) }

        respuesta.complete(cobrar)
        primero.join()
        assertThat(folioOcupado(otro, vm.ui.value)).isFalse()
        assertThat(vm.cobrar(otro)!!.orderId).isEqualTo("o2")
    }

    @Test
    fun dialogoDeOtroGuardadoNoConfirma() = runTest {
        // A: el diálogo «Cambió desde la noche» manda el cambio que ENSEÑA; si ya no es el pendiente (otro guardado u otro total), nada.
        val g = guardado()
        conGuardados(g, guardado("g2", folio = "B222"))
        val cambio = ResultadoYaLlego.CambioDeTotal(antes = "84.00", ahora = "90.00", quitar = listOf("PUNTOS"), fichaInactiva = false)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cambio
        coEvery { folios.yaLlego("v1", "g1", "90.00", listOf("PUNTOS")) } returns cobrar
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta(falta = "90.00"))))
        val vm = vm()
        vm.yaLlego(g)

        assertThat(vm.cobrarConElTotalNuevo(CambioPendiente(guardado("g2", folio = "B222"), cambio))).isNull()
        assertThat(vm.cobrarConElTotalNuevo(CambioPendiente(g, cambio.copy(ahora = "95.00")))).isNull()
        coVerify(exactly = 1) { folios.yaLlego(any(), any(), any(), any()) }
        assertThat(vm.ui.value.cambioDeTotal).isEqualTo(CambioPendiente(g, cambio))

        assertThat(vm.cobrarConElTotalNuevo(CambioPendiente(g, cambio))!!.initialAmount).isEqualTo("90.00")
    }

    @Test
    fun avisoDeEfectivoPorRevisarGanaAlDeSinConfirmar() = runTest {
        // C: la cuenta ya existe y su efectivo espera a un gerente: ese aviso se queda y nada lo repone al regresar.
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        coEvery { cola.hayCobroSinRegistrar("v1", "o1") } returns true
        val vm = vm()

        assertThat(vm.yaLlego(g)).isNull()
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.COBRO_SIN_REGISTRAR)

        vm.cerrarAviso()
        vm.pantallaVisible()
        assertThat(vm.ui.value.aviso).isNull()
    }

    @Test
    fun busquedaFallidaQuitaLoYaConvertido() = runTest {
        // D: la búsqueda del SERVIDOR falla tras una lectura buena: sale lo que ya está en «Por pagar»/«Por entregar» y lo que dejó la sección.
        val g3 = guardado("g3", folio = "Z5Z5")
        estado.value = EstadoDeFolios(
            counts = ConteoDeFolios(0, 0, alLlegar = 3), alLlegar = listOf(g3), siguienteAlLlegar = "c2", actualizadoEnMs = 1_000L,
        )
        coEvery { folios.cargarMasAlLlegar("v1", null, "W4K") } returnsMany listOf(
            Result.success(paginaAlLlegar(listOf(guardado("g1", folio = "W4K7"), guardado("g2", folio = "W4K8")))),
            Result.failure(java.io.IOException("sin respuesta")),
            Result.failure(java.io.IOException("sin respuesta")),
        )
        val vm = vm()
        vm.buscar("W4K")
        advanceTimeBy(301)
        assertThat(vm.ui.value.alLlegar.map { it.guardadoId }).containsExactly("g1", "g2")

        // Otra caja convirtió W4K7: ya está en «Por pagar». Hay más páginas de la sección: g2 pudo seguir ahí.
        estado.value = estado.value.copy(porPagar = listOf(cuenta()), counts = ConteoDeFolios(1, 0, alLlegar = 2), actualizadoEnMs = 2_000L)
        advanceTimeBy(301)
        assertThat(vm.ui.value.alLlegar.map { it.guardadoId }).containsExactly("g2")

        // La sección ya cabe en una página y g2 no viene: dejó la sección.
        estado.value = estado.value.copy(siguienteAlLlegar = null, counts = ConteoDeFolios(1, 0, alLlegar = 1), actualizadoEnMs = 3_000L)
        advanceTimeBy(301)
        assertThat(vm.ui.value.alLlegar).isEmpty()
    }

    // endregion
    // region — Fix Codex r2 (codex-cajas-tpv-r2.md)

    @Test
    fun sinRedNuncaDiceVentaNormal() {
        // #3: con lista vieja o sin ella, ningún texto sin red invita a cobrar un pedido como venta normal (pudo quedar saldado).
        assertThat(cuerpoSinConexion(PorPagarUi())).doesNotContain("venta normal")
        assertThat(cuerpoSinConexion(PorPagarUi(alLlegarSinLista = true))).doesNotContain("venta normal")
        assertThat(TextosPorPagar.FOLIO_SIN_RED).doesNotContain("venta normal")
        assertThat(TextosPorPagar.noSePudoRevisar(sinRed = true).cuerpo).doesNotContain("venta normal")
    }

    @Test
    fun guardadoConvertidoSaleDeTodasLasListas() = runTest {
        // #7: un guardado cuyo folio ya es cuenta («Por pagar» o «Por entregar») sale de toda la sección, también de lo cargado con
        // «Cargar más» y de lo hallado por la búsqueda.
        val convertido = guardado("g1", folio = "W4K7")
        val otro = guardado("g2", folio = "B222")
        estado.value = EstadoDeFolios(
            counts = ConteoDeFolios(1, 0, alLlegar = 2), porPagar = listOf(cuenta()), alLlegar = listOf(otro, convertido),
            siguienteAlLlegar = "c3", actualizadoEnMs = 1_000L,
        )
        coEvery { folios.cargarMasAlLlegar("v1", null, "W4K") } returns Result.success(paginaAlLlegar(listOf(convertido)))
        val vm = vm()
        assertThat(vm.ui.value.alLlegar.map { it.guardadoId }).containsExactly("g2")

        vm.buscar("W4K")
        advanceTimeBy(301)
        assertThat(vm.ui.value.alLlegar).isEmpty()

        estado.value = estado.value.copy(porPagar = emptyList(), porEntregar = listOf(cuenta(falta = "0.00")), actualizadoEnMs = 2_000L)
        vm.buscar("")
        assertThat(vm.ui.value.alLlegar.map { it.guardadoId }).containsExactly("g2")
    }

    @Test
    fun comandaPendienteSaleEnLaPrimeraLecturaBuena() = runTest {
        // #8: el saldo liquidó la cuenta y releer sus renglones falló: la comanda queda pendiente y sale UNA vez con la primera lectura
        // buena que trae el folio con sus renglones.
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        every { saldo.saldoDe("o1") } returns SaldoGuardado.EnDuda(mockk())
        coEvery { saldo.resolver("o1") } returns DesenlaceDeSaldo.Cobrado(0, 8400, "HB7T", 0)
        coEvery { folios.leerPedido("v1", "o1") } returns Result.failure(java.io.IOException("sin respuesta"))
        val vm = vm()

        assertThat(vm.yaLlego(g)).isNull()
        verify(exactly = 0) { despues.alConfirmarse(any()) }

        val pagada = folio("o1", folio = "W4K7", nombre = null, total = "84.00", falta = "0.00", estado = "ACCEPTED")
        estado.value = estado.value.copy(porEntregar = listOf(pagada), sinConexion = true, actualizadoEnMs = 2_000L)
        verify(exactly = 0) { despues.alConfirmarse(any()) }

        estado.value = estado.value.copy(sinConexion = false, actualizadoEnMs = 3_000L)
        val comanda = io.mockk.slot<ComandaDeFolio>()
        verify(exactly = 1) { despues.alConfirmarse(capture(comanda)) }
        assertThat(comanda.captured.orderId).isEqualTo("o1")
        assertThat(comanda.captured.renglones).isNotEmpty()

        estado.value = estado.value.copy(actualizadoEnMs = 4_000L)
        verify(exactly = 1) { despues.alConfirmarse(any()) }
    }

    @Test
    fun avisoDeOtroFolioNoTapaElDeSinConfirmar() = runTest {
        // Regresión 1: el aviso específico de B (saldo sin confirmar) no se toma por el de A: cuando falla el lector de A, A avisa lo suyo.
        val a = guardado("gA", folio = "A111")
        val b = folio("oB", folio = "B222", nombre = null, total = "50.00")
        conGuardados(a, porPagar = listOf(b))
        every { saldo.saldoDe("oB") } returns SaldoGuardado.EnDuda(mockk())
        coEvery { saldo.resolver("oB") } returns DesenlaceDeSaldo.Incierto
        coEvery { folios.yaLlego("v1", "gA", null, null) } returns ResultadoYaLlego.Cobrar("oA", "A111")
        coEvery { folios.listar("v1", false) } returns
            Result.success(pagina(porPagar = listOf(folio("oA", folio = "A111", nombre = null, total = "84.00"), b)))
        val vm = vm()
        val lector = CompletableDeferred<Boolean>()

        val toque = launch(dispatcher) { vm.yaLlego(a) { lector.await() } }
        vm.abrir(b)
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.SALDO_SIN_CONFIRMAR)
        lector.complete(false)
        toque.join()

        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("Folio A111")
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(sinConfirmar)
    }

    @Test
    fun cancelarNoApagaCobrarDeOtroFolio() = runTest {
        // Regresión 2: «Cancelar pedido» sólo ocupa SU guardado; el «Cobrar» de otro folio sigue.
        val g = guardado()
        val otro = folio("o2", folio = "X9P2", nombre = null, total = "50.00")
        conGuardados(g, porPagar = listOf(otro))
        val respuesta = CompletableDeferred<ResultadoCancelarGuardado>()
        coEvery { folios.cancelarGuardado("v1", "g1") } coAnswers { respuesta.await() }
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(otro)))
        val vm = vm()

        vm.cancelarGuardado(g)
        assertThat(folioOcupado(otro, vm.ui.value)).isFalse()
        assertThat(vm.cobrar(otro)!!.orderId).isEqualTo("o2")
        assertThat(vm.yaLlego(g)).isNull() // su propio «Ya llegó» sí espera a la cancelación
        coVerify(exactly = 0) { folios.yaLlego(any(), any(), any(), any()) }

        respuesta.complete(ResultadoCancelarGuardado.CANCELADO)
        assertThat(vm.ui.value.ocupados).isEmpty()
    }

    // endregion
    // region — Rumbo A (founder, 5-dic): el SERVIDOR decide el guardado; la terminal no recuerda «Revisar» ni el total confirmado

    @Test
    fun sinRespuestaAvisaYElSiguienteToqueVaSinCuerpoAlMismoGuardado() = runTest {
        // El aviso dice qué hacer, con «Entendido» (sin «Revisar»); nada queda ocupado, la tarjeta vuelve a decir «Ya llegó» y el siguiente
        // toque manda el MISMO guardado sin cuerpo (el SERVIDOR contesta dónde quedó).
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returnsMany listOf(ResultadoYaLlego.SinRespuesta, cobrar)
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta())))
        val vm = vm()

        assertThat(vm.yaLlego(g)).isNull()

        val aviso = vm.ui.value.aviso!!
        assertThat(aviso.titulo).isEqualTo("Folio W4K7")
        assertThat(aviso.cuerpo).isEqualTo(sinConfirmar)
        assertThat(aviso.boton).isEqualTo("Entendido")
        assertThat(aviso.irAPorEntregar).isFalse()
        assertThat(vm.ui.value.ocupados).isEmpty()
        assertThat(vm.ui.value.yaLlegoDe).isNull()
        assertThat(textoDeYaLlego(g, vm.ui.value)).isEqualTo("Ya llegó")

        vm.cerrarAviso()
        assertThat(vm.ui.value.aviso).isNull()
        assertThat(vm.yaLlego(g)!!.orderId).isEqualTo("o1")
        coVerify(exactly = 2) { folios.yaLlego("v1", "g1", null, null) }
        coVerify(exactly = 2) { folios.yaLlego(any(), any(), any(), any()) }
    }

    @Test
    fun cobrarConfirmadoConRespuestaPerdidaElSiguienteVaSinCuerpo() = runTest {
        // La caja confirmó «Cobrar $90.00» y se perdió la respuesta. El siguiente «Ya llegó» va SIN cuerpo: si el SERVIDOR vuelve a cotizar,
        // otra vez el diálogo (nunca se cobra sin confirmar); si otra caja ya lo pasó a cuenta (`YA_LLEGO` + `POR_PAGAR`), abre ESE folio.
        val g = guardado()
        conGuardados(g)
        val cambio = ResultadoYaLlego.CambioDeTotal(antes = "84.00", ahora = "90.00", quitar = listOf("PUNTOS"), fichaInactiva = false)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returnsMany listOf(cambio, cambio, cobrar)
        coEvery { folios.yaLlego("v1", "g1", "90.00", listOf("PUNTOS")) } returns ResultadoYaLlego.SinRespuesta
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta(falta = "90.00"))))
        val vm = vm()
        var abrio = false

        vm.yaLlego(g)
        assertThat(vm.cobrarConElTotalNuevo(vm.ui.value.cambioDeTotal!!) { abrio = true; true }).isNull()
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(sinConfirmar)
        assertThat(vm.ui.value.cambioDeTotal).isNull()
        vm.cerrarAviso()

        assertThat(vm.yaLlego(g) { abrio = true; true }).isNull()
        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.cambioDeTotal).isEqualTo(CambioPendiente(g, cambio))
        coVerify(exactly = 0) { folios.listar(any(), any()) }
        vm.noCobrarElTotalNuevo()

        val apertura = vm.yaLlego(g) { abrio = true; true }
        assertThat(apertura!!.orderId).isEqualTo("o1")
        assertThat(apertura.initialAmount).isEqualTo("90.00")
        assertThat(abrio).isTrue()
        coVerify(exactly = 3) { folios.yaLlego("v1", "g1", null, null) }
        coVerify(exactly = 1) { folios.yaLlego("v1", "g1", "90.00", listOf("PUNTOS")) }
    }

    @Test
    fun falloAntesDeAbrirConAvisoDeReintentoAvisaSinConfirmarYElEspecificoSeQueda() = runTest {
        // La cuenta nació pero la libreta de la terminal no se dejó leer: el aviso de reintento («No se pudo revisar el folio») lo
        // reemplaza el de sin confirmar, que sí dice cómo reintentar. «Cobrar» de «Por pagar» no cambia.
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta())))
        coEvery { libreta.hayDineroEnJuegoDeLaVenta("o1") } throws IllegalStateException("libreta ilegible")
        val vm = vm()
        var abrio = false

        assertThat(vm.yaLlego(g) { abrio = true; true }).isNull()
        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("Folio W4K7")
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(sinConfirmar)
        assertThat(vm.ui.value.ocupados).isEmpty()

        vm.cerrarAviso()
        assertThat(vm.cobrar(cuenta())).isNull()
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.noSePudoRevisar(sinRed = false))

        // Un aviso específico (efectivo de esa cuenta que espera a un gerente) gana: no se tapa.
        vm.cerrarAviso()
        coEvery { libreta.hayDineroEnJuegoDeLaVenta("o1") } returns false
        coEvery { cola.hayCobroSinRegistrar("v1", "o1") } returns true
        assertThat(vm.yaLlego(g) { abrio = true; true }).isNull()
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.COBRO_SIN_REGISTRAR)
        assertThat(abrio).isFalse()
    }

    @Test
    fun permisoQuitadoEnLaEsperaDiceSinConfirmar() = runTest {
        // Permisos 4d-2 (antes decía «Tu puesto ya no puede…»): sin saber cómo quedó, «vuelve a tocar «Ya llegó»» es seguro: el toque
        // pide el PIN de un gerente si hace falta y nunca abre el cobro sin `payments:create` propio.
        val g = guardado()
        conGuardados(g)
        var puedeCobrar = true
        coEvery { permisos.hasPermission("payments:create") } answers { puedeCobrar }
        var vista: PorPagarViewModel? = null
        coEvery { folios.yaLlego("v1", "g1", null, null) } coAnswers {
            puedeCobrar = false
            vista!!.pantallaVisible()
            ResultadoYaLlego.SinRespuesta
        }
        val vm = vm().also { vista = it }

        assertThat(vm.yaLlego(g)).isNull()
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(sinConfirmar)

        // Igual si la cuenta ya nació y le quitan el permiso mientras se prepara el lector (que no abre).
        puedeCobrar = true
        vm.pantallaVisible()
        vm.cerrarAviso()
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(cuenta())))
        assertThat(vm.yaLlego(g) { puedeCobrar = false; vm.pantallaVisible(); false }).isNull()
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo(sinConfirmar)
    }

    @Test
    fun permisoQuitadoMientrasSeReleeCuentaNoAbreElCobro() = runTest {
        // Codex r4 #2: «Ya llegó» creó la cuenta y, mientras se relee, la TPV se entera de que le quitaron `payments:create`.
        val g = guardado()
        conGuardados(g)
        var puedeCobrar = true
        coEvery { permisos.hasPermission("payments:create") } answers { puedeCobrar }
        var vista: PorPagarViewModel? = null
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        coEvery { folios.listar("v1", false) } coAnswers {
            puedeCobrar = false
            vista!!.pantallaVisible()
            Result.success(pagina(porPagar = listOf(cuenta())))
        }
        val vm = vm().also { vista = it }
        var abrio = false

        assertThat(vm.yaLlego(g) { abrio = true; true }).isNull()
        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.aviso!!.cuerpo).isEqualTo("Ya está en Por pagar: lo cobra quien tenga permiso de cobrar")
    }

    @Test
    fun volverTrasSinRespuestaNoReponeNada() = runTest {
        // Ni «Entendido» y volver, ni otra pantalla, ni salir durante «Abriendo…» reponen un aviso: no hay «Revisar» ni memoria.
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns ResultadoYaLlego.SinRespuesta
        val vm1 = vm()
        vm1.yaLlego(g)
        vm1.cerrarAviso()
        vm1.pantallaVisible()
        assertThat(vm1.ui.value.aviso).isNull()

        val vm2 = vm()
        vm2.pantallaVisible()
        assertThat(vm2.ui.value.aviso).isNull()
        assertThat(textoDeYaLlego(g, vm2.ui.value)).isEqualTo("Ya llegó")

        coEvery { folios.yaLlego("v1", "g1", null, null) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        val toque = launch(dispatcher) { vm2.yaLlego(g) }
        assertThat(textoDeYaLlego(g, vm2.ui.value)).isEqualTo("Abriendo…")
        toque.cancel() // la cajera volvió al Inicio
        assertThat(vm2.ui.value.ocupados).isEmpty()

        val vm3 = vm()
        vm3.pantallaVisible()
        assertThat(vm3.ui.value.aviso).isNull()
        assertThat(textoDeYaLlego(g, vm3.ui.value)).isEqualTo("Ya llegó")
    }

    @Test
    fun ningunaSalidaSinConfirmarInvitaACobrarComoVentaNueva() {
        // La cuenta pudo nacer: el aviso de sin confirmar nunca invita a cobrarlo como venta (nueva o normal).
        assertThat(sinConfirmar).doesNotContain("venta")
        assertThat(TextosPorPagar.NO_SE_PUDO_CONFIRMAR_LLEGADA).doesNotContain("venta")
        assertThat(TextosPorPagar.POR_PAGAR).isEqualTo("Por pagar") // la sección que nombra el aviso se llama así en la terminal
    }

    // endregion

    // region — hz:a5bfc2b4:D1: pedidos para la salida de su clase (se pagan al llegar y se preparan solos a su hora)

    /** Mañana, 7 de noviembre, en la Ciudad de México: la clase termina a las 09:00 y el pedido sale solo a las 08:45. */
    private val salidaDeManana = Salida(hora = Instant.parse("2026-11-07T15:00:00Z"), clase = "Yoga")
    private val enEspera = salidaDeManana.copy(sale = Instant.parse("2026-11-07T14:45:00Z"))

    private fun folioDeSalida(id: String = "a") = folio(id).copy(esDeSalida = true, salida = salidaDeManana)

    /** El mismo folio, ya cobrado por otra caja a las 10:21. Con `sale` espera su hora en «Por entregar», con los que salen solos. */
    private fun Folio.cobrado(salida: Salida?) = copy(
        falta = BigDecimal("0.00"), estado = "ACCEPTED", pagadoEn = Instant.parse("2026-11-06T16:21:00Z"), esDeSalida = true, salida = salida,
    )

    /** «Ahora» según el SERVIDOR: el reloj de este aparato trae otra fecha. */
    private fun relojDelServidor(ahora: Instant) {
        estado.value = estado.value.copy(desfaseDelServidorMs = ahora.toEpochMilli() - System.currentTimeMillis())
    }

    /** Lo que lee la cajera: título, texto y botón (y si el botón la lleva a «Por entregar»). */
    private fun PorPagarViewModel.avisoALaVista() = ui.value.aviso!!.copy(especifico = false)
    private fun conEntendido(titulo: String, cuerpo: String) = AvisoDeFolio(titulo, cuerpo, "Entendido", irAPorEntregar = false, especifico = false)
    private fun aPorEntregar(titulo: String, cuerpo: String) =
        AvisoDeFolio(titulo, cuerpo, "Ver en «Por entregar»", irAPorEntregar = true, especifico = false)

    @Test
    fun `cuando sale sola se dice hoy con su hora, manana o con su fecha`() {
        assertThat(cuandoSale(Instant.parse("2026-11-06T17:45:00Z"), ahora, mexico)).isEqualTo("a las 11:45")
        assertThat(cuandoSale(enEspera.sale!!, ahora, mexico)).isEqualTo("mañana a las 08:45")
        assertThat(cuandoSale(Instant.parse("2026-12-24T14:45:00Z"), ahora, mexico)).isEqualTo("el 24 dic a las 08:45")
    }

    @Test
    fun `la linea de su salida dice el dia, la hora y la clase`() {
        fun linea(hora: String, clase: String? = "Yoga") = lineaDeSalida(Salida(Instant.parse(hora), clase), ahora, mexico)
        assertThat(linea("2026-11-06T15:00:00Z")).isEqualTo("Para la salida de hoy, 09:00 · Yoga")
        assertThat(linea("2026-11-07T15:00:00Z")).isEqualTo("Para la salida de mañana, 09:00 · Yoga")
        assertThat(linea("2026-12-24T15:00:00Z")).isEqualTo("Para la salida del 24 dic, 09:00 · Yoga")
        assertThat(linea("2026-11-07T15:00:00Z", clase = null)).isEqualTo("Para la salida de mañana, 09:00")
        // Ayer no es «hoy» ni «mañana»: con su fecha.
        assertThat(linea("2026-11-05T15:00:00Z")).isEqualTo("Para la salida del 5 nov, 09:00 · Yoga")
    }

    @Test
    fun `hoy y manana son los del negocio y no los del aparato`() {
        // El aparato está en Tokio, y el negocio a un minuto de su medianoche: en UTC y en el aparato ya es el día siguiente.
        val zonaDelAparato = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Tokyo"))
        try {
            val sale = Instant.parse("2026-12-24T14:45:00Z")
            val salida = Salida(Instant.parse("2026-12-24T15:00:00Z"), "Yoga")
            val antes = Instant.parse("2026-12-24T05:59:00Z") // 23 dic, 23:59
            val despues = Instant.parse("2026-12-24T06:00:00Z") // 24 dic, 00:00
            assertThat(cuandoSale(sale, antes, mexico)).isEqualTo("mañana a las 08:45")
            assertThat(cuandoSale(sale, despues, mexico)).isEqualTo("a las 08:45")
            assertThat(lineaDeSalida(salida, antes, mexico)).isEqualTo("Para la salida de mañana, 09:00 · Yoga")
            assertThat(lineaDeSalida(salida, despues, mexico)).isEqualTo("Para la salida de hoy, 09:00 · Yoga")
            // «Mañana» también cruza el año.
            assertThat(cuandoSale(Instant.parse("2027-01-01T14:45:00Z"), Instant.parse("2027-01-01T05:59:00Z"), mexico)).isEqualTo("mañana a las 08:45")
        } finally {
            java.util.TimeZone.setDefault(zonaDelAparato)
        }
    }

    @Test
    fun `los doce meses salen en corto y en espanol`() {
        val meses = listOf("01", "02", "03", "04", "05", "06", "07", "08", "09", "10", "11", "12")
            .map { cuandoSale(Instant.parse("2027-$it-15T15:00:00Z"), ahora, mexico) }
        assertThat(meses).containsExactly(
            "el 15 ene a las 09:00", "el 15 feb a las 09:00", "el 15 mar a las 09:00", "el 15 abr a las 09:00",
            "el 15 may a las 09:00", "el 15 jun a las 09:00", "el 15 jul a las 09:00", "el 15 ago a las 09:00",
            "el 15 sep a las 09:00", "el 15 oct a las 09:00", "el 15 nov a las 09:00", "el 15 dic a las 09:00",
        ).inOrder()
    }

    @Test
    fun `Vence en N min de uno de salida solo sale en la ultima media hora`() {
        fun de(minutos: Long, salida: Salida? = salidaDeManana, sinConexion: Boolean = false) =
            vencimiento(folio("a", venceEn = ahora.plusSeconds(minutos * 60)).copy(salida = salida), ahora, sinConexion, mexico)?.texto
        assertThat(de(31)).isNull()
        assertThat(de(30)).isEqualTo("Vence en 30 min")
        assertThat(de(4)).isEqualTo("Vence en 4 min")
        // Uno sin salida, como hoy; y vencido o sin red, también el de salida.
        assertThat(de(31, salida = null)).isEqualTo("Vence en 31 min")
        assertThat(de(-1)).isEqualTo("Venció a las 10:29")
        assertThat(de(31, sinConexion = true)).isEqualTo("Vence a las 11:01")
    }

    @Test
    fun `la nota de Se prepara al llegar depende de si los hay para su salida`() {
        val deAntesDeAbrir = "Los pidieron antes de que abrieras caja. No van a cocina hasta que el cliente llegue y los cobres."
        val paraSuSalida = "Los pidieron para cuando termine su clase: cóbralos cuando pasen y salen solos a su hora."
        val normal = guardado("g1")
        val deSalida = guardado("g2").copy(salida = salidaDeManana)
        assertThat(notasAlLlegar(listOf(normal))).containsExactly(deAntesDeAbrir)
        assertThat(notasAlLlegar(listOf(deSalida))).containsExactly(paraSuSalida)
        assertThat(notasAlLlegar(listOf(deSalida, normal))).containsExactly(deAntesDeAbrir, paraSuSalida).inOrder()
        // La sección con conteo y sin renglones a la vista: como hoy.
        assertThat(notasAlLlegar(emptyList())).containsExactly(deAntesDeAbrir)
    }

    @Test
    fun `lo que espera su hora no se ofrece entregar`() {
        assertThat(sePuedeEntregar(folioDeSalida().cobrado(enEspera))).isFalse()
        // Con su salida y sin hora de salir (se devolvió completa esperando), tampoco; ya suelto llega sin ella y se entrega como cualquiera.
        assertThat(sePuedeEntregar(folioDeSalida().cobrado(salidaDeManana))).isFalse()
        assertThat(sePuedeEntregar(folioDeSalida().cobrado(null))).isTrue()
    }

    @Test
    fun yaLlegoEnEsperaDiceCuandoSaleSola() = runTest {
        val g = guardado().copy(salida = salidaDeManana)
        conGuardados(g)
        relojDelServidor(ahora)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns ResultadoYaLlego.EnEspera("o1", "W4K7", enEspera)
        val vm = vm()
        var abrio = false

        assertThat(vm.yaLlego(g) { abrio = true; true }).isNull()

        // Ni «entrégalo», ni «no hay nada por cobrar», ni «Ver en «Por entregar»».
        assertThat(vm.avisoALaVista()).isEqualTo(conEntendido("Folio W4K7", "Pagado · sale sola mañana a las 08:45"))
        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.ocupados).isEmpty()
        coVerify(exactly = 0) { folios.listar(any(), any()) }
        verify(atLeast = 1) { vigia.sondearYa() }
    }

    @Test
    fun yaLlegoEnEsperaUsaElDiaDelNegocioYLaHoraDelServidor() = runTest {
        // Negocio en Tijuana, 22:30 del 23 de diciembre: en la Ciudad de México y en UTC ya es 24.
        every { storage.getVenueTimezone() } returns "America/Tijuana"
        VenueTimeZone.invalidateCache()
        val g = guardado()
        conGuardados(g)
        relojDelServidor(Instant.parse("2026-12-24T06:30:00Z"))
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns
            ResultadoYaLlego.EnEspera("o1", "W4K7", Salida(Instant.parse("2026-12-24T17:00:00Z"), "Yoga", Instant.parse("2026-12-24T16:45:00Z")))
        val vm = vm()

        vm.yaLlego(g)

        assertThat(vm.avisoALaVista().cuerpo).isEqualTo("Pagado · sale sola mañana a las 08:45")
    }

    @Test
    fun yaLlegoEnEsperaSinHoraLegibleTampocoMandaAEntregar() = runTest {
        val g = guardado()
        conGuardados(g)
        val vm = vm()
        for (sinHora in listOf(null, salidaDeManana)) {
            coEvery { folios.yaLlego("v1", "g1", null, null) } returns ResultadoYaLlego.EnEspera("o1", "W4K7", sinHora)
            assertThat(vm.yaLlego(g)).isNull()
            assertThat(vm.avisoALaVista()).isEqualTo(conEntendido("Folio W4K7", "Pagado · sale sola a su hora"))
        }
    }

    @Test
    fun elCobroDeUnoDeSalidaLlevaSuMarca() = runTest {
        val conClase = folioDeSalida("a")
        val claseCancelada = folioDeSalida("b").copy(salida = null)
        val normal = folio("c")
        cargado(porPagar = listOf(conClase, claseCancelada, normal))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(conClase, claseCancelada, normal)))
        val vm = vm()

        assertThat(vm.cobrar(conClase)!!.folio.esDeSalida).isTrue()
        assertThat(vm.cobrar(claseCancelada)!!.folio.esDeSalida).isTrue()
        assertThat(vm.cobrar(normal)!!.folio.esDeSalida).isFalse()
    }

    @Test
    fun otraCajaLoCobroYEsperaDiceCuandoSale() = runTest {
        val ana = folioDeSalida()
        cargado(porPagar = listOf(ana))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porEntregar = listOf(ana.cobrado(enEspera))))
        coEvery { folios.leerPedido("v1", "a") } returns Result.success(ana.cobrado(enEspera))
        val vm = vm()

        assertThat(vm.cobrar(ana)).isNull()

        assertThat(vm.avisoALaVista())
            .isEqualTo(aPorEntregar("Este folio ya se pagó", "Lo cobró otra caja a las 10:21. Sale sola mañana a las 08:45."))
        verify(atLeast = 1) { vigia.sondearYa() }
    }

    @Test
    fun otraCajaLoCobroYYaSalioDiceLoDeHoy() = runTest {
        val ana = folioDeSalida()
        cargado(porPagar = listOf(ana))
        val yaSalio = ana.cobrado(null)
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porEntregar = listOf(yaSalio)))
        coEvery { folios.leerPedido("v1", "a") } returns Result.success(yaSalio)
        val vm = vm()

        assertThat(vm.cobrar(ana)).isNull()

        assertThat(vm.avisoALaVista())
            .isEqualTo(aPorEntregar("Este folio ya se pagó", "Lo cobró otra caja a las 10:21. Ya está en «Por entregar»."))
    }

    @Test
    fun otraCajaLoCobroYNoSePudoLeerNoDiceCuandoSale() = runTest {
        // La fila de la pantalla es de antes de que el SERVIDOR dijera que es de salida: lo dice la de la relectura.
        val ana = folio("a")
        cargado(porPagar = listOf(ana))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porEntregar = listOf(ana.cobrado(null))))
        coEvery { folios.leerPedido("v1", "a") } returns Result.failure(IOException("sin respuesta"))
        val vm = vm()

        assertThat(vm.cobrar(ana)).isNull()

        assertThat(vm.avisoALaVista()).isEqualTo(aPorEntregar("Este folio ya se pagó", "Lo cobró otra caja a las 10:21."))
    }

    @Test
    fun deSalidaFueraDeLasListasYSinHoraDeSalirDiceLoDeHoy() = runTest {
        // Leído por id: venció, se canceló o ya se entregó. Nadie dice que se pagó.
        val ana = folioDeSalida()
        cargado(porPagar = listOf(ana))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina())
        coEvery { folios.leerPedido("v1", "a") } returns Result.success(ana.copy(estado = "CANCELLED"))
        val vm = vm()

        assertThat(vm.cobrar(ana)).isNull()

        assertThat(vm.ui.value.aviso!!.titulo).isEqualTo("Este folio ya no está por pagar")
    }

    @Test
    fun deSalidaFueraDeLasListasYSinPoderLeerloNoInventaQuePaso() = runTest {
        // Puede estar pagado y esperando su hora: «venció, se canceló o ya se entregó» sería falso. No se sabe, y se dice.
        val ana = folioDeSalida()
        cargado(porPagar = listOf(ana))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina())
        val vm = vm()
        val textos = mapOf(
            IOException("sin respuesta") to "Sin conexión: este folio se cobra cuando vuelva la conexión.",
            BackendHttpException(503, "Servicio no disponible") to "Inténtalo de nuevo.",
        )
        for ((error, cuerpo) in textos) {
            coEvery { folios.leerPedido("v1", "a") } returns Result.failure(error)
            assertThat(vm.cobrar(ana)).isNull()
            assertThat(vm.avisoALaVista()).isEqualTo(conEntendido("No se pudo revisar el folio", cuerpo))
        }
    }

    @Test
    fun sinHoraEnLaListaElDiaSeCuentaConLaDelServidor() = runTest {
        val ana = folioDeSalida()
        cargado(porPagar = listOf(ana))
        relojDelServidor(ahora)
        coEvery { folios.listar("v1", false) } returns Result.success(pagina().copy(horaDelServidor = null))
        coEvery { folios.leerPedido("v1", "a") } returns Result.success(ana.cobrado(enEspera))
        val vm = vm()

        assertThat(vm.cobrar(ana)).isNull()

        assertThat(vm.avisoALaVista().cuerpo).isEqualTo("Lo cobró otra caja a las 10:21. Sale sola mañana a las 08:45.")
    }

    @Test
    fun yaLlegoDeUnoQueOtraCajaCobroDiceCuandoSale() = runTest {
        // El POST contestó «cóbralo» y, antes de la relectura, otra caja lo cobró: el folio provisional sabe por su guardado que es de salida.
        val g = guardado().copy(salida = salidaDeManana)
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        coEvery { folios.listar("v1", false) } returns Result.success(pagina())
        coEvery { folios.leerPedido("v1", "o1") } returns Result.success(cuenta().cobrado(enEspera))
        val vm = vm()

        assertThat(vm.yaLlego(g)).isNull()

        assertThat(vm.avisoALaVista())
            .isEqualTo(aPorEntregar("Este folio ya se pagó", "Lo cobró otra caja a las 10:21. Sale sola mañana a las 08:45."))
    }

    /** El cobro con saldo de [orderId] que el SERVIDOR sí registró y que liquidó la cuenta (la app murió antes de confirmarlo). */
    private fun saldoQueLiquido(orderId: String) {
        every { saldo.saldoDe(orderId) } returns SaldoGuardado.EnDuda(mockk())
        coEvery { saldo.resolver(orderId) } returns DesenlaceDeSaldo.Cobrado(0, 13400, "HB7T", 0)
    }

    @Test
    fun saldoQueLiquidaUnoDeSalidaDiceCuandoSale() = runTest {
        val ana = folioDeSalida()
        cargado(porPagar = listOf(ana))
        relojDelServidor(ahora)
        saldoQueLiquido("a")
        coEvery { folios.leerPedido("v1", "a") } returns Result.success(ana.cobrado(enEspera))
        val vm = vm()

        vm.abrir(ana)

        verify(exactly = 1) { despues.alConfirmarse(match { it.orderId == "a" && it.esDeSalida }) }
        assertThat(vm.avisoALaVista())
            .isEqualTo(aPorEntregar("Pagado con saldo", "El folio WA ya está pagado. Sale sola mañana a las 08:45."))
    }

    @Test
    fun saldoQueLiquidaUnoDeSalidaQueYaSalioDiceLoDeHoy() = runTest {
        val ana = folioDeSalida()
        cargado(porPagar = listOf(ana))
        saldoQueLiquido("a")
        coEvery { folios.leerPedido("v1", "a") } returns Result.success(ana.cobrado(null))
        val vm = vm()

        vm.abrir(ana)

        verify(exactly = 1) { despues.alConfirmarse(match { it.orderId == "a" && it.esDeSalida }) }
        assertThat(vm.avisoALaVista()).isEqualTo(aPorEntregar("Pagado con saldo", "El folio WA ya está pagado. Está en «Por entregar»."))
    }

    @Test
    fun saldoQueLiquidaUnoDeSalidaSinPoderLeerloIgualSeConfirma() = runTest {
        // Su papel lo saca el vigía a su hora: se confirma aunque no se haya podido leer.
        val g = guardado().copy(salida = salidaDeManana)
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        saldoQueLiquido("o1")
        coEvery { folios.leerPedido("v1", "o1") } returns Result.failure(IOException("sin respuesta"))
        val vm = vm()

        assertThat(vm.yaLlego(g)).isNull()

        verify(exactly = 1) { despues.alConfirmarse(match { it.orderId == "o1" && it.esDeSalida }) }
        assertThat(vm.avisoALaVista()).isEqualTo(aPorEntregar("Pagado con saldo", "El folio W4K7 ya está pagado."))

        // Y cuando por fin sale en «Por entregar», no se confirma otra vez.
        estado.value = estado.value.copy(porEntregar = listOf(cuenta().cobrado(null)), actualizadoEnMs = 3_000L)
        verify(exactly = 1) { despues.alConfirmarse(any()) }
    }

    @Test
    fun saldoQueLiquidaDesdeYaLlegoSabePorIdQueEsDeSalida() = runTest {
        val g = guardado()
        conGuardados(g)
        relojDelServidor(ahora)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        saldoQueLiquido("o1")
        coEvery { folios.leerPedido("v1", "o1") } returns Result.success(cuenta().cobrado(enEspera))
        val vm = vm()

        vm.yaLlego(g)

        verify(exactly = 1) { despues.alConfirmarse(match { it.orderId == "o1" && it.esDeSalida }) }
        assertThat(vm.avisoALaVista().cuerpo).isEqualTo("El folio W4K7 ya está pagado. Sale sola mañana a las 08:45.")
    }

    @Test
    fun comandaPendienteDeUnoDeSalidaVaConSuMarca() = runTest {
        // No se sabía que era de salida (ni el guardado lo decía ni se pudo leer): lo dice la primera lectura buena que lo trae.
        val g = guardado()
        conGuardados(g)
        coEvery { folios.yaLlego("v1", "g1", null, null) } returns cobrar
        saldoQueLiquido("o1")
        coEvery { folios.leerPedido("v1", "o1") } returns Result.failure(IOException("sin respuesta"))
        val vm = vm()
        vm.yaLlego(g)
        verify(exactly = 0) { despues.alConfirmarse(any()) }

        estado.value = estado.value.copy(porEntregar = listOf(cuenta().cobrado(null)), actualizadoEnMs = 3_000L)

        verify(exactly = 1) { despues.alConfirmarse(match { it.orderId == "o1" && it.esDeSalida }) }
    }

    // «Salen solos a su hora» y «Preparar ya»

    /** Pagado y esperando: sale [minutos] después (o antes) de las 08:45 de mañana. */
    private fun espera(id: String, minutos: Long = 0) = folioDeSalida(id).cobrado(enEspera.copy(sale = enEspera.sale!!.plusSeconds(minutos * 60)))

    /** Se devolvió completa mientras esperaba: sigue con su salida, sin hora de salir, los segundos que tarda el SERVIDOR en cerrarla. */
    private fun devueltaEsperando(id: String) = folioDeSalida(id).cobrado(salidaDeManana).copy(marca = MarcaDeCierre.DEVUELTO)

    private fun porEntregarYa(id: String, estado: String = "ACCEPTED") = folio(id, falta = "0.00", estado = estado)

    @Test
    fun `Por entregar va en dos grupos y los que esperan por su hora`() = runTest {
        cargado(porEntregar = listOf(espera("s2", 30), porEntregarYa("leo"), devueltaEsperando("d"), espera("s1"), porEntregarYa("sofi", "READY")))
        val vm = vm()

        assertThat(vm.ui.value.yaTocaEntregar.map { it.orderId }).containsExactly("leo", "sofi").inOrder()
        // La devuelta no trae a qué hora sale: va por la de su salida (09:00).
        assertThat(vm.ui.value.salenSolos.map { it.orderId }).containsExactly("s1", "d", "s2").inOrder()

        // «Cargar más» trae de los dos: cada uno a su grupo.
        estado.value = estado.value.copy(porEntregar = estado.value.porEntregar + espera("s0", -60) + porEntregarYa("eva"))
        assertThat(vm.ui.value.yaTocaEntregar.map { it.orderId }).containsExactly("leo", "sofi", "eva").inOrder()
        assertThat(vm.ui.value.salenSolos.map { it.orderId }).containsExactly("s0", "s1", "d", "s2").inOrder()
    }

    @Test
    fun `con mas de una pagina los numeros de los dos grupos son los del SERVIDOR`() = runTest {
        cargado(porEntregar = listOf(porEntregarYa("leo"), espera("s1")))
        estado.value = estado.value.copy(counts = ConteoDeFolios(porPagar = 0, porEntregar = 150, enEspera = 40))
        val vm = vm()
        assertThat(vm.ui.value.numeroPorEntregar to vm.ui.value.numeroEnEspera).isEqualTo(110 to 40)

        estado.value = estado.value.copy(porEntregar = estado.value.porEntregar + espera("s2", 30) + porEntregarYa("eva"))
        assertThat(vm.ui.value.numeroPorEntregar to vm.ui.value.numeroEnEspera).isEqualTo(110 to 40)
    }

    @Test
    fun `la busqueda encuentra en los dos grupos`() = runTest {
        val leo = porEntregarYa("leo").copy(folio = "W8M2C", nombre = "Leo")
        val ana = espera("a").copy(folio = "W7K3P")
        cargado(porEntregar = listOf(ana, leo))
        val vm = vm()

        vm.buscar("7k3")
        assertThat(vm.ui.value.salenSolos).containsExactly(ana)
        assertThat(vm.ui.value.yaTocaEntregar).isEmpty()
        assertThat(muestraSinResultados(vm.ui.value)).isFalse()

        vm.buscar("leo")
        assertThat(vm.ui.value.yaTocaEntregar).containsExactly(leo)
        assertThat(vm.ui.value.salenSolos).isEmpty()
    }

    @Test
    fun `con un SERVIDOR viejo Por entregar queda como hoy`() = runTest {
        cargado(porEntregar = listOf(porEntregarYa("leo"), porEntregarYa("sofi", "READY")))
        val ui = vm().ui.value
        assertThat(ui.yaTocaEntregar).isEqualTo(ui.porEntregar)
        assertThat(ui.salenSolos).isEmpty()
        assertThat(ui.numeroPorEntregar to ui.numeroEnEspera).isEqualTo(2 to 0)
    }

    @Test
    fun `Preparar ya lo manda, avisa y despierta al vigia`() = runTest {
        val ana = espera("a")
        cargado(porEntregar = listOf(ana, espera("b", 30)))
        coEvery { folios.prepararYa("v1", "a", null) } returns Result.success(Unit)
        val vm = vm()
        vm.abrir(ana)

        vm.prepararYa(ana)

        assertThat(vm.ui.value.toast).isEqualTo("WA se está preparando")
        assertThat(vm.ui.value.aviso).isNull()
        assertThat(vm.ui.value.seleccionado).isNull()
        assertThat(vm.ui.value.ocupados).isEmpty()
        // Sube en ese mismo toque, ya suelto, y los dos números con él.
        assertThat(vm.ui.value.yaTocaEntregar).containsExactly(ana.copy(salida = null))
        assertThat(vm.ui.value.salenSolos.map { it.orderId }).containsExactly("b")
        assertThat(vm.ui.value.numeroPorEntregar to vm.ui.value.numeroEnEspera).isEqualTo(1 to 1)
        coVerifyOrder {
            // Ruling 69: ANTES de mandarlo, como «Abrir y cobrar»: si su papel no sale en esta terminal, la banda lo dice.
            vigia.abiertoAqui("a", "WA")
            folios.prepararYa("v1", "a", null)
            vigia.sondearYa()
        }
        // El papel lo saca el vigía de una lectura fresca, nunca esta respuesta.
        coVerify(exactly = 0) { folios.reclamarImpresion(any(), any()) }
    }

    @Test
    fun `el adelantado sube en el mismo toque y no sale dos veces cuando el SERVIDOR ya lo trae suelto`() = runTest {
        val ana = espera("a")
        val suelto = ana.copy(salida = null)
        cargado(porEntregar = listOf(ana))
        coEvery { folios.prepararYa("v1", "a", null) } returns Result.success(Unit)
        val vm = vm()
        fun aLaVista() = vm.ui.value.run { Triple(yaTocaEntregar, salenSolos, numeroPorEntregar to numeroEnEspera) }
        val arriba = Triple(listOf(suelto), emptyList<Folio>(), 1 to 0)

        vm.prepararYa(ana)
        assertThat(aLaVista()).isEqualTo(arriba)
        assertThat(sePuedeEntregar(vm.ui.value.yaTocaEntregar.single())).isTrue()

        // Una lectura que salió antes de mandarlo todavía lo trae (y lo cuenta) esperando: no regresa abajo con su botón.
        estado.value = estado.value.copy(actualizadoEnMs = 2_000L)
        assertThat(aLaVista()).isEqualTo(arriba)

        // La buena ya lo trae suelto: una sola vez, y los números son los del SERVIDOR.
        estado.value = estado.value.copy(porEntregar = listOf(suelto), counts = ConteoDeFolios(0, 1), actualizadoEnMs = 3_000L)
        assertThat(aLaVista()).isEqualTo(arriba)
    }

    @Test
    fun `si la red se cae tras Preparar ya el pedido sigue arriba y los numeros cuadran`() = runTest {
        val leo = porEntregarYa("leo")
        val ana = espera("a")
        val beto = espera("b", 30)
        cargado(porEntregar = listOf(leo, ana, beto))
        coEvery { folios.prepararYa("v1", "a", null) } returns Result.success(Unit)
        val vm = vm()
        vm.prepararYa(ana)

        // Se cae antes de la lectura siguiente: la lista que queda a la vista es la de antes de mandarlo.
        estado.value = estado.value.copy(sinConexion = true)

        assertThat(vm.ui.value.yaTocaEntregar).containsExactly(leo, ana.copy(salida = null)).inOrder()
        assertThat(vm.ui.value.salenSolos).containsExactly(beto)
        assertThat(vm.ui.value.numeroPorEntregar to vm.ui.value.numeroEnEspera).isEqualTo(2 to 1)

        // Y abierto dice lo mismo: ya no espera su hora.
        vm.abrir(ana)
        assertThat(vm.ui.value.seleccionado).isEqualTo(ana.copy(salida = null))
    }

    @Test
    fun `Listo y Entregado sacan al adelantado aunque la lista siga atrasada`() = runTest {
        val ana = espera("a")
        val beto = espera("b", 30)
        coEvery { folios.prepararYa("v1", "a", null) } returns Result.success(Unit)
        coEvery { folios.listo("v1", "a") } returns Result.success(Unit)
        coEvery { folios.entregado("v1", "a") } returns Result.success(Unit)
        for (accion in listOf(PorPagarViewModel::listo, PorPagarViewModel::entregado)) {
            cargado(porEntregar = listOf(ana, beto))
            val vm = vm()
            fun aLaVista() = vm.ui.value.run { porEntregar to (numeroPorEntregar to numeroEnEspera) }
            vm.prepararYa(ana)

            accion(vm, vm.ui.value.yaTocaEntregar.single())
            assertThat(aLaVista()).isEqualTo(listOf(beto) to (0 to 1))

            // Una lectura de antes de adelantarlo: ni abajo esperando ni arriba otra vez.
            estado.value = estado.value.copy(actualizadoEnMs = 2_000L)
            assertThat(aLaVista()).isEqualTo(listOf(beto) to (0 to 1))

            // Una de después de adelantarlo y antes de entregarlo ya lo trae suelto: tampoco regresa con sus botones.
            estado.value = estado.value.copy(
                porEntregar = listOf(ana.copy(salida = null), beto), counts = ConteoDeFolios(0, 2, enEspera = 1), actualizadoEnMs = 3_000L,
            )
            assertThat(vm.ui.value.porEntregar).containsExactly(beto)
        }
    }

    @Test
    fun `sin el PIN Preparar ya ni se manda ni se anota para avisar de su papel`() = runTest {
        val ana = espera("a")
        cargado(porEntregar = listOf(ana))
        coEvery { permisos.hasPermission("orders:update") } returns false
        val vm = vm()

        vm.prepararYa(ana)

        coVerify(exactly = 0) { folios.prepararYa(any(), any(), any()) }
        verify(exactly = 0) { vigia.abiertoAqui(any(), any()) }
        assertThat(vm.ui.value.salenSolos).containsExactly(ana)
    }

    @Test
    fun `si su hora llega mientras se manda tampoco se esconde`() = runTest {
        val ana = espera("a")
        val suelto = ana.copy(salida = null)
        val respuesta = CompletableDeferred<Result<Unit>>()
        coEvery { folios.prepararYa("v1", "a", null) } coAnswers { respuesta.await() }
        cargado(porEntregar = listOf(ana))
        val vm = vm()
        vm.prepararYa(ana)
        estado.value = estado.value.copy(porEntregar = listOf(suelto), counts = ConteoDeFolios(0, 1), actualizadoEnMs = 2_000L)
        respuesta.complete(Result.success(Unit))
        assertThat(vm.ui.value.yaTocaEntregar).containsExactly(suelto)

        // Y si la lista ya lo traía suelto cuando se tocó el renglón viejo.
        cargado(porEntregar = listOf(suelto))
        val otra = vm()
        otra.prepararYa(ana)
        assertThat(otra.ui.value.toast).isEqualTo("WA se está preparando")
        assertThat(otra.ui.value.yaTocaEntregar).containsExactly(suelto)
    }

    @Test
    fun cancelarUnoDeSalidaPorPagarLoEsconde() = runTest {
        val ana = folioDeSalida()
        cargado(porPagar = listOf(ana))
        coEvery { folios.cancelar("v1", "a") } returns Result.success(Unit)
        val vm = vm()
        vm.cancelar(ana)
        assertThat(vm.ui.value.porPagar).isEmpty()
        assertThat(vm.ui.value.numeroPorPagar).isEqualTo(0)
    }

    @Test
    fun `dos toques seguidos en Preparar ya mandan uno`() = runTest {
        val ana = espera("a")
        cargado(porEntregar = listOf(ana))
        val respuesta = CompletableDeferred<Result<Unit>>()
        coEvery { folios.prepararYa("v1", "a", null) } coAnswers { respuesta.await() }
        val vm = vm()
        vm.prepararYa(ana)
        assertThat(vm.ui.value.ocupados).containsExactly("a")
        vm.prepararYa(ana)
        respuesta.complete(Result.success(Unit))
        coVerify(exactly = 1) { folios.prepararYa(any(), any(), any()) }
    }

    @Test
    fun `Preparar ya con la respuesta perdida dice lo que trae la relectura`() = runTest {
        val ana = espera("a")
        val suelto = ana.copy(salida = null)
        val quedo = AvisoDeFolio("Folio WA", "El folio WA quedó en preparación")
        val casos = listOf(
            Result.success(suelto) to quedo,
            // Por id puede llegar suelto y todavía con su salida: lo que ya no trae es la hora de salir.
            Result.success(ana.copy(salida = salidaDeManana)) to quedo,
            Result.success(ana) to AvisoDeFolio("No se pudo mandar a preparar", "Inténtalo de nuevo."),
            Result.success(suelto.copy(estado = "READY")) to TextosPorPagar.YA_CAMBIO,
            Result.success(suelto.copy(estado = "COMPLETED", marca = MarcaDeCierre.DEVUELTO)) to TextosPorPagar.YA_CAMBIO,
            Result.success(ana.copy(marca = MarcaDeCierre.DEVOLVIENDO)) to TextosPorPagar.YA_CAMBIO,
            Result.failure<Folio>(IOException("sin respuesta")) to AvisoDeFolio("Folio WA", "Sin conexión. Estado sin confirmar."),
        )
        cargado(porEntregar = listOf(ana))
        coEvery { folios.prepararYa("v1", "a", null) } returns Result.failure(IOException("sin respuesta"))
        val vm = vm()
        for ((leido, aviso) in casos) {
            coEvery { folios.leerPedido("v1", "a") } returns leido
            vm.prepararYa(ana)
            assertThat(vm.ui.value.aviso).isEqualTo(aviso)
            assertThat(vm.ui.value.toast).isNull()
            assertThat(vm.ui.value.salenSolos).containsExactly(ana)
            vm.cerrarAviso()
        }
        // Pudo haberse adelantado de verdad: si su papel no sale aquí, también se avisa.
        verify(exactly = casos.size) { vigia.abiertoAqui("a", "WA") }
    }

    @Test
    fun `Preparar ya que el SERVIDOR no hace dice por que`() = runTest {
        val ana = espera("a")
        val yaNo = "Reembolsado: este pedido ya no se prepara."
        val casos = listOf(
            PedidoYaCambio("READY", null, "x") to TextosPorPagar.YA_CAMBIO,
            PedidoYaCambio("COMPLETED", MarcaDeCierre.DEVUELTO, yaNo) to AvisoDeFolio("Este folio ya cambió", yaNo),
            http("PAYMENT_REQUIRED") to TextosPorPagar.SIN_PAGAR,
            http("ORDER_NOT_FOUND") to AvisoDeFolio("No se pudo mandar a preparar", "Inténtalo de nuevo."),
        )
        cargado(porEntregar = listOf(ana))
        val vm = vm()
        for ((error, aviso) in casos) {
            coEvery { folios.prepararYa("v1", "a", null) } returns Result.failure(error)
            vm.prepararYa(ana)
            assertThat(vm.ui.value.aviso).isEqualTo(aviso)
            assertThat(vm.ui.value.toast).isNull()
            vm.cerrarAviso()
        }
    }

    @Test
    fun `sin red Preparar ya no se manda ni se guarda para despues`() = runTest {
        val ana = espera("a")
        cargado(porEntregar = listOf(ana), sinConexion = true)
        val vm = vm()
        vm.prepararYa(ana)
        estado.value = estado.value.copy(sinConexion = false)
        coVerify(exactly = 0) { folios.prepararYa(any(), any(), any()) }
        assertThat(vm.ui.value.ocupados).isEmpty()
    }

    @Test
    fun `antes de adelantarlo se pregunta con el dia y la hora de su salida`() {
        fun cuerpo(hora: String) = TextosPorPagar.prepararCuerpo(diaDeLaSalida(Salida(Instant.parse(hora), "Yoga"), ahora, mexico))
        val sigue = "Si lo mandas ahora, sale su comanda en este momento."
        assertThat(TextosPorPagar.prepararTitulo("W7K3P")).isEqualTo("¿Preparar W7K3P ya?")
        assertThat(cuerpo("2026-11-06T18:00:00Z")).isEqualTo("Es para la salida de hoy, 12:00. $sigue")
        assertThat(cuerpo("2026-11-07T15:00:00Z")).isEqualTo("Es para la salida de mañana, 09:00. $sigue")
        assertThat(cuerpo("2026-12-24T15:00:00Z")).isEqualTo("Es para la salida del 24 dic, 09:00. $sigue")
    }

    @Test
    fun `ya es su hora solo se dice sin poder leer la lista`() {
        val sale = enEspera.sale!!
        fun dice(e: EstadoDeFolios) = listOf(-60L, 0L, 60L).map { yaEsSuHoraSinRed(sale, e, sale.plusSeconds(it)) }
        assertThat(dice(EstadoDeFolios(sinConexion = true))).containsExactly(false, true, true).inOrder()
        assertThat(dice(EstadoDeFolios(desactualizado = true))).containsExactly(false, true, true).inOrder()
        assertThat(dice(EstadoDeFolios())).containsExactly(false, false, false)
    }

    @Test
    fun otraCajaLoCobroYLaListaDiceCuandoSale() = runTest {
        // La lectura por id no contestó, pero la lista ya lo trae esperando.
        val ana = folioDeSalida()
        cargado(porPagar = listOf(ana))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porEntregar = listOf(ana.cobrado(enEspera))))
        coEvery { folios.leerPedido("v1", "a") } returns Result.failure(IOException("sin respuesta"))
        val vm = vm()

        assertThat(vm.cobrar(ana)).isNull()

        assertThat(vm.avisoALaVista())
            .isEqualTo(aPorEntregar("Este folio ya se pagó", "Lo cobró otra caja a las 10:21. Sale sola mañana a las 08:45."))
    }

    // endregion

    // region — hz:77a30fe8:D2: la sucursal suspendida

    private val suspendida = "Sucursal suspendida: no se puede cobrar. Avísale al dueño."

    @Test
    fun `suspendida - Cobrar un folio no abre el cobro y dice por que`() = runTest {
        val ana = folio("7k3p")
        cargado(porPagar = listOf(ana))
        coEvery { folios.listar("v1", false) } returns Result.success(pagina(porPagar = listOf(ana)))
        every { storage.sucursalSuspendida() } returns true
        val vm = vm()
        var abrio = false

        assertThat(vm.cobrar(ana) { abrio = true }).isNull()

        assertThat(abrio).isFalse()
        assertThat(vm.ui.value.aviso?.cuerpo).isEqualTo(suspendida)
        assertThat(vm.ui.value.ocupados).isEmpty()
    }

    /** Lo ya cobrado manda: un cobro con saldo en duda se comprueba igual, y su aviso va antes que el de la suspensión. */
    @Test
    fun `P1 suspendida - un cobro con saldo en duda se comprueba primero`() = runTest {
        val ana = folio("7k3p")
        cargado(porPagar = listOf(ana))
        every { storage.sucursalSuspendida() } returns true
        every { saldo.saldoDe("7k3p") } returns SaldoGuardado.EnDuda(mockk(relaxed = true))
        coEvery { saldo.resolver("7k3p") } returns com.jaac.avoqado_tpv.features.giftcards.data.DesenlaceDeSaldo.Incierto
        val vm = vm()

        vm.cobrar(ana)

        coVerify(atLeast = 1) { saldo.resolver("7k3p") }
        assertThat(vm.ui.value.aviso).isEqualTo(TextosPorPagar.SALDO_SIN_CONFIRMAR)
    }

    @Test
    fun `suspendida - Ya llego no manda nada ni pide PIN, y deja la pantalla libre`() = runTest {
        val g = guardado()
        conGuardados(g)
        every { storage.sucursalSuspendida() } returns true
        val vm = vm()

        assertThat(vm.yaLlego(g)).isNull()

        coVerify(exactly = 0) { folios.yaLlego(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { autorizacion.paraPermiso(any(), any(), any(), any(), any(), any()) }
        assertThat(vm.ui.value.aviso?.cuerpo).isEqualTo(suspendida)
        assertThat(vm.ui.value.ocupados).isEmpty()
    }

    @Test
    fun `suspendida - Abrir y cobrar no manda cobrar la tarjeta apartada`() = runTest {
        val t1 = tarjeta("t1", folio = "W7K3P")
        conTarjetas(t1)
        every { storage.sucursalSuspendida() } returns true
        val vm = vm()

        vm.abrirYCobrar(t1)

        coVerify(exactly = 0) { folios.aceptar(any(), any(), any()) }
        assertThat(vm.ui.value.aviso?.cuerpo).isEqualTo(suspendida)
        assertThat(vm.ui.value.ocupados).isEmpty()
    }

    /** Entregar lo ya pagado no es cobrar. */
    @Test
    fun `suspendida - Listo y Entregado siguen`() = runTest {
        val leo = folio("m2c", falta = "0.00", estado = "ACCEPTED")
        cargado(porEntregar = listOf(leo))
        every { storage.sucursalSuspendida() } returns true
        coEvery { folios.entregado("v1", "m2c") } returns Result.success(Unit)
        val vm = vm()

        vm.entregado(leo)

        coVerify(exactly = 1) { folios.entregado("v1", "m2c") }
    }

    // endregion
}
