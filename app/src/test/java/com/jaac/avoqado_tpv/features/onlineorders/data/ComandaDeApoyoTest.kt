package com.jaac.avoqado_tpv.features.onlineorders.data

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.printer.ComandaNoEmpezada
import com.jaac.avoqado_tpv.core.printer.PrinterManager
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio
import com.jaac.avoqado_tpv.features.onlineorders.domain.FolioModificador
import com.jaac.avoqado_tpv.features.onlineorders.domain.FolioProducto
import com.jaac.avoqado_tpv.features.ordering.domain.OrderItem
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext

/**
 * La comanda de apoyo de un folio ya cobrado (P4, decisión 18 del diseño): reclama, imprime y confirma sólo si el papel salió.
 * Nadie la vigila: sin impresora, con el reclamo perdido o con el papel fallido no hace nada más y el folio sigue en «Por entregar».
 */
class ComandaDeApoyoTest {

    private val folios = mockk<FoliosRepository>()
    private val impresora = mockk<PrinterManager>()
    private val comanda = ComandaDeApoyo(folios, impresora)

    private val folio = ComandaDeFolio(
        orderId = "ord-1",
        orderNumber = "W7K3P",
        nombre = "Ana",
        nota = "sin azúcar, por favor",
        renglones = listOf(
            FolioProducto("Latte", 2, "tibio", listOf(FolioModificador("Leche de almendra", 1), FolioModificador("Shot extra", 2))),
            FolioProducto("Croissant", 1, null, emptyList()),
        ),
    )

    private fun imprime(resultado: Result<Unit>) {
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns resultado
    }

    @Before
    fun setUp() {
        every { impresora.isPrinterAvailable() } returns true
        coEvery { folios.reclamarImpresion("v1", "ord-1") } returns Result.success(ReclamoDeComanda(true))
        coEvery { folios.confirmarImpresion("v1", "ord-1") } returns Result.success(true)
        imprime(Result.success(Unit))
    }

    @Test
    fun `con impresora reclama, imprime y confirma, en ese orden`() = runTest {
        comanda.intentar("v1", folio)

        coVerifyOrder {
            folios.reclamarImpresion("v1", "ord-1")
            impresora.printKitchenTicket("W7K3P", null, any(), null, "Ana", "sin azúcar, por favor", true, any(), any())
            folios.confirmarImpresion("v1", "ord-1")
        }
    }

    @Test
    fun `la comanda lleva cada renglon con su cantidad, sus extras y su nota, sin precios`() = runTest {
        val renglones = slot<List<OrderItem>>()
        every { impresora.printKitchenTicket(any(), any(), capture(renglones), any(), any(), any(), true, any(), any()) } returns Result.success(Unit)

        comanda.intentar("v1", folio)

        assertThat(renglones.captured.map { "${it.quantity}x ${it.productName}" }).containsExactly("2x Latte", "1x Croissant").inOrder()
        assertThat(renglones.captured[0].modifiers.map { it.name }).containsExactly("Leche de almendra", "2x Shot extra").inOrder()
        assertThat(renglones.captured[0].notes).isEqualTo("tibio")
        assertThat(renglones.captured[1].modifiers).isEmpty()
        assertThat(renglones.captured.all { it.orderId == "ord-1" }).isTrue()
    }

    @Test
    fun `D7 el paquete de clases no va a la cocina y lo demas si`() = runTest {
        val renglones = slot<List<OrderItem>>()
        every { impresora.printKitchenTicket(any(), any(), capture(renglones), any(), any(), any(), true, any(), any()) } returns Result.success(Unit)

        comanda.intentar("v1", folio.copy(renglones = listOf(FolioProducto("5 clases", 1, null, emptyList(), esPaquete = true)) + folio.renglones))

        assertThat(renglones.captured.map { it.productName }).containsExactly("Latte", "Croissant").inOrder()
    }

