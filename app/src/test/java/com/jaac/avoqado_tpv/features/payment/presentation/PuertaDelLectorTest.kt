package com.jaac.avoqado_tpv.features.payment.presentation

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withContext
import org.junit.Test
import java.io.File

/** hz:d9cc7052:D2 (bloque 2): «Tarjeta» se toca una vez en «Cobrar mesa», y el lector se abre a lo más una vez por pedido. */
@OptIn(ExperimentalCoroutinesApi::class)
class PuertaDelLectorTest {

    private var lectores = 0
    private val regresos = mutableListOf<String>()
    private val alcance = TestScope(UnconfinedTestDispatcher())

    private fun puerta(saleSola: Boolean = true, revisar: suspend () -> RevisionDelLector = { RevisionDelLector.Sigue }) =
        PuertaDelLector(CobroDeMesa(saleSola, revisar, regresar = { regresos += it }), alcance).also { it.llegoAlFrente() }

    private val abre: () -> Unit = { lectores++ }

    // region — cuándo no hay nada que elegir

    private fun decidir(
        cuentas: Int = 1,
        reglaContestada: Boolean = false,
        conMeses: Boolean = false,
        conCripto: Boolean = false,
        sinTarjeta: Boolean = false,
        tarjetaEncendida: Boolean = true,
    ) = decidirSiSaleSola(cuentas, reglaContestada, conMeses, conCripto, sinTarjeta, tarjetaEncendida)

    @Test fun `una cuenta, sin meses ni cripto, sale sola`() = assertThat(decidir()).isEqualTo(SaleSola.SALE)

    @Test fun `con meses o cripto hay algo que elegir`() {
        assertThat(decidir(conMeses = true)).isEqualTo(SaleSola.NO)
        assertThat(decidir(conCripto = true)).isEqualTo(SaleSola.NO)
    }

    @Test fun `con dos cuentas espera la regla, y contestada con dos se elige`() {
        assertThat(decidir(cuentas = 2)).isEqualTo(SaleSola.ESPERA)
        assertThat(decidir(cuentas = 2, reglaContestada = true)).isEqualTo(SaleSola.NO)
        // La regla dejó una.
        assertThat(decidir(cuentas = 1, reglaContestada = true)).isEqualTo(SaleSola.SALE)
    }

    @Test fun `solo efectivo no espera, tarjeta apagada por un momento si`() {
        assertThat(decidir(sinTarjeta = true, tarjetaEncendida = false)).isEqualTo(SaleSola.NO)
        assertThat(decidir(tarjetaEncendida = false)).isEqualTo(SaleSola.ESPERA)
        assertThat(decidir(cuentas = 0, tarjetaEncendida = false)).isEqualTo(SaleSola.ESPERA)
    }

    // endregion

    // region — fuera de Mesas

    @Test fun `fuera de Mesas la puerta esta abierta y nunca sale sola`() {
        val puerta = PuertaDelLector(null, alcance)
        puerta.abrir({ true }, preparar = abre)
        assertThat(lectores).isEqualTo(1)
        puerta.salirSola(SaleSola.SALE, { true }, abre)
        assertThat(lectores).isEqualTo(1)
        assertThat(puerta.puedeSalirSola).isFalse()
        assertThat(puerta.ocupada).isFalse()
    }

    // endregion

    // region — un solo lector por pedido

    @Test fun `sale sola una vez aunque la pantalla se vuelva a pintar`() {
        val puerta = puerta()
        puerta.salirSola(SaleSola.ESPERA, { true }, abre)
        assertThat(lectores).isEqualTo(0)
        puerta.salirSola(SaleSola.SALE, { true }, abre)
        puerta.salirSola(SaleSola.SALE, { true }, abre)
        assertThat(lectores).isEqualTo(1)
    }

