package com.jaac.avoqado_tpv.features.onlineorders.presentation

import android.app.Application
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.features.giftcards.data.CobroConSaldoRepository
import com.jaac.avoqado_tpv.features.giftcards.data.SaldoGuardado
import com.jaac.avoqado_tpv.features.onlineorders.data.FoliosRepository
import com.jaac.avoqado_tpv.features.onlineorders.data.VigiaDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.EstadoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.Folio
import com.jaac.avoqado_tpv.features.onlineorders.domain.Guardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.PaginaDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.ResultadoCancelarGuardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.ResultadoYaLlego
import com.jaac.avoqado_tpv.features.onlineorders.domain.Salida
import com.jaac.avoqado_tpv.features.onlineorders.domain.TarjetaPorAbrir
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion
import com.jaac.avoqado_tpv.features.permissions.presentation.override.AutorizacionDeGerente
import com.jaac.avoqado_tpv.features.tables.presentation.cerrarPantallas
import com.jaac.avoqado_tpv.features.tables.presentation.dice
import com.jaac.avoqado_tpv.features.tables.presentation.esperar
import com.jaac.avoqado_tpv.features.tables.presentation.esperarMs
import com.jaac.avoqado_tpv.features.tables.presentation.laPantallaAhora
import com.jaac.avoqado_tpv.features.tables.presentation.laPantallaQueda
import com.jaac.avoqado_tpv.features.tables.presentation.laVentanaAhora
import com.jaac.avoqado_tpv.features.tables.presentation.nodos
import com.jaac.avoqado_tpv.features.tables.presentation.queSeTocan
import com.jaac.avoqado_tpv.features.tables.presentation.textos
import com.jaac.avoqado_tpv.features.tables.presentation.tocar
import com.jaac.avoqado_tpv.features.tables.presentation.tocarConElDedo
import com.jaac.avoqado_tpv.soltarMain
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.math.BigDecimal
import java.time.Instant

