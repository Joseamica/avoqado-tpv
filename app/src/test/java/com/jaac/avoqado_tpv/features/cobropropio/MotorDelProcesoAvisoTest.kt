package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.motor.MotorDeCobro
import com.avoqado.motorlab.AvisoDelLector
import com.avoqado.motorlab.LectorPax
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.domain.repository.TerminalConfigRepository
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Bloque 2 (P11): lo que pide el lector se mira en el PROCESO, no en la venta: sigue tras «Nuevo pago», y mirarlo no arma el lector en una
 * terminal que no cobra con el motor. El lector es un doble con los dos flujos del de verdad; la copia corre en el reloj virtual (`alcance`
 * = `backgroundScope`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class MotorDelProcesoAvisoTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val db = Room.inMemoryDatabaseBuilder(context, AvoqadoDatabase::class.java).allowMainThreadQueries().build()
    private val folio = AttemptId.nuevo()

    private val delLector = MutableStateFlow<AvisoDelLector>(AvisoDelLector.Nada)
    private val sinChip = MutableStateFlow<AttemptId?>(null)
    private val lector = mockk<LectorPax> {
        every { aviso } returns delLector
        every { soloAntena } returns sinChip
    }
    private var creados = 0
    private val motorDoble = mockk<MotorDeCobro>(relaxed = true) { every { resolucionesTardias } returns MutableSharedFlow() }

    @After fun cerrar() = db.close()

    private fun TestScope.motorDelProceso() = MotorDelProceso(
        context, mockk<DeviceInfoManager> { every { getSerialNumber() } returns "AVQD-1234567890" },
        mockk<TerminalConfigRepository> { every { getCachedConfig() } returns null }, db, { mockk() },
        TokenDeLaTerminal(mockk(relaxed = true)), mockk<LectorDelProceso> { every { dueno } returns DuenoDelLector.SDK },
        "https://qa.ejemplo.test/api/v1/",
    ).apply {
        alcance = backgroundScope
        crearLector = { creados++; this@MotorDelProcesoAvisoTest.lector }
        fabrica = { _, _, _ -> motorDoble }
    }

    @Test fun `p11c el aviso del proceso es Nada sin crear el lector`() = runTest {
        val m = motorDelProceso()
        assertEquals(AvisoDelLector.Nada, m.avisoDelLector.first())
        assertEquals(0, creados)
    }

    @Test fun `p11d al crear el lector el aviso del proceso sigue al del lector`() = runTest {
        val m = motorDelProceso()
        // Lo que el lector ya pedía cuando se empezó a copiar también cuenta.
        delLector.value = AvisoDelLector.PideNip(folio, 1)
        m.lector
        runCurrent()
        assertEquals(AvisoDelLector.PideNip(folio, 1), m.avisoDelLector.value)

        delLector.value = AvisoDelLector.RetiraLaTarjeta(folio)
        runCurrent()
        assertEquals(AvisoDelLector.RetiraLaTarjeta(folio), m.avisoDelLector.value)
        assertEquals(1, creados)
    }

    @Test fun `p11e el aviso no depende de la venta, un pago nuevo no lo limpia y el lector si al vaciarse la ranura`() = runTest {
        val m = motorDelProceso()
        m.lector
        delLector.value = AvisoDelLector.RetiraLaTarjeta(folio)
        runCurrent()

        // «Nuevo pago»: la venta siguiente le vuelve a pedir el motor y el lector al proceso, con la tarjeta de la anterior en la ranura.
        assertSame(motorDoble, m.motor(AfiliacionDelMotor("cm1caja0001", "SERIE00099", "4321")))
        assertSame(lector, m.lector)
        runCurrent()
        assertEquals(AvisoDelLector.RetiraLaTarjeta(folio), m.avisoDelLector.value)

        delLector.value = AvisoDelLector.Nada
        runCurrent()
        assertEquals(AvisoDelLector.Nada, m.avisoDelLector.value)
        assertEquals(1, creados)
    }

    @Test fun `p11i soloAntena del proceso es false sin crear el lector y sigue al del lector`() = runTest {
        val m = motorDelProceso()
        assertEquals(false, m.soloAntena.first())
        assertEquals(0, creados)

        m.lector
        sinChip.value = folio
        runCurrent()
        assertEquals(true, m.soloAntena.value)
        sinChip.value = null
        runCurrent()
        assertEquals(false, m.soloAntena.value)
    }

    @Test fun `p11j la secuencia del lector NoRetires, PideNip 1, NoRetires, RetiraLaTarjeta llega igual al aviso del proceso y la franja dice No retires la tarjeta en las tres primeras`() =
        runTest {
            val m = motorDelProceso()
            m.lector
            val pide = listOf(
                AvisoDelLector.NoRetiresLaTarjeta(folio), AvisoDelLector.PideNip(folio, 1), AvisoDelLector.NoRetiresLaTarjeta(folio),
                AvisoDelLector.RetiraLaTarjeta(folio),
            )
            val vistos = pide.map {
                delLector.value = it
                runCurrent()
                m.avisoDelLector.value
            }
            assertEquals(pide, vistos)
            assertEquals(List(3) { "No retires la tarjeta" } + "Retira la tarjeta", vistos.map { textoDeLaFranja(it)?.grande })
        }

    /** El chip no contestó a la primera, el cliente la sacó y la metió otra vez, y a la segunda sí. */
    @Test fun `p11k la secuencia NoRetires, MeteOtraVez, NoRetires llega igual al aviso del proceso y la franja la dice`() = runTest {
        val m = motorDelProceso()
        m.lector
        val pide = listOf(
            AvisoDelLector.NoRetiresLaTarjeta(folio), AvisoDelLector.MeteOtraVez(folio), AvisoDelLector.NoRetiresLaTarjeta(folio),
        )
        val vistos = pide.map {
            delLector.value = it
            runCurrent()
            m.avisoDelLector.value
        }
        assertEquals(pide, vistos)
        assertEquals(
            listOf("No retires la tarjeta", "Saca la tarjeta y métela otra vez", "No retires la tarjeta"),
            vistos.map { textoDeLaFranja(it)?.grande },
        )
    }
}
