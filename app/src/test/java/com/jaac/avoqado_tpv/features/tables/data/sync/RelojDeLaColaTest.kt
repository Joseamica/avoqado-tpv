package com.jaac.avoqado_tpv.features.tables.data.sync

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentDao
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** hz:80ad6cb1:D2 (paso C): la marca de salida la pone el único escritor de acuses, antes de escribirlo, y sólo avanza. */
class RelojDeLaColaTest {

    @Test
    fun la_marca_de_un_acuse_ya_esta_puesta_cuando_la_fila_se_ve_confirmada() = runTest {
        val dao = mockk<SyncIntentDao>()
        val secureStorage = mockk<SecureStorage>()
        every { secureStorage.getSerialNumber() } returns "term-1"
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

    /** Codex c-r1 #1: lo que entra a la cola después de una lectura también cuenta como cambio; el cobro propio ya contado, no. */
    @Test
    fun lo_que_entra_cambia_la_cola_salvo_lo_que_ya_se_conto() {
        val reloj = RelojDeLaCola()
        val lectura = reloj.sello()
        assertThat(reloj.cambioDesde(lectura)).isFalse()

        reloj.alEntrar("c1")
        assertThat(reloj.cambioDesde(lectura)).isTrue()
        assertThat(reloj.cambioDesde(lectura, salvo = setOf("c1"))).isFalse()
        assertThat(reloj.cambioDesde(reloj.sello())).isFalse()
    }

    @Test
    fun la_marca_de_entrada_ya_esta_puesta_cuando_la_fila_se_escribe() = runTest {
        val dao = mockk<SyncIntentDao>()
        val secureStorage = mockk<SecureStorage>(relaxed = true)
        lateinit var outbox: SyncOutbox
        var marcadaAlEscribir: Boolean? = null
        coEvery { dao.insertWithSeq(any()) } coAnswers {
            marcadaAlEscribir = outbox.reloj.cambioDesde(1)
            1L
        }
        outbox = SyncOutbox(dao, mockk<TablesApiService>(), secureStorage, shiftRepository = com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture())
        outbox.reloj.sello()

        outbox.enqueue("v", SyncIntentTypes.ADD_ITEMS, com.google.gson.JsonObject(), id = "r1")

        assertThat(marcadaAlEscribir).isTrue()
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
