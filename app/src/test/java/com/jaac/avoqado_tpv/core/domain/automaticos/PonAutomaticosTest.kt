package com.jaac.avoqado_tpv.core.domain.automaticos

import android.app.Application
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.Range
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
import java.time.Instant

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

    private fun idPara(catalogAt: String?) = pon.para("cafe", "bebidas", 5000, catalogAt, null)?.id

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

        assertThat(pon.para("cafe", "bebidas", 5000, vieja, null))
            .isEqualTo(AutomaticoDelRenglon("feliz", "Regla feliz", 20.0, "f-feliz", "2026-12-29T22:05:00Z"))
    }

    @Test fun `pasa el producto y su categoria a la regla`() = runTest {
        bajar(nueva, regla("solo-te", ""","productIds":["te"]"""), """{"id":"cat","name":"x","value":5,"scope":"CATEGORY","categoryIds":["panes"],"firma":"f"}""")

        assertThat(pon.para("te", "bebidas", 5000, nueva, null)?.id).isEqualTo("solo-te")
        assertThat(pon.para("concha", "panes", 5000, nueva, null)?.id).isEqualTo("cat")
        assertThat(pon.para("cafe", "bebidas", 5000, nueva, null)).isNull()
        assertThat(pon.para("cafe", null, 5000, nueva, null)).isNull()
    }

    @Test fun `el precio decide entre un porcentaje y un monto, y el renglon se lleva el monto`() = runTest {
        bajar(nueva, regla("veinte"), """{"id":"cinco","name":"Cinco pesos menos","montoCents":500,"scope":"ITEM","firma":"f-cinco"}""")

        assertThat(pon.para("crema", "piel", 5000, nueva, null)?.id).isEqualTo("veinte") // $10 contra $5
        assertThat(pon.para("crema", "piel", 1000, nueva, null)) // $2 contra $5
            .isEqualTo(AutomaticoDelRenglon("cinco", "Cinco pesos menos", 0.0, "f-cinco", "2026-12-29T22:00:00Z", montoCents = 500))
    }

    /** El texto tal como lo dejó la versión que todavía saltaba los montos: tras actualizar sin internet ya se pone. */
    @Test fun `un monto que guardo la version anterior se lee al arrancar`() {
        contexto.getSharedPreferences("reglas_de_caja", Context.MODE_PRIVATE).edit().putString(
            nueva,
            """{"venueId":"v1","arranque":"2","transcurridoAlBajar":1000,"relojDelAparatoAlBajar":2000,"automaticos":[{"id":"m",""" +
                """"name":"Diez pesos menos","montoCents":1000,"priority":0,"scope":"CATEGORY","productIds":[],"categoryIds":["cortes"],""" +
                """"validFrom":null,"validUntil":null,"daysOfWeek":[],"timeFrom":null,"timeUntil":null,"requiere":[],"firma":"f-m"}]}""",
        ).commit()

        val puesto = pon.para("fleco", "cortes", 8000, nueva, null)

        assertThat(puesto?.montoCents).isEqualTo(1000)
        assertThat(puesto?.firma).isEqualTo("f-m")
    }

    /** hz:2eb4740a:D14 */
    @Test fun `la de un grupo entra solo con alguien de ese grupo, y dice de quien es`() = runTest {
        bajar(
            nueva,
            """{"id":"g30","name":"Empleados","customerGroupId":"g1","porcentaje":30,"requiere":["GRUPO"],"scope":"ITEM","firma":"f-g30"}""",
            regla("general"),
        )

        assertThat(pon.para("cafe", "bebidas", 5000, nueva, "g1"))
            .isEqualTo(AutomaticoDelRenglon("g30", "Empleados", 30.0, "f-g30", "2026-12-29T22:00:00Z", grupoId = "g1"))
        assertThat(pon.para("cafe", "bebidas", 5000, nueva, "g2")?.id).isEqualTo("general")
        assertThat(pon.para("cafe", "bebidas", 5000, nueva, null))
            .isEqualTo(AutomaticoDelRenglon("general", "Regla general", 20.0, "f-general", "2026-12-29T22:00:00Z"))
    }

    @Test fun `la hora de agregar es la del SERVIDOR, haya reglas o no, y sin ninguna bajada la del aparato`() = runTest {
        val antes = System.currentTimeMillis()
        assertThat(Instant.parse(pon.horaDeAgregar()).toEpochMilli()).isIn(Range.closed(antes, System.currentTimeMillis()))

        bajar(nueva)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        assertThat(pon.horaDeAgregar()).isEqualTo("2026-12-29T22:05:00Z")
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
