package com.jaac.avoqado_tpv.features.tables.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.FloorElement
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.SaldoDeLaCuenta
import com.jaac.avoqado_tpv.features.tables.domain.model.TableTimeColors
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.math.BigDecimal

/** hz:9a3fa1e1:D4: el último plano de Mesas sigue ahí aunque la app se cierre sin internet. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class PlanoGuardadoTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val archivo = File(context.filesDir, "plano_de_mesas.json")

    private val conAbono = OpenCheckSummary(
        id = "c1", orderNumber = "ORD-1", covers = 4, total = BigDecimal("1310.50"), itemCount = 3, waiterName = "Luis",
        saldo = SaldoDeLaCuenta(total = BigDecimal("1310.50"), pagado = BigDecimal("220.00"), restante = BigDecimal("1090.50")),
    )
    private val plano = PlanoGuardado.Plano(
        venueId = "v1",
        mesas = listOf(
            DiningTable(id = "m1", number = "1", positionX = 0.25f, areaId = "a", areaName = "Terraza", openOrders = listOf(conAbono)),
            DiningTable(id = "b1", number = "Barra 1", isTabSlot = true),
        ),
        decoracion = listOf(FloorElement(id = "e1", type = "WALL", positionX = 0f, positionY = 0.5f, endX = 1f, endY = 0.5f)),
        mesasPorMesero = true,
        colores = TableTimeColors(enabled = true, orangeMinutes = 30, redMinutes = 60),
    )

    @Test
    fun otro_arranque_de_la_app_lee_el_mismo_plano() = runTest {
        PlanoGuardado(context).guardar(plano)

        val leido = PlanoGuardado(context).leer("v1")
        assertThat(leido).isEqualTo(plano)
        assertThat(leido!!.mesas.first().openChecksTotalDisplay).isEqualTo("$1,090.50")
    }

    @Test
    fun el_de_otro_negocio_no_se_ensena() = runTest {
        PlanoGuardado(context).guardar(plano)

        assertThat(PlanoGuardado(context).leer("v2")).isNull()
    }

    /** Al actualizar la app, lo que trae una mesa pudo cambiar: lo que le faltara al archivo tronaría la pantalla. */
    @Test
    fun el_que_guardo_otra_version_de_la_app_no_se_usa() = runTest {
        PlanoGuardado(context).guardar(plano.copy(version = plano.version - 1))

        assertThat(PlanoGuardado(context).leer("v1")).isNull()
    }

    @Test
    fun sin_archivo_o_con_uno_que_no_se_entiende_no_hay_plano_y_se_puede_guardar_otro() = runTest {
        assertThat(PlanoGuardado(context).leer("v1")).isNull()

        archivo.writeText("{\"venueId\":")
        val guardado = PlanoGuardado(context)
        assertThat(guardado.leer("v1")).isNull()
        guardado.guardar(plano)
        assertThat(PlanoGuardado(context).leer("v1")).isEqualTo(plano)
    }
}
