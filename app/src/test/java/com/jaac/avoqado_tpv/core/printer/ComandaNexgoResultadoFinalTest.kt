package com.jaac.avoqado_tpv.core.printer

import com.angelpay.angelpaysdk.AngelPaySDK
import com.jaac.avoqado_tpv.features.onlineorders.data.ComandaDeApoyo
import com.jaac.avoqado_tpv.features.onlineorders.data.FoliosRepository
import com.jaac.avoqado_tpv.features.onlineorders.data.ReclamoDeComanda
import com.jaac.avoqado_tpv.features.onlineorders.data.ResultadoDeComanda
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio
import com.jaac.avoqado_tpv.features.onlineorders.domain.FolioProducto
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPaySdkGateway
import com.nexgo.oaf.apiv3.SdkResult
import com.nexgo.oaf.apiv3.device.printer.Printer
import com.nexgo.oaf.apiv3.device.printer.OnPrintListener
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = android.app.Application::class, sdk = [28])
class ComandaNexgoResultadoFinalTest {
    private val printer = mockk<Printer>(relaxed = true)
    private val gateway = AngelPaySdkGateway()
    private val folios = mockk<FoliosRepository>()
    private lateinit var manager: PrinterManager
    private val folio = ComandaDeFolio(
        "ord-1", "W5GZD", "Ana", null,
        listOf(FolioProducto("Latte", 1, null, emptyList())),
    )

    @Before fun setup() {
        mockkObject(AngelPaySDK)
        every { AngelPaySDK.getDeviceInfo() } returns null
        every { AngelPaySDK.printTicket(any()) } returns Result.success(Unit)
        every { printer.status } returns SdkResult.Printer_PaperLack
        gateway.receiptPrinterFactory = { printer }
        manager = PrinterManager(mockk(relaxed = true), mockk(relaxed = true), javax.inject.Provider { gateway })
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(manager, false)
        coEvery { folios.reclamarImpresion("v1", "ord-1") } returns Result.success(ReclamoDeComanda(true))
        coEvery { folios.confirmarImpresion("v1", "ord-1") } returns Result.success(true)
    }

    @After fun finish() = unmockkAll()

    @Test fun `una comanda sin papel no se confirma aunque el SDK acepte el envio`() = runBlocking {
        ComandaDeApoyo(folios, manager).intentar("v1", folio)

        coVerify(exactly = 1) { folios.reclamarImpresion("v1", "ord-1") }
        coVerify(exactly = 0) { folios.confirmarImpresion(any(), any()) }
        verify(exactly = 0) { printer.startPrint(any(), any()) }
        verify(exactly = 0) { AngelPaySDK.printTicket(any()) }
    }

    private fun callbackFinal(code: Int) {
        every { printer.status } returns SdkResult.Success
        val started = CountDownLatch(1)
        var callback: OnPrintListener? = null
        every { printer.startPrint(any(), any()) } answers {
            callback = secondArg()
            started.countDown()
            SdkResult.Success
        }
        val executor = Executors.newSingleThreadExecutor()
        val pending = executor.submit {
            runBlocking { ComandaDeApoyo(folios, manager).intentar("v1", folio) }
        }
        try {
            assertTrue("la comanda debe llegar a la impresora", started.await(5, TimeUnit.SECONDS))
            assertFalse("aceptar startPrint no acredita papel", pending.isDone)
            coVerify(exactly = 0) { folios.confirmarImpresion(any(), any()) }
            callback!!.onPrintResult(code)
            pending.get(5, TimeUnit.SECONDS)
            coVerify(exactly = if (code == SdkResult.Success) 1 else 0) { folios.confirmarImpresion("v1", "ord-1") }
            verify(exactly = 1) { printer.startPrint(any(), any()) }
            verify(exactly = 0) { AngelPaySDK.printTicket(any()) }
        } finally {
            callback?.onPrintResult(SdkResult.Printer_PaperLack)
            executor.shutdownNow()
        }
    }

    @Test fun `el fallo final de papel no confirma una comanda cuyo inicio fue aceptado`() {
        callbackFinal(SdkResult.Printer_PaperLack)
    }

    @Test fun `solo el callback final exitoso confirma la comanda una vez`() {
        callbackFinal(SdkResult.Success)
    }

