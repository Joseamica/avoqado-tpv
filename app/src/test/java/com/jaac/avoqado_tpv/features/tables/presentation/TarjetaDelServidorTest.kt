package com.jaac.avoqado_tpv.features.tables.presentation

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.features.tables.data.efectivoEnColaDe
import com.jaac.avoqado_tpv.features.tables.data.efectivoPorConfirmarEn
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailPayment
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDiscountLine
import com.jaac.avoqado_tpv.features.tables.domain.model.RenglonDeLaTarjeta
import com.jaac.avoqado_tpv.features.tables.domain.model.TarjetaDeLaCuenta
import com.jaac.avoqado_tpv.features.tables.data.SaldoDeMesaSinRed
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.math.BigDecimal

/**
 * hz:80ad6cb1:D2 (paso B): la tarjeta de la cuenta de Mesas la arma el SERVIDOR (`tarjetaDeLaCuenta.ts`) y siempre suma; la TPV sólo le
 * agrega «Efectivo por confirmar», el efectivo de ESTA terminal que la lectura todavía no cuenta, sin contarlo dos veces.
 */
class TarjetaDelServidorTest {

    // region — el efectivo por confirmar

    private fun cobro(id: String, cuenta: String, centavos: Long, estado: String = SyncIntentEntity.STATUS_PENDING, resultado: String? = null) =
        SyncIntentEntity(
            id = id,
            venueId = "v",
            seq = 1,
            type = SyncIntentTypes.PAY_CASH,
            payloadJson = """{"orderId":"$cuenta","amountCents":$centavos,"tipCents":500,"method":"CASH"}""",
            status = estado,
            resultJson = resultado,
        )

    private fun pago(llave: String, estado: String = "COMPLETED", tipo: String = "REGULAR") =
        OrderDetailPayment(id = "p-$llave", amount = BigDecimal("50.00"), status = estado, idempotencyKey = llave, type = tipo)

    @Test
    fun en_la_cola_cuenta_solo_el_efectivo_pendiente_de_esta_cuenta_y_sin_propina() {
        val filas = listOf(
            cobro("c1", "orden-1", 5000),
            cobro("c2", "orden-2", 3000),
            cobro("c3", "orden-1", 2000, estado = SyncIntentEntity.STATUS_ACKED),
            cobro("c4", "orden-1", 0),
            SyncIntentEntity(id = "r1", venueId = "v", seq = 2, type = SyncIntentTypes.ADD_ITEMS, payloadJson = """{"orderId":"orden-1"}"""),
        )
        assertThat(efectivoEnColaDe(listOf("orden-1"), filas)).containsExactly("c1", 5000L)
    }

    @Test
    fun por_el_id_local_de_la_apertura_sin_red_tambien_cuenta() {
        val filas = listOf(cobro("c1", "local-9", 1500))
        assertThat(efectivoEnColaDe(listOf("orden-1", "local-9"), filas)).containsExactly("c1", 1500L)
    }

    @Test
    fun pendiente_que_la_lectura_no_trae_se_cuenta() {
        val alLeer = mapOf("c1" to 5000L)
        val ahora = mapOf("c1" to cobro("c1", "orden-1", 5000))
        assertThat(efectivoPorConfirmarEn(alLeer, ahora, emptyList())).isEqualTo(BigDecimal("50.00"))
    }

    @Test
    fun el_que_la_lectura_ya_trae_no_se_cuenta_dos_veces() {
        val alLeer = mapOf("c1" to 5000L)
        // Subió mientras la lectura viajaba y la lectura ya lo trae (su llave es el id del intent).
        val ahora = mapOf("c1" to cobro("c1", "orden-1", 5000, estado = SyncIntentEntity.STATUS_ACKED, resultado = """{"orderId":"orden-1"}"""))
        assertThat(efectivoPorConfirmarEn(alLeer, ahora, listOf(pago("c1")))).isEqualTo(BigDecimal("0.00"))
    }