    @Test
    fun `D7 un folio de puros paquetes no reclama ni saca papel`() = runTest {
        val resultado = comanda.intentar("v1", folio.copy(renglones = listOf(FolioProducto("5 clases", 1, null, emptyList(), esPaquete = true))))

        assertThat(resultado).isEqualTo(ResultadoDeComanda.OTRA_CAJA)
        coVerify(exactly = 0) { folios.reclamarImpresion(any(), any()) }
        verify(exactly = 0) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `si printKitchenTicket devuelve failure no confirma y el folio sigue en Por entregar`() = runTest {
        imprime(Result.failure(Exception("Error al imprimir comanda (código: 2)")))

        comanda.intentar("v1", folio)

        coVerify(exactly = 1) { folios.reclamarImpresion("v1", "ord-1") }
        coVerify(exactly = 0) { folios.confirmarImpresion(any(), any()) }
    }

    @Test
    fun `sin impresora no intenta nada`() = runTest {
        every { impresora.isPrinterAvailable() } returns false

        comanda.intentar("v1", folio)

        coVerify(exactly = 0) { folios.reclamarImpresion(any(), any()) }
        verify(exactly = 0) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { folios.confirmarImpresion(any(), any()) }
    }

    @Test
    fun `reclamo perdido no imprime`() = runTest {
        coEvery { folios.reclamarImpresion("v1", "ord-1") } returns Result.success(ReclamoDeComanda(false))

        comanda.intentar("v1", folio)

        verify(exactly = 0) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { folios.confirmarImpresion(any(), any()) }
    }

    @Test
    fun `sin red al reclamar no imprime`() = runTest {
        coEvery { folios.reclamarImpresion("v1", "ord-1") } returns Result.failure(IOException("sin red"))

        comanda.intentar("v1", folio)

        verify(exactly = 0) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { folios.confirmarImpresion(any(), any()) }
    }

    @Test
    fun `un fallo de la impresora que truena no sale de la comanda`() = runTest {
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } throws IllegalStateException("SDK")

        comanda.intentar("v1", folio)

        coVerify(exactly = 0) { folios.confirmarImpresion(any(), any()) }
    }

    @Test
    fun `Ruling 9 con posibleRepetida la comanda dice POSIBLE REPETIDA arriba`() = runTest {
        coEvery { folios.reclamarImpresion("v1", "ord-1") } returns Result.success(ReclamoDeComanda(true, posibleRepetida = true))
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns Result.success(Unit)

        comanda.intentar("v1", folio)

        verify(exactly = 1) { impresora.printKitchenTicket("W7K3P", null, any(), null, "Ana", "sin azúcar, por favor", true, true, any()) }
        coVerify(exactly = 1) { folios.confirmarImpresion("v1", "ord-1") }
    }

    @Test
    fun `D661 intentar dice si salio, si la tiene otra caja o si no salio aqui`() = runTest {
        assertThat(comanda.intentar("v1", folio)).isEqualTo(ResultadoDeComanda.IMPRESA)

        coEvery { folios.reclamarImpresion("v1", "ord-1") } returns Result.success(ReclamoDeComanda(false))
        assertThat(comanda.intentar("v1", folio)).isEqualTo(ResultadoDeComanda.OTRA_CAJA)

        // Otra terminal: en ésta su papel ya salió, y no se intenta de nuevo (hz:a5bfc2b4:D1).
        coEvery { folios.reclamarImpresion("v1", "ord-1") } returns Result.success(ReclamoDeComanda(true))
        imprime(Result.failure(Exception("Error al imprimir comanda (código: 2)")))
        assertThat(ComandaDeApoyo(folios, impresora).intentar("v1", folio)).isEqualTo(ResultadoDeComanda.NO_SALIO)

        every { impresora.isPrinterAvailable() } returns false
        assertThat(comanda.puedeImprimir()).isFalse()
        assertThat(comanda.intentar("v1", folio)).isEqualTo(ResultadoDeComanda.NO_SALIO)
    }

