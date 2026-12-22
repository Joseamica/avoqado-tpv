package com.jaac.avoqado_tpv.features.onlineorders.presentation

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.onlineorders.domain.EstadoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.Folio
import com.jaac.avoqado_tpv.features.onlineorders.domain.FolioProducto
import com.jaac.avoqado_tpv.features.onlineorders.domain.Guardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.MarcaDeCierre
import com.jaac.avoqado_tpv.features.onlineorders.domain.Salida
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset

/**
 * hz:a5bfc2b4:D1 — lo que la cajera LEE en «Por pagar» de un pedido para la salida de su clase. Se compone la pantalla de verdad y se
 * leen sus textos: con el ViewModel en verde, la línea podría no pintarse. Alta (2000 dp) para que la lista componga todos sus renglones.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = "w360dp-h2000dp-xhdpi")
class PorPagarDeSalidaPantallaTest {

    /** 6 de noviembre, 10:30 en el negocio (UTC−6). */
    private val ahora = Instant.parse("2026-11-06T16:30:00Z")
    private val deManana = Salida(Instant.parse("2026-11-07T15:00:00Z"), "Yoga")

    private fun porPagar(folio: String, minutos: Long = 22, salida: Salida? = null) = Folio(
        orderId = folio, onlineOrderId = null, folio = folio, estado = "PENDING_ACCEPTANCE", nombre = "Ana", telefono = null, nota = null,
        creadoEn = null, venceEn = ahora.plusSeconds(minutos * 60), total = BigDecimal("134.00"), falta = BigDecimal("134.00"),
        estadoDePago = null, necesitaImprimir = false, productos = listOf(FolioProducto("Shake", 1, null, emptyList())),
        esDeSalida = salida != null, salida = salida,
    )

    private fun pagado(folio: String, salida: Salida? = null) =
        porPagar(folio, salida = salida).copy(estado = "ACCEPTED", falta = BigDecimal("0.00"), pagadoEn = Instant.parse("2026-11-06T16:21:00Z"))

    private fun guardado(folio: String, salida: Salida? = null) = Guardado(
        guardadoId = "g$folio", folio = folio, nombre = "Leo", total = BigDecimal("84.00"), productos = listOf(FolioProducto("Café", 2, null, emptyList())),
        valeHasta = ahora.plusSeconds(3_600), abrimos = null, creadoEn = null, desenlace = null, salida = salida,
    )

    private fun lista(porPagar: List<Folio> = emptyList(), porEntregar: List<Folio> = emptyList(), alLlegar: List<Guardado> = emptyList()) = PorPagarUi(
        folios = EstadoDeFolios(showTile = true, porPagar = porPagar, porEntregar = porEntregar, alLlegar = alLlegar, actualizadoEnMs = ahora.toEpochMilli()),
        porPagar = porPagar, porEntregar = porEntregar, numeroPorPagar = porPagar.size, numeroPorEntregar = porEntregar.size,
        puedeEntregar = true, alLlegar = alLlegar, numeroAlLlegar = alLlegar.size, seccionAlLlegar = alLlegar.isNotEmpty(),
    )

    private fun textos(ui: PorPagarUi, relojDelAparato: Instant = ahora): List<String> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CompositionLocalProvider(LocalContext provides sinRecursos(activity)) {
                MaterialTheme {
                    PorPagarContenido(
                        ui, relojDelAparato.toEpochMilli(), ZoneOffset.ofHours(-6), {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
                        onAbrirYCobrar = {}, onYaLlego = {}, onCancelarGuardado = {}, onCargarMasAlLlegar = {},
                        onCobrarConElTotalNuevo = { _ -> }, onNoCobrarElTotalNuevo = {},
                    )
                }
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
        fun aplanar(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::aplanar)
        return aplanar((vistaDeCompose(activity.window.decorView) as RootForTest).semanticsOwner.rootSemanticsNode)
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
    }

    /** Con `Config.NONE` faltan los textos de las librerías y el buscador le pide a Material el suyo de error, que aquí no se ve. */
    private fun sinRecursos(base: Context) = object : ContextWrapper(base) {
        private val vacios = object : Resources(base.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = ""
        }

        override fun getResources() = vacios
    }

    private fun vistaDeCompose(view: View): View? = when {
        view is ViewRootForTest -> view
        view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { vistaDeCompose(view.getChildAt(it)) }
        else -> null
    }

    @Test
    fun `sin salida la pantalla dice exactamente lo de hoy`() {
        assertThat(textos(lista(listOf(porPagar("W1P2G")), listOf(pagado("W2E3N")), listOf(guardado("W3G4D"))))).containsExactly(
            TextosPorPagar.TITULO, "Folio o nombre",
            "Se prepara al llegar · 1", "Los pidieron antes de que abrieras caja. No van a cocina hasta que la clienta llegue y los cobres.",
            "W3G4D", "Leo", "$84.00", "2 × Café", "Ya llegó", "Cancelar pedido",
            "Por pagar · 1", "W1P2G", "Ana", "$134.00", "1 producto", "Vence en 22 min",
            "Por entregar · 1", "W2E3N", "Ana", "$134.00", "Pagado a las 10:21", "1 producto", "Listo", "Entregado",
        )
    }

    @Test
    fun `cada renglon dice para que salida es`() {
        val textos = textos(
            lista(
                porPagar = listOf(porPagar("W1P2G", minutos = 45, salida = deManana)),
                porEntregar = listOf(pagado("W2E3N", Salida(Instant.parse("2026-11-06T18:00:00Z"), "Pilates"))),
                alLlegar = listOf(guardado("W3G4D", Salida(Instant.parse("2026-12-24T15:00:00Z"), null))),
            ),
        )
        assertThat(textos.filter { it.startsWith("Para la salida") }).containsExactly(
            "Para la salida de mañana, 09:00 · Yoga", "Para la salida de hoy, 12:00 · Pilates", "Para la salida del 24 dic, 09:00",
        )
        assertThat(textos.filter { it.startsWith("Vence") }).isEmpty()
        // Ya salió: se entrega como cualquiera.
        assertThat(textos).containsAtLeast("Listo", "Entregado")
    }

    @Test
    fun `el dia es el del SERVIDOR aunque el aparato ande en otra fecha`() {
        val ui = lista(porPagar = listOf(porPagar("W1P2G", salida = deManana)))
        val textos = textos(ui.copy(folios = ui.folios.copy(desfaseDelServidorMs = 86_400_000)), relojDelAparato = ahora.minusSeconds(86_400))
        assertThat(textos).contains("Para la salida de mañana, 09:00 · Yoga")
    }

    @Test
    fun `la nota de la seccion habla de los que hay`() {
        val deAntesDeAbrir = "Los pidieron antes de que abrieras caja. No van a cocina hasta que la clienta llegue y los cobres."
        val paraSuSalida = "Los pidieron para cuando termine su clase: cóbralos cuando pasen y salen solos a su hora."
        fun notas(vararg g: Guardado) = textos(lista(alLlegar = g.toList())).filter { it.startsWith("Los pidieron") }
        assertThat(notas(guardado("W3G4D"))).containsExactly(deAntesDeAbrir)
        assertThat(notas(guardado("W3G4D", deManana))).containsExactly(paraSuSalida)
        assertThat(notas(guardado("W3G4D"), guardado("W4G5D", deManana))).containsExactly(deAntesDeAbrir, paraSuSalida)
    }

    @Test
    fun `el folio pagado que espera su hora dice cuando sale y no ofrece entregarlo`() {
        // Abierto cuando esta u otra caja lo cobró: ya no viene en las listas y el detalle se releyó por id.
        val espera = pagado("W1P2G", deManana.copy(sale = Instant.parse("2026-11-07T14:45:00Z")))
        val textos = textos(lista().copy(seleccionado = espera))
        assertThat(textos).contains("Pagado · sale sola mañana a las 08:45")
        assertThat(textos).containsNoneOf("Listo", "Entregado")

        // Si mientras espera se pide su reembolso, eso es lo que se dice: ya no va a salir.
        val devolviendo = textos(lista().copy(seleccionado = espera.copy(marca = MarcaDeCierre.DEVOLVIENDO)))
        assertThat(devolviendo).contains("Reembolsando…")
        assertThat(devolviendo.filter { "sale sola" in it }).isEmpty()
    }
}