    @Test
    fun subio_a_esta_cuenta_despues_de_leer_sigue_por_confirmar_hasta_que_la_lectura_lo_traiga() {
        val alLeer = mapOf("c1" to 5000L)
        val ahora = mapOf("c1" to cobro("c1", "orden-1", 5000, estado = SyncIntentEntity.STATUS_ACKED, resultado = """{"orderId":"orden-1"}"""))
        assertThat(efectivoPorConfirmarEn(alLeer, ahora, emptyList())).isEqualTo(BigDecimal("50.00"))
    }

    @Test
    fun el_que_cayo_en_una_cuenta_aparte_no_es_de_esta() {
        val alLeer = mapOf("c1" to 5000L)
        val aparte = """{"orderId":"orden-1","cuentaAparte":{"orderId":"orden-7"}}"""
        val ahora = mapOf("c1" to cobro("c1", "orden-1", 5000, estado = SyncIntentEntity.STATUS_ACKED, resultado = aparte))
        assertThat(efectivoPorConfirmarEn(alLeer, ahora, emptyList())).isEqualTo(BigDecimal("0.00"))
    }

    @Test
    fun un_rechazado_o_descartado_no_resta_lo_frena_cobro_por_revisar() {
        val alLeer = mapOf("c1" to 5000L, "c2" to 1000L)
        val ahora = mapOf("c1" to cobro("c1", "orden-1", 5000, estado = SyncIntentEntity.STATUS_REJECTED), "c2" to null)
        assertThat(efectivoPorConfirmarEn(alLeer, ahora, emptyList())).isEqualTo(BigDecimal("0.00"))
    }

    @Test
    fun una_devolucion_o_un_cobro_sin_terminar_con_esa_llave_no_lo_trae() {
        val alLeer = mapOf("c1" to 5000L)
        val ahora = mapOf("c1" to cobro("c1", "orden-1", 5000))
        val pagos = listOf(pago("c1", tipo = "REFUND"), pago("c1", estado = "PENDING"))
        assertThat(efectivoPorConfirmarEn(alLeer, ahora, pagos)).isEqualTo(BigDecimal("50.00"))
    }

    // region — el sello de cada lectura (Codex b-r3 #2): un efectivo cuenta para la lectura que salió antes de que subiera

    private val cola = mockk<SyncOutbox>()
    private var filas = listOf<SyncIntentEntity>()
    private var subidas = mapOf<String, SyncIntentEntity>()

    private fun saldo(): SaldoDeMesaSinRed {
        coEvery { cola.vivasQueMencionan("v", "orden-1") } coAnswers { filas }
        coEvery { cola.aperturasConfirmadasConResultado("v", "orden-1") } returns emptyList()
        coEvery { cola.leer("v", any()) } coAnswers { val id = secondArg<String>(); filas.firstOrNull { it.id == id } ?: subidas[id] }
        return SaldoDeMesaSinRed(cola)
    }

    private val conTarjeta = OrderDetail(id = "orden-1", total = BigDecimal("115.00"), tarjeta = TarjetaDeLaCuenta(total = BigDecimal("115.00")))
    private fun subido(id: String) = cobro(id, "orden-1", 5000, estado = SyncIntentEntity.STATUS_ACKED, resultado = """{"orderId":"orden-1"}""")

    @Test
    fun subio_despues_de_que_salio_la_lectura_y_ella_no_lo_trae_sigue_por_confirmar() = runTest {
        val s = saldo()
        filas = listOf(cobro("c1", "orden-1", 5000))
        val sello = s.antesDeLeer("v", "orden-1")
        filas = emptyList(); subidas = mapOf("c1" to subido("c1"))

        assertThat(s.efectivoPorConfirmar("v", "orden-1", emptyList(), sello, conTarjeta)).isEqualTo(BigDecimal("50.00"))
    }

    @Test
    fun una_lectura_que_salio_cuando_ya_habia_subido_no_lo_cuenta() = runTest {
        val s = saldo()
        filas = listOf(cobro("c1", "orden-1", 5000))
        s.antesDeLeer("v", "orden-1")
        filas = emptyList(); subidas = mapOf("c1" to subido("c1"))
        val despues = s.antesDeLeer("v", "orden-1")

        // Salió después de que subió: si no lo trae, está en otra parte.
        assertThat(s.efectivoPorConfirmar("v", "orden-1", emptyList(), despues, conTarjeta)).isEqualTo(BigDecimal("0.00"))
    }