    /** hz:a5bfc2b4:D1: un 403 es de quien tiene la sesión, no de otra caja; lo demás que impide reclamar sigue como estaba. */
    @Test
    fun `sin permiso para imprimir no salio aqui y cualquier otro reclamo fallido sigue siendo de otra caja`() = runTest {
        fun http(codigo: Int) = Result.failure<ReclamoDeComanda>(BackendHttpException(statusCode = codigo, message = "HTTP $codigo"))
        val casos = listOf(
            http(403) to ResultadoDeComanda.SIN_PERMISO,
            http(401) to ResultadoDeComanda.OTRA_CAJA,
            http(404) to ResultadoDeComanda.OTRA_CAJA,
            http(409) to ResultadoDeComanda.OTRA_CAJA,
            http(500) to ResultadoDeComanda.OTRA_CAJA,
            Result.failure<ReclamoDeComanda>(IOException("sin red")) to ResultadoDeComanda.OTRA_CAJA,
            Result.success(ReclamoDeComanda(false)) to ResultadoDeComanda.OTRA_CAJA,
        )
        for ((reclamo, esperado) in casos) {
            coEvery { folios.reclamarImpresion("v1", "ord-1") } returns reclamo
            assertWithMessage("$reclamo").that(comanda.intentar("v1", folio)).isEqualTo(esperado)
        }
        verify(exactly = 0) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { folios.confirmarImpresion(any(), any()) }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // hz:a5bfc2b4:D1: lo que ya salió aquí no se vuelve a imprimir solo: se confirma.
    // ═══════════════════════════════════════════════════════════════════════════

    private val sinRed = Result.failure<Boolean>(IOException("sin red"))
    private fun http(codigo: Int) = Result.failure<Boolean>(BackendHttpException(statusCode = codigo, message = "HTTP $codigo"))
    private fun papeles(cuantos: Int) =
        verify(exactly = cuantos) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }

    /** La confirmación de cada pedido contesta [respuesta]; lo que se confirmó queda aquí, en orden. */
    private val confirmados = mutableListOf<String>()
    private fun confirma(respuesta: () -> Result<Boolean>) {
        coEvery { folios.reclamarImpresion(any(), any()) } returns Result.success(ReclamoDeComanda(true))
        coEvery { folios.confirmarImpresion(any(), any()) } answers { confirmados += "${firstArg<String>()}/${secondArg<String>()}"; respuesta() }
    }

    @Test
    fun `si la confirmacion se queda sin respuesta la siguiente vuelta la manda otra vez y ya no insiste`() = runTest {
        for (perdida in listOf(sinRed, http(500), http(503))) {
            val caja = ComandaDeApoyo(folios, impresora)
            confirmados.clear()
            confirma { perdida }
            assertThat(caja.intentar("v1", folio)).isEqualTo(ResultadoDeComanda.IMPRESA)
            caja.confirmarPendientes("v1")
            assertWithMessage("$perdida").that(confirmados).hasSize(2)

            confirma { Result.success(true) }
            caja.confirmarPendientes("v1")
            caja.confirmarPendientes("v1")
            assertWithMessage("$perdida: contestada, ya no se insiste").that(confirmados).hasSize(3)
        }
        papeles(3) // uno por caja
    }

    @Test
    fun `lo que ya salio aqui y el servidor vuelve a pedir se reclama y se confirma sin otro papel`() = runTest {
        confirma { sinRed }
        comanda.intentar("v1", folio)
        confirma { Result.success(true) }

        assertThat(comanda.intentar("v1", folio)).isEqualTo(ResultadoDeComanda.IMPRESA)
        papeles(1)
        coVerify(exactly = 2) { folios.reclamarImpresion("v1", "ord-1") }
        assertThat(confirmados).containsExactly("v1/ord-1", "v1/ord-1")

        // Si esa confirmación también se pierde, sigue pendiente; y si el SERVIDOR la pide después de haber contestado, tampoco sale otra.
        confirma { sinRed }
        assertThat(comanda.intentar("v1", folio)).isEqualTo(ResultadoDeComanda.IMPRESA)
        comanda.confirmarPendientes("v1")
        assertThat(confirmados).hasSize(4)
        papeles(1)
    }

