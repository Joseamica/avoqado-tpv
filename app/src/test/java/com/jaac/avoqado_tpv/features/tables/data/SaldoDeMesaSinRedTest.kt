package com.jaac.avoqado_tpv.features.tables.data

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.MainDispatcherRule
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.RelojDeLaCola
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.math.BigDecimal

/**
 * D86 (encargo 3af794): el saldo con el que la TPV cobra en efectivo una mesa que ELLA abrió sin red. Todo sale de lo que esta
 * terminal le mandó (rondas, valuadas al mandarlas) menos el efectivo que ya encoló; lo que no se puede asegurar queda en gris.
 */
class SaldoDeMesaSinRedTest {

    @get:org.junit.Rule val mainDispatcherRule = MainDispatcherRule()

    private val cuenta = "local-1"
    private var seq = 0L

    private fun fila(tipo: String, payload: String, estado: String = SyncIntentEntity.STATUS_PENDING, id: String = "i${seq + 1}") =
        SyncIntentEntity(id = id, venueId = "v", seq = ++seq, type = tipo, payloadJson = payload, status = estado)

    private fun apertura() = fila(SyncIntentTypes.OPEN_TABLE, """{"tableId":"m1","covers":2,"localOrderId":"$cuenta"}""", id = "abrir")
    private fun ronda(id: String) = fila(SyncIntentTypes.ADD_ITEMS, """{"localOrderId":"$cuenta","items":[{"productId":"p","quantity":1}]}""", id = id)
    private fun cobro(id: String, centavos: Long, propina: Long = 0) =
        fila(SyncIntentTypes.PAY_CASH, """{"localOrderId":"$cuenta","amountCents":$centavos,"tipCents":$propina,"method":"CASH"}""", id = id)

    @Test
    fun rondas_menos_lo_cobrado_es_lo_que_falta() {
        val filas = listOf(apertura(), ronda("r1"), ronda("r2"), cobro("c1", 2000, propina = 500))
        val saldo = saldoDeCuentaProvisional(cuenta, filas, mapOf("r1" to BigDecimal("45.00"), "r2" to BigDecimal("20.50")))

        assertThat(saldo).isInstanceOf(SaldoSinRed.Conocido::class.java)
        saldo as SaldoSinRed.Conocido
        assertThat(saldo.rondas).isEqualTo(BigDecimal("65.50"))
        // La propina no paga la cuenta: sólo amountCents.
        assertThat(saldo.cobrado).isEqualTo(BigDecimal("20.00"))
        assertThat(saldo.porPagar).isEqualTo(BigDecimal("45.50"))
    }

    @Test
    fun cobrado_de_mas_no_da_negativo() {
        val saldo = saldoDeCuentaProvisional(cuenta, listOf(apertura(), ronda("r1"), cobro("c1", 5000)), mapOf("r1" to BigDecimal("45.00")))
        assertThat((saldo as SaldoSinRed.Conocido).porPagar).isEqualTo(BigDecimal("0.00"))
    }

    @Test
    fun sin_la_apertura_en_la_cola_queda_en_gris() {
        val saldo = saldoDeCuentaProvisional(cuenta, listOf(ronda("r1")), mapOf("r1" to BigDecimal("45.00")))
        assertThat(saldo).isEqualTo(SaldoSinRed.EnGris(SALDO_NO_RECUPERADO))
    }

    @Test
    fun una_ronda_en_la_cola_sin_su_valor_queda_en_gris() {
        // P. ej. la app se reinició: la cola sigue en disco, la libreta en memoria no.
        val saldo = saldoDeCuentaProvisional(cuenta, listOf(apertura(), ronda("r1")), emptyMap())
        assertThat(saldo).isEqualTo(SaldoSinRed.EnGris(SALDO_NO_RECUPERADO))
    }

    @Test
    fun un_valor_de_la_libreta_sin_su_ronda_pendiente_queda_en_gris() {
        // La ronda se descartó (rechazo en línea) o ya subió: la libreta ya no describe la cola.
        val saldo = saldoDeCuentaProvisional(cuenta, listOf(apertura()), mapOf("r1" to BigDecimal("45.00")))
        assertThat(saldo).isEqualTo(SaldoSinRed.EnGris(CUENTA_SE_ACTUALIZA))
    }