    /** Codex b-r4 #2: «Ver cuenta» y «Cobrar» revisan la cola a la vez; la que termina tarde no regresa la marca de la nueva. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun una_revision_que_termina_tarde_no_regresa_la_marca() = runTest {
        val s = saldo()
        filas = listOf(cobro("c1", "orden-1", 5000))
        val espera = CompletableDeferred<Unit>()
        var primera = true
        coEvery { cola.vivasQueMencionan("v", "orden-1") } coAnswers {
            if (primera) {
                primera = false
                espera.await()
            }
            filas
        }
        val tarde = async { s.antesDeLeer("v", "orden-1") }
        runCurrent()
        val nueva = s.antesDeLeer("v", "orden-1")
        espera.complete(Unit)
        tarde.await()
        filas = emptyList(); subidas = mapOf("c1" to subido("c1"))

        assertThat(s.efectivoPorConfirmar("v", "orden-1", emptyList(), nueva, conTarjeta)).isEqualTo(BigDecimal("50.00"))
    }

    @Test
    fun el_cobro_recien_hecho_cuenta_para_la_cuenta_que_ya_se_veia() = runTest {
        val s = saldo()
        val vista = s.antesDeLeer("v", "orden-1")
        subidas = mapOf("c1" to subido("c1"))
        s.anotarCobro("c1")

        assertThat(s.efectivoPorConfirmar("v", "orden-1", emptyList(), vista, conTarjeta)).isEqualTo(BigDecimal("50.00"))
    }

    @Test
    fun sin_tarjeta_del_servidor_no_se_calcula() = runTest {
        val s = saldo()
        filas = listOf(cobro("c1", "orden-1", 5000))
        val sello = s.antesDeLeer("v", "orden-1")

        assertThat(s.efectivoPorConfirmar("v", "orden-1", emptyList(), sello, conTarjeta.copy(tarjeta = null))).isEqualTo(BigDecimal.ZERO)
    }

    // endregion

    // region — la tarjeta del SERVIDOR en la pantalla

    /** El caso r3 #1: $115 con un fijo de $20 y después una cortesía de toda la cuenta (rebaja $95, no $115). */
    private fun cortesiaSobreFijo(pagado: String = "0", restante: String = "0") = OrderDetail(
        id = "orden-1",
        subtotal = BigDecimal("115.00"),
        discountAmount = BigDecimal("115.00"),
        total = BigDecimal("0.00"),
        orderDiscounts = listOf(
            OrderDiscountLine(id = "d1", name = "Fijo", amount = BigDecimal("20.00")),
            OrderDiscountLine(id = "d2", name = "Cortesía", amount = BigDecimal("115.00")),
        ),
        tarjeta = TarjetaDeLaCuenta(
            renglones = listOf(
                RenglonDeLaTarjeta(tipo = "SUBTOTAL", etiqueta = "Subtotal", importe = BigDecimal("115.00")),
                RenglonDeLaTarjeta(tipo = "DESCUENTO", id = "d1", etiqueta = "Fijo", importe = BigDecimal("-20.00")),
                RenglonDeLaTarjeta(tipo = "DESCUENTO", id = "d2", etiqueta = "Cortesía", importe = BigDecimal("-95.00")),
            ),
            total = BigDecimal("0.00"),
            pagado = BigDecimal(pagado),
            restante = BigDecimal(restante),
        ),
    )

    @Test
    fun quitar_pregunta_con_lo_que_de_verdad_rebaja_el_renglon() {
        val pregunta = preguntaDeQuitar(PorQuitar("d2", esCargo = false), cortesiaSobreFijo())
        assertThat(pregunta!!.renglon).contains("95.00")
        assertThat(pregunta.renglon).doesNotContain("115.00")
    }

    @Test
    fun sin_tarjeta_del_servidor_quitar_pregunta_como_antes() {
        val vieja = cortesiaSobreFijo().copy(tarjeta = null)
        assertThat(preguntaDeQuitar(PorQuitar("d2", esCargo = false), vieja)!!.renglon).contains("115.00")
    }