    @Test
    fun `mientras la confirmacion no contesta tampoco sale otra`() = runTest {
        val caja = ComandaDeApoyo(folios, impresora, EmptyCoroutineContext) { 0L }
        val colgada = CompletableDeferred<Result<Boolean>>()
        coEvery { folios.confirmarImpresion("v1", "ord-1") } coAnswers { colgada.await() }
        val veces = List(2) { async { caja.intentar("v1", folio) }.also { runCurrent() } }
        try {
            papeles(1)
        } finally {
            colgada.complete(Result.success(true)) // `intentar` no se cancela: sin respuesta, una falla de aquí se quedaría esperando
        }
        assertThat(veces.awaitAll()).containsExactly(ResultadoDeComanda.IMPRESA, ResultadoDeComanda.IMPRESA)
        papeles(1)
    }

    @Test
    fun `si el servidor contesta que no, tambien es respuesta y no se insiste`() = runTest {
        for (contesta in listOf(Result.success(false), http(400), http(403), http(404), Result.failure(PedidoYaCambio("COMPLETED", null, "ya cambió")))) {
            val caja = ComandaDeApoyo(folios, impresora)
            confirmados.clear()
            confirma { contesta }
            caja.intentar("v1", folio)
            caja.confirmarPendientes("v1")
            assertWithMessage("$contesta").that(confirmados).hasSize(1)
        }
    }

    @Test
    fun `el papel que no salio no se confirma despues y se vuelve a intentar`() = runTest {
        confirma { Result.success(true) }
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns Result.failure(Exception("sin papel"))
        assertThat(comanda.intentar("v1", folio)).isEqualTo(ResultadoDeComanda.NO_SALIO)
        comanda.confirmarPendientes("v1")
        assertThat(confirmados).isEmpty()

        imprime(Result.success(Unit))
        assertThat(comanda.intentar("v1", folio)).isEqualTo(ResultadoDeComanda.IMPRESA)
        papeles(2)
    }

    @Test
    fun `con el servidor colgado y varias pendientes se espera una sola por vuelta`() = runTest {
        confirma { sinRed }
        for (id in listOf("a", "b", "c")) comanda.intentar("v1", folio.copy(orderId = id))
        confirmados.clear()

        comanda.confirmarPendientes("v1")
        assertThat(confirmados).containsExactly("v1/a")

        confirma { Result.success(true) }
        comanda.confirmarPendientes("v1")
        assertThat(confirmados).containsExactly("v1/a", "v1/a", "v1/b", "v1/c").inOrder()
    }

    @Test
    fun `solo se confirman las del negocio de la sesion y las del otro esperan a que regrese`() = runTest {
        confirma { sinRed }
        comanda.intentar("v1", folio)
        comanda.intentar("v2", folio.copy(orderId = "ord-2"))
        confirmados.clear()
        confirma { Result.success(true) }

        comanda.confirmarPendientes("v2")
        assertThat(confirmados).containsExactly("v2/ord-2")
        comanda.confirmarPendientes("v1")
        assertThat(confirmados).containsExactly("v2/ord-2", "v1/ord-1").inOrder()
    }

    @Test
    fun `recuerda los ultimos 200 papeles`() = runTest {
        confirma { Result.success(true) }
        for (n in 1..201) comanda.intentar("v1", folio.copy(orderId = "p$n"))
        papeles(201)

        comanda.intentar("v1", folio.copy(orderId = "p2")) // el más viejo de los 200
        papeles(201)
        comanda.intentar("v1", folio.copy(orderId = "p1")) // ya no se acuerda: sale otra
        papeles(202)
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // D661 · Ruling 50: un reclamo que envejeció esperando la impresora (ocupada, sin papel, otra comanda) ya no se imprime.
    // ═══════════════════════════════════════════════════════════════════════════

    private var monotonico = 0L
    private val conReloj = ComandaDeApoyo(folios, impresora) { monotonico }

    /** La impresora queda libre [espera] ms después y, ya libre, pregunta si todavía toca (como el PrinterManager de verdad). */
    private fun impresoraQueTarda(espera: Long) {
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            monotonico += espera
            if (arg<(() -> Boolean)?>(8)?.invoke() == false) Result.failure(ComandaNoEmpezada()) else Result.success(Unit)
        }
    }