    @Test
    fun otro_cambio_sin_subir_de_la_cuenta_queda_en_gris() {
        val mover = fila(SyncIntentTypes.MOVE_ORDER, """{"localOrderId":"$cuenta","targetTableId":"m2"}""")
        val saldo = saldoDeCuentaProvisional(cuenta, listOf(apertura(), ronda("r1"), mover), mapOf("r1" to BigDecimal("45.00")))
        assertThat(saldo).isEqualTo(SaldoSinRed.EnGris(CAMBIOS_SIN_SINCRONIZAR))
    }

    /** N86 sin internet, 23-dic: corregir «Ana» por «Pedro» dejaba la cuenta sin poder cobrarse en efectivo. Las personas sí pueden mover el total. */
    @Test
    fun D2_cambiar_solo_el_nombre_no_impide_cobrar() {
        fun con(cambio: String) = saldoDeCuentaProvisional(
            cuenta, listOf(apertura(), ronda("r1"), fila(SyncIntentTypes.UPDATE_DETAILS, """{"localOrderId":"$cuenta",$cambio}""")), mapOf("r1" to BigDecimal("45.00")),
        )
        assertThat((con("\"name\":\"Pedro\"") as SaldoSinRed.Conocido).porPagar).isEqualTo(BigDecimal("45.00"))
        assertThat(con("\"name\":\"Pedro\",\"covers\":8")).isEqualTo(SaldoSinRed.EnGris(CAMBIOS_SIN_SINCRONIZAR))
    }

    @Test
    fun un_rechazo_de_la_cuenta_queda_en_gris() {
        val rechazada = fila(SyncIntentTypes.ADD_ITEMS, """{"localOrderId":"$cuenta","items":[]}""", estado = SyncIntentEntity.STATUS_REJECTED, id = "r9")
        val saldo = saldoDeCuentaProvisional(cuenta, listOf(apertura(), ronda("r1"), rechazada), mapOf("r1" to BigDecimal("45.00")))
        assertThat(saldo).isEqualTo(SaldoSinRed.EnGris(CAMBIOS_SIN_SINCRONIZAR))
    }

    @Test
    fun las_filas_de_otra_cuenta_no_cuentan() {
        val otra = fila(SyncIntentTypes.MOVE_ORDER, """{"localOrderId":"otra","targetTableId":"m2"}""")
        val otroCobro = fila(SyncIntentTypes.PAY_CASH, """{"orderId":"local-10","amountCents":999}""")
        val saldo = saldoDeCuentaProvisional(cuenta, listOf(apertura(), ronda("r1"), otra, otroCobro), mapOf("r1" to BigDecimal("45.00")))
        assertThat((saldo as SaldoSinRed.Conocido).porPagar).isEqualTo(BigDecimal("45.00"))
    }

    @Test
    fun un_cobro_con_importe_ilegible_queda_en_gris() {
        val raro = fila(SyncIntentTypes.PAY_CASH, """{"localOrderId":"$cuenta","amountCents":"veinte"}""")
        val saldo = saldoDeCuentaProvisional(cuenta, listOf(apertura(), ronda("r1"), raro), mapOf("r1" to BigDecimal("45.00")))
        assertThat(saldo).isEqualTo(SaldoSinRed.EnGris(SALDO_NO_RECUPERADO))
    }

    @Test
    fun la_libreta_guarda_rondas_por_cuenta_y_sigue_al_ascenso() {
        val libreta = SaldoDeMesaSinRed.Libreta()
        libreta.anotarRonda(cuenta, "r1", BigDecimal("45.00"))
        libreta.anotarRonda("otra", "r2", BigDecimal("10.00"))

        assertThat(libreta.rondasDe(cuenta)).containsExactly("r1", BigDecimal("45.00"))
        libreta.olvidar(cuenta)
        assertThat(libreta.rondasDe(cuenta)).isEmpty()
        assertThat(libreta.rondasDe("otra")).containsExactly("r2", BigDecimal("10.00"))
    }

