package com.jaac.avoqado_tpv.features.onlineorders.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaPorImprimir
import com.jaac.avoqado_tpv.features.onlineorders.domain.ConteoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.Folio
import com.jaac.avoqado_tpv.features.onlineorders.domain.PaginaDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.Salida
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.math.BigDecimal
import java.time.Instant
import java.util.concurrent.Executor
import kotlin.coroutines.EmptyCoroutineContext

/**
 * hz:a5bfc2b4:D1: la red se cae al cobrar aquí en efectivo y sigue caída a su hora. El SERVIDOR lo ve por pagar y ninguna otra caja lo
 * sabe: lo dice esta terminal, con lo que tiene en su cola de cobros (la de verdad, en memoria).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class CobradoSinRedAvisaRoomTest {
    private lateinit var db: AvoqadoDatabase
    private val folios = mockk<FoliosRepository>()
    private val storage = mockk<SecureStorage>(relaxed = true)

    /** Las 8:45 del SERVIDOR, la hora de prepararlos; todo se cuenta en milisegundos desde ahí. */
    private val ocho45 = Instant.parse("2026-12-24T14:45:00Z").toEpochMilli()
    private var hora = 0L
    private var respuesta: Result<PaginaDeFolios> = Result.failure(IOException("sin red"))

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AvoqadoDatabase::class.java)
            .allowMainThreadQueries().setQueryExecutor(Executor { it.run() }).setTransactionExecutor(Executor { it.run() }).build()
        every { storage.getToken() } returns "tok"
        every { storage.getVenueId() } returns "v1"
        every { storage.getStaffId() } returns "st1"
        coEvery { folios.listar("v1", any(), any()) } coAnswers { respuesta }
    }

    @After fun tearDown() { db.close() }

    private fun porPagar(id: String, prepararA: Long? = ocho45) = Folio(
        orderId = id, onlineOrderId = null, folio = "W$id", estado = "PENDING_ACCEPTANCE", nombre = "Ana", telefono = null, nota = null,
        creadoEn = null, venceEn = null, total = BigDecimal("10.00"), falta = BigDecimal("10.00"), estadoDePago = "PENDING",
        necesitaImprimir = false, productos = emptyList(), esDeSalida = true,
        salida = Salida(Instant.ofEpochMilli(ocho45 + 900_000), "Yoga", prepararA = prepararA?.let(Instant::ofEpochMilli)),
    )

    private fun pagado(id: String) = porPagar(id).copy(
        estado = "ACCEPTED", falta = BigDecimal("0.00"), salida = Salida(Instant.ofEpochMilli(ocho45 + 900_000), "Yoga", sale = Instant.ofEpochMilli(ocho45)),
    )

    private fun lista(
        porPagar: List<Folio>,
        porEntregar: List<Folio> = emptyList(),
        comandas: List<ComandaPorImprimir> = emptyList(),
    ): (Long) -> Result<PaginaDeFolios> = { ms ->
        Result.success(
            PaginaDeFolios(
                Instant.ofEpochMilli(ocho45 + ms), true, 30, ConteoDeFolios(porPagar.size, porEntregar.size), porPagar, porEntregar,
                emptyMap(), emptyList(), comandas,
            ),
        )
    }

    private val sinRed: (Long) -> Result<PaginaDeFolios> = { Result.failure(IOException("sin red")) }

    /** Pregunta [ms] después de las 8:45 y dice de cuáles avisa la franja. */
    private fun VigiaDeFolios.pregunta(ms: Long, contesta: (Long) -> Result<PaginaDeFolios> = sinRed): List<String> {
        hora = ocho45 + ms
        respuesta = contesta(ms)
        sondearYa()
        return estado.value.comandasSinSalir.map { it.orderId }
    }

    private suspend fun cobro(
        orderId: String, ms: Long, estado: String = "PENDING", monto: String = "10.00", venueId: String = "v1", rechazado: Boolean = false,
    ) {
        db.pendingPaymentDao().insert(
            PendingPaymentEntity(
                referenceNumber = "CASH-$orderId-$ms", venueId = venueId, staffId = "st1", amount = monto, tip = "0.00", rating = null,
                merchantAccountId = "", blumonSerialNumber = "", maskedPan = null, cardBrand = null, entryMode = "OTHER",
                isInternational = false, authorizationNumber = "EFECTIVO", orderId = orderId, createdAt = ocho45 + ms,
                syncStatus = estado, permanent = rechazado,
            ),
        )
    }

    private fun conVigia(cola: PendingPaymentDao = db.pendingPaymentDao(), bloque: suspend (VigiaDeFolios) -> Unit) = runTest {
        hora = ocho45 - 3_600_000
        val scope = CoroutineScope(coroutineContext + UnconfinedTestDispatcher(testScheduler) + SupervisorJob())
        val vigia = VigiaDeFolios(
            folios, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), storage, { hora }, { }, { }, { true },
            ComandaDeApoyo(folios, mockk(relaxed = true), EmptyCoroutineContext) { 0L }, cola, checadas = mockk(relaxed = true),
        )
        try {
            vigia.iniciar(scope)
            bloque(vigia)
        } finally {
            scope.cancel()
        }
    }

    private val seCobraA = -53 * 60_000L // 7:52

    @Test
    fun cobradoAquiSinInternetLoDiceALosDosMinutosYMedioDeSuHoraYElQueNoSeCobroNo() = conVigia { vigia ->
        vigia.pregunta(seCobraA - 60_000, lista(listOf(porPagar("s"), porPagar("noPagado"))))
        cobro("s", seCobraA)
        for (ms in listOf(seCobraA, 0L, 149_999L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms)).isEmpty()
        assertThat(vigia.pregunta(150_000)).containsExactly("s")
        assertThat(vigia.estado.value.comandasSinSalir.single().folio).isEqualTo("Ws")
        // «Entendido» es para siempre.
        vigia.descartarComandasSinSalir(listOf("s"))
        for (ms in listOf(180_000L, 600_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms)).isEmpty()
    }

    @Test
    fun alVolverLaRedLoLlevaElServidor() = conVigia { vigia ->
        val sinSubir = lista(listOf(porPagar("s")))
        vigia.pregunta(seCobraA - 60_000, sinSubir)
        cobro("s", seCobraA)
        vigia.pregunta(0)
        assertThat(vigia.pregunta(150_000)).containsExactly("s")
        assertThat(vigia.pregunta(600_000, sinSubir)).isEmpty()
        // Ya subió y nadie saca su papel: se avisa como cualquiera que esta terminal ve faltar.
        val porSalir = lista(emptyList(), listOf(pagado("s").copy(salida = null)), listOf(ComandaPorImprimir("s", "Ws")))
        for (ms in listOf(630_000L, 674_999L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms, porSalir)).isEmpty()
        assertThat(vigia.pregunta(675_000, porSalir)).containsExactly("s")
    }

    @Test
    fun siSeCobraPasadaSuHoraEsperaLos45SegundosSinLista() = conVigia { vigia ->
        vigia.pregunta(160_000, lista(listOf(porPagar("s"))))
        cobro("s", 165_000)
        for (ms in listOf(170_000L, 214_999L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms)).isEmpty()
        assertThat(vigia.pregunta(215_000)).containsExactly("s")
    }

    @Test
    fun soloCuentaElCobroQueLoSaldaYQueElServidorNoHabiaDescontado() = conVigia { vigia ->
        val leida = seCobraA - 60_000
        val ids = listOf("enCola", "enDos", "seReintenta", "yaSubio", "abono", "abonoYaDescontado", "rechazado", "deOtroNegocio")
        vigia.pregunta(leida, lista(ids.map { porPagar(it) } + porPagar("sinHora", prepararA = null)))
        cobro("enCola", seCobraA, estado = "SYNCING")
        cobro("enDos", seCobraA, monto = "4.00")
        cobro("enDos", seCobraA + 1, monto = "6.00")
        cobro("seReintenta", seCobraA, estado = "FAILED")
        cobro("yaSubio", seCobraA, estado = "SUCCESS")
        cobro("abono", seCobraA, monto = "4.00")
        cobro("abonoYaDescontado", leida - 60_000, estado = "SUCCESS")
        cobro("rechazado", seCobraA, estado = "FAILED", rechazado = true)
        cobro("deOtroNegocio", seCobraA, venueId = "v2")
        cobro("sinHora", seCobraA)

        vigia.pregunta(0)
        assertThat(vigia.pregunta(150_000)).containsExactly("enCola", "enDos", "seReintenta", "yaSubio")
    }

    @Test
    fun siNoSePuedeLeerLaColaLoDemasSeAvisaIgual() {
        val ilegible = mockk<PendingPaymentDao> { coEvery { deLasCuentas(any(), any()) } throws IllegalStateException("disco") }
        conVigia(ilegible) { vigia ->
            vigia.pregunta(-60_000, lista(listOf(porPagar("s")), listOf(pagado("p"))))
            vigia.pregunta(0)
            assertThat(vigia.pregunta(150_000)).containsExactly("p")
        }
    }
}
