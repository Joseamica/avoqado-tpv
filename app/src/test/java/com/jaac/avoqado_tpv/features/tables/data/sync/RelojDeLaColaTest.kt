package com.jaac.avoqado_tpv.features.tables.data.sync

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentDao
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * hz:80ad6cb1:D2 (paso C): la marca de salida la pone el único escritor de acuses, antes de escribirlo, y sólo avanza; las escrituras de
 * cobros se cuentan mientras ocurren (dirección B).
 */
class RelojDeLaColaTest {

    @Test
    fun la_marca_de_un_acuse_ya_esta_puesta_cuando_la_fila_se_ve_confirmada() = runTest {
        val dao = mockk<SyncIntentDao>()
        val secureStorage = mockk<SecureStorage>()
        every { secureStorage.getSerialNumber() } returns "term-1"
        every { secureStorage.getFirmaDeAutor() } returns null
        lateinit var outbox: SyncOutbox
        var marcadaAlEscribir: Boolean? = null
        coEvery { dao.resolve("c1", any(), any(), any(), any()) } answers {
            // Quien lea la fila ya confirmada (justo después de esta escritura) ya debe ver su marca.
            marcadaAlEscribir = "c1" in outbox.reloj.salidasDesde(1)
            1
        }
        outbox = SyncOutbox(dao, mockk<TablesApiService>(), secureStorage, shiftRepository = com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture())
        outbox.reloj.sello()

        outbox.applyAck("c1", "ACKED", null)

        assertThat(marcadaAlEscribir).isTrue()
    }

    @Test
    fun cuenta_para_la_lectura_que_ya_habia_salido_y_no_para_la_que_sale_despues() {
        val reloj = RelojDeLaCola()
        val antes = reloj.sello()
        reloj.alSalir("c1")
        val despues = reloj.sello()

        assertThat(reloj.salidasDesde(antes)).containsExactly("c1")
        assertThat(reloj.salidasDesde(despues)).isEmpty()
    }

    /** Codex c-r3 #1 (dirección B): mientras la fila de un cobro se escribe todavía no se ve; quien va a cobrar espera a que termine. */
    @Test
    fun la_escritura_de_un_cobro_se_cuenta_mientras_ocurre() = runTest {
        val dao = mockk<SyncIntentDao>()
        val secureStorage = mockk<SecureStorage>(relaxed = true)
        lateinit var outbox: SyncOutbox
        var terminoMientrasEscribia: Boolean? = null
        coEvery { dao.insertWithSeq(any()) } coAnswers {
            terminoMientrasEscribia = outbox.reloj.esperarEscrituras(setOf("orden-A"), topeMs = 20)
            1L
        }
        outbox = SyncOutbox(dao, mockk<TablesApiService>(), secureStorage, shiftRepository = com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture())

        outbox.enqueue("v", SyncIntentTypes.ADD_ITEMS, com.google.gson.JsonObject().apply { addProperty("orderId", "orden-A") }, id = "r1")

        assertThat(terminoMientrasEscribia).isFalse()
        assertThat(outbox.reloj.esperarEscrituras(setOf("orden-A"), topeMs = 0)).isTrue()
    }

    /** hz:14c40593:D5 (T2): separar escribe la llave de la cuenta nueva, y «Deshacer» la nombra como origen: quien la cobre también espera. */
    @Test
    fun separar_y_deshacer_tambien_cuentan_como_escritura_de_la_cuenta_nueva() = runTest {
        val dao = mockk<SyncIntentDao>()
        lateinit var outbox: SyncOutbox
        val terminaron = mutableListOf<Boolean>()
        coEvery { dao.insertWithSeq(any()) } coAnswers {
            terminaron += outbox.reloj.esperarEscrituras(setOf("K"), topeMs = 20)
            1L
        }
        outbox = SyncOutbox(dao, mockk<TablesApiService>(), mockk<SecureStorage>(relaxed = true), shiftRepository = com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture())

        for ((tipo, llave) in listOf(SyncIntentTypes.SPLIT_ORDER to "newLocalOrderId", SyncIntentTypes.MERGE_ORDERS to "sourceLocalOrderId")) {
            outbox.enqueue("v", tipo, com.google.gson.JsonObject().apply { addProperty("orderId", "O"); addProperty(llave, "K") })
        }

        assertThat(terminaron).containsExactly(false, false)
    }

    @Test
    fun la_espera_termina_cuando_termina_la_escritura() = runTest {
        val reloj = RelojDeLaCola()
        val sigue = kotlinx.coroutines.CompletableDeferred<Unit>()
        launch { reloj.escribiendo(setOf("orden-A")) { sigue.await() } }
        testScheduler.runCurrent()
        val espera = async { reloj.esperarEscrituras(setOf("orden-A"), topeMs = 5_000) }
        testScheduler.runCurrent()
        assertThat(espera.isCompleted).isFalse()

        sigue.complete(Unit)

        assertThat(espera.await()).isTrue()
    }

    /** Una escritura que falla (el disco, la caja cerrada) también deja de contarse: la tarjeta no espera para siempre. */
    @Test
    fun una_escritura_que_falla_deja_de_contarse() = runTest {
        val reloj = RelojDeLaCola()
        runCatching { reloj.escribiendo<Unit>(setOf("orden-A")) { error("no se pudo guardar") } }

        assertThat(reloj.esperarEscrituras(setOf("orden-A"), topeMs = 0)).isTrue()
    }

    /** Una escritura atorada (Room o el candado de la caja) no deja la tarjeta esperando para siempre: al tope, no se cobra. */
    @Test
    fun una_escritura_atorada_vence_el_tope() = runTest {
        val reloj = RelojDeLaCola()
        val atorada = launch { reloj.escribiendo(setOf("orden-A")) { kotlinx.coroutines.awaitCancellation() } }
        testScheduler.runCurrent()

        assertThat(reloj.esperarEscrituras(setOf("orden-A"), topeMs = 100)).isFalse()
        atorada.cancel()
    }

    /** Codex c-plan-b #6: lo que se escribe de otra mesa no hace esperar; lo que no se sabe de quién es, sí. */
    @Test
    fun solo_espera_las_escrituras_de_su_cuenta() = runTest {
        val reloj = RelojDeLaCola()
        val otraMesa = launch { reloj.escribiendo(setOf("orden-B")) { kotlinx.coroutines.awaitCancellation() } }
        testScheduler.runCurrent()

        assertThat(reloj.esperarEscrituras(setOf("orden-A", "local-A"), topeMs = 0)).isTrue()
        assertThat(reloj.esperarEscrituras(setOf("orden-B"), topeMs = 0)).isFalse()

        val sinCuenta = launch { reloj.escribiendo(null) { kotlinx.coroutines.awaitCancellation() } }
        testScheduler.runCurrent()
        assertThat(reloj.esperarEscrituras(setOf("orden-A"), topeMs = 0)).isFalse()

        otraMesa.cancel()
        sinCuenta.cancel()
    }

    @Test
    fun la_marca_solo_avanza() {
        val reloj = RelojDeLaCola()
        reloj.sello()
        reloj.alSalir("c1")
        val nueva = reloj.sello()
        reloj.alSalir("c1") // el mismo acuse repetido más tarde (reintento): no la regresa
        reloj.sello()
        reloj.alSalir("c2")

        assertThat(reloj.salidasDesde(nueva)).containsExactly("c1", "c2")
    }
}