    @Test
    fun `Ruling 50 un reclamo de 75 s al soltarse la impresora no se imprime ni se confirma - uno mas joven sale como hoy`() = runTest {
        impresoraQueTarda(75_000)
        assertThat(conReloj.intentar("v1", folio, edadMaximaDelReclamo = 75_000)).isEqualTo(ResultadoDeComanda.RECLAMO_VENCIDO)
        coVerify(exactly = 0) { folios.confirmarImpresion(any(), any()) }

        impresoraQueTarda(74_999)
        assertThat(conReloj.intentar("v1", folio, edadMaximaDelReclamo = 75_000)).isEqualTo(ResultadoDeComanda.IMPRESA)
        coVerify(exactly = 1) { folios.confirmarImpresion("v1", "ord-1") }
    }

    @Test
    fun `Ruling 50 la edad cuenta desde que se pide el reclamo - una respuesta lenta tambien cuenta`() = runTest {
        coEvery { folios.reclamarImpresion("v1", "ord-1") } coAnswers {
            monotonico += 30_000
            Result.success(ReclamoDeComanda(true))
        }
        impresoraQueTarda(45_000)

        assertThat(conReloj.intentar("v1", folio, edadMaximaDelReclamo = 75_000)).isEqualTo(ResultadoDeComanda.RECLAMO_VENCIDO)
        coVerify(exactly = 0) { folios.confirmarImpresion(any(), any()) }
    }

    @Test
    fun `Ruling 50 sin tope - la comanda de un folio pagado en caja sale aunque haya esperado`() = runTest {
        // Nadie más la pediría (no está en `comandasPorImprimir`): se prefiere imprimir tarde a no imprimir.
        impresoraQueTarda(200_000)
        assertThat(conReloj.intentar("v1", folio)).isEqualTo(ResultadoDeComanda.IMPRESA)
        coVerify(exactly = 1) { folios.confirmarImpresion("v1", "ord-1") }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // hz:a5bfc2b4:D1: la N86 lee la tarjeta y mueve la impresora por el mismo chip. Imprimir con el lector esperando lo congeló ~33 s (23-dic).
    // ═══════════════════════════════════════════════════════════════════════════

    private var lectorEnUso = false
    private val conLector = ComandaDeApoyo(folios, impresora, EmptyCoroutineContext, { lectorEnUso }) { monotonico }

    @Test
    fun `con el lector esperando una tarjeta ni se reclama ni se imprime, y sale en cuanto se suelta`() = runTest {
        for (tope in listOf(null, 75_000L)) {
            val conLector = ComandaDeApoyo(folios, impresora, EmptyCoroutineContext, { lectorEnUso }) { monotonico }
            lectorEnUso = true
            val pedida = async { conLector.intentar("v1", folio, tope) }
            advanceTimeBy(60_000)
            coVerify(exactly = 0) { folios.reclamarImpresion(any(), any()) }
            verify(exactly = 0) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }

            lectorEnUso = false
            assertThat(pedida.await()).isEqualTo(ResultadoDeComanda.IMPRESA)
            coVerify(exactly = 1) { folios.confirmarImpresion("v1", "ord-1") }
            io.mockk.clearMocks(folios, impresora)
            setUp()
        }
    }

