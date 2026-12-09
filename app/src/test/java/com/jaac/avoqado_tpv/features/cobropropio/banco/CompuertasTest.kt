package com.jaac.avoqado_tpv.features.cobropropio.banco

import android.app.Application
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.libreta.Compuerta
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File

/**
 * Task 4 (§8, #12): la muerte se simula con una copia consistente de la base en una compuerta de la libreta, FUERA de la
 * transacción: «antes de abrir» equivale a morir antes del commit y «después del commit», a morir justo después. La copia se
 * reabre con otro motor y otro proceso, y lo que le pase al original después nunca la toca. Que ninguna compuerta corra dentro
 * de una transacción lo revisa `BancoSobreLaBase.close()`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class CompuertasTest {

    @get:Rule val carpeta = TemporaryFolder()

    private fun banco(bloque: (BancoSobreLaBase) -> Unit) = BancoSobreLaBase(carpeta.newFolder()).use(bloque)

    @Test(timeout = T) fun `antes de abrir la copia no trae la escritura y despues del commit si`() = banco { p1 ->
        val antes = p1.copiarEn("anotar", Compuerta.ANTES_DE_ABRIR)
        val despues = p1.copiarEn("anotar", Compuerta.DESPUES_DEL_COMMIT)
        val s = p1.venta(0)
        assertTrue(p1.esperar(p1.cobrar(s)).last() is EventoDeCobro.Aprobado)
        assertEquals("el original siguió", EstadoDelIntento.APROBADO, p1.fila(s.id)?.estado)
        assertTrue("las dos compuertas hicieron su copia", antes.exists() && despues.exists())

        p1.reabrir(antes, "p2").use { p2 ->
            assertNull("la copia de antes de abrir no trae el folio", p2.fila(s.id))
            p2.reabrir(despues, "p3").use { p3 ->
                assertEquals("la copia de después del commit trae el folio anotado", EstadoDelIntento.ANOTADO, p3.fila(s.id)?.estado)
            }
        }
    }

    @Test(timeout = T) fun `la limpieza del original nunca toca la copia`() = banco { p1 ->
        val copia = p1.copiarEn("anotar", Compuerta.DESPUES_DEL_COMMIT)
        val s = p1.venta(0)
        assertTrue(p1.esperar(p1.cobrar(s)).last() is EventoDeCobro.Aprobado)
        assertEquals("el original siguió después de la copia", EstadoDelIntento.APROBADO, p1.fila(s.id)?.estado)
        assertTrue("la compuerta hizo la copia", copia.exists())

        p1.reabrir(copia, "p2").use { p2 ->
            // p1 murió (su ejecutor se canceló y su base se cerró). Se borra el original entero: la copia no depende de él.
            for (sufijo in listOf("", "-wal", "-shm")) File(p1.archivo.path + sufijo).delete()
            assertFalse("el original ya no está", p1.archivo.exists())

            val f = p2.fila(s.id)
            assertEquals("la copia sigue como en la compuerta", EstadoDelIntento.ANOTADO, f?.estado)
            assertEquals("con el proceso que la anotó", "p1", f?.procesoId)
            assertEquals("otro motor sobre la copia la recupera", listOf(s.id), p2.recuperar())
            assertEquals(EstadoDelIntento.NO_SALIO, p2.fila(s.id)?.estado)
            assertEquals("nada más salió al banco", 1, p2.ventas)
        }
    }

    private companion object {
        const val T = 60_000L
    }
}
