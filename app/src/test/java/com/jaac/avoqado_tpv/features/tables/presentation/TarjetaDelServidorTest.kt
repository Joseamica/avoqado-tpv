package com.jaac.avoqado_tpv.features.tables.presentation

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.features.tables.data.efectivoDe
import com.jaac.avoqado_tpv.features.tables.data.efectivoDeLaColaDePagosEn
import com.jaac.avoqado_tpv.features.tables.data.efectivoPorConfirmarEn
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailPayment
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDiscountLine
import com.jaac.avoqado_tpv.features.tables.domain.model.RenglonDeLaTarjeta
import com.jaac.avoqado_tpv.features.tables.domain.model.TarjetaDeLaCuenta
import com.jaac.avoqado_tpv.features.tables.data.SaldoDeMesaSinRed
import com.jaac.avoqado_tpv.features.tables.data.sync.RelojDeLaCola
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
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
    fun de_la_cola_cuenta_solo_el_efectivo_de_esta_cuenta_y_sin_propina() {
        assertThat(efectivoDe(listOf("orden-1"), cobro("c1", "orden-1", 5000))).isEqualTo(5000L)
        assertThat(efectivoDe(listOf("orden-1"), cobro("c2", "orden-2", 3000))).isNull()
        assertThat(efectivoDe(listOf("orden-1"), cobro("c4", "orden-1", 0))).isNull()
        val ronda = SyncIntentEntity(id = "r1", venueId = "v", seq = 2, type = SyncIntentTypes.ADD_ITEMS, payloadJson = """{"orderId":"orden-1"}""")
        assertThat(efectivoDe(listOf("orden-1"), ronda)).isNull()
    }

    @Test
    fun por_el_id_local_de_la_apertura_sin_red_tambien_cuenta() {
        assertThat(efectivoDe(listOf("orden-1", "local-9"), cobro("c1", "local-9", 1500))).isEqualTo(1500L)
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
    fun el_que_cayo_en_una_cuenta_aparte_es_de_esa_cuenta() {
        val aparte = cobro("c1", "orden-1", 5000, estado = SyncIntentEntity.STATUS_ACKED, resultado = """{"orderId":"orden-1","cuentaAparte":{"orderId":"orden-7"}}""")
        assertThat(efectivoDe(listOf("orden-7"), aparte)).isEqualTo(5000L)
        assertThat(efectivoDe(listOf("orden-1"), aparte)).isNull()
        assertThat(efectivoPorConfirmarEn(mapOf("c1" to 5000L), mapOf("c1" to aparte), emptyList(), listOf("orden-7")))
            .isEqualTo(BigDecimal("50.00"))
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

    // region — el efectivo de la pantalla de tarjeta (cola de pagos), Codex c-r2 #3/#4

    private fun pagoEnCola(id: Long, llave: String?, estado: String, efectivo: Boolean = true, permanente: Boolean = false) =
        com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity(
            id = id, referenceNumber = if (efectivo) "CASH-$id" else "REF-$id", venueId = "v", staffId = "s", amount = "50.00", tip = "5.00",
            rating = null, merchantAccountId = "m", blumonSerialNumber = "b", maskedPan = null, cardBrand = null, entryMode = "CHIP",
            isInternational = false, authorizationNumber = if (efectivo) "EFECTIVO" else "123456", idempotencyKey = llave,
            orderId = "orden-1", createdAt = 0L, syncStatus = estado, permanent = permanente,
        )

    @Test
    fun el_efectivo_de_la_pantalla_de_tarjeta_cuenta_mientras_sube_y_si_subio_despues_de_leer() {
        val sube = pagoEnCola(1, "k1", "SYNCING")
        val subioDespues = pagoEnCola(2, "k2", "SUCCESS")
        val subioAntes = pagoEnCola(3, "k3", "SUCCESS")
        val salidas = setOf(RelojDeLaCola.idDePago(2))

        assertThat(efectivoDeLaColaDePagosEn(listOf(sube, subioDespues, subioAntes), salidas, emptyList())).isEqualTo(BigDecimal("100.00"))
        // La que la lectura ya trae no se cuenta dos veces.
        assertThat(efectivoDeLaColaDePagosEn(listOf(sube, subioDespues), salidas, listOf(pago("k2")))).isEqualTo(BigDecimal("50.00"))
    }

    @Test
    fun una_tarjeta_un_rechazado_para_siempre_o_uno_sin_llave_de_esa_cola_no_cuentan() {
        val filas = listOf(
            pagoEnCola(1, "k1", "PENDING", efectivo = false),
            pagoEnCola(2, "k2", "FAILED", permanente = true),
            pagoEnCola(3, null, "PENDING"),
        )
        assertThat(efectivoDeLaColaDePagosEn(filas, emptySet(), emptyList())).isEqualTo(BigDecimal("0.00"))
    }

    /** hz:80ad6cb1:D2 (Codex c-plan-b #2): un fallo pasajero vuelve a subir solo (`resetAllFailed`): sigue por confirmar. */
    @Test
    fun un_efectivo_que_fallo_de_paso_sigue_por_confirmar() {
        assertThat(efectivoDeLaColaDePagosEn(listOf(pagoEnCola(2, "k2", "FAILED")), emptySet(), emptyList())).isEqualTo(BigDecimal("50.00"))
    }

    // region — el sello de cada lectura (paso C): un efectivo cuenta para la lectura que salió antes de que la cola lo confirmara

    private val cola = mockk<SyncOutbox>()
    private val reloj = RelojDeLaCola()
    private var filas = listOf<SyncIntentEntity>()
    private var subidas = mapOf<String, SyncIntentEntity>()

    private fun saldo(): SaldoDeMesaSinRed {
        every { cola.reloj } returns reloj
        coEvery { cola.vivasQueMencionan("v", "orden-1") } coAnswers { filas }
        coEvery { cola.aperturasConfirmadasConResultado("v", "orden-1") } returns emptyList()
        coEvery { cola.confirmadasConCuentaAparte(any(), any()) } returns emptyList()
        coEvery { cola.leer("v", any()) } coAnswers { val id = secondArg<String>(); filas.firstOrNull { it.id == id } ?: subidas[id] }
        return SaldoDeMesaSinRed(cola)
    }

    private val conTarjeta = OrderDetail(id = "orden-1", total = BigDecimal("115.00"), tarjeta = TarjetaDeLaCuenta(total = BigDecimal("115.00")))
    private fun subido(id: String) = cobro(id, "orden-1", 5000, estado = SyncIntentEntity.STATUS_ACKED, resultado = """{"orderId":"orden-1"}""")

    /** Lo que hace el único escritor de acuses: marca y después confirma la fila. */
    private fun confirma(id: String) {
        reloj.alSalir(id)
        filas = filas.filterNot { it.id == id }
        subidas = subidas + (id to subido(id))
    }

    @Test
    fun pendiente_cuenta_para_cualquier_lectura() = runTest {
        val s = saldo()
        filas = listOf(cobro("c1", "orden-1", 5000))
        val sello = s.sello()

        assertThat(s.efectivoPorConfirmar("v", "orden-1", emptyList(), sello, conTarjeta)).isEqualTo(BigDecimal("50.00"))
    }

    @Test
    fun subio_despues_de_que_salio_la_lectura_y_ella_no_lo_trae_sigue_por_confirmar() = runTest {
        val s = saldo()
        filas = listOf(cobro("c1", "orden-1", 5000))
        val sello = s.sello()
        confirma("c1")

        assertThat(s.efectivoPorConfirmar("v", "orden-1", emptyList(), sello, conTarjeta)).isEqualTo(BigDecimal("50.00"))
    }

    @Test
    fun una_lectura_que_salio_cuando_ya_habia_subido_no_lo_cuenta() = runTest {
        val s = saldo()
        filas = listOf(cobro("c1", "orden-1", 5000))
        confirma("c1")
        val despues = s.sello()

        // Salió después de que subió: si no lo trae, está en otra parte.
        assertThat(s.efectivoPorConfirmar("v", "orden-1", emptyList(), despues, conTarjeta)).isEqualTo(BigDecimal("0.00"))
    }

    /** Codex b-r7 #1: el abono nace y sube entre las dos revisiones de la cola; nadie lo vio pendiente, pero la cola lo marcó al salir. */
    @Test
    fun un_efectivo_que_nace_y_sube_mientras_la_lectura_viaja_si_cuenta() = runTest {
        val s = saldo()
        val sello = s.sello()
        filas = listOf(cobro("c1", "orden-1", 5000))
        confirma("c1")

        assertThat(s.efectivoPorConfirmar("v", "orden-1", emptyList(), sello, conTarjeta)).isEqualTo(BigDecimal("50.00"))
    }

    @Test
    fun uno_rechazado_al_salir_no_resta() = runTest {
        val s = saldo()
        filas = listOf(cobro("c1", "orden-1", 5000))
        val sello = s.sello()
        reloj.alSalir("c1")
        filas = emptyList(); subidas = mapOf("c1" to cobro("c1", "orden-1", 5000, estado = SyncIntentEntity.STATUS_REJECTED))

        assertThat(s.efectivoPorConfirmar("v", "orden-1", emptyList(), sello, conTarjeta)).isEqualTo(BigDecimal("0.00"))
    }

    @Test
    fun sin_tarjeta_del_servidor_no_se_calcula() = runTest {
        val s = saldo()
        filas = listOf(cobro("c1", "orden-1", 5000))
        val sello = s.sello()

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