    @Test fun `el toque del mesero mientras sale sola no abre otro lector`() {
        val red = CompletableDeferred<RevisionDelLector>()
        val puerta = puerta { red.await() }
        puerta.salirSola(SaleSola.SALE, { true }, abre)
        assertThat(puerta.ocupada).isTrue()
        puerta.abrir({ true }, preparar = abre)
        puerta.abrir({ true }, preparar = abre)
        red.complete(RevisionDelLector.Sigue)
        assertThat(lectores).isEqualTo(1)
        assertThat(puerta.ocupada).isFalse()
    }

    /** Codex plan-r2 #3: vencida la espera, la preparación que termina tarde ya no abre nada: manda el toque. */
    @Test fun `vencida la espera ya no sale sola`() {
        val puerta = puerta()
        puerta.salirSola(SaleSola.ESPERA, { true }, abre)
        puerta.soltar()
        puerta.salirSola(SaleSola.SALE, { true }, abre)
        assertThat(lectores).isEqualTo(0)
        puerta.abrir({ true }, preparar = abre)
        assertThat(lectores).isEqualTo(1)
    }

    @Test fun `una entrada que ya se mostro no sale sola`() {
        val puerta = puerta(saleSola = false)
        puerta.salirSola(SaleSola.SALE, { true }, abre)
        assertThat(lectores).isEqualTo(0)
    }

    @Test fun `atras mientras revisa no abre el lector y deja tocar otra vez`() {
        val red = CompletableDeferred<RevisionDelLector>()
        val puerta = puerta { red.await() }
        puerta.abrir({ true }, preparar = abre)
        puerta.soltar()
        red.complete(RevisionDelLector.Sigue)
        assertThat(lectores).isEqualTo(0)
        assertThat(puerta.ocupada).isFalse()
    }

    // endregion

    // region — un toque viejo no abre el lector

    @Test fun `si bloquearon la terminal mientras el cliente elegia propina, no sale sola`() {
        val puerta = puerta()
        puerta.dejoElFrente()
        puerta.llegoAlFrente()
        puerta.salirSola(SaleSola.SALE, { true }, abre)
        assertThat(lectores).isEqualTo(0)
        assertThat(puerta.puedeSalirSola).isFalse()
    }

    @Test fun `si dejo el frente y volvio mientras se revisaba, no abre`() {
        val red = CompletableDeferred<RevisionDelLector>()
        val puerta = puerta { red.await() }
        puerta.abrir({ true }, preparar = abre)
        puerta.dejoElFrente()
        puerta.llegoAlFrente()
        red.complete(RevisionDelLector.Sigue)
        assertThat(lectores).isEqualTo(0)
        assertThat(puerta.ocupada).isFalse()
    }

    @Test fun `si sigue tapada al terminar, no abre`() {
        lateinit var puerta: PuertaDelLector
        puerta = puerta { puerta.dejoElFrente(); RevisionDelLector.Sigue }
        puerta.abrir({ true }, preparar = abre)
        assertThat(lectores).isEqualTo(0)
    }

    /** Sin propina ni calificación, la tarjeta puede salir mientras la pantalla todavía va entrando: espera a que llegue, no se rinde. */
    @Test fun `mientras la pantalla va entrando espera, y al llegar sale sola`() {
        val puerta = PuertaDelLector(CobroDeMesa(true, { RevisionDelLector.Sigue }, regresar = {}), alcance)
        puerta.salirSola(SaleSola.SALE, { true }, abre)
        assertThat(lectores).isEqualTo(0)
        assertThat(puerta.puedeSalirSola).isTrue()
        puerta.llegoAlFrente()
        puerta.salirSola(SaleSola.SALE, { true }, abre)
        assertThat(lectores).isEqualTo(1)
    }