    @Test fun `las reimpresiones conservan la negativa del SDK y no resuelven el gateway`() {
        every { AngelPaySDK.printTicket(any()) } returns Result.failure<Unit>(IllegalStateException("C219"))

        assertTrue(manager.printCashConfirmationReceipt("119.00").isFailure)
        assertTrue(manager.printKitchenTicket("W5GZD", orderItems = listOf(mockk(relaxed = true))).isFailure)

        verify(exactly = 2) { AngelPaySDK.printTicket(any()) }
        verify(exactly = 0) { printer.startPrint(any(), any()) }
    }

    @Test fun `la comanda en PAX no obtiene el proveedor de AngelPay`() {
        val provider = mockk<javax.inject.Provider<AngelPaySdkGateway>>()
        val pax = PrinterManager(mockk(relaxed = true), mockk(relaxed = true), provider)
        val hardware = mockk<ImpresoraTermica>(relaxed = true)
        every { hardware.start() } returns 0
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(pax, true)
        PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }.set(pax, lazyOf(hardware))

        assertTrue(pax.printKitchenTicket("W5GZD", orderItems = listOf(mockk(relaxed = true)), esComandaDeFolio = true).isSuccess)

        verify(exactly = 0) { provider.get() }
        verify(exactly = 0) { AngelPaySDK.printTicket(any()) }
    }

    /** D661 · Ruling 9/37: el reclamo se concedió sobre otro que venció sin confirmarse: la cocina lo lee antes que nada. */
    @Test fun `Ruling 9 una comanda posiblemente repetida dice POSIBLE REPETIDA arriba de todo`() {
        val pax = PrinterManager(mockk(relaxed = true), mockk(relaxed = true), mockk())
        val hardware = mockk<ImpresoraTermica>(relaxed = true)
        every { hardware.start() } returns 0
        val renglones = mutableListOf<String>()
        every { hardware.printStr(capture(renglones), any()) } returns Unit
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(pax, true)
        PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }.set(pax, lazyOf(hardware))

        assertTrue(pax.printKitchenTicket("W5GZD", orderItems = listOf(mockk(relaxed = true)), esComandaDeFolio = true, posibleRepetida = true).isSuccess)
        val marca = renglones.indexOfFirst { it.contains("POSIBLE REPETIDA") }
        assertTrue("la marca sale: $renglones", marca >= 0)
        assertTrue("antes del encabezado de la comanda", marca < renglones.indexOfFirst { it.contains("COMANDA DE COCINA") })
        assertTrue(renglones.any { it.contains("revisa si ya salió") })

        renglones.clear()
        assertTrue(pax.printKitchenTicket("W5GZD", orderItems = listOf(mockk(relaxed = true)), esComandaDeFolio = true).isSuccess)
        assertFalse("sin la marca, como siempre", renglones.any { it.contains("POSIBLE REPETIDA") })
    }

    /**
     * D661 · Ruling 50 (enmendado): se pregunta justo antes del ARRANQUE físico (`start()`), con todo ya dictado y la impresora en mano;
     * si ya no toca, no arranca: el dictado se tira y no sale nada.
     */
    @Test fun `Ruling 50 si ya no toca justo antes de arrancar la impresora no sale nada aunque ya este dictada`() {
        val pax = PrinterManager(mockk(relaxed = true), mockk(relaxed = true), mockk())
        val hardware = mockk<ImpresoraTermica>(relaxed = true)
        every { hardware.start() } returns 0
        val renglones = mutableListOf<String>()
        every { hardware.printStr(capture(renglones), any()) } returns Unit
        PrinterManager::class.java.getDeclaredField("esHardwarePax").apply { isAccessible = true }.setBoolean(pax, true)
        PrinterManager::class.java.getDeclaredField("impresoraPax\$delegate").apply { isAccessible = true }.set(pax, lazyOf(hardware))
        val candado = PrinterManager::class.java.getDeclaredField("candado").apply { isAccessible = true }.get(pax)!!
        var dictadosAlPreguntar = -1
        var conLaImpresora = false

        val r = pax.printKitchenTicket(
            "W5GZD", orderItems = listOf(mockk(relaxed = true)), esComandaDeFolio = true,
            sigueVigente = {
                dictadosAlPreguntar = renglones.size
                conLaImpresora = Thread.holdsLock(candado)
                false
            },
        )
        assertTrue("se pregunta ya dictada, justo antes de arrancar: $dictadosAlPreguntar", dictadosAlPreguntar > 0)
        assertTrue("con la impresora en mano", conLaImpresora)
        assertTrue("regresa ComandaNoEmpezada: ${r.exceptionOrNull()}", r.exceptionOrNull() is ComandaNoEmpezada)
        verify(exactly = 0) { hardware.start() }

        assertTrue(pax.printKitchenTicket("W5GZD", orderItems = listOf(mockk(relaxed = true)), esComandaDeFolio = true, sigueVigente = { true }).isSuccess)
        verify(exactly = 1) { hardware.start() }
    }

    /**
     * Ruling 107 (Codex r2). En la Nexgo el camino es: vigencia → preparar e iniciar la impresora → cargar los renglones → `startPrint`.
     * Si esa espera cruza el reclamo (y el SERVIDOR ya admitió la devolución), la comanda no debe arrancar. Se detiene el gateway a media
     * carga de renglones, el reloj pasa el reclamo y se suelta: cero `startPrint`, cero confirmaciones, y el desenlace de hoy.
     */
    @Test fun `Ruling 107 en la Nexgo la vigencia se decide justo antes de startPrint - un reclamo que vence cargando los renglones no sale`() {
        every { printer.status } returns SdkResult.Success
        every { printer.initPrinter() } returns SdkResult.Success
        every { printer.startPrint(any(), any()) } answers {
            secondArg<OnPrintListener>().onPrintResult(SdkResult.Success)
            SdkResult.Success
        }
        val cargando = CountDownLatch(1)
        val soltar = CountDownLatch(1)
        val primera = java.util.concurrent.atomic.AtomicBoolean(true)
        every { printer.appendPrnStr(any<String>(), any<Int>(), any<com.nexgo.oaf.apiv3.device.printer.AlignEnum>(), any<Boolean>()) } answers {
            if (primera.getAndSet(false)) {
                cargando.countDown()
                soltar.await(5, TimeUnit.SECONDS)
            }
            SdkResult.Success
        }
        val reloj = java.util.concurrent.atomic.AtomicLong(0L)
        val executor = Executors.newSingleThreadExecutor()
        val pendiente = executor.submit<ResultadoDeComanda> {
            runBlocking {
                ComandaDeApoyo(folios, manager, kotlin.coroutines.EmptyCoroutineContext) { reloj.get() }
                    .intentar("v1", folio, ComandaDeApoyo.EDAD_MAXIMA_DEL_RECLAMO_MS)
            }
        }
        try {
            assertTrue("la comanda llega a cargar renglones", cargando.await(5, TimeUnit.SECONDS))
            reloj.set(ComandaDeApoyo.EDAD_MAXIMA_DEL_RECLAMO_MS) // el reclamo envejeció mientras se cargaban (y se devolvió el pedido)
            soltar.countDown()
            assertEquals(ResultadoDeComanda.RECLAMO_VENCIDO, pendiente.get(5, TimeUnit.SECONDS))
            verify(exactly = 0) { printer.startPrint(any(), any()) }
            coVerify(exactly = 0) { folios.confirmarImpresion(any(), any()) }
        } finally {
            soltar.countDown()
            executor.shutdownNow()
        }
    }

    /**
     * La impresora de verdad por fuera: junta los renglones de cada papel y lo termina cuando la prueba lo diga. Mientras, contesta
     * «ocupada», también a lo que manda [AngelPaySDK.printTicket] (la copia de «Pagos»), que es la misma impresora.
     */
    private inner class ImpresoraALaVista {
        val papeles = java.util.concurrent.CopyOnWriteArrayList<List<String>>()
        private val enCurso = java.util.concurrent.CopyOnWriteArrayList<String>()
        private val saliendo = java.util.concurrent.LinkedBlockingQueue<OnPrintListener>()
        @Volatile private var ocupada = false

        private fun sale(papel: List<String>, alTerminar: OnPrintListener) {
            check(!ocupada) { "se encimó con otro papel" }
            ocupada = true
            papeles.add(papel)
            saliendo.add(OnPrintListener { codigo -> ocupada = false; alTerminar.onPrintResult(codigo) })
        }

        init {
            every { printer.status } returns SdkResult.Success
            every { printer.initPrinter() } answers { if (ocupada) SdkResult.Printer_Busy else SdkResult.Success }
            every { AngelPaySDK.printTicket(any()) } answers {
                sale(firstArg<com.angelpay.angelpaysdk.models.PrintTicketRequest>().body.flatMap { listOfNotNull(it.text, it.left, it.right) }) {}
                Result.success(Unit) // contesta al ENVIAR
            }
            every { printer.appendPrnStr(any<String>(), any<Int>(), any<com.nexgo.oaf.apiv3.device.printer.AlignEnum>(), any<Boolean>()) } answers {
                enCurso += firstArg<String>(); SdkResult.Success
            }
            every { printer.startPrint(any(), any()) } answers {
                sale(enCurso.toList(), secondArg()); enCurso.clear(); SdkResult.Success
            }
        }

        fun loQueSale(): OnPrintListener = checkNotNull(saliendo.poll(5, TimeUnit.SECONDS)) { "ningún papel llegó a la impresora" }
        fun nadaMasSale() = saliendo.isEmpty()
    }

    private val recibo = com.angelpay.angelpaysdk.models.PrintTicketRequest(body = listOf("RECIBO", "TOTAL").map {
        com.angelpay.angelpaysdk.models.PrintTicketItemRequest(
            type = com.angelpay.angelpaysdk.models.PrintTicketItemType.TEXT, text = it, addSpacingAfter = 0)
    })

    /** [segundo] llega con el papel de [primero] saliendo: espera su turno y salen los dos. */
    private fun elSegundoEsperaSuTurno(primero: () -> Any, segundo: () -> Any): Pair<List<Any>, List<List<String>>> {
        val impresora = ImpresoraALaVista()
        val cajera = Executors.newFixedThreadPool(2)
        try {
            val uno = cajera.submit<Any> { primero() }
            val papelDeUno = impresora.loQueSale()
            val dos = cajera.submit<Any> { segundo() }
            Thread.sleep(300)
            assertFalse("el segundo espera, no falla", dos.isDone)
            assertTrue("y no toca la impresora", impresora.nadaMasSale())
            papelDeUno.onPrintResult(SdkResult.Success)
            impresora.loQueSale().onPrintResult(SdkResult.Success)
            return listOf(uno.get(5, TimeUnit.SECONDS), dos.get(5, TimeUnit.SECONDS)) to impresora.papeles.toList()
        } finally {
            cajera.shutdownNow()
        }
    }

    private fun esElRecibo(papel: List<String>) = papel == listOf("RECIBO", "TOTAL")
    private fun esLaComanda(papel: List<String>) = papel.any { it.contains("Latte") } && papel.none { it == "RECIBO" || it == "TOTAL" }
    private val imprimirRecibo = { runBlocking { gateway.printTicket(recibo).isSuccess } }
    private val sacarComanda = { runBlocking { ComandaDeApoyo(folios, manager).intentar("v1", folio, ComandaDeApoyo.EDAD_MAXIMA_DEL_RECLAMO_MS) } }

    @Test fun `el recibo que se toca con una comanda saliendo espera y salen los dos sin mezclarse`() {
        val (desenlaces, papeles) = elSegundoEsperaSuTurno(primero = sacarComanda, segundo = imprimirRecibo)
        assertEquals(listOf(ResultadoDeComanda.IMPRESA, true), desenlaces)
        assertTrue("$papeles", papeles.size == 2 && esLaComanda(papeles[0]) && esElRecibo(papeles[1]))
    }

    /** También la del pedido recién cobrado, con su recibo delante. */
    @Test fun `la comanda que llega con un recibo saliendo espera y salen los dos sin mezclarse`() {
        val (desenlaces, papeles) = elSegundoEsperaSuTurno(primero = imprimirRecibo, segundo = sacarComanda)
        assertEquals(listOf(true, ResultadoDeComanda.IMPRESA), desenlaces)
        assertTrue("$papeles", papeles.size == 2 && esElRecibo(papeles[0]) && esLaComanda(papeles[1]))
        coVerify(exactly = 1) { folios.confirmarImpresion("v1", "ord-1") }
    }

    /** hz:a5bfc2b4:D1: con la copia o el resumen saliendo, la comanda de las 9:00 encontraba la impresora ocupada. */
    @Test fun `la copia y el resumen de Pagos hacen la misma fila que el recibo y la comanda`() {
        val pago = com.jaac.avoqado_tpv.features.payments.domain.models.Payment(
            id = "pago-1", orderId = null, orderNumber = null, venueId = "v1",
            amount = java.math.BigDecimal("90.00"), tipAmount = java.math.BigDecimal.ZERO, totalAmount = java.math.BigDecimal("90.00"),
            method = com.jaac.avoqado_tpv.features.payments.domain.models.PaymentMethod.CASH, processedBy = null,
            createdAt = java.time.Instant.parse("2026-12-22T18:00:00Z"),
            status = com.jaac.avoqado_tpv.features.payments.domain.models.PaymentStatus.COMPLETED, tableName = null,
        )
        val copia = { manager.printPaymentHistoryReceipt(pago).isSuccess }
        val resumen = { manager.printPaymentsSummary(listOf(pago), "Hoy").isSuccess }
        for ((papel, titulo) in listOf(copia to "COMPROBANTE DE PAGO", resumen to "RESUMEN DE PAGOS")) {
            fun esElPapel(renglones: List<String>) = renglones.any { it.contains(titulo) }
            for ((otro, salio, esElOtro) in listOf(
                Triple(imprimirRecibo, true, ::esElRecibo), Triple(sacarComanda, ResultadoDeComanda.IMPRESA, ::esLaComanda),
            )) {
                val (detras, papelesDetras) = elSegundoEsperaSuTurno(primero = otro, segundo = papel)
                assertEquals(listOf(salio, true), detras)
                assertTrue("$papelesDetras", papelesDetras.size == 2 && esElOtro(papelesDetras[0]) && esElPapel(papelesDetras[1]))
                val (delante, papelesDelante) = elSegundoEsperaSuTurno(primero = papel, segundo = otro)
                assertEquals(listOf(true, salio), delante)
                assertTrue("$papelesDelante", papelesDelante.size == 2 && esElPapel(papelesDelante[0]) && esElOtro(papelesDelante[1]))
            }
        }
        verify(exactly = 8) { AngelPaySDK.printTicket(any()) } // por el SDK: conserva sus candados de reimpresión (C219/C220)
    }

    @Test fun `la comanda cuyo reclamo vencio esperando el recibo no sale`() {
        val impresora = ImpresoraALaVista()
        val reloj = java.util.concurrent.atomic.AtomicLong(0L)
        val cajera = Executors.newFixedThreadPool(2)
        try {
            val delRecibo = cajera.submit<Any> { imprimirRecibo() }
            val papelDelRecibo = impresora.loQueSale()
            val comanda = cajera.submit<ResultadoDeComanda> {
                runBlocking {
                    ComandaDeApoyo(folios, manager, kotlin.coroutines.EmptyCoroutineContext) { reloj.get() }
                        .intentar("v1", folio, ComandaDeApoyo.EDAD_MAXIMA_DEL_RECLAMO_MS)
                }
            }
            Thread.sleep(300)
            assertFalse("espera su turno", comanda.isDone)
            reloj.set(ComandaDeApoyo.EDAD_MAXIMA_DEL_RECLAMO_MS)
            papelDelRecibo.onPrintResult(SdkResult.Success)
            assertEquals(ResultadoDeComanda.RECLAMO_VENCIDO, comanda.get(5, TimeUnit.SECONDS))
            assertEquals(true, delRecibo.get(5, TimeUnit.SECONDS))
            assertTrue("sólo salió el recibo: ${impresora.papeles}", impresora.papeles.size == 1 && esElRecibo(impresora.papeles.single()))
            coVerify(exactly = 0) { folios.confirmarImpresion(any(), any()) }
        } finally {
            cajera.shutdownNow()
        }
    }

    /**
     * D661 · Ruling 69 (b), ronda 3: un arranque fallido de la impresora no se queda guardado, pero tampoco se reintenta en cada uso
     * (`canPrintReceipt` se lee al pintar: sin tope, una PAX con la impresora mala reintentaba en cada recomposición). A lo más uno cada
     * [REINTENTO_DE_ARRANQUE_MS]; uno bueno se guarda.
     */
    @Test fun `Ruling 69 un arranque fallido de la impresora se reintenta a lo mas cada 30 s y uno bueno se guarda`() {
        var ahora = 1_000L
        var intentos = 0
        var arranca = false
        val impresora by lazyQueReintenta(reloj = { ahora }) {
            intentos++
            if (arranca) "PAX" else null
        }
        assertNull("la primera falla", impresora)
        assertEquals(1, intentos)

        ahora += 10_000
        arranca = true
        assertNull("a los 10 s no se intenta otra vez", impresora)
        assertNull(impresora)
        assertEquals(1, intentos)

        ahora += REINTENTO_DE_ARRANQUE_MS - 10_000
        assertEquals("a los 30 s se intenta y arranca, sin reiniciar la app", "PAX", impresora)
        assertEquals(2, intentos)

        ahora += 10 * REINTENTO_DE_ARRANQUE_MS
        assertEquals("PAX", impresora)
        assertEquals("la buena se guarda", 2, intentos)
    }
}