    @Test
    fun restante_sale_con_abono_con_efectivo_por_confirmar_y_no_cuando_repite_el_total() {
        val c = OrderDetail(
            id = "orden-1",
            subtotal = BigDecimal("100.00"),
            total = BigDecimal("100.00"),
            tarjeta = TarjetaDeLaCuenta(total = BigDecimal("100.00"), restante = BigDecimal("100.00")),
        )
        assertThat(muestraRestante(c, BigDecimal("100.00"), BigDecimal.ZERO)).isFalse()
        assertThat(muestraRestante(c, BigDecimal("50.00"), BigDecimal("50.00"))).isTrue()
        val conAbono = c.copy(tarjeta = c.tarjeta!!.copy(pagado = BigDecimal("40.00"), restante = BigDecimal("60.00")))
        assertThat(muestraRestante(conAbono, BigDecimal("60.00"), BigDecimal.ZERO)).isTrue()
        val enCurso = c.copy(tarjeta = c.tarjeta!!.copy(enCurso = BigDecimal("30.00"), restante = BigDecimal("70.00")))
        assertThat(muestraRestante(enCurso, BigDecimal("70.00"), BigDecimal.ZERO)).isTrue()
    }

    @Test
    fun pagar_en_ver_cuenta_descuenta_el_efectivo_por_confirmar() {
        val c = OrderDetail(id = "orden-1", total = BigDecimal("115.00"), amountLeft = BigDecimal("115.00"))
        assertThat(montoDePagar(false, c, null, porConfirmar = BigDecimal("50.00"))).isEqualToIgnoringScale("65.00")
        assertThat(montoDePagar(false, c, null, porConfirmar = BigDecimal("200.00"))).isEqualToIgnoringScale("0")
        // La mesa abierta sin red aquí ya resta su efectivo en su saldo sin red.
        assertThat(montoDePagar(true, null, BigDecimal("30.00"), porConfirmar = BigDecimal("50.00"))).isEqualToIgnoringScale("30.00")
    }

    @Test
    fun la_tarjeta_llega_del_json_del_servidor_y_un_servidor_viejo_no_la_trae() {
        val gson = Gson()
        val json = """
            {"id":"orden-1","total":103,"amount_left":103,
             "payments":[{"id":"p1","amount":10,"status":"COMPLETED","idempotencyKey":"c1","type":"REGULAR"}],
             "tarjeta":{"estado":"ABIERTA","total":103,"pagado":0,"enCurso":0,"restante":103,
               "renglones":[{"tipo":"SUBTOTAL","id":null,"etiqueta":"Subtotal","importe":100},
                            {"tipo":"DESCUENTO","id":"d1","etiqueta":"10% cumpleaños","importe":-10},
                            {"tipo":"CARGO","id":"s1","etiqueta":"Servicio","importe":13}]}}
        """.trimIndent()
        val c = gson.fromJson(json, OrderDetail::class.java)
        assertThat(c.tarjeta!!.renglones.map { it.importe.toPlainString() }).containsExactly("100", "-10", "13").inOrder()
        assertThat(c.tarjeta!!.renglones[1].id).isEqualTo("d1")
        assertThat(c.payments.single().idempotencyKey).isEqualTo("c1")
        assertThat(c.tarjeta!!.desglose).isTrue()
        assertThat(gson.fromJson("""{"id":"orden-1","total":5}""", OrderDetail::class.java).tarjeta).isNull()
        val sinDesglose = gson.fromJson("""{"id":"o","tarjeta":{"desglose":false,"renglones":[],"total":15,"restante":15}}""", OrderDetail::class.java)
        assertThat(sinDesglose.tarjeta!!.desglose).isFalse()
    }

    @Test
    fun monto_a_cobrar_solo_acepta_centavos() {
        listOf("", "12", "12.", "12.5", "12.50", ".5", "+12.50", " 12 ").forEach { assertThat(montoConCentavos(it)).isTrue() }
        listOf("12.345", "1.2.3", "abc", "-5", "12,50", "$12").forEach { assertThat(montoConCentavos(it)).isFalse() }
    }

    // endregion
}
