package com.jaac.avoqado_tpv.features.cuentas

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.features.cuentas.data.CuentaPorCobrar
import com.jaac.avoqado_tpv.features.cuentas.data.CuentasPorCobrarRepository
import com.jaac.avoqado_tpv.features.cuentas.data.PaginaDeCuentas
import com.jaac.avoqado_tpv.features.cuentas.presentation.CuentasPorCobrarViewModel
import com.jaac.avoqado_tpv.features.cuentas.presentation.TextosDeCuentas
import com.jaac.avoqado_tpv.features.cuentas.presentation.detalleDeCuenta
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder
import com.jaac.avoqado_tpv.soltarMain
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset

/** hz:0e9fdf20:D11: «Cuentas por cobrar» en la terminal: la lista, la búsqueda y lo que se revisa antes de abrir el cobro. */
@OptIn(ExperimentalCoroutinesApi::class)
class CuentasPorCobrarViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val repo = mockk<CuentasPorCobrarRepository>()
    private val storage = mockk<SecureStorage>(relaxed = true)
    private val cola = mockk<PendingPaymentDao> {
        coEvery { hayCobroSinRegistrar(any(), any()) } returns false
        coEvery { hayCobroSubiendose(any(), any()) } returns false
    }
    private val enCurso = mockk<PaymentStateHolder> { every { isCharging() } returns false }
    private val libreta = mockk<PaymentAttemptLedger> { coEvery { hayDineroEnJuegoDeLaVenta(any()) } returns false }

    private val ana = CuentaPorCobrar(
        id = "o1", orderNumber = "ORD-1", nombre = "Ana López", citaAt = Instant.parse("2026-12-25T22:30:00Z"),
        productos = listOf("Corte"), totalDeProductos = 2, falta = BigDecimal("350.00"), abiertaEn = Instant.parse("2026-12-25T18:10:00Z"),
    )

    @Before fun antes() {
        Dispatchers.setMain(dispatcher)
        every { storage.getVenueId() } returns "v1"
        every { storage.sucursalSuspendida() } returns false
        coEvery { repo.listar("v1", any()) } returns Result.success(PaginaDeCuentas(listOf(ana), 1))
        coEvery { repo.releer("v1", "o1") } returns Result.success(ana)
    }

    @After fun despues() = soltarMain()

    private val conexion = ConnectionStateManager()
    private fun vm() = CuentasPorCobrarViewModel(repo, storage, cola, enCurso, libreta, conexion)

    @Test fun `al verse lee las cuentas de la sucursal`() = runTest(dispatcher) {
        val vm = vm()
        assertThat(vm.ui.value.cuentas).isNull()
        vm.cargar()
        assertThat(vm.ui.value.cuentas).containsExactly(ana)
        assertThat(vm.ui.value.falla).isNull()
    }

    @Test fun `sin red lo dice, conserva la lista que ya se veía y se quita al volver`() = runTest(dispatcher) {
        val vm = vm()
        vm.cargar()
        coEvery { repo.listar("v1", any()) } returns Result.failure(IOException("sin red"))
        vm.cargar()
        assertThat(vm.ui.value.falla).isEqualTo(TextosDeCuentas.SIN_CONEXION)
        assertThat(vm.ui.value.cuentas).containsExactly(ana)

        coEvery { repo.listar("v1", any()) } returns Result.success(PaginaDeCuentas(listOf(ana), 1))
        vm.cargar()
        assertThat(vm.ui.value.falla).isNull()
    }

    @Test fun `mientras se ve se actualiza sola - cada 5 s sin conexión y cada 30 s con ella`() = runTest(dispatcher) {
        coEvery { repo.listar("v1", any()) } returns Result.failure(IOException("sin red"))
        val vm = vm()
        val viendo = launch { vm.mantenerAlDia() }
        assertThat(vm.ui.value.falla).isEqualTo(TextosDeCuentas.SIN_CONEXION)

        coEvery { repo.listar("v1", any()) } returns Result.success(PaginaDeCuentas(listOf(ana), 1))
        advanceTimeBy(5_001)
        assertThat(vm.ui.value.falla).isNull()
        assertThat(vm.ui.value.cuentas).containsExactly(ana)

        val beto = ana.copy(id = "o2")
        coEvery { repo.listar("v1", any()) } returns Result.success(PaginaDeCuentas(listOf(beto, ana), 2))
        advanceTimeBy(29_000)
        assertThat(vm.ui.value.cuentas).containsExactly(ana)
        advanceTimeBy(1_001)
        assertThat(vm.ui.value.cuentas).containsExactly(beto, ana)
        viendo.cancel()
    }

    @Test fun `si la conexión se va o vuelve, la lee en ese momento`() = runTest(dispatcher) {
        coEvery { repo.listar("v1", any()) } returns Result.success(PaginaDeCuentas(listOf(ana), 1))
        val vm = vm()
        val viendo = launch { vm.mantenerAlDia() }

        coEvery { repo.listar("v1", any()) } returns Result.failure(IOException("sin red"))
        conexion.setInternetConnected(false)
        advanceTimeBy(1)
        assertThat(vm.ui.value.falla).isEqualTo(TextosDeCuentas.SIN_CONEXION)

        coEvery { repo.listar("v1", any()) } returns Result.success(PaginaDeCuentas(listOf(ana), 1))
        conexion.setInternetConnected(true)
        advanceTimeBy(1)
        assertThat(vm.ui.value.falla).isNull()
        viendo.cancel()
    }

    @Test fun `un puesto sin permiso y un error del SERVIDOR no se confunden con estar sin red`() = runTest(dispatcher) {
        val vm = vm()
        coEvery { repo.listar("v1", any()) } returns Result.failure(BackendHttpException(statusCode = 403, message = "x"))
        vm.cargar()
        assertThat(vm.ui.value.falla).isEqualTo(TextosDeCuentas.SIN_PERMISO)
        coEvery { repo.listar("v1", any()) } returns Result.failure(BackendHttpException(statusCode = 500, message = "x"))
        vm.cargar()
        assertThat(vm.ui.value.falla).isEqualTo(TextosDeCuentas.NO_SE_PUDO_CARGAR)
    }

    @Test fun `buscar espera a que dejen de teclear y una respuesta vieja no pisa a la nueva`() = runTest(dispatcher) {
        val vm = vm()
        val lenta = CompletableDeferred<Unit>()
        coEvery { repo.listar("v1", "an") } coAnswers { lenta.await(); Result.success(PaginaDeCuentas(emptyList(), 0)) }
        vm.buscar("a")
        vm.buscar("an")
        advanceTimeBy(500)
        coVerify(exactly = 0) { repo.listar("v1", "a") }

        vm.buscar("ana")
        advanceTimeBy(500)
        lenta.complete(Unit)
        advanceTimeBy(500)
        assertThat(vm.ui.value.cuentas).containsExactly(ana)
        coVerify(exactly = 1) { repo.listar("v1", "ana") }
    }

    @Test fun `cobrar relee la cuenta y abre el cobro con lo que falta AHORA`() = runTest(dispatcher) {
        coEvery { repo.releer("v1", "o1") } returns Result.success(ana.copy(falta = BigDecimal("200.00")))
        val vm = vm()
        vm.cargar()
        val abiertas = mutableListOf<CuentaPorCobrar>()
        vm.cobrar(ana) { abiertas += it }
        assertThat(abiertas.single().falta).isEqualTo(BigDecimal("200.00"))
        assertThat(vm.ui.value.abriendo).isNull()
    }

    @Test fun `P1 lo que ya cobró otro aparato no se vuelve a cobrar - avisa y recarga`() = runTest(dispatcher) {
        coEvery { repo.releer("v1", "o1") } returns Result.success(null)
        val vm = vm()
        vm.cargar()
        coEvery { repo.listar("v1", any()) } returns Result.success(PaginaDeCuentas(emptyList(), 0))
        vm.cobrar(ana) { error("no debe abrir el cobro") }
        assertThat(vm.ui.value.aviso).isEqualTo(TextosDeCuentas.YA_NO_ESTA)
        assertThat(vm.ui.value.cuentas).isEmpty()
        vm.cerrarAviso()
        assertThat(vm.ui.value.aviso).isNull()
    }

    @Test fun `P1 con dinero de esta cuenta sin confirmar en la terminal no se abre otro cobro`() = runTest(dispatcher) {
        val vm = vm()
        vm.cargar()
        suspend fun aviso(): Any? {
            vm.cerrarAviso()
            vm.cobrar(ana) { error("no debe abrir el cobro") }
            return vm.ui.value.aviso
        }
        coEvery { libreta.hayDineroEnJuegoDeLaVenta("o1") } returns true
        assertThat(aviso()).isEqualTo(TextosDeCuentas.TARJETA_SIN_REGISTRAR)
        coEvery { cola.hayCobroSubiendose("v1", "o1") } returns true
        assertThat(aviso()).isEqualTo(TextosDeCuentas.SUBIENDOSE)
        coEvery { cola.hayCobroSinRegistrar("v1", "o1") } returns true
        assertThat(aviso()).isEqualTo(TextosDeCuentas.SIN_REGISTRAR)
        every { enCurso.isCharging() } returns true
        assertThat(aviso()).isEqualTo(TextosDeCuentas.EN_CURSO)
        every { enCurso.isCharging() } returns false
        coEvery { cola.hayCobroSinRegistrar("v1", "o1") } throws IllegalStateException("base ilegible")
        assertThat(aviso()).isEqualTo(TextosDeCuentas.NO_SE_PUDO_REVISAR)
        coVerify(exactly = 0) { repo.releer(any(), any()) }
    }

    @Test fun `sin red o con la sucursal suspendida no se empieza ningún cobro`() = runTest(dispatcher) {
        val vm = vm()
        vm.cargar()
        coEvery { repo.releer("v1", "o1") } returns Result.failure(IOException("sin red"))
        vm.cobrar(ana) { error("no debe abrir el cobro") }
        assertThat(vm.ui.value.aviso).isEqualTo(TextosDeCuentas.SIN_RED_PARA_COBRAR)

        every { storage.sucursalSuspendida() } returns true
        vm.cobrar(ana) { error("no debe abrir el cobro") }
        assertThat(vm.ui.value.aviso).isEqualTo(TextosDeCuentas.SUSPENDIDA)
    }

    @Test fun `P1 dos toques seguidos abren un solo cobro`() = runTest(dispatcher) {
        val contesta = CompletableDeferred<Unit>()
        coEvery { repo.releer("v1", "o1") } coAnswers { contesta.await(); Result.success(ana) }
        val vm = vm()
        vm.cargar()
        var abiertas = 0
        launch { vm.cobrar(ana) { abiertas++ } }
        assertThat(vm.ui.value.abriendo).isEqualTo("o1")
        launch { vm.cobrar(ana.copy(id = "o2")) { abiertas++ } }
        contesta.complete(Unit)
        assertThat(abiertas).isEqualTo(1)
        assertThat(vm.ui.value.abriendo).isNull()
    }

    @Test fun `el renglón dice la cita en la hora del negocio y cuántos productos faltan por nombrar`() {
        val ahora = Instant.parse("2026-12-25T18:30:00Z")
        val mexico = ZoneOffset.ofHours(-6)
        assertThat(detalleDeCuenta(ana, ahora, mexico)).isEqualTo("Cita a las 16:30 · Corte y 1 más")
        val apartada = ana.copy(citaAt = null, productos = listOf("Café", "Pan"), abiertaEn = Instant.parse("2026-12-24T18:10:00Z"))
        assertThat(detalleDeCuenta(apartada, ahora, mexico)).isEqualTo("Abierta el 24 dic a las 12:10 · Café, Pan")
        assertThat(detalleDeCuenta(ana.copy(productos = emptyList(), totalDeProductos = 0), ahora, mexico)).isEqualTo("Cita a las 16:30")
        assertThat(detalleDeCuenta(ana, ahora, mexico, "reserva")).isEqualTo("Reserva a las 16:30 · Corte y 1 más")
    }

    /** hz:4088e050:D1 */
    @Test fun `donde se reservan mesas se dice reserva, y en los demas giros o sin saberlo, cita`() {
        for ((giro, cosa) in listOf("RESTAURANT" to "reserva", " bar " to "reserva", "SALON" to "cita", "RETAIL_STORE" to "cita", null to "cita")) {
            every { storage.getVenueType() } returns giro
            assertThat(vm().cosa).isEqualTo(cosa)
        }
        assertThat(TextosDeCuentas.vacioAyuda("reserva")).isEqualTo("Al marcar que un cliente llegó a su reserva, su cuenta aparece aquí.")
    }
}