    @Test
    fun un_cobro_propio_rechazado_deja_la_mesa_por_revisar() {
        val rechazado = fila(SyncIntentTypes.PAY_CASH, """{"localOrderId":"$cuenta","amountCents":4000}""", estado = SyncIntentEntity.STATUS_REJECTED)
        val saldo = saldoDeCuentaProvisional(cuenta, listOf(apertura(), ronda("r1"), rechazado), mapOf("r1" to BigDecimal("100.00")))
        assertThat(saldo).isEqualTo(SaldoSinRed.EnGris(MESA_COBRO_POR_REVISAR))
    }

    @Test
    fun en_una_cuenta_del_servidor_lo_propio_sin_subir_y_el_cobro_rechazado_bloquean() {
        val ronda = fila(SyncIntentTypes.ADD_ITEMS, """{"orderId":"orden-1","items":[]}""")
        val cobro = fila(SyncIntentTypes.PAY_CASH, """{"localOrderId":"$cuenta","amountCents":4000}""")
        val cobroRechazado = cobro.copy(status = SyncIntentEntity.STATUS_REJECTED)
        val rondaRechazada = ronda.copy(status = SyncIntentEntity.STATUS_REJECTED)
        val cuentas = listOf("orden-1", cuenta)

        assertThat(pendienteDeSubirEn(cuentas, emptyList())).isNull()
        assertThat(pendienteDeSubirEn(cuentas, listOf(ronda))).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)
        assertThat(pendienteDeSubirEn(cuentas, listOf(ronda, cobro))).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        assertThat(pendienteDeSubirEn(cuentas, listOf(cobroRechazado))).isEqualTo(MESA_COBRO_POR_REVISAR)
        // Un rechazo que no es cobro ya no va a llegar: el SERVIDOR manda.
        assertThat(pendienteDeSubirEn(cuentas, listOf(rondaRechazada))).isNull()
        // De otra cuenta no cuenta.
        assertThat(pendienteDeSubirEn(listOf("orden-2"), listOf(ronda, cobroRechazado))).isNull()
    }

    /** hz:14c40593:D5 (T2): al separar, `orderId` es la cuenta original; la que nació viene en `createdOrderId`. */
    @Test
    fun una_cuenta_tambien_nace_de_separar_otra() {
        val aceptada = fila(SyncIntentTypes.SPLIT_ORDER, """{"orderId":"orden-1","newLocalOrderId":"$cuenta"}""", estado = SyncIntentEntity.STATUS_ACKED)
            .copy(resultJson = """{"orderId":"orden-1","sourceVersion":8,"createdOrderId":"orden-2","createdOrderNumber":"A-102","createdVersion":3}""")

        assertThat(aperturaConfirmadaDe(cuenta, listOf(aceptada))).isEqualTo(AperturaConfirmada("orden-2", "A-102", 3))
        assertThat(idsLocalesDe("orden-2", listOf(aceptada))).containsExactly(cuenta)
        assertThat(idsLocalesDe("orden-1", listOf(aceptada))).isEmpty()
        val enLaCola = aceptada.copy(status = SyncIntentEntity.STATUS_PENDING, resultJson = null)
        assertThat(aperturaConfirmadaDe(cuenta, listOf(enLaCola))).isNull()
    }

    /** hz:14c40593:D5 (T3): lo cobrado en una cuenta que no se pudo separar casi siempre cae en la original: se busca también con esa llave. */
    @Test
    fun la_llave_de_una_separacion_que_no_procedio_tambien_es_de_la_original() {
        val separacion = fila(SyncIntentTypes.SPLIT_ORDER, """{"orderId":"orden-1","newLocalOrderId":"$cuenta"}""")
        for (estado in listOf(SyncIntentEntity.STATUS_REJECTED, SyncIntentEntity.STATUS_DISMISSED, SyncIntentEntity.STATUS_DISCARDED)) {
            assertThat(idsLocalesDe("orden-1", listOf(separacion.copy(status = estado)))).containsExactly(cuenta)
            assertThat(idsLocalesDe("orden-2", listOf(separacion.copy(status = estado)))).isEmpty()
        }
        assertThat(idsLocalesDe("orden-1", listOf(separacion))).isEmpty() // en la cola, la nueva sigue siendo otra cuenta
    }

    /** hz:14c40593:D5 (T3): la cola no trae precios; sin esto, una ronda sin red en la cuenta original la deja en gris. */
    @Test
    fun la_ronda_que_se_queda_en_la_cola_anota_su_valor_tambien_en_una_cuenta_del_SERVIDOR() = runTest {
        for ((llego, anotadas) in listOf(false to 1, true to 0)) {
            val sesion = TableSession.Active(tableId = "m1", orderId = "orden-1", version = 3)
            val carrito = PendingRoundCart().apply {
                ensureOrder(sesion)
                repeat(2) { addSimple(productId = "cafe", name = "Café", unitPrice = BigDecimal("45.00")) }
            }
            val repository = mockk<TablesRepository>()
            var llave = ""
            coEvery { repository.addItems("v", "orden-1", any(), any(), any(), any()) } coAnswers {
                llave = arg(4)
                Result.success(OrderDetail(id = "orden-1", items = listOf(OrderDetailItem(id = if (llego) "item-1" else "pending-0"))))
            }
            val saldo = SaldoDeMesaSinRed(mockk())

            EnvioDeRondas(carrito, TableSession(), repository, mockk(), saldo).enviar("v", sesion)

            assertThat(saldo.libreta.rondasDe("orden-1").toList()).isEqualTo(listOf(llave to BigDecimal("90.00")).take(anotadas))
        }
    }

    @Test
    fun los_ids_locales_de_una_cuenta_salen_de_su_apertura_confirmada() {
        val confirmada = apertura().copy(status = SyncIntentEntity.STATUS_ACKED, resultJson = """{"localOrderId":"$cuenta","orderId":"orden-1"}""")
        val otra = fila(SyncIntentTypes.OPEN_TABLE, """{"localOrderId":"local-9"}""", estado = SyncIntentEntity.STATUS_ACKED).copy(resultJson = """{"orderId":"orden-9"}""")
        assertThat(idsLocalesDe("orden-1", listOf(confirmada, otra))).containsExactly(cuenta)
        assertThat(aperturaConfirmadaDe(cuenta, listOf(confirmada, otra))?.orderId).isEqualTo("orden-1")
    }

    // region — hz:80ad6cb1:D2 (dirección A, founder 14-dic): la regla única de «Tarjeta»

    private val subiendo = DineroPropio(llave = "k1", estado = "PENDING", quieta = false)
    private val revisado = DineroPropio(llave = "k2", estado = "FAILED·true·true·false", quieta = true)
    private fun pago(llave: String, status: String = "COMPLETED", type: String? = "REGULAR") =
        com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailPayment(idempotencyKey = llave, status = status, type = type)

    @Test
    fun lo_que_sigue_subiendo_frena_salvo_que_la_lectura_traiga_su_llave() {
        val foto = mapOf("c1" to subiendo)
        assertThat(laLecturaNoTraeDineroPropio(foto, foto, emptySet(), emptyList())).isTrue()
        assertThat(laLecturaNoTraeDineroPropio(foto, foto, emptySet(), listOf(pago("k1")))).isFalse()
        // Un reembolso o un cobro no completado con esa llave no cuenta como traído.
        assertThat(laLecturaNoTraeDineroPropio(foto, foto, emptySet(), listOf(pago("k1", type = "REFUND")))).isTrue()
        assertThat(laLecturaNoTraeDineroPropio(foto, foto, emptySet(), listOf(pago("k1", status = "PENDING")))).isTrue()
    }

    @Test
    fun lo_que_ya_estaba_quieto_y_nadie_toco_no_frena() {
        val foto = mapOf("pago:7" to revisado, "libreta:a1" to DineroPropio(llave = null, estado = "HECHO", quieta = true))
        assertThat(laLecturaNoTraeDineroPropio(foto, foto, emptySet(), emptyList())).isFalse()
        // Quieto que se borró mientras tanto (un cobro subido que la cola limpia): tampoco.
        assertThat(laLecturaNoTraeDineroPropio(foto, emptyMap(), emptySet(), emptyList())).isFalse()
    }

    /** Codex c-r5 #1: un cobro con tarjeta «Revisado» que se reintenta a mano y sube mientras viaja la lectura, que todavía no lo trae. */
    @Test
    fun lo_revisado_que_se_reintenta_mientras_se_lee_frena() {
        val antes = mapOf("pago:7" to revisado)
        val despues = mapOf("pago:7" to revisado.copy(estado = "SUCCESS·true·true·false"))
        assertThat(laLecturaNoTraeDineroPropio(antes, despues, setOf("pago:7"), emptyList())).isTrue()
        assertThat(laLecturaNoTraeDineroPropio(antes, despues, setOf("pago:7"), listOf(pago("k2")))).isFalse()
        // Aunque la fila se vea igual, si el reloj la vio salir de la cola mientras se leía, se compara por su llave.
        assertThat(laLecturaNoTraeDineroPropio(antes, antes, setOf("pago:7"), emptyList())).isTrue()
    }

    @Test
    fun lo_que_aparece_durante_la_lectura_frena_y_sin_llave_siempre() {
        val nueva = mapOf("c9" to subiendo.copy(llave = "k9"))
        assertThat(laLecturaNoTraeDineroPropio(emptyMap(), nueva, emptySet(), emptyList())).isTrue()
        assertThat(laLecturaNoTraeDineroPropio(emptyMap(), nueva, emptySet(), listOf(pago("k9")))).isFalse()
        // Un intento de la libreta que aparta dinero no trae llave: frena mientras aparte.
        val enLaLibreta = mapOf("libreta:a2" to DineroPropio(llave = null, estado = "CERCA", quieta = false))
        assertThat(laLecturaNoTraeDineroPropio(enLaLibreta, enLaLibreta, emptySet(), listOf(pago("k9")))).isTrue()
    }

    @Test
    fun lo_que_subia_y_desaparece_mientras_se_lee_se_compara_por_su_llave() {
        val antes = mapOf("c1" to subiendo)
        assertThat(laLecturaNoTraeDineroPropio(antes, emptyMap(), setOf("c1"), emptyList())).isTrue()
        assertThat(laLecturaNoTraeDineroPropio(antes, emptyMap(), setOf("c1"), listOf(pago("k1")))).isFalse()
    }

    // endregion

    /** hz:d9cc7052:D2 (Codex r1 #5): con algo propio por subir, la ventana de la mesa no promete un importe. */
    @Test
    fun tiene_algo_sin_subir_si_esta_en_la_cola_de_mesas_o_en_la_de_pagos() = runTest {
        val outbox = mockk<SyncOutbox>()
        val pagos = mockk<PendingPaymentDao>()
        val saldo = SaldoDeMesaSinRed(outbox, pagos)
        every { outbox.reloj } returns RelojDeLaCola()
        coEvery { outbox.aperturasConfirmadasConResultado("v", cuenta) } returns emptyList()
        coEvery { outbox.vivasQueMencionan("v", cuenta) } returns emptyList()
        coEvery { pagos.deLasCuentas("v", listOf(cuenta)) } returns emptyList()
        assertThat(saldo.tieneAlgoSinSubir("v", cuenta)).isFalse()

        coEvery { outbox.vivasQueMencionan("v", cuenta) } returns listOf(ronda("r1"))
        assertThat(saldo.tieneAlgoSinSubir("v", cuenta)).isTrue()

        coEvery { outbox.vivasQueMencionan("v", cuenta) } returns emptyList()
        coEvery { pagos.deLasCuentas("v", listOf(cuenta)) } returns listOf(mockk())
        assertThat(saldo.tieneAlgoSinSubir("v", cuenta)).isTrue()

        // Codex código r1 #2: el efectivo en cola nombra la cuenta original, pero el SERVIDOR lo pondrá en la aparte, que es ésta.
        // r2 #2: lo de otra cuenta que no tiene que ver (p. ej. atorado en otra mesa) no le quita el importe.
        coEvery { pagos.deLasCuentas("v", listOf(cuenta)) } returns emptyList()
        coEvery { outbox.aperturasConfirmadasConResultado("v", "original") } returns emptyList()
        coEvery { outbox.vivasQueMencionan("v", "original") } returns
            listOf(fila(SyncIntentTypes.PAY_CASH, """{"orderId":"original","amountCents":999}"""))
        assertThat(saldo.tieneAlgoSinSubir("v", cuenta)).isFalse()
        assertThat(saldo.tieneAlgoSinSubir("v", cuenta, aparteDe = "original")).isTrue()
    }

    /** N86 sin internet, 23-dic: tras guardar una cortesía, la cuenta seguía diciendo «Cobrar $107.10» como si nada. */
    @Test
    fun D4_lo_que_espera_en_la_cola_y_cambia_el_total_de_la_cuenta() = runTest {
        val outbox = mockk<SyncOutbox> { every { reloj } returns RelojDeLaCola() }
        coEvery { outbox.aperturasConfirmadasConResultado("v", "orden-1") } returns emptyList()
        suspend fun cambiaCon(tipo: String, estado: String = SyncIntentEntity.STATUS_PENDING): Boolean {
            coEvery { outbox.vivasQueMencionan("v", "orden-1") } returns listOf(fila(tipo, """{"orderId":"orden-1"}""", estado))
            return SaldoDeMesaSinRed(outbox).totalPorCambiar("v", "orden-1", emptyList())
        }

        // Ni la ronda ni el efectivo: ésos ya se dicen aparte.
        assertThat(SyncIntentTypes.ALL.filter { cambiaCon(it) }).containsExactly(
            SyncIntentTypes.COMP_ORDER, SyncIntentTypes.APPLY_DISCOUNT, SyncIntentTypes.APPLY_SERVICE_CHARGE, SyncIntentTypes.SPLIT_ORDER,
            SyncIntentTypes.SPLIT_BY_SEAT, SyncIntentTypes.MERGE_ORDERS, SyncIntentTypes.CANCEL_ORDER,
        )
        assertThat(cambiaCon(SyncIntentTypes.COMP_ORDER, SyncIntentEntity.STATUS_REJECTED)).isFalse()
    }

    @Test
    fun D4_las_cuentas_con_algo_sin_subir_que_cambia_su_importe_van_por_su_id_real() = runTest {
        val outbox = mockk<SyncOutbox>()
        val pagos = mockk<PendingPaymentDao>()
        coEvery { outbox.porSubir("v") } returns listOf(
            fila(SyncIntentTypes.ADD_ITEMS, """{"orderId":"ronda"}"""),
            fila(SyncIntentTypes.PAY_CASH, """{"orderId":"efectivo"}"""),
            fila(SyncIntentTypes.APPLY_DISCOUNT, """{"orderId":"descuento"}"""),
            fila(SyncIntentTypes.MOVE_ORDER, """{"orderId":"movida"}"""),
            fila(SyncIntentTypes.ASSIGN_ORDER, """{"orderId":"reasignada"}"""),
            fila(SyncIntentTypes.ADD_ITEMS, """{"localOrderId":"$cuenta"}"""),
            fila(SyncIntentTypes.ADD_ITEMS, """{"localOrderId":"sin-subir"}"""),
        )
        coEvery { outbox.aperturasConfirmadasQueMencionan("v", cuenta) } returns
            listOf(apertura().copy(status = SyncIntentEntity.STATUS_ACKED, resultJson = """{"orderId":"abierta-sin-red"}"""))
        coEvery { outbox.aperturasConfirmadasQueMencionan("v", "sin-subir") } returns emptyList()
        coEvery { pagos.cuentasConCobroSinSubir("v") } returns listOf("tarjeta")

        assertThat(SaldoDeMesaSinRed(outbox, pagos).cuentasPorSincronizar("v"))
            .containsExactly("ronda", "efectivo", "descuento", "abierta-sin-red", "tarjeta")
    }

    @Test
    fun hz14c40593_D5_la_cuenta_que_se_separo_sin_red_no_dice_sin_subir_porque_el_plano_ya_dice_lo_que_le_quedo() = runTest {
        val outbox = mockk<SyncOutbox>()
        val pagos = mockk<PendingPaymentDao>()
        coEvery { outbox.porSubir("v") } returns listOf(
            fila(SyncIntentTypes.SPLIT_ORDER, """{"orderId":"orden-4","newLocalOrderId":"K1"}"""),
            fila(SyncIntentTypes.PAY_CASH, """{"localOrderId":"K1"}"""),
            fila(SyncIntentTypes.PAY_CASH, """{"orderId":"orden-4"}"""),
        )
        coEvery { outbox.aperturasConfirmadasQueMencionan("v", "K1") } returns emptyList()
        coEvery { pagos.cuentasConCobroSinSubir("v") } returns emptyList()
        val saldo = SaldoDeMesaSinRed(outbox, pagos)

        assertThat(saldo.cuentasPorSincronizar("v")).isEmpty()

        // La tarjeta que falta registrar no está en ese resto: ahí sí lo dice.
        coEvery { pagos.cuentasConCobroSinSubir("v") } returns listOf("orden-4")
        assertThat(saldo.cuentasPorSincronizar("v")).containsExactly("orden-4")

        // Deshacer una que ya había subido: de la cola no sale cuánto le queda, así que sí lo dice.
        coEvery { pagos.cuentasConCobroSinSubir("v") } returns emptyList()
        coEvery { outbox.porSubir("v") } returns
            listOf(fila(SyncIntentTypes.MERGE_ORDERS, """{"orderId":"orden-4","sourceOrderId":"orden-5","deshacerSeparacion":true}"""))
        assertThat(saldo.cuentasPorSincronizar("v")).containsExactly("orden-4")
    }

    /** hz:d9cc7052:D2 (Codex código r3 #3): quien ya consultó la cola antes de escucharla necesita también la primera foto. */
    @Test
    fun los_cambios_de_la_cola_traen_la_primera_foto_solo_si_se_pide() = runTest {
        val outbox = mockk<SyncOutbox>()
        every { outbox.observarCambios("v") } returns flowOf(0)
        val saldo = SaldoDeMesaSinRed(outbox)

        assertThat(saldo.cambiosDeLaCola("v").toList()).isEmpty()
        assertThat(saldo.cambiosDeLaCola("v", conLaDeAhora = true).toList()).hasSize(1)
    }

    @Test
    fun el_acuse_de_la_apertura_que_llega_entre_dos_lecturas_no_esconde_la_ronda() = runTest {
        // Codex r14 #1 (hz:403fe421:D6): vale para el aviso de «Ver cuenta» y para «Pagar».
        val apertura = apertura()
        val ronda = ronda("r1")
        suspend fun conAcuseEnMedio(pregunta: suspend (SaldoDeMesaSinRed) -> Boolean): Boolean {
            var confirmada = false
            val cola = mockk<SyncOutbox>(relaxed = true)
            coEvery { cola.vivasQueMencionan(any(), any()) } returns emptyList()
            coEvery { cola.vivasQueMencionan("v", cuenta) } returns listOf(ronda)
            coEvery { cola.vivasQueMencionan("v", "localOrderId") } answers {
                (if (confirmada) listOf(ronda) else listOf(apertura, ronda)).also { confirmada = true }
            }
            coEvery { cola.aperturasConfirmadasConResultado("v", "orden-1") } answers {
                val acuse = apertura.copy(status = SyncIntentEntity.STATUS_ACKED, resultJson = """{"orderId":"orden-1"}""")
                (if (confirmada) listOf(acuse) else emptyList()).also { confirmada = true }
            }
            return pregunta(SaldoDeMesaSinRed(cola))
        }
        assertThat(conAcuseEnMedio { it.rondaSinSubir("v", "orden-1", emptyList(), "m1", null) }).isTrue()
        assertThat(conAcuseEnMedio { it.pendienteDeSubir("v", "orden-1", mesa = "m1") != null }).isTrue()
    }
}
