package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Dirección B (Task 7, punto 6): el dueño del lector de la PAX sale de una marca guardada, una vez por proceso. Aquí, los casos
 * a y b (la marca); la Task 7 agrega los de la venta con el armado de `PaymentViewModelTest`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class SinSdkConMotorTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun marca() = context.getSharedPreferences("lector_del_proceso", Context.MODE_PRIVATE)

    @Test fun `a el dueno sale de la marca, una vez por proceso`() {
        assertEquals(DuenoDelLector.SDK, LectorDelProceso(context).dueno)

        assertTrue(marca().edit().putString("dueno", "").commit())
        assertEquals(DuenoDelLector.SDK, LectorDelProceso(context).dueno)

        assertTrue(marca().edit().putInt("dueno", 7).commit())
        assertEquals(DuenoDelLector.SDK, LectorDelProceso(context).dueno)

        assertTrue(marca().edit().putString("dueno", "MOTOR").commit())
        val esteProceso = LectorDelProceso(context)
        // La escritura va antes de cualquier lectura: aun así no cambia el dueño de ESTE proceso.
        assertTrue(esteProceso.anotarParaElSiguiente(DuenoDelLector.SDK))
        assertEquals(DuenoDelLector.MOTOR, esteProceso.dueno)
        assertEquals(DuenoDelLector.SDK, LectorDelProceso(context).dueno)
    }

    @Test fun `b la marca se escribe con commit`() {
        for (resultado in listOf(true, false)) {
            val editor = mockk<SharedPreferences.Editor>()
            every { editor.putString(any(), any()) } returns editor
            every { editor.commit() } returns resultado
            val preferencias = mockk<SharedPreferences>()
            every { preferencias.getString("dueno", null) } returns null
            every { preferencias.edit() } returns editor
            val contexto = mockk<Context>()
            every { contexto.getSharedPreferences("lector_del_proceso", Context.MODE_PRIVATE) } returns preferencias

            assertEquals(resultado, LectorDelProceso(contexto).anotarParaElSiguiente(DuenoDelLector.MOTOR))

            verify(exactly = 1) { editor.putString("dueno", "MOTOR") }
            verify(exactly = 1) { editor.commit() }
            verify(exactly = 0) { editor.apply() }
        }
    }
}