    /** Codex código-r1 #4: bloquearon la terminal a media revisión y otra caja abonó: la respuesta tardía no cierra el cobro detrás del bloqueo. */
    @Test fun `una respuesta que ordena regresar no mueve una pantalla que dejo el frente`() {
        val red = CompletableDeferred<RevisionDelLector>()
        val puerta = puerta { withContext(NonCancellable) { red.await() } }
        puerta.abrir({ true }, preparar = abre)
        puerta.dejoElFrente()
        red.complete(RevisionDelLector.Regresa("La cuenta cambió"))
        assertThat(regresos).isEmpty()
        assertThat(puerta.ocupada).isFalse()
    }

    /** Un pedido soltado que termina tarde no libera el que vino después: si lo liberara, otro toque abriría un segundo lector. */
    @Test fun `un pedido viejo que termina tarde no libera el nuevo`() {
        val redes = List(2) { CompletableDeferred<RevisionDelLector>() }
        var pedidos = 0
        val puerta = puerta { val red = redes[pedidos++]; withContext(NonCancellable) { red.await() } }
        puerta.abrir({ true }, preparar = abre)
        puerta.soltar()
        puerta.abrir({ true }, preparar = abre)
        redes[0].complete(RevisionDelLector.Sigue)
        assertThat(puerta.ocupada).isTrue()
        puerta.abrir({ true }, preparar = abre)
        redes[1].complete(RevisionDelLector.Sigue)
        assertThat(lectores).isEqualTo(1)
        assertThat(pedidos).isEqualTo(2)
    }

    /** Codex código-r1 #2: «atrás» antes de que la revisión alcance a empezar dejaba «Preparando la tarjeta…» sin salida. */
    @Test fun `soltar antes de que empiece la revision deja la pantalla libre`() {
        val puerta = PuertaDelLector(CobroDeMesa(true, { RevisionDelLector.Sigue }, regresar = {}), TestScope(StandardTestDispatcher()))
        puerta.abrir({ true }, preparar = abre)
        assertThat(puerta.ocupada).isTrue()
        puerta.soltar()
        assertThat(puerta.ocupada).isFalse()
    }

    /** Codex plan-r2 #4: la cuenta de cobro cambió mientras se releía la de la mesa. */
    @Test fun `si la cuenta de cobro ya es otra, no abre`() {
        val puerta = puerta()
        puerta.abrir({ false }, preparar = abre)
        assertThat(lectores).isEqualTo(0)
        assertThat(puerta.ocupada).isFalse()
    }

    // endregion

    // region — lo que no pasa la revisión

    @Test fun `sin respuesta se queda con el aviso y se puede tocar otra vez`() {
        var contesta = false
        val puerta = puerta { if (contesta) RevisionDelLector.Sigue else RevisionDelLector.SinConfirmar("sin confirmar") }
        puerta.salirSola(SaleSola.SALE, { true }, abre)
        assertThat(puerta.aviso).isEqualTo("sin confirmar")
        var aMetodos = 0
        puerta.abrir({ true }, sinConfirmar = { aMetodos++ }, preparar = abre)
        assertThat(aMetodos).isEqualTo(1)
        assertThat(puerta.ocupada).isFalse()
        assertThat(regresos).isEmpty()
        contesta = true
        puerta.abrir({ true }, preparar = abre)
        assertThat(puerta.aviso).isNull()
        assertThat(lectores).isEqualTo(1)
    }

    @Test fun `la cuenta cambio y regresa una vez, sin ensenar Metodo de Pago`() {
        val puerta = puerta { RevisionDelLector.Regresa("La cuenta cambió") }
        puerta.salirSola(SaleSola.SALE, { true }, abre)
        puerta.abrir({ true }, preparar = abre)
        assertThat(regresos).containsExactly("La cuenta cambió")
        assertThat(lectores).isEqualTo(0)
        assertThat(puerta.ocupada).isTrue()
    }

    // endregion

    // region — nadie abre el lector por fuera (los botones)

    private fun fuente(ruta: String) = File("src/main/java/com/jaac/avoqado_tpv/features/payment/presentation/$ruta").readText()

