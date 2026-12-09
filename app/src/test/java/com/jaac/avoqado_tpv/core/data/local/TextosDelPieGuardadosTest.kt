package com.jaac.avoqado_tpv.core.data.local

import android.content.SharedPreferences
import com.jaac.avoqado_tpv.core.printer.Alineacion
import com.jaac.avoqado_tpv.core.printer.TextoDelPie
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** hz:41d22374:D2: los textos del pie viven en UN valor con su negocio adentro, como los datos fiscales (D50). */
class TextosDelPieGuardadosTest {

    private val disco = mutableMapOf<String, String>()

    private fun prefs(): SharedPreferences = mockk { every { getString(any(), any()) } answers { disco[firstArg()] ?: secondArg() } }

    private fun guardar(venueId: String, textos: List<TextoDelPie>) {
        val editor = mockk<SharedPreferences.Editor>()
        every { editor.putString(any(), any()) } answers { disco[firstArg()] = secondArg(); editor }
        every { editor.apply() } returns Unit
        SecureStorage.escribirTextosDelPie(editor, venueId, textos).apply()
    }

    private val politica = listOf(
        TextoDelPie(listOf("Gracias por tu compra", ""), Alineacion.CENTRO),
        TextoDelPie(listOf("Cambios por talla: 15 días"), Alineacion.IZQUIERDA),
    )

    @Test
    fun `lo guardado de un negocio regresa igual para ese negocio`() {
        guardar("venue-A", politica)

        assertEquals(politica, SecureStorage.leerTextosDelPie(prefs(), "venue-A"))
    }

    @Test
    fun `P1 el texto de un negocio nunca sale en el ticket de otro`() {
        guardar("venue-A", politica)

        assertNull(SecureStorage.leerTextosDelPie(prefs(), "venue-B"))
        assertNull(SecureStorage.leerTextosDelPie(prefs(), null))
    }

    @Test
    fun `nunca bajados o danados es no se, y el ticket sale con su Gracias`() {
        assertNull(SecureStorage.leerTextosDelPie(prefs(), "venue-A"))

        disco["textos_del_pie_del_ticket"] = "{roto"
        assertNull(SecureStorage.leerTextosDelPie(prefs(), "venue-A"))
    }

    @Test
    fun `un negocio sin textos guarda una lista vacia, distinta de no se`() {
        guardar("venue-A", emptyList())

        assertEquals(emptyList<TextoDelPie>(), SecureStorage.leerTextosDelPie(prefs(), "venue-A"))
    }
}
