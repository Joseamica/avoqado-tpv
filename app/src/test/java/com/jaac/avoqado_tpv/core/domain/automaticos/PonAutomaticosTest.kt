package com.jaac.avoqado_tpv.core.domain.automaticos

import android.app.Application
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.ReglasDeCaja
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import io.mockk.called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** hz:2eb4740a:D13: cada producto usa las reglas de SU bajada; la hora sale de la más nueva. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class PonAutomaticosTest {

    private val contexto get() = ApplicationProvider.getApplicationContext<Application>()
    private val almacen = mockk<SecureStorage> {
        every { getVenueId() } returns "v1"
        every { getVenueTimezone() } returns "America/Mexico_City"
    }
    private val guardadas by lazy { ReglasDeCaja(contexto) }
    private val pon by lazy { PonAutomaticos(guardadas, almacen) }

    private val vieja = "2026-12-29T20:00:00.000Z" // 14:00 en México
    private val nueva = "2026-12-29T22:00:00.000Z" // 16:00

    @Before fun preparar() {
        VenueTimeZone.invalidateCache()
        Settings.Global.putInt(contexto.contentResolver, Settings.Global.BOOT_COUNT, 3)
    }

    @After fun limpiar() = VenueTimeZone.invalidateCache()

    private fun regla(id: String, mas: String = "") = """{"id":"$id","name":"Regla $id","value":20,"scope":"ITEM","firma":"f-$id"$mas}"""

    private suspend fun bajar(catalogAt: String, vararg reglas: String) =
        guardadas.guardar("v1", JsonParser.parseString(reglas.joinToString(",", "[", "]")), catalogAt, guardadas.marcaDeSalida())

    private fun idPara(catalogAt: String?) = pon.para("cafe", "bebidas", catalogAt)?.id

    @Test fun `cada producto usa las reglas de su misma bajada, lleguen en el orden que lleguen`() = runTest {
        bajar(nueva, regla("nueva"))
        bajar(vieja, regla("vieja"))

        assertThat(idPara(vieja)).isEqualTo("vieja")
        assertThat(idPara(nueva)).isEqualTo("nueva")
    }

    @Test fun `la bajada propia de Mesas sirve antes de que conteste la segunda, y despues tambien`() = runTest {
        bajar(vieja, regla("mesas"))
        assertThat(idPara(vieja)).isEqualTo("mesas")

        bajar(nueva) // el dueño la apagó entre las dos: el menú que se está viendo conserva la suya
        assertThat(idPara(vieja)).isEqualTo("mesas")
        assertThat(idPara(nueva)).isNull()
    }

    @Test fun `sin pareja usa las de la mas nueva`() = runTest {
        bajar(vieja, regla("vieja"))
        bajar(nueva, regla("nueva"))

        assertThat(idPara(null)).isEqualTo("nueva")
        assertThat(idPara("2026-12-29T10:00:00.000Z")).isEqualTo("nueva")
    }

    @Test fun `trae la regla completa y la hora del SERVIDOR de la bajada mas nueva`() = runTest {
        // Con la hora de su propia bajada (14:05) la ventana todavía no abre.
        bajar(vieja, regla("feliz", ""","timeFrom":"16:00","timeUntil":"18:00""""))
        bajar(nueva)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))

        assertThat(pon.para("cafe", "bebidas", vieja))
            .isEqualTo(AutomaticoDelRenglon("feliz", "Regla feliz", 20.0, "f-feliz", "2026-12-29T22:05:00Z"))
    }

    @Test fun `pasa el producto y su categoria a la regla`() = runTest {
        bajar(nueva, regla("solo-te", ""","productIds":["te"]"""), """{"id":"cat","name":"x","value":5,"scope":"CATEGORY","categoryIds":["panes"],"firma":"f"}""")

        assertThat(pon.para("te", "bebidas", nueva)?.id).isEqualTo("solo-te")
        assertThat(pon.para("concha", "panes", nueva)?.id).isEqualTo("cat")
        assertThat(pon.para("cafe", "bebidas", nueva)).isNull()
        assertThat(pon.para("cafe", null, nueva)).isNull()
    }

    @Test fun `las reglas de otro negocio no salen de esta terminal`() = runTest {
        bajar(nueva, regla("nueva"))
        every { almacen.getVenueId() } returns "v2"

        assertThat(idPara(nueva)).isNull()
    }

    @Test fun `sin ninguna regla no se lee el almacen cifrado`() = runTest {
        assertThat(idPara(nueva)).isNull()
        bajar(nueva)
        assertThat(idPara(nueva)).isNull()

        verify { almacen wasNot called }
    }
}
