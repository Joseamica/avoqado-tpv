package com.jaac.avoqado_tpv.features.onlineorders.presentation

import android.app.Application
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaPorImprimir
import com.jaac.avoqado_tpv.features.onlineorders.domain.DesenlaceDeGuardado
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
import org.robolectric.shadows.ShadowDialog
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
        porPagar = porPagar, porEntregar = porEntregar, numeroPorPagar = porPagar.size,
        numeroPorEntregar = porEntregar.count { !it.esperaSuHora }, numeroEnEspera = porEntregar.count { it.esperaSuHora },
        puedeEntregar = true, alLlegar = alLlegar, numeroAlLlegar = alLlegar.size, seccionAlLlegar = alLlegar.isNotEmpty(),
    )

    /** Pagado y esperando su hora: sale mañana a las 08:45 si no se dice otra. */
    private fun espera(folio: String, sale: Instant = Instant.parse("2026-11-07T14:45:00Z"), nota: String? = null) =
        pagado(folio, deManana.copy(sale = sale)).copy(nota = nota)

    /** Se devolvió completa mientras esperaba: sigue con su salida y sin hora de salir hasta que el SERVIDOR la cierra. */
    private fun devuelta(folio: String) = pagado(folio, deManana).copy(marca = MarcaDeCierre.DEVUELTO)

    /** Los folios que la cajera mandó a preparar, ya confirmados. */
    private val adelantados = mutableListOf<String>()

    /** Cada cierre de un aviso: con su botón principal, o sólo cerrarlo. */
    private val cierres = mutableListOf<Boolean>()

    private fun textos(ui: PorPagarUi, relojDelAparato: Instant = ahora): List<String> = nodos(pantalla(ui, relojDelAparato).window).textos()

    private fun pantalla(
        ui: PorPagarUi,
        relojDelAparato: Instant = ahora,
        activity: ComponentActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get(),
    ): ComponentActivity {
        activity.setContent {
            CompositionLocalProvider(LocalContext provides sinRecursos(activity)) {
                MaterialTheme {
                    PorPagarContenido(
                        ui, relojDelAparato.toEpochMilli(), ZoneOffset.ofHours(-6), {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { cierres += it }, {},
                        onAbrirYCobrar = {}, onYaLlego = {}, onCancelarGuardado = {}, onCargarMasAlLlegar = {},
                        onCobrarConElTotalNuevo = { _ -> }, onNoCobrarElTotalNuevo = {}, onPrepararYa = { adelantados += it.folio },
                    )
                }
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    private fun nodos(ventana: Window): List<SemanticsNode> {
        fun aplanar(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::aplanar)
        return aplanar((vistaDeCompose(ventana.decorView) as RootForTest).semanticsOwner.rootSemanticsNode)
    }

    private fun List<SemanticsNode>.textos() = flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    private fun tocar(ventana: Window, texto: String) {
        nodos(ventana).single { SemanticsActions.OnClick in it.config && listOf(it).textos() == listOf(texto) }
            .config[SemanticsActions.OnClick].action!!.invoke()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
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
                porEntregar = listOf(
                    pagado("W2E3N", Salida(Instant.parse("2026-11-06T18:00:00Z"), "Pilates", sale = Instant.parse("2026-11-06T17:45:00Z"))),
                    pagado("W4F5H"),
                ),
                alLlegar = listOf(guardado("W3G4D", Salida(Instant.parse("2026-12-24T15:00:00Z"), null))),
            ),
        )
        assertThat(textos.filter { it.startsWith("Para la salida") }).containsExactly(
            "Para la salida de mañana, 09:00 · Yoga", "Para la salida de hoy, 12:00 · Pilates", "Para la salida del 24 dic, 09:00",
        )
        assertThat(textos.filter { it.startsWith("Vence") }).isEmpty()
        // El que ya soltaron llega sin su salida: se entrega como cualquiera.
        assertThat(textos).containsAtLeast("Listo", "Entregado")
    }

    @Test
    fun `sin internet el que se cobro aqui y ya es su hora lo dice en su tarjeta y el que no se cobro no`() {
        val ui = lista(porPagar = listOf(porPagar("W1P2G", salida = deManana), porPagar("W2E3N", salida = deManana)))
        fun avisos(sinSalir: List<ComandaPorImprimir>) =
            textos(ui.copy(folios = ui.folios.copy(sinConexion = true, comandasSinSalir = sinSalir))).count { it == TextosPorPagar.ES_SU_HORA_SIN_RED }
        assertThat(avisos(emptyList())).isEqualTo(0)
        assertThat(avisos(listOf(ComandaPorImprimir("W1P2G", "W1P2G")))).isEqualTo(1)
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

    /** hz:be9ff982:D1: el que la clienta ya pagó en línea y se prepara cuando llegue. */
    private fun pagadoAlLlegar(folio: String, confirmado: Boolean = true, desenlace: DesenlaceDeGuardado? = null) =
        guardado(folio).copy(guardadoId = null, orderId = "o$folio", pagado = confirmado, desenlace = desenlace)

    /** Lo que se lee de la sección, de su encabezado al de «Por pagar» (la barra con el título se lee al final). */
    private fun seccionAlLlegar(ui: PorPagarUi) =
        textos(ui).dropWhile { !it.startsWith("Se prepara al llegar ·") }.takeWhile { !it.startsWith("Por pagar ·") && it != TextosPorPagar.TITULO }

    @Test
    fun `un pagado dice Pagado con su monto y no ofrece cancelarlo ni cobrarlo`() {
        assertThat(seccionAlLlegar(lista(alLlegar = listOf(pagadoAlLlegar("W3G4D"))))).containsExactly(
            "Se prepara al llegar · 1", "Los pidieron antes de que abrieras caja. No van a cocina hasta que la clienta llegue.",
            "W3G4D", "Leo", "$84.00", "2 × Café", "Pagado", "Ya llegó",
        ).inOrder()
    }

    @Test
    fun `uno que el banco no confirma dice Confirmando el pago y nunca Pagado`() {
        assertThat(seccionAlLlegar(lista(alLlegar = listOf(pagadoAlLlegar("W3G4D", confirmado = false))))).containsExactly(
            "Se prepara al llegar · 1", "Los pidieron antes de que abrieras caja. No van a cocina hasta que la clienta llegue.",
            "W3G4D", "Leo", "$84.00", "2 × Café", "Confirmando el pago", "Ya llegó",
        ).inOrder()
    }

    @Test
    fun `un pagado que vencio dice quien lo resuelve y no trae botones`() {
        val vencido = pagadoAlLlegar("W3G4D", desenlace = DesenlaceDeGuardado.VENCIDO)
        assertThat(seccionAlLlegar(lista(alLlegar = listOf(vencido)))).containsExactly(
            "Se prepara al llegar · 1", "Los pidieron antes de que abrieras caja. No van a cocina hasta que la clienta llegue.",
            "W3G4D", "Leo", "$84.00", "2 × Café", "Pagado", "Venció: el dueño lo devuelve o lo marca entregado desde el panel. No lo cobres.",
        ).inOrder()
    }

    @Test
    fun `uno que vencio sin que el banco confirme solo dice Confirmando el pago`() {
        val vencido = pagadoAlLlegar("W3G4D", confirmado = false, desenlace = DesenlaceDeGuardado.VENCIDO)
        assertThat(seccionAlLlegar(lista(alLlegar = listOf(vencido)))).containsExactly(
            "Se prepara al llegar · 1", "Los pidieron antes de que abrieras caja. No van a cocina hasta que la clienta llegue.",
            "W3G4D", "Leo", "$84.00", "2 × Café", "Confirmando el pago",
        ).inOrder()
    }

    @Test
    fun `sin red el pagado dice que Ya llego necesita internet y el guardado lo de hoy`() {
        val ui = lista(alLlegar = listOf(pagadoAlLlegar("W3G4D"), guardado("W4G5D")))
        val textos = seccionAlLlegar(ui.copy(folios = ui.folios.copy(sinConexion = true)))
        assertThat(textos).containsAtLeast(
            "W3G4D", "Pagado", "Ya llegó", "Sin conexión: «Ya llegó» necesita internet", "W4G5D", "Necesita conexión",
        ).inOrder()
        assertThat(textos.count { it == "Sin conexión: «Ya llegó» necesita internet" }).isEqualTo(1)
    }

    @Test
    fun `un guardado y un pagado con el mismo folio salen los dos y solo el guardado se cancela`() {
        val textos = seccionAlLlegar(lista(alLlegar = listOf(guardado("W3G4D"), pagadoAlLlegar("W3G4D"))))
        assertThat(listOf("W3G4D", "Ya llegó", "Pagado", "Cancelar pedido").map { t -> textos.count { it == t } }).containsExactly(2, 2, 1, 1).inOrder()
        assertThat(textos.filter { "los cobres" in it }).isEmpty()
    }

    private fun dialogo(
        aviso: AvisoDeFolio,
        dePagado: Boolean,
        activity: ComponentActivity = Robolectric.buildActivity(SinTextosDeLibrerias::class.java).setup().get(),
    ): Dialog {
        pantalla(lista(alLlegar = listOf(pagadoAlLlegar("W3G4D"))).copy(aviso = aviso, avisoDePagado = dePagado), activity = activity)
        return ShadowDialog.getLatestDialog()
    }

    private fun pasan(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))

    @Test
    fun `un doble toque en el aviso de un pagado no cierra el que sigue`() {
        fun entregalo(folio: String) = AvisoDeFolio("Folio $folio", "Ya está pagado: entrégalo", boton = "Ver en «Por entregar»", irAPorEntregar = true)
        val activity = Robolectric.buildActivity(SinTextosDeLibrerias::class.java).setup().get()
        val primero = dialogo(entregalo("W3G4D"), dePagado = true, activity)
        pasan(500)
        tocar(primero.window!!, "Entendido")
        assertThat(cierres).containsExactly(false)

        // El que sigue sale en la misma ventana y con los botones en el mismo lugar: el segundo toque del doble cae en él.
        val segundo = dialogo(entregalo("W5M2D"), dePagado = true, activity)
        assertThat(segundo).isSameInstanceAs(primero)
        pasan(50)
        assertThat(nodos(segundo.window!!).textos()).contains("Folio W5M2D")
        tocar(segundo.window!!, "Entendido")
        tocar(segundo.window!!, "Ver en «Por entregar»")
        assertThat(cierres).containsExactly(false)

        pasan(500)
        tocar(segundo.window!!, "Ver en «Por entregar»")
        assertThat(cierres).containsExactly(false, true).inOrder()
    }

    @Test
    fun `el aviso de un pagado no se cierra con un toque fuera y Entendido no manda a Por entregar`() {
        fun Dialog.tocarFuera() = listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { onTouchEvent(MotionEvent.obtain(0, 0, it, -50f, -50f, 0)) }
        val entregalo = AvisoDeFolio("Folio W3G4D", "Ya está pagado: entrégalo", boton = "Ver en «Por entregar»", irAPorEntregar = true)

        // Los demás, como siempre: un botón, y un toque fuera es ese botón.
        val deSiempre = dialogo(entregalo, dePagado = false)
        assertThat(nodos(deSiempre.window!!).textos()).containsExactly("Folio W3G4D", "Ya está pagado: entrégalo", "Ver en «Por entregar»")
        deSiempre.tocarFuera()
        assertThat(cierres).containsExactly(true)
        cierres.clear()

        val dePagado = dialogo(entregalo, dePagado = true)
        assertThat(nodos(dePagado.window!!).textos())
            .containsExactly("Folio W3G4D", "Ya está pagado: entrégalo", "Entendido", "Ver en «Por entregar»")
        pasan(500)
        dePagado.tocarFuera()
        assertThat(cierres).isEmpty()
        tocar(dePagado.window!!, "Entendido")
        tocar(dePagado.window!!, "Ver en «Por entregar»")
        assertThat(cierres).containsExactly(false, true).inOrder()

        // Los que no mandan a ningún lado siguen con su único botón.
        val vencio = dialogo(AvisoDeFolio("Folio W3G4D", TextosPorPagar.VENCIO_PAGADO), dePagado = true)
        assertThat(nodos(vencio.window!!).textos()).containsExactly("Folio W3G4D", TextosPorPagar.VENCIO_PAGADO, "Entendido")
    }

    @Test
    fun `el folio pagado que espera su hora dice cuando sale y solo ofrece adelantarlo`() {
        val textos = detalle(espera("W1P2G", nota = "sin hielo"))
        assertThat(textos).containsAtLeast("Pagado · sale sola mañana a las 08:45", "Para la salida de mañana, 09:00 · Yoga", "Preparar ya")
        assertThat(textos.filter { "sin hielo" in it }).isNotEmpty()
        assertThat(textos).containsNoneOf("Listo", "Entregado")
    }

    private fun detalle(f: Folio) = textos(lista(porEntregar = listOf(f)).copy(seleccionado = f))

    @Test
    fun `el que se devolvio o se esta devolviendo mientras esperaba lo dice y no se puede adelantar`() {
        for ((f, marca) in listOf(espera("W1P2G").copy(marca = MarcaDeCierre.DEVOLVIENDO) to "Reembolsando…", devuelta("W1P2G") to "Reembolsado")) {
            val cerrado = detalle(f)
            assertThat(cerrado).contains(marca)
            assertThat(cerrado.filter { "sale sola" in it }).isEmpty()
            assertThat(cerrado).containsNoneOf("Preparar ya", "Listo", "Entregado")
        }
    }

    @Test
    fun `Por entregar va en dos grupos y cada uno dice solo lo suyo`() {
        val textos = textos(
            lista(porEntregar = listOf(espera("W1P2G", sale = Instant.parse("2026-11-07T15:15:00Z")), pagado("W2E3N"), devuelta("W5H6J"), espera("W3G4D"))),
        )
        assertThat(textos).containsAtLeast(
            "Por entregar · 1", "W2E3N", "Listo", "Entregado", "Salen solos a su hora · 3", "W3G4D", "W5H6J", "Reembolsado", "W1P2G",
        ).inOrder()
        assertThat(listOf("Preparar ya", "Listo", "Entregado", "Reembolsado").map { t -> textos.count { it == t } }).containsExactly(2, 1, 1, 1).inOrder()
        assertThat(textos.filter { "sale sola" in it }).hasSize(2)
        assertThat(textos).doesNotContain(TextosPorPagar.NADA_POR_ENTREGAR)
    }

    @Test
    fun `el renglon que espera dice cuando sale, para que salida es y su nota`() {
        assertThat(textos(lista(porEntregar = listOf(espera("W1P2G", nota = "Clase cancelada · sin hielo"))))).containsExactly(
            TextosPorPagar.TITULO, "Folio o nombre", "Por pagar · 0", TextosPorPagar.VACIO, "Por entregar · 0", TextosPorPagar.NADA_POR_ENTREGAR,
            "Salen solos a su hora · 1", "W1P2G", "Ana", "$134.00", "1 producto", "Pagado · sale sola mañana a las 08:45",
            "Para la salida de mañana, 09:00 · Yoga", "Nota: Clase cancelada · sin hielo", "Preparar ya",
        )
    }

    @Test
    fun `con la pagina llena de los que esperan no dice que no hay nada por entregar`() {
        val textos = textos(lista(porEntregar = listOf(espera("W1P2G"))).copy(numeroPorEntregar = 3))
        assertThat(textos).containsAtLeast("Por entregar · 3", "Salen solos a su hora · 1")
        assertThat(textos).doesNotContain(TextosPorPagar.NADA_POR_ENTREGAR)
    }

    @Test
    fun `buscando se ven los dos grupos`() {
        val textos = textos(lista(porEntregar = listOf(espera("W1P2G"), pagado("W2E3N"))).copy(busqueda = "ana", buscando = true))
        assertThat(textos).containsAtLeast("W2E3N", "Listo", "Salen solos a su hora · 1", "W1P2G", "Preparar ya").inOrder()
    }

    /** Pudo salir ya en otra caja: no se da por hecho que falte. Por qué no se sabe lo dice la franja de arriba. */
    private val preparalo = "Ya es su hora. Si su comanda no ha salido en otra caja, prepáralo: aquí puede salir después."

    /** Uno que espera y una devuelta, [segundos] después (o antes) de su hora según el SERVIDOR; el reloj del aparato va [corrido] segundos. */
    private fun aSuHora(segundos: Long, corrido: Long = 0, estado: (EstadoDeFolios) -> EstadoDeFolios): List<String> {
        val ui = lista(porEntregar = listOf(espera("W1P2G"), devuelta("W5H6J")))
        return textos(
            ui.copy(folios = estado(ui.folios.copy(desfaseDelServidorMs = -corrido * 1_000))),
            relojDelAparato = Instant.parse("2026-11-07T14:45:00Z").plusSeconds(segundos + corrido),
        )
    }

    @Test
    fun `sin conexion y ya a su hora dice que se prepare`() {
        val vuelve = "«Preparar ya» vuelve con la conexión"
        for (corrido in listOf(-1_200L, 1_200L)) {
            val antes = aSuHora(-60, corrido) { it.copy(sinConexion = true) }
            assertThat(antes).containsAtLeast("Pagado · sale sola a las 08:45", vuelve, "Reembolsado")
            assertThat(antes).containsNoneOf(preparalo, "Preparar ya")

            val despues = aSuHora(60, corrido) { it.copy(sinConexion = true) }
            // Una sola vez: a la devuelta nunca se le dice que la preparen.
            assertThat(despues.count { it == preparalo }).isEqualTo(1)
            assertThat(despues).contains("Reembolsado")
            assertThat(despues.filter { it.startsWith("Pedidos por pagar · Sin conexión:") }).hasSize(1)
            assertThat(despues).containsNoneOf("Preparar ya", vuelve)
            assertThat(despues.filter { "sale sola" in it }).isEmpty()
        }
    }

    @Test
    fun `con conexion o al volver ya no dice que se prepare`() {
        // Un 4xx no dejó leer la lista: tampoco va a salir sola, y el botón sigue por si el SERVIDOR ya contesta.
        assertThat(aSuHora(60) { it.copy(desactualizado = true) })
            .containsAtLeast("Sin actualizar: la lista puede no estar al día.", preparalo, "Preparar ya").inOrder()
        // Con red la suelta en segundos: lo de siempre.
        val conRed = aSuHora(60) { it }
        assertThat(conRed).containsAtLeast("Pagado · sale sola a las 08:45", "Preparar ya")
        assertThat(conRed).doesNotContain(preparalo)
    }

    @Test
    fun `sin nadie esperando el grupo no se pinta`() {
        // Un SERVIDOR viejo, o el que ya se soltó: «Listo» y «Entregado», como hoy.
        val suelto = textos(lista(porEntregar = listOf(pagado("W1P2G"))))
        assertThat(suelto).containsAtLeast("Por entregar · 1", "Listo", "Entregado")
        assertThat(suelto.filter { it.startsWith("Salen solos") }).isEmpty()
    }

    /** El diálogo de Material pide sus textos al contexto de su propia ventana, y con `Config.NONE` no están. */
    class SinTextosDeLibrerias : ComponentActivity() {
        private val vacios by lazy {
            val r = baseContext.resources
            object : Resources(r.assets, r.displayMetrics, r.configuration) {
                override fun getText(id: Int): CharSequence = ""
            }
        }

        override fun getResources(): Resources = vacios
    }

    @Test
    fun `Preparar ya pregunta antes de mandarlo`() {
        val activity = Robolectric.buildActivity(SinTextosDeLibrerias::class.java).setup().get()
        val ventana = pantalla(lista(porEntregar = listOf(espera("W1P2G"))), activity = activity).window
        fun dialogo() = ShadowDialog.getLatestDialog().window!!

        pasan(500)
        tocar(ventana, "Preparar ya")
        assertThat(adelantados).isEmpty()
        assertThat(nodos(dialogo()).textos()).containsExactly(
            "¿Preparar W1P2G ya?", "Es para la salida de mañana, 09:00. Si lo mandas ahora, sale su comanda en este momento.", "No", "Sí, preparar",
        )
        tocar(dialogo(), "No")
        assertThat(adelantados).isEmpty()

        pasan(500)
        tocar(ventana, "Preparar ya")
        pasan(500)
        tocar(dialogo(), "Sí, preparar")
        assertThat(adelantados).containsExactly("W1P2G")
    }
}