    @Test
    fun `si se cierra la sesion mientras espera al lector ya no la reclama`() = runTest {
        lectorEnUso = true
        val pedida = async { conLector.intentar("v1", folio, 75_000) }
        advanceTimeBy(5_000)
        pedida.cancel()
        lectorEnUso = false
        advanceTimeBy(5_000)
        assertThat(pedida.isCancelled).isTrue()
        coVerify(exactly = 0) { folios.reclamarImpresion(any(), any()) }
    }

    @Test
    fun `si el lector se enciende con la comanda ya reclamada no arranca el papel, y sale al soltarse sin otro reclamo`() = runTest {
        impresoraQueTarda(0)
        coEvery { folios.reclamarImpresion("v1", "ord-1") } answers { lectorEnUso = true; Result.success(ReclamoDeComanda(true)) }
        val pedida = async { conLector.intentar("v1", folio, 75_000) }
        advanceTimeBy(20_000)
        coVerify(exactly = 0) { folios.confirmarImpresion(any(), any()) }

        lectorEnUso = false
        assertThat(pedida.await()).isEqualTo(ResultadoDeComanda.IMPRESA)
        coVerify(exactly = 1) { folios.reclamarImpresion("v1", "ord-1") }
    }

    @Test
    fun `el lector que se enciende justo antes de arrancar el papel lo detiene`() = runTest {
        var vueltas = 0
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            if (++vueltas == 1) lectorEnUso = true // «Tarjeta» mientras la comanda se dicta
            if (arg<(() -> Boolean)?>(8)?.invoke() == false) Result.failure(ComandaNoEmpezada()) else Result.success(Unit)
        }
        val pedida = async { conLector.intentar("v1", folio, 75_000) }
        advanceTimeBy(5_000)
        assertThat(vueltas).isEqualTo(1)

        lectorEnUso = false
        assertThat(pedida.await()).isEqualTo(ResultadoDeComanda.IMPRESA)
        assertThat(vueltas).isEqualTo(2)
    }

    @Test
    fun `si el cobro dura mas que el reclamo no sale aqui - la siguiente lectura la vuelve a pedir`() = runTest {
        impresoraQueTarda(0)
        coEvery { folios.reclamarImpresion("v1", "ord-1") } answers { lectorEnUso = true; Result.success(ReclamoDeComanda(true)) }
        val pedida = async { conLector.intentar("v1", folio, 75_000) }
        advanceTimeBy(1_000)
        monotonico += 75_000
        lectorEnUso = false

        assertThat(pedida.await()).isEqualTo(ResultadoDeComanda.RECLAMO_VENCIDO)
        coVerify(exactly = 0) { folios.confirmarImpresion(any(), any()) }
    }

    /**
     * D661 · ronda 3: el papel es bloqueante (la Nexgo espera la respuesta de su SDK sin tope). La comanda lo corre en un hilo de E/S
     * aunque la pida el hilo principal: con el papel colgado, el hilo de quien la pidió sigue libre (un hilo real, no un reloj de prueba).
     */
    @Test
    fun `el papel colgado corre fuera del hilo de quien pide la comanda y ese hilo sigue libre`() {
        runBlocking {
            val quienPide = Executors.newSingleThreadExecutor { Thread(it, "quien-pide") }.asCoroutineDispatcher()
            val empezo = CountDownLatch(1)
            val suelta = CountDownLatch(1)
            var hiloDelPapel: String? = null
            every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
                hiloDelPapel = Thread.currentThread().name
                empezo.countDown()
                suelta.await(5, TimeUnit.SECONDS)
                Result.success(Unit)
            }
            try {
                val resultado = async(quienPide) { comanda.intentar("v1", folio) }
                assertThat(empezo.await(5, TimeUnit.SECONDS)).isTrue()
                assertThat(withTimeoutOrNull(2_000) { withContext(quienPide) { "libre" } }).isEqualTo("libre")
                suelta.countDown()
                assertThat(resultado.await()).isEqualTo(ResultadoDeComanda.IMPRESA)
                assertThat(hiloDelPapel).isNotEqualTo("quien-pide")
            } finally {
                suelta.countDown()
                quienPide.close()
            }
        }
    }
}
