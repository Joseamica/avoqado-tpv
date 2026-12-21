package com.jaac.avoqado_tpv.features.payment.presentation

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.payment.domain.model.MerchantAccount
import io.mockk.mockk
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

    private fun puerta(saleSola: Boolean = true, revisar: suspend (efectivo: Boolean) -> RevisionDelLector = { RevisionDelLector.Sigue }) =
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
        puerta.abrir(preparar = abre)
        assertThat(lectores).isEqualTo(1)
        puerta.salirSola(SaleSola.SALE, abre)
        assertThat(lectores).isEqualTo(1)
        assertThat(puerta.puedeSalirSola).isFalse()
        assertThat(puerta.ocupada).isFalse()
    }

    // endregion

    // region — un solo lector por pedido

    @Test fun `sale sola una vez aunque la pantalla se vuelva a pintar`() {
        val puerta = puerta()
        puerta.salirSola(SaleSola.ESPERA, abre)
        assertThat(puerta.ocupada).isFalse()
        repeat(3) { puerta.salirSola(SaleSola.SALE, abre); puerta.aplicar(tarjeta = true) }
        assertThat(lectores).isEqualTo(1)
        assertThat(puerta.ocupada).isFalse()
    }

    @Test fun `el toque del mesero mientras sale sola no abre otro lector`() {
        val red = CompletableDeferred<RevisionDelLector>()
        val puerta = puerta { red.await() }
        puerta.salirSola(SaleSola.SALE, abre)
        assertThat(puerta.ocupada).isTrue()
        repeat(2) { puerta.abrir(preparar = abre) }
        red.complete(RevisionDelLector.Sigue)
        puerta.abrir(preparar = abre) // contestada y sin pintar todavía: sigue siendo el mismo pedido
        repeat(2) { puerta.aplicar(tarjeta = true) }
        assertThat(lectores).isEqualTo(1)
    }

    /** Codex plan-r2 #3: vencida la espera, la preparación que termina tarde ya no abre nada: manda el toque. */
    @Test fun `vencida la espera ya no sale sola`() {
        val puerta = puerta()
        puerta.salirSola(SaleSola.ESPERA, abre)
        puerta.soltar()
        puerta.salirSola(SaleSola.SALE, abre)
        puerta.aplicar(tarjeta = true)
        assertThat(lectores).isEqualTo(0)
        puerta.abrir(preparar = abre)
        puerta.aplicar(tarjeta = true)
        assertThat(lectores).isEqualTo(1)
    }

    @Test fun `una entrada que ya se mostro no sale sola`() {
        val puerta = puerta(saleSola = false)
        puerta.salirSola(SaleSola.SALE, abre)
        assertThat(puerta.ocupada).isFalse()
    }

    /** Un pedido soltado que termina tarde no libera el que vino después: si lo liberara, otro toque abriría un segundo lector. */
    @Test fun `un pedido viejo que termina tarde no libera ni contesta el nuevo`() {
        val redes = List(2) { CompletableDeferred<RevisionDelLector>() }
        var pedidos = 0
        val puerta = puerta { val red = redes[pedidos++]; withContext(NonCancellable) { red.await() } }
        puerta.abrir(preparar = abre)
        puerta.soltar()
        puerta.abrir(preparar = abre)
        redes[0].complete(RevisionDelLector.Sigue)
        puerta.aplicar(tarjeta = true)
        assertThat(lectores).isEqualTo(0)
        assertThat(puerta.ocupada).isTrue()
        redes[1].complete(RevisionDelLector.Sigue)
        puerta.aplicar(tarjeta = true)
        assertThat(lectores).isEqualTo(1)
    }

    // endregion

    // region — el lector lo abre la pantalla, con la regla del botón «Tarjeta» (founder, 15-dic, A)

    @Test fun `que la cuenta siga igual no abre nada hasta que la pantalla se pinta`() {
        val puerta = puerta()
        puerta.abrir(preparar = abre)
        assertThat(lectores).isEqualTo(0)
        assertThat(puerta.ocupada).isTrue()
        puerta.aplicar(tarjeta = true)
        assertThat(lectores).isEqualTo(1)
    }

    /** Codex código-r1 #1, r2 #1 y #4: le quitaron el permiso, se cayó la red o se movió la cuenta de cobro: el botón ya está en gris. */
    @Test fun `con el boton ya apagado no abre, y queda Metodo de Pago`() {
        val puerta = puerta()
        puerta.abrir(preparar = abre)
        puerta.aplicar(tarjeta = false)
        puerta.aplicar(tarjeta = true) // que se vuelva a encender no revive ese toque
        assertThat(lectores).isEqualTo(0)
        assertThat(puerta.ocupada).isFalse()
    }

    @Test fun `la regla del boton`() {
        val cuenta = mockk<MerchantAccount>()
        assertThat(tarjetaEncendida(null, moviendoLaCuenta = false, cuenta)).isTrue()
        assertThat(tarjetaEncendida("Tu puesto no puede cobrar", moviendoLaCuenta = false, cuenta)).isFalse()
        assertThat(tarjetaEncendida(null, moviendoLaCuenta = true, cuenta)).isFalse()
        assertThat(tarjetaEncendida(null, moviendoLaCuenta = false, null)).isFalse()
    }

    /** Codex código-r2 #3: mientras se revisaba empezó otra cosa (registrar un efectivo): la respuesta se tira, sea la que sea. */
    @Test fun `si la pantalla ya esta en otra cosa, la respuesta se tira`() {
        listOf(RevisionDelLector.Sigue, RevisionDelLector.SinConfirmar("x"), RevisionDelLector.Regresa("x")).forEach { respuesta ->
            var aMetodos = 0
            val puerta = puerta { respuesta }
            puerta.abrir(sinConfirmar = { aMetodos++ }, preparar = abre)
            puerta.aplicar(tarjeta = null)
            puerta.aplicar(tarjeta = true)
            assertThat(lectores + aMetodos + regresos.size).isEqualTo(0)
            assertThat(puerta.ocupada).isFalse()
        }
    }

    // endregion

    // region — un toque viejo no abre el lector

    /** Sin propina ni calificación, la tarjeta puede salir mientras la pantalla todavía va entrando: espera a que llegue, no se rinde. */
    @Test fun `mientras la pantalla va entrando espera, y al llegar sale sola`() {
        val puerta = PuertaDelLector(CobroDeMesa(true, { RevisionDelLector.Sigue }, regresar = {}), alcance)
        puerta.salirSola(SaleSola.SALE, abre)
        assertThat(puerta.ocupada).isFalse()
        assertThat(puerta.puedeSalirSola).isTrue()
        puerta.llegoAlFrente()
        puerta.salirSola(SaleSola.SALE, abre)
        puerta.aplicar(tarjeta = true)
        assertThat(lectores).isEqualTo(1)
    }

    @Test fun `si bloquearon la terminal mientras el cliente elegia propina, no sale sola`() {
        val puerta = puerta()
        puerta.dejoElFrente()
        puerta.llegoAlFrente()
        puerta.salirSola(SaleSola.SALE, abre)
        assertThat(puerta.ocupada).isFalse()
        assertThat(puerta.puedeSalirSola).isFalse()
    }

    /**
     * Codex código-r1 #4 y r2 #2: bloquearon la terminal a media revisión, o en la misma pintada en que llegó la respuesta. No abre el lector,
     * y al volver hace falta otro toque.
     */
    @Test fun `una respuesta no abre el lector de una pantalla que dejo el frente`() {
        listOf(true, false).forEach { yaContesto ->
            val red = CompletableDeferred<RevisionDelLector>()
            val puerta = puerta { withContext(NonCancellable) { red.await() } }
            puerta.abrir(preparar = abre)
            if (yaContesto) red.complete(RevisionDelLector.Sigue)
            puerta.dejoElFrente()
            if (!yaContesto) red.complete(RevisionDelLector.Sigue)
            puerta.aplicar(tarjeta = true)
            puerta.llegoAlFrente()
            puerta.aplicar(tarjeta = true)
            assertThat(lectores).isEqualTo(0)
            assertThat(puerta.ocupada).isFalse()
        }
    }

    /**
     * Codex código-r3 #2: la revisión ya confirmó que otra caja abonó y en ese instante bloquean la terminal. No se mueve detrás del bloqueo,
     * pero tampoco se olvida: al desbloquear regresa a «Cobrar mesa», en vez de ofrecer «Efectivo» por el importe de antes.
     */
    @Test fun `la cuenta cambio y bloquearon la terminal, regresa al desbloquear`() {
        val puerta = puerta { RevisionDelLector.Regresa("La cuenta cambió") }
        puerta.abrir(preparar = abre)
        puerta.dejoElFrente()
        puerta.aplicar(tarjeta = true)
        puerta.soltar() // código-r4: «atrás» del sistema, que el aviso de bloqueo no intercepta
        assertThat(regresos).isEmpty()
        assertThat(puerta.ocupada).isTrue()
        puerta.llegoAlFrente()
        puerta.aplicar(tarjeta = true)
        assertThat(regresos).containsExactly("La cuenta cambió")
        assertThat(lectores).isEqualTo(0)
    }

    /** Código-r3 #3, decidido así: con «Tarjeta» ya en gris también regresa. La cuenta sí cambió y quedarse enseñaría el importe de antes. */
    @Test fun `la cuenta cambio y el boton se apago, regresa igual`() {
        val puerta = puerta { RevisionDelLector.Regresa("La cuenta cambió") }
        puerta.abrir(preparar = abre)
        puerta.aplicar(tarjeta = false)
        assertThat(regresos).containsExactly("La cuenta cambió")
    }

    /** Codex código-r1 #2: «atrás» antes de que la revisión alcance a empezar dejaba «Preparando la tarjeta…» sin salida. */
    @Test fun `soltar antes de que empiece la revision deja la pantalla libre`() {
        val puerta = PuertaDelLector(CobroDeMesa(true, { RevisionDelLector.Sigue }, regresar = {}), TestScope(StandardTestDispatcher()))
        puerta.abrir(preparar = abre)
        assertThat(puerta.ocupada).isTrue()
        puerta.soltar()
        assertThat(puerta.ocupada).isFalse()
    }

    // endregion

    // region — lo que no pasa la revisión

    @Test fun `sin respuesta se queda con el aviso y se puede tocar otra vez`() {
        var contesta = false
        var aMetodos = 0
        val puerta = puerta { if (contesta) RevisionDelLector.Sigue else RevisionDelLector.SinConfirmar("sin confirmar") }
        puerta.abrir(sinConfirmar = { aMetodos++ }, preparar = abre)
        puerta.aplicar(tarjeta = true)
        assertThat(puerta.aviso).isEqualTo("sin confirmar")
        assertThat(aMetodos).isEqualTo(1)
        assertThat(puerta.ocupada).isFalse()
        assertThat(regresos).isEmpty()
        contesta = true
        puerta.abrir(preparar = abre)
        assertThat(puerta.aviso).isNull()
        puerta.aplicar(tarjeta = true)
        assertThat(lectores).isEqualTo(1)
    }

    @Test fun `la cuenta cambio y regresa una vez, sin ensenar Metodo de Pago`() {
        val puerta = puerta { RevisionDelLector.Regresa("La cuenta cambió") }
        puerta.salirSola(SaleSola.SALE, abre)
        repeat(2) { puerta.aplicar(tarjeta = true) }
        puerta.abrir(preparar = abre)
        assertThat(regresos).containsExactly("La cuenta cambió")
        assertThat(lectores).isEqualTo(0)
        assertThat(puerta.ocupada).isTrue()
    }

    // endregion

    // region — hz:2c97a6ba:D2: «Efectivo» de «Método de Pago»: se revisa la cuenta, luego se pregunta y al final se registra

    private var registrados = 0
    private val avisados = mutableListOf<String>()
    private fun PuertaDelLector.tocarEfectivo(total: String = "45.00") =
        cobrarEnEfectivo(total, sinConfirmar = { avisados += "sin confirmar" }) { registrados++ }

    @Test fun `el efectivo revisa la cuenta, pregunta con su total y registra al confirmar`() {
        val pedidos = mutableListOf<Boolean>()
        val puerta = puerta { efectivo -> pedidos += efectivo; RevisionDelLector.Sigue }
        puerta.tocarEfectivo()
        assertThat(puerta.esEfectivo).isTrue()
        assertThat(puerta.porConfirmar).isNull()
        puerta.aplicar(tarjeta = true)
        assertThat(pedidos).containsExactly(true)
        assertThat(puerta.porConfirmar?.total).isEqualTo("45.00")
        assertThat(puerta.ocupada).isFalse()
        assertThat(registrados).isEqualTo(0)
        puerta.confirmar()
        assertThat(registrados).isEqualTo(1)
        assertThat(puerta.porConfirmar).isNull()
    }

    @Test fun `confirmar dos veces registra una, y despues la tarjeta vuelve a ser tarjeta`() {
        val puerta = puerta()
        puerta.tocarEfectivo()
        puerta.aplicar(tarjeta = true)
        repeat(2) { puerta.confirmar() }
        assertThat(registrados).isEqualTo(1)
        puerta.abrir(preparar = abre)
        assertThat(puerta.esEfectivo).isFalse()
        puerta.aplicar(tarjeta = true)
        assertThat(lectores).isEqualTo(1)
    }

    @Test fun `cancelar la pregunta no registra nada`() {
        val puerta = puerta()
        puerta.tocarEfectivo()
        puerta.aplicar(tarjeta = true)
        puerta.soltar()
        puerta.confirmar()
        assertThat(registrados).isEqualTo(0)
        assertThat(puerta.porConfirmar).isNull()
    }

    /** «Sólo efectivo», sin sesión de tarjeta o sin cuenta elegida: «Tarjeta» está en gris y el efectivo se cobra igual. */
    @Test fun `el efectivo no depende de que Tarjeta este encendida`() {
        val puerta = puerta()
        puerta.tocarEfectivo()
        puerta.aplicar(tarjeta = false)
        puerta.confirmar()
        assertThat(registrados).isEqualTo(1)
        // Un pedido de tarjeta con el botón apagado sigue sin abrir nada.
        puerta.abrir(preparar = abre)
        puerta.aplicar(tarjeta = false)
        assertThat(lectores).isEqualTo(0)
    }

    @Test fun `la cuenta cambio y el efectivo ni se pregunta, regresa a Cobrar mesa`() {
        val puerta = puerta { RevisionDelLector.Regresa("La cuenta cambió") }
        puerta.tocarEfectivo()
        puerta.aplicar(tarjeta = false)
        assertThat(regresos).containsExactly("La cuenta cambió")
        puerta.confirmar()
        assertThat(puerta.porConfirmar).isNull()
        assertThat(registrados).isEqualTo(0)
    }

    @Test fun `sin poder confirmar la cuenta queda el aviso y no se pregunta`() {
        val puerta = puerta { RevisionDelLector.SinConfirmar("Se actualiza") }
        puerta.tocarEfectivo()
        puerta.aplicar(tarjeta = true)
        assertThat(puerta.aviso).isEqualTo("Se actualiza")
        assertThat(avisados).hasSize(1)
        assertThat(puerta.porConfirmar).isNull()
        assertThat(puerta.ocupada).isFalse()
    }

    /** Founder, 17-dic («b»): mientras nadie confirme, no hay efectivo recibido que perder. Apagar la pantalla o un cobro del POS encima lo dejan. */
    @Test fun `si la pantalla deja el frente, el efectivo sin confirmar se acaba`() {
        val red = CompletableDeferred<RevisionDelLector>()
        val revisando = puerta { red.await() }
        revisando.tocarEfectivo()
        revisando.dejoElFrente()
        red.complete(RevisionDelLector.Sigue)
        revisando.llegoAlFrente()
        revisando.aplicar(tarjeta = true)
        assertThat(revisando.porConfirmar).isNull()

        val preguntando = puerta()
        preguntando.tocarEfectivo()
        preguntando.aplicar(tarjeta = true)
        preguntando.dejoElFrente()
        preguntando.llegoAlFrente()
        assertThat(preguntando.porConfirmar).isNull()
        preguntando.confirmar()
        assertThat(registrados).isEqualTo(0)
    }

    /** Astra, 17-dic: otra caja abona con «¿Confirmas $45.00?» abierta. La pregunta se quita, se revisa otra vez y ya no se cobra de más. */
    @Test fun `si la cuenta cambia con la pregunta abierta, se revisa otra vez`() {
        val respuestas = ArrayDeque(listOf<RevisionDelLector>(RevisionDelLector.Sigue, RevisionDelLector.Sigue, RevisionDelLector.Regresa("La cuenta cambió")))
        val puerta = puerta { respuestas.removeFirst() }
        puerta.tocarEfectivo()
        puerta.aplicar(tarjeta = true)
        puerta.laCuentaCambio()
        assertThat(puerta.porConfirmar).isNull()
        puerta.confirmar()
        assertThat(registrados).isEqualTo(0)
        // El aviso era de algo que no mueve este cobro: se vuelve a preguntar lo mismo.
        puerta.aplicar(tarjeta = true)
        assertThat(puerta.porConfirmar?.total).isEqualTo("45.00")
        puerta.laCuentaCambio()
        puerta.aplicar(tarjeta = true)
        assertThat(regresos).containsExactly("La cuenta cambió")
        // Ya va de regreso: otro aviso no la hace regresar dos veces.
        puerta.laCuentaCambio()
        puerta.aplicar(tarjeta = true)
        assertThat(regresos).hasSize(1)
        assertThat(registrados).isEqualTo(0)
    }

    @Test fun `si la cuenta cambia a media revision, vale la segunda respuesta`() {
        val vieja = CompletableDeferred<RevisionDelLector>()
        var vueltas = 0
        val puerta = puerta { if (++vueltas == 1) vieja.await() else RevisionDelLector.Regresa("La cuenta cambió") }
        puerta.tocarEfectivo()
        puerta.laCuentaCambio()
        vieja.complete(RevisionDelLector.Sigue)
        puerta.aplicar(tarjeta = true)
        assertThat(regresos).containsExactly("La cuenta cambió")
        assertThat(puerta.porConfirmar).isNull()
    }

    /** Codex r3 #1: la revisión ya contestó «sigue igual» y la pantalla todavía no lo pinta: el aviso que llega ahí tampoco se pierde. */
    @Test fun `un aviso entre la respuesta y la pregunta tambien se revisa`() {
        val respuestas = ArrayDeque(listOf<RevisionDelLector>(RevisionDelLector.Sigue, RevisionDelLector.Regresa("La cuenta cambió")))
        val puerta = puerta { respuestas.removeFirst() }
        puerta.tocarEfectivo()
        assertThat(puerta.contestada).isEqualTo(RevisionDelLector.Sigue)
        puerta.laCuentaCambio()
        puerta.aplicar(tarjeta = true)
        assertThat(puerta.porConfirmar).isNull()
        assertThat(regresos).containsExactly("La cuenta cambió")
    }

    /** Y si lo que contestó fue «la cuenta cambió», ese regreso manda: no se revisa otra vez ni se regresa dos veces. */
    @Test fun `un aviso con el regreso ya contestado no lo cambia`() {
        var vueltas = 0
        val puerta = puerta { vueltas++; RevisionDelLector.Regresa("La cuenta cambió") }
        puerta.tocarEfectivo()
        puerta.laCuentaCambio()
        puerta.aplicar(tarjeta = true)
        puerta.laCuentaCambio()
        assertThat(vueltas).isEqualTo(1)
        assertThat(regresos).hasSize(1)
    }

    @Test fun `un cambio de la cuenta no toca la tarjeta ni un efectivo ya confirmado`() {
        var vueltas = 0
        val puerta = puerta { vueltas++; RevisionDelLector.Sigue }
        puerta.laCuentaCambio()
        puerta.abrir(preparar = abre)
        puerta.laCuentaCambio()
        puerta.aplicar(tarjeta = true)
        puerta.tocarEfectivo()
        puerta.aplicar(tarjeta = true)
        puerta.confirmar()
        puerta.laCuentaCambio()
        assertThat(vueltas).isEqualTo(2)
        assertThat(lectores).isEqualTo(1)
        assertThat(registrados).isEqualTo(1)
    }

    /** Visto en la PAX (17-dic): al revisar un efectivo, arriba decía «Pago con Tarjeta». */
    @Test fun `mientras se revisa un efectivo la pantalla no habla de la tarjeta`() {
        assertThat(tituloDeLaRevision(efectivo = true)).isEqualTo("Pago en Efectivo")
        assertThat(textoDeLaRevision(efectivo = true)).isEqualTo("Revisando la cuenta…")
        assertThat(fuente("PaymentScreen.kt")).contains("tituloDeLaRevision(puerta.esEfectivo)")
    }

    @Test fun `atras a media revision si cancela el efectivo`() {
        val red = CompletableDeferred<RevisionDelLector>()
        val puerta = puerta { red.await() }
        puerta.tocarEfectivo()
        puerta.soltar()
        red.complete(RevisionDelLector.Sigue)
        puerta.aplicar(tarjeta = true)
        assertThat(puerta.porConfirmar).isNull()
        assertThat(puerta.ocupada).isFalse()
    }

    @Test fun `dos toques en Efectivo revisan una vez`() {
        val red = CompletableDeferred<RevisionDelLector>()
        var vueltas = 0
        val puerta = puerta { vueltas++; red.await() }
        repeat(2) { puerta.tocarEfectivo() }
        red.complete(RevisionDelLector.Sigue)
        repeat(2) { puerta.aplicar(tarjeta = true) }
        repeat(2) { puerta.confirmar() }
        assertThat(vueltas).isEqualTo(1)
        assertThat(registrados).isEqualTo(1)
    }

    /** Codex código-r4 #1: «Efectivo» y «atrás» casi a la vez dejaban la pregunta encima de «Propina», y «Confirmar» registraba desde ahí. */
    @Test fun `si la pantalla ya va en otro paso, la pregunta se quita`() {
        listOf(PuertaDelLector(null, alcance), puerta()).forEach { puerta ->
            puerta.tocarEfectivo()
            puerta.aplicar(tarjeta = true)
            assertThat(puerta.porConfirmar).isNotNull()
            puerta.aplicar(tarjeta = null)
            assertThat(puerta.porConfirmar).isNull()
            puerta.confirmar()
            assertThat(registrados).isEqualTo(0)
        }
    }

    /** POS, Pago rápido, Cobrar, folios y kiosco: pregunta de una vez, y apagar la pantalla deja la pregunta, como siempre. */
    @Test fun `fuera de Mesas pregunta sin revisar`() {
        val puerta = PuertaDelLector(null, alcance)
        puerta.llegoAlFrente()
        puerta.tocarEfectivo()
        assertThat(puerta.ocupada).isFalse()
        puerta.dejoElFrente()
        puerta.llegoAlFrente()
        assertThat(puerta.porConfirmar?.total).isEqualTo("45.00")
        puerta.confirmar()
        assertThat(registrados).isEqualTo(1)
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
                val porElToque = codigo.split("puerta.abrir { $llamada").size - 1
                assertThat(sola.split(llamada).size - 1).isEqualTo(1)
                assertThat(porElToque).isAtLeast(1)
                assertThat(codigo.split(llamada).size - 1).isEqualTo(porElToque + 1)
            }
    }

    /** hz:2c97a6ba:D2: en las dos pantallas, el efectivo de una mesa se pregunta en la puerta: el botón y «Cobrar en Efectivo» del error. */
    @Test fun `las pantallas solo cobran efectivo por la puerta`() {
        mapOf(
            "PaymentScreen.kt" to listOf("viewModel.processCashPayment(", "viewModel.processCashPaymentFromError("),
            "angelpay/AngelPayPaymentScreen.kt" to listOf("viewModel.startCashPayment("),
        ).forEach { (archivo, llamadas) ->
            val codigo = fuente(archivo).lines().filterNot { it.trim().startsWith("//") || it.trim().startsWith("*") }.joinToString("\n")
            assertThat(codigo).contains("AplicarLaRevision(puerta, tarjetaDeEstaPantalla)\n    ConfirmarEfectivo(puerta, tarjetaDeEstaPantalla)")
            llamadas.forEach { llamada -> assertThat(codigo.split(llamada).size - 1).isEqualTo(1) }
        }
        val pax = fuente("PaymentScreen.kt")
        assertThat(pax).contains("puerta.cobrarEnEfectivo(currentState.totalAmount) { viewModel.processCashPayment(currentState.subtotal) }")
        // Fuera de Mesas «Cobrar en Efectivo» del error cobra directo, como siempre; en una mesa revisa y pregunta.
        assertThat(pax).contains("val registrar = { viewModel.processCashPaymentFromError(contexto) }")
        assertThat(pax).contains("if (puerta.esDeMesa && contexto?.isValid() == true) puerta.cobrarEnEfectivo(")
        assertThat(fuente("angelpay/AngelPayPaymentScreen.kt")).contains("puerta.cobrarEnEfectivo(currentState.totalAmount) { viewModel.startCashPayment() }")
        // La pregunta ya no vive en la lista: desaparecía al revisar la cuenta.
        assertThat(fuente("MerchantSelectionContent.kt")).doesNotContain("showCashConfirmationDialog")
    }

    /** Codex plan-r2 #6: «Reintentar» el registro de un efectivo ya recibido no espera ni revisa nada; el de la tarjeta sí. */
    @Test fun `reintentar un efectivo ya recibido no pasa por la puerta`() {
        val pantalla = fuente("PaymentScreen.kt")
        val alReintentar = pantalla.substring(pantalla.indexOf("onRetry = {", pantalla.indexOf("title = tituloDelError(currentState.message)")))
        val bloque = alReintentar.substring(0, alReintentar.indexOf("onOpenShift = {"))
        assertThat(bloque).contains("reintentoDeEfectivo")
        assertThat(bloque).contains("puerta.abrir")
        // Codex código-r1 #3: sin respuesta al reintentar, a «Método de Pago» con su aviso y su «Efectivo», no al mismo error.
        assertThat(bloque).contains("sinConfirmar = { viewModel.returnToSelectingMerchantFromError(contexto) }")
        // Código-r3 #1: los otros botones de ese error acaban el reintento: no abre el lector en «Método de Pago» ni pisa el efectivo.
        listOf("onCancel = {", "onCashFallback = {").forEach { boton ->
            assertThat(alReintentar.substringAfter(boton).lines().map { it.trim() }.first { it.isNotEmpty() && !it.startsWith("//") }).isEqualTo("puerta.soltar()")
        }
    }

    /** Una sola regla: la que enciende el botón es la que deja abrir el lector, en las dos pantallas. */
    @Test fun `el boton y el lector usan la misma regla`() {
        assertThat(fuente("MerchantSelectionContent.kt")).contains("val cardEnabled = tarjetaEncendida(motivoSinTarjeta, merchantSwitchingLoading, currentMerchant)")
        listOf("PaymentScreen.kt", "angelpay/AngelPayPaymentScreen.kt").forEach { archivo ->
            val pantalla = fuente(archivo)
            assertThat(pantalla).contains("AplicarLaRevision(puerta, tarjetaDeEstaPantalla)")
            assertThat(pantalla.substringAfter("val tarjetaDeEstaPantalla: Boolean? =").substringBefore("AplicarLaRevision(")).contains("tarjetaEncendida(")
            assertThat(pantalla).contains("tarjetaEncendida = tarjetaDeEstaPantalla == true,")
        }
    }

    /** La propina sólo vuelve a «Cobrar mesa» si esta pantalla NUNCA intentó cobrar (ni tarjeta ni efectivo): con un intento, sale como siempre. */
    @Test fun `salir con la propina solo sin haber intentado cobrar`() {
        val navegacion = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/navigation/AppNavigation.kt").readText()
        assertThat(navegacion).contains("rememberCobroDeMesa(navController, backStackEntry, pagoVm::yaSeIntentoCobrar)")
        assertThat(navegacion).contains("rememberCobroDeMesa(navController, backStackEntry, angelVm::yaSeIntentoCobrar)")
        val cobroDeMesa = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/navigation/CobroDeMesaEnLaNavegacion.kt").readText()
        assertThat(cobroDeMesa).contains("(!yaSeIntentoCobrar() && cobrarMesa != null")
        assertThat(cobroDeMesa).contains("revisarAntesDelLector(yaSeIntentoCobrar(), efectivo)")
        assertThat(cobroDeMesa).contains("cobrarMesa?.cambiosDeLaCuenta")
        assertThat(navegacion.split("salirSinCobrar()").size - 1).isEqualTo(2)
        assertThat(navegacion.split("cobroDeMesa = cobroDeMesa,").size - 1).isEqualTo(2)
    }

    // endregion
}