/**
 * hz:24d26862:D4 (N86, 24-dic): dos toques en el mismo punto marcaban también el pedido de abajo, que sube a ese lugar: «Entregado» a los 255 ms y
 * «Listo» a los 326. Aquí corre la pantalla con su ViewModel y se toca con el dedo: la lista se mueve, el dedo no.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = "w360dp-h1200dp-xhdpi")
class PorPagarToqueRepetidoTest {

    /** La última lectura del SERVIDOR. */
    private val lectura = MutableStateFlow(EstadoDeFolios())

    /** Lo que salió hacia el SERVIDOR, en orden. */
    private val mandados = mutableListOf<String>()
    private fun sale(que: String): Result<Unit> = Result.success(Unit).also { mandados += que }

    private val folios = mockk<FoliosRepository> {
        coEvery { listo("v1", any(), any()) } coAnswers { sale("listo ${secondArg<String>()}") }
        coEvery { entregado("v1", any(), any()) } coAnswers { sale("entregado ${secondArg<String>()}") }
        coEvery { prepararYa("v1", any(), any()) } coAnswers { sale("preparar ${secondArg<String>()}") }
        coEvery { aceptar("v1", any(), true) } coAnswers { sale("abrir ${secondArg<String>()}") }
        // Sin total aceptado, el SERVIDOR cotiza otro: sale la pregunta.
        coEvery { yaLlego("v1", any(), any(), any(), any()) } coAnswers {
            if (thirdArg<String?>() == null) ResultadoYaLlego.CambioDeTotal("84.00", "90.00", listOf("PUNTOS"), fichaInactiva = false)
            else ResultadoYaLlego.ConfirmandoPago.also { sale("cobrar ${thirdArg<String>()}") }
        }
        coEvery { cancelar("v1", any(), any()) } coAnswers { sale("cancelar ${secondArg<String>()}") }
        coEvery { cancelarGuardado("v1", any(), any()) } coAnswers {
            sale("cancelar guardado ${secondArg<String>()}")
            ResultadoCancelarGuardado.CANCELADO
        }
        coEvery { yaLlegoPagado("v1", any(), any()) } coAnswers {
            sale("llegó ${secondArg<String>()}")
            ResultadoYaLlego.ConfirmandoPago
        }
        // «Cobrar» relee el folio antes de abrir el cobro.
        coEvery { listar(any(), any(), any()) } coAnswers {
            sale("cobrar")
            Result.failure<PaginaDeFolios>(IOException("sin respuesta"))
        }
    }
    private val vigia = mockk<VigiaDeFolios>(relaxed = true) { every { estado } returns lectura }
    private val permisos = mockk<PermissionsRepository> { coEvery { hasPermission(any()) } returns true }
    private val autorizacion = mockk<AutorizacionDeGerente>()
    private val storage = mockk<SecureStorage>(relaxed = true) {
        every { getVenueId() } returns "v1"
        every { getStaffId() } returns "s1"
        every { getVenueTimezone() } returns "America/Mexico_City"
    }
    private val cola = mockk<PendingPaymentDao> {
        coEvery { hayCobroSubiendose(any(), any()) } returns false
        coEvery { hayCobroSinRegistrar(any(), any()) } returns false
    }
    private val libreta = mockk<PaymentAttemptLedger> { coEvery { hayDineroEnJuegoDeLaVenta(any()) } returns false }
    private val saldo = mockk<CobroConSaldoRepository> {
        every { saldoDe(any()) } returns SaldoGuardado.Ninguno
        every { pendientes() } returns emptyList()
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        VenueTimeZone.invalidateCache()
    }

    @After
    fun tearDown() {
        cerrarPantallas()
        soltarMain()
        VenueTimeZone.invalidateCache()
    }

    private fun porPagar(id: String) = Folio(
        orderId = id, onlineOrderId = null, folio = "W$id", estado = "PENDING_ACCEPTANCE", nombre = "Ana", telefono = null, nota = null, creadoEn = null,
        venceEn = null, total = BigDecimal("134.00"), falta = BigDecimal("134.00"), estadoDePago = null, necesitaImprimir = false, productos = emptyList(),
    )

    private fun pagado(id: String) = porPagar(id).copy(estado = "ACCEPTED", falta = BigDecimal("0.00"))

    private fun espera(id: String) =
        pagado(id).copy(salida = Salida(Instant.parse("2026-12-26T15:00:00Z"), "Yoga", sale = Instant.parse("2026-12-26T14:45:00Z")))

    private fun alLlegar(id: String) = Guardado(
        guardadoId = null, folio = "W$id", nombre = "Ana", total = BigDecimal("84.00"), productos = emptyList(), valeHasta = null, abrimos = null,
        creadoEn = null, desenlace = null, orderId = id, pagado = true,
    )

    private fun porAbrir(id: String) =
        TarjetaPorAbrir(orderId = id, folio = "W$id", nombre = "Ana", total = BigDecimal("84.00"), creadoEn = null, cobrando = false)

    private val sinNadie = EstadoDeFolios(showTile = true, actualizadoEnMs = 1_000L)

    private fun abrir(e: EstadoDeFolios): PorPagarViewModel {
        mandados.clear()
        lectura.value = e
        val vm = PorPagarViewModel(vigia, folios, permisos, storage, cola, PaymentStateHolder(), libreta, saldo, mockk(relaxed = true), autorizacion)
        nodos { PorPagarScreen(onBack = {}, onCobrar = { true }, viewModel = vm) }
        laPantallaQueda(alFrente = true)
        return vm
    }

    /** El centro del primer botón que sólo dice [texto], con la pantalla quieta: antes deja pasar un segundo y la acomoda (aquí nadie la dibuja). */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun donde(texto: String): Offset {
        laPantallaAhora().first().root!!.measureAndLayoutForTest()
        return laPantallaAhora().queSeTocan().first { listOf(it).textos() == listOf(texto) }.boundsInRoot.center
    }

    /** Dos en la misma sección y dos toques en el mismo punto: sólo cuenta el primero. Uno más, a propósito, sí marca el que subió, y una sola vez. */
    private fun repetir(boton: String, manda: String, e: EstadoDeFolios, busqueda: String = "") {
        abrir(e).buscar(busqueda)
        val dedo = donde(boton)

        tocarConElDedo(dedo)
        tocarConElDedo(dedo)
        assertWithMessage("$boton «$busqueda»").that(mandados).containsExactly("$manda a")

        assertWithMessage("el de abajo quedó bajo el dedo").that(donde(boton)).isEqualTo(dedo)
        tocarConElDedo(dedo)
        assertWithMessage("$boton «$busqueda» a propósito").that(mandados).containsExactly("$manda a", "$manda b").inOrder()
    }

    private val dosPagados = sinNadie.copy(porEntregar = listOf(pagado("a"), pagado("b")))

    @Test
    fun `dos toques en Entregado no entregan el que sube a ese lugar, tampoco buscando`() {
        repetir("Entregado", "entregado", dosPagados)
        repetir("Entregado", "entregado", dosPagados, busqueda = "ana")
    }

    @Test
    fun `dos toques en Listo no marcan el que sube a ese lugar, tampoco buscando`() {
        repetir("Listo", "listo", dosPagados)
        repetir("Listo", "listo", dosPagados, busqueda = "ana")
    }

    /** Abrir es cobrar: la tarjeta de otra persona, sin que nadie leyera su pedido. */
    @Test
    fun `dos toques en Abrir y cobrar no cobran el que sube a ese lugar`() =
        repetir("Abrir y cobrar", "abrir", sinNadie.copy(tarjetasPorAbrir = listOf(porAbrir("a"), porAbrir("b"))))

    @Test
    fun `con el PIN de un gerente, repetir el toque no marca otro ni pide otro PIN`() {
        var pines = 0
        coEvery { permisos.hasPermission("orders:update") } returns false
        coEvery { autorizacion.paraPermiso(any(), any(), any(), any(), any(), any()) } coAnswers { Autorizacion.ConPin("tok${++pines}") }

        repetir("Listo", "listo", dosPagados)

        assertThat(pines).isEqualTo(2)
        coVerify(exactly = 1) { folios.listo("v1", "a", "tok1") }
        coVerify(exactly = 1) { folios.listo("v1", "b", "tok2") }
    }

    /** Uno cada 200 a 450 ms (la animación del toque corre el reloj): la ráfaga dura más que el medio segundo, y cada toque ignorado lo reinicia. */
    @Test
    fun `cinco toques seguidos marcan uno solo`() {
        for ((boton, manda) in listOf("Entregado" to "entregado", "Listo" to "listo")) {
            abrir(sinNadie.copy(porEntregar = ('a'..'f').map { pagado("$it") }))
            val dedo = donde(boton)
            repeat(5) { tocarConElDedo(dedo) }
            assertWithMessage(boton).that(mandados).containsExactly("$manda a")
        }
    }

    /** El dedo ya iba y algo de arriba movió la lista: cae en un botón que no es el que se leyó. */
    @Test
    fun `lo que se pinta arriba tambien mueve los botones`() {
        val antes = sinNadie.copy(porEntregar = listOf(pagado("a")))
        val llegan = listOf(
            antes.copy(alLlegar = listOf(alLlegar("x"))), antes.copy(tarjetasPorAbrir = listOf(porAbrir("x"))),
            antes.copy(porPagar = listOf(porPagar("x"))), antes.copy(desactualizado = true),
        )
        for ((n, despues) in llegan.withIndex()) {
            abrir(despues)
            val dedo = donde("Entregado")
            lectura.value = antes
            assertThat(donde("Entregado")).isNotEqualTo(dedo)

            lectura.value = despues
            esperarMs(60)
            tocarConElDedo(dedo)
            assertWithMessage("$n").that(mandados).isEmpty()

            assertThat(donde("Entregado")).isEqualTo(dedo)
            tocarConElDedo(dedo)
            assertWithMessage("$n a propósito").that(mandados).containsExactly("entregado a")
        }
    }

    /** hz:be9ff982:D1: el de arriba llegó en otra caja; «Ya llegó» del siguiente mandaría a cocina el de otra persona. */
    @Test
    fun `el dedo que iba a Ya llego no marca el que subio a ese lugar`() {
        abrir(sinNadie.copy(alLlegar = listOf(alLlegar("a"), alLlegar("b"))))
        val dedo = donde("Ya llegó")

        lectura.value = sinNadie.copy(alLlegar = listOf(alLlegar("b")))
        esperarMs(60)
        tocarConElDedo(dedo)
        assertThat(mandados).isEmpty()

        assertThat(donde("Ya llegó")).isEqualTo(dedo)
        tocarConElDedo(dedo)
        assertThat(mandados).containsExactly("llegó b")
    }

    /** Con el folio abierto, otra caja lo marca «Listo»: «Entregado» sale donde estaba «Listo». */
    @Test
    fun `en el folio, Listo no pasa a Entregado debajo del dedo`() {
        val vm = abrir(dosPagados)
        vm.abrir(pagado("a"))
        val dedo = donde("Listo")
        lectura.value = dosPagados.copy(porEntregar = listOf(pagado("a").copy(estado = "READY"), pagado("b")))
        esperarMs(60)
        tocarConElDedo(dedo)
        assertThat(mandados).isEmpty()

        assertThat(donde("Entregado").y).isEqualTo(dedo.y)
        tocarConElDedo(dedo)
        assertThat(mandados).containsExactly("entregado a")

        // Y dos toques en «Listo» desde el folio: el primero lo marca y regresa a la lista.
        abrir(dosPagados).abrir(pagado("a"))
        val listo = donde("Listo")
        tocarConElDedo(listo)
        tocarConElDedo(listo)
        assertThat(mandados).containsExactly("listo a")
    }

    /** N86: el primer toque, en la tarjeta, abre el folio, y a los 0.35 s el segundo cae en el botón que salió en ese mismo punto. */
    @Test
    fun `dos toques en una tarjeta por entregar solo abren su folio`() {
        for ((boton, manda) in listOf("Listo" to "listo", "Entregado" to "entregado")) {
            val vm = abrir(dosPagados)
            vm.abrir(pagado("a"))
            val dedo = donde(boton)
            vm.cerrarFolio()
            // Los de arriba recorren la lista hasta que en ese punto quede una tarjeta, y no uno de sus botones.
            assertThat((0..4).any { n ->
                lectura.value = sinNadie.copy(porPagar = List(n) { porPagar("p$it") }, porEntregar = List(14) { pagado("$it") })
                laPantallaAhora().queSeTocan().count { dedo in it.boundsInRoot } == 1
            }).isTrue()

            tocarConElDedo(dedo)
            val abierto = vm.ui.value.seleccionado!!
            assertThat(abierto.falta.signum()).isEqualTo(0)
            esperarMs(200)
            tocarConElDedo(dedo)
            assertWithMessage(boton).that(mandados).isEmpty()

            esperarMs(500)
            tocarConElDedo(dedo)
            assertWithMessage("$boton a propósito").that(mandados).containsExactly("$manda ${abierto.orderId}")
        }
    }

    /** El primer toque, en su renglón, abre el folio; el segundo cae abajo, en «Cobrar». */
    @Test
    fun `dos toques en un renglon por pagar no empiezan el cobro`() {
        val vm = abrir(sinNadie.copy(porPagar = listOf(porPagar("a"))))
        vm.abrir(porPagar("a"))
        val dedo = donde("Cobrar $134.00")
        vm.cerrarFolio()
        esperar()

        vm.abrir(porPagar("a"))
        esperarMs(60)
        tocarConElDedo(dedo)
        assertThat(mandados).isEmpty()
        esperarMs(500)
        tocarConElDedo(dedo)
        assertThat(mandados).containsExactly("cobrar")
    }

    /** El segundo toque de «Entendido», o de la última cifra del PIN, cae en la lista que esa ventana tapaba. */
    @Test
    fun `al quitarse una ventana de encima la lista tambien espera`() {
        abrir(dosPagados)
        val dedo = donde("Entregado")
        laPantallaQueda(alFrente = false)
        esperar()
        laPantallaQueda(alFrente = true)
        tocarConElDedo(dedo)
        assertThat(mandados).isEmpty()
        esperarMs(500)
        tocarConElDedo(dedo)
        assertThat(mandados).containsExactly("entregado a")
    }

    /** Sale su comanda en ese momento: la pregunta se contesta después de que se vio. */
    @Test
    fun `dos toques en Preparar ya solo preguntan`() {
        abrir(sinNadie.copy(porEntregar = listOf(espera("a"), espera("b"))))
        fun siPreparar() = laVentanaAhora(espera = false).queSeTocan().single { it.dice("Sí, preparar") }.tocar()

        tocarConElDedo(donde("Preparar ya"))
        siPreparar()
        assertThat(mandados).isEmpty()
        esperarMs(500)
        siPreparar()
        assertThat(mandados).containsExactly("preparar a")
    }

    /** Lo que se manda desde la pantalla sale en el cuadro que sigue: 60 ms. */
    private fun enLaVentana(boton: String) {
        laVentanaAhora(espera = false).queSeTocan().single { it.dice(boton) }.tocar()
        esperarMs(60)
    }

    /** hz:24d26862:D5: la pregunta del total nuevo sale cuando el SERVIDOR contesta, con el dedo todavía repitiendo «Ya llegó». */
    @Test
    fun `dos toques en Ya llego no cobran el total nuevo sin leerlo`() {
        abrir(sinNadie.copy(alLlegar = listOf(alLlegar("a").copy(guardadoId = "g1", orderId = null, pagado = false))))
        tocarConElDedo(donde("Ya llegó"))
        enLaVentana("Cobrar $90.00")
        assertThat(mandados).isEmpty()
        esperarMs(500)
        enLaVentana("Cobrar $90.00")
        assertThat(mandados).containsExactly("cobrar 90.00")
    }

    @Test
    fun `dos toques en Cancelar pedido solo preguntan`() {
        abrir(sinNadie.copy(alLlegar = listOf(alLlegar("a").copy(guardadoId = "g1", orderId = null, pagado = false))))
        tocarConElDedo(donde("Cancelar pedido"))
        enLaVentana("Cancelar pedido")
        assertThat(mandados).isEmpty()
        esperarMs(500)
        enLaVentana("Cancelar pedido")
        assertThat(mandados).containsExactly("cancelar guardado g1")
    }

    @Test
    fun `dos toques en Cancelar folio solo preguntan`() {
        val vm = abrir(sinNadie.copy(porPagar = listOf(porPagar("a"))))
        vm.abrir(porPagar("a"))
        tocarConElDedo(donde("Cancelar folio"))
        enLaVentana("Sí, cancelar")
        assertThat(mandados).isEmpty()
        esperarMs(500)
        enLaVentana("Sí, cancelar")
        assertThat(mandados).containsExactly("cancelar a")
    }
}
