package com.jaac.avoqado_tpv.features.payment.presentation.transactions

import com.jaac.avoqado_tpv.soltarMain
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.payment.domain.processor.PaymentPostOperationsAdapter
import com.jaac.avoqado_tpv.features.payment.domain.processor.PostOperationsAdapterFactory
import com.jaac.avoqado_tpv.features.payment.domain.processor.ProcessorType
import com.jaac.avoqado_tpv.features.payment.domain.processor.UnifiedTransaction
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * D3 (encargo 0292fc, Codex r1 #3 de D1, 12-nov): la pantalla «Transacciones» del superadmin cancelaba o devolvía llamando
 * DIRECTO al adaptador de AngelPay, sin la libreta, sin el candado de «devolución pendiente» y sin registrar nada en Avoqado.
 * Una devolución hecha ahí no quedaba en Avoqado y no impedía otra por el camino normal sobre el mismo pago.
 *
 * Desde aquí la pantalla SÓLO CONSULTA: el único camino que mueve dinero de vuelta es Pagos → el pago → Reembolso
 * (`RecordAngelPayRefundUseCase`), que sí escribe la libreta, revisa los candados y registra en Avoqado.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TransaccionesSoloConsultaTest {

    private val dispatcher = StandardTestDispatcher()
    private val adapter = mockk<PaymentPostOperationsAdapter>(relaxed = true)
    private val factory = mockk<PostOperationsAdapterFactory>()

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { factory.get(any()) } returns adapter
    }

    @After fun tearDown() {
        soltarMain()
    }

    @Test fun `abrir la pantalla con una referencia ya no devuelve ni cancela nada`() = runTest(dispatcher) {
        // La ruta vieja aceptaba `autoRefundReference` y, al encontrar la venta en el historial, la devolvía sola.
        coEvery { adapter.getTransactionHistory(any()) } returns Result.success(listOf(venta("ref-A")))
        val vm = PaymentTransactionsViewModel(
            SavedStateHandle(mapOf("processorType" to "ANGELPAY", "autoRefundReference" to "ref-A")),
            factory,
        )
        try {
            advanceUntilIdle()
            coVerify(exactly = 0) { adapter.refundTransaction(any(), any(), any(), any()) }
            coVerify(exactly = 0) { adapter.cancelTransaction(any(), any(), any(), any()) }
            assertThat(vm.uiState.value.transactions).hasSize(1)
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test fun `dos toques en Imprimir son un ticket y un toque cuando ya termino saca otro`() = runTest(dispatcher) {
        coEvery { adapter.getTransactionHistory(any()) } returns Result.success(listOf(venta("ref-A")))
        val seguir = CompletableDeferred<Unit>()
        coEvery { adapter.printTicket(any()) } coAnswers { seguir.await(); Result.success(Unit) }
        val vm = PaymentTransactionsViewModel(SavedStateHandle(mapOf("processorType" to "ANGELPAY")), factory)
        try {
            advanceUntilIdle()
            repeat(3) { vm.printTicket(venta("ref-A")); advanceUntilIdle() }
            coVerify(exactly = 1) { adapter.printTicket(any()) }

            seguir.complete(Unit)
            advanceUntilIdle()
            vm.printTicket(venta("ref-A"))
            advanceUntilIdle()
            coVerify(exactly = 2) { adapter.printTicket(any()) }
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test fun `D1 mientras un ticket va en camino la pantalla sabe cual es y al terminar o fallar lo suelta`() = runTest(dispatcher) {
        coEvery { adapter.getTransactionHistory(any()) } returns Result.success(listOf(venta("ref-A"), venta("ref-B")))
        for ((desenlace, mensaje) in listOf(
            Result.success(Unit) to "Ticket enviado a imprimir",
            Result.failure<Unit>(Exception("La impresora está ocupada")) to "Error imprimiendo: La impresora está ocupada",
        )) {
            val seguir = CompletableDeferred<Unit>()
            coEvery { adapter.printTicket(any()) } coAnswers { seguir.await(); desenlace }
            val vm = PaymentTransactionsViewModel(SavedStateHandle(mapOf("processorType" to "ANGELPAY")), factory)
            try {
                advanceUntilIdle()
                assertThat(vm.uiState.value.imprimiendo).isNull()
                vm.printTicket(venta("ref-B"))
                assertThat(vm.uiState.value.imprimiendo).isEqualTo(venta("ref-B"))
                advanceUntilIdle()
                vm.refreshHistory()
                advanceUntilIdle()
                assertThat(vm.uiState.value.imprimiendo).isEqualTo(venta("ref-B")) // volver a consultar no lo suelta
                seguir.complete(Unit)
                advanceUntilIdle()
                assertThat(vm.uiState.value.imprimiendo).isNull()
                assertThat(vm.uiState.value.message).isEqualTo(mensaje)
            } finally {
                vm.viewModelScope.cancel()
            }
        }
    }

    @Test fun `D1 el boton del que va en camino dice Imprimiendo y ninguno se puede tocar`() {
        val pantalla = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/transactions/PaymentTransactionsScreen.kt").readText()
        assertThat(pantalla).contains("canPrint = uiState.canPrintTickets && uiState.imprimiendo == null,")
        assertThat(pantalla).contains("tx == uiState.imprimiendo -> \"Imprimiendo…\"")
        val tarjeta = pantalla.substringAfter("private fun TransactionCard(").substringAfter("onClick = onPrint,")
        assertThat(tarjeta.substringBefore("OutlinedButton(")).contains("enabled = canPrint,")
    }

    @Test fun `la pantalla y su ViewModel no llaman a cancelar ni a devolver del adaptador`() {
        val base = "src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/transactions"
        val viewModel = File("$base/PaymentTransactionsViewModel.kt").readText()
        val pantalla = File("$base/PaymentTransactionsScreen.kt").readText()
        for (fuente in listOf(viewModel, pantalla)) {
            assertThat(fuente).doesNotContain(".cancelTransaction(")
            assertThat(fuente).doesNotContain(".refundTransaction(")
            assertThat(fuente).doesNotContain("autoRefund")
        }
        // La tarjeta de cada venta ya no trae botones de dinero. («Cancelar» sigue existiendo, a propósito, en el diálogo de
        // correo: cierra el diálogo y no toca dinero; por eso se mira sólo la tarjeta.)
        val tarjeta = pantalla.substring(pantalla.indexOf("private fun TransactionCard("))
        assertThat(tarjeta).doesNotContain("Text(\"Cancelar\")")
        assertThat(tarjeta).doesNotContain("Text(\"Devolver\")")
        assertThat(tarjeta).doesNotContain("onCancel")
        assertThat(tarjeta).doesNotContain("onRefund")
        // Y le dice al superadmin por dónde sí se devuelve (texto escrito aquí, no la constante: así esta prueba compila
        // también contra el código viejo y su rojo es por el defecto, no por una referencia que no existe).
        assertThat(pantalla).contains(
            "Aquí sólo se consulta. Para cancelar o reembolsar una venta, entra con un usuario del negocio a Pagos, abre el pago y usa Reembolso: así queda registrado en Avoqado."
        )
    }

    @Test fun `la ruta ya no acepta una referencia para devolver sola`() {
        val rutas = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/navigation/NavRoute.kt").readText()
        val navegacion = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/navigation/AppNavigation.kt").readText()
        assertThat(rutas).doesNotContain("autoRefundReference")
        assertThat(navegacion).doesNotContain("autoRefundReference")
    }

    private fun venta(ref: String) = UnifiedTransaction(
        processorType = ProcessorType.ANGELPAY,
        reference = ref, amount = 100.0, authorizationCode = "123", status = "APPROVED",
        cardType = "VISA", last4 = "1234", cardBin = "411111", entryMode = "CHIP",
        date = "2026-11-13", time = "10:00", operationType = "SALE", merchantName = "Negocio A",
        affiliation = "123", terminal = "N86", folio = "1", waiter = "Ana", tip = 0.0,
        issuingBank = null, cardMethod = "CREDIT", creationDate = "2026-11-13", aid = null, arqc = null,
        postOperationType = null, postOperationReference = null, postOperationAuthorization = null,
        postOperationStatus = null,
    )
}
