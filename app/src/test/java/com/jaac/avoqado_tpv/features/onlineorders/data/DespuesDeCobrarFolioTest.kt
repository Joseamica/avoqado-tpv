package com.jaac.avoqado_tpv.features.onlineorders.data

import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio
import com.jaac.avoqado_tpv.features.onlineorders.domain.FolioProducto
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException

/**
 * P4 (tienda híbrida): con el cobro de un folio YA registrado, la terminal lo acepta (T2/T9) y después intenta la comanda de apoyo.
 * Nada de esto se encola: si «aceptar» falla o la app muere, la sincronización del SERVIDOR (`syncPaidFolios`) acepta el folio la
 * próxima vez que alguien lee la lista.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DespuesDeCobrarFolioTest {

    private val folios = mockk<FoliosRepository>()
    private val comanda = mockk<ComandaDeApoyo>(relaxed = true)
    private val storage = mockk<SecureStorage> { every { getVenueId() } returns "v1" }

    private val folio = ComandaDeFolio("ord-1", "W7K3P", "Ana", null, listOf(FolioProducto("Latte", 1, null, emptyList())))

    @Test
    fun `despues de cobrar con red acepta el folio y despues intenta la comanda`() = runTest {
        coEvery { folios.aceptar("v1", "ord-1") } returns Result.success(Unit)
        val despues = DespuesDeCobrarFolio(folios, comanda, storage).also { it.alcance = this }

        despues.alConfirmarse(folio)
        advanceUntilIdle()

        coVerifyOrder {
            folios.aceptar("v1", "ord-1")
            comanda.intentar("v1", folio)
        }
    }

    @Test
    fun `si aceptar falla igual intenta la comanda, sin encolarlo ni reintentarlo`() = runTest {
        coEvery { folios.aceptar("v1", "ord-1") } returns Result.failure(IOException("sin red"))
        val despues = DespuesDeCobrarFolio(folios, comanda, storage).also { it.alcance = this }

        despues.alConfirmarse(folio)
        advanceUntilIdle()

        coVerify(exactly = 1) { comanda.intentar("v1", folio) }
        // Una sola llamada y nada más: si la app muere, el folio lo pasa a «Por entregar» el SERVIDOR al leer la lista.
        coVerify(exactly = 1) { folios.aceptar("v1", "ord-1") }
        confirmVerified(folios)
    }

    @Test
    fun `sin negocio guardado no hace nada`() = runTest {
        every { storage.getVenueId() } returns null
        val despues = DespuesDeCobrarFolio(folios, comanda, storage).also { it.alcance = this }

        despues.alConfirmarse(folio)
        advanceUntilIdle()

        coVerify(exactly = 0) { folios.aceptar(any(), any()) }
        coVerify(exactly = 0) { comanda.intentar(any(), any()) }
    }

    @Test
    fun `un error inesperado no tumba la app`() = runTest {
        coEvery { folios.aceptar("v1", "ord-1") } throws IllegalStateException("inesperado")
        // Con el alcance de la prueba, una excepción que se escapara tumbaría runTest (en la app, la cerraría).
        val despues = DespuesDeCobrarFolio(folios, comanda, storage).also { it.alcance = this }

        despues.alConfirmarse(folio)
        advanceUntilIdle()

        coVerify(exactly = 1) { folios.aceptar("v1", "ord-1") }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // hz:a5bfc2b4:D1 — un pedido para la salida de una clase: lo suelta el SERVIDOR a su hora y su papel lo saca el vigía.
    // ═══════════════════════════════════════════════════════════════════════════

    private val vigia = mockk<VigiaDeFolios>(relaxed = true)
    private val deSalida = folio.copy(esDeSalida = true)

    @Test
    fun `al cobrar uno de salida se acepta, no se imprime y se despierta al vigia`() = runTest {
        coEvery { folios.aceptar("v1", "ord-1") } returns Result.success(Unit)
        val despues = DespuesDeCobrarFolio(folios, comanda, storage, vigia).also { it.alcance = this }

        despues.alConfirmarse(deSalida)
        advanceUntilIdle()

        // Se apunta como suyo ANTES de aceptarlo: aceptado y a su hora, el vigía ya puede estar sacando su papel.
        coVerifyOrder {
            vigia.abiertoAqui("ord-1", "W7K3P")
            folios.aceptar("v1", "ord-1")
            vigia.sondearYa()
        }
        verify(exactly = 1) { vigia.sondearYa() }
        // Ni reclamo ni papel: `reclamarImpresion` (print/claim) tampoco se llama aquí (el mock es estricto y no tiene esa respuesta).
        coVerify(exactly = 0) { comanda.intentar(any(), any(), any()) }
        confirmVerified(folios)
    }

    /** «Aceptar» repetido sobre uno que ya espera contesta 409: el vigía se despierta igual (y si ya era su hora, el papel sale). */
    @Test
    fun `si aceptar uno de salida falla, tampoco se imprime y el vigia se despierta igual`() = runTest {
        coEvery { folios.aceptar("v1", "ord-1") } returns Result.failure(IOException("sin red"))
        val despues = DespuesDeCobrarFolio(folios, comanda, storage, vigia).also { it.alcance = this }

        despues.alConfirmarse(deSalida)
        advanceUntilIdle()

        verify(exactly = 1) { vigia.abiertoAqui("ord-1", "W7K3P") }
        verify(exactly = 1) { vigia.sondearYa() }
        coVerify(exactly = 0) { comanda.intentar(any(), any(), any()) }
        coVerify(exactly = 1) { folios.aceptar("v1", "ord-1") }
        confirmVerified(folios)
    }

    @Test
    fun `uno sin salida sigue como hoy - se intenta su comanda y nadie despierta al vigia`() = runTest {
        coEvery { folios.aceptar("v1", "ord-1") } returns Result.success(Unit)
        val despues = DespuesDeCobrarFolio(folios, comanda, storage, vigia).also { it.alcance = this }

        despues.alConfirmarse(folio)
        advanceUntilIdle()

        coVerify(exactly = 1) { comanda.intentar("v1", folio) }
        verify(exactly = 0) { vigia.sondearYa() }
        verify(exactly = 0) { vigia.abiertoAqui(any(), any()) }
    }
}