    /** Todo lo que abre el lector desde las dos pantallas de cobro pasa por la puerta: los botones y la salida sola. Nada más lo llama. */
    @Test fun `las pantallas solo abren el lector por la puerta`() {
        mapOf("PaymentScreen.kt" to "viewModel.startPayment(", "angelpay/AngelPayPaymentScreen.kt" to "viewModel.startCardPayment(")
            .forEach { (archivo, llamada) ->
                val codigo = fuente(archivo).lines().filterNot { it.trim().startsWith("//") || it.trim().startsWith("*") }.joinToString("\n")
                val sola = codigo.substringAfter("SalirSolaSiNoHayNadaQueElegir(").substringBefore("if (preparandoLaTarjeta)")
                val porElToque = codigo.split("puerta.abrir(sigueIgual) { $llamada").size - 1
                assertThat(sola.split(llamada).size - 1).isEqualTo(1)
                assertThat(porElToque).isAtLeast(1)
                assertThat(codigo.split(llamada).size - 1).isEqualTo(porElToque + 1)
            }
    }

    /** Codex plan-r2 #6: «Reintentar» el registro de un efectivo ya recibido no espera ni revisa nada; el de la tarjeta sí. */
    @Test fun `reintentar un efectivo ya recibido no pasa por la puerta`() {
        val pantalla = fuente("PaymentScreen.kt")
        val alReintentar = pantalla.substring(pantalla.indexOf("onRetry = {", pantalla.indexOf("title = tituloDelError(currentState.message)")))
        val bloque = alReintentar.substring(0, alReintentar.indexOf("onOpenShift = {"))
        assertThat(bloque).contains("reintentoDeEfectivo")
        assertThat(bloque).contains("puerta.abrir")
        // Codex código-r1 #3: sin respuesta al reintentar, a «Método de Pago» con su aviso y su «Efectivo», no al mismo error.
        // Código-r2 #3: pero si ya se está registrando un efectivo, la respuesta tardía no le cambia la pantalla.
        assertThat(bloque.substringAfter("sinConfirmar = {").trimStart())
            .startsWith("if (viewModel.state.value is PaymentState.Error) viewModel.returnToSelectingMerchantFromError(contexto)")
    }

    /** Codex código-r1 #1: el puesto perdió «Cobrar» mientras se releía la cuenta: el lector no abre. */
    @Test fun `el permiso se vuelve a mirar al terminar la revision`() {
        assertThat(fuente("PaymentScreen.kt").split("sinPermisoAhora.value == null").size - 1).isEqualTo(2)
        assertThat(fuente("angelpay/AngelPayPaymentScreen.kt").split("sinPermisoAhora.value == null").size - 1).isEqualTo(1)
    }

    /** La propina sólo vuelve a «Cobrar mesa» si esta pantalla NUNCA intentó cobrar (ni tarjeta ni efectivo): con un intento, sale como siempre. */
    @Test fun `salir con la propina solo sin haber intentado cobrar`() {
        val navegacion = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/navigation/AppNavigation.kt").readText()
        assertThat(navegacion).contains("rememberCobroDeMesa(navController, backStackEntry, pagoVm::yaSeIntentoCobrar)")
        assertThat(navegacion).contains("rememberCobroDeMesa(navController, backStackEntry, angelVm::yaSeIntentoCobrar)")
        val cobroDeMesa = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/navigation/CobroDeMesaEnLaNavegacion.kt").readText()
        assertThat(cobroDeMesa).contains("(!yaSeIntentoCobrar() && cobrarMesa != null")
        assertThat(cobroDeMesa).contains("revisarAntesDelLector(yaSeIntentoCobrar())")
        assertThat(navegacion.split("salirSinCobrar()").size - 1).isEqualTo(2)
        assertThat(navegacion.split("cobroDeMesa = cobroDeMesa,").size - 1).isEqualTo(2)
    }

    // endregion
}
