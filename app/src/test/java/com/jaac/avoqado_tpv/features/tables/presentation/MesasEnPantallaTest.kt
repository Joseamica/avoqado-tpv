package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticoDelRenglon
import com.jaac.avoqado_tpv.core.domain.variantes.EntradaDeCatalogo
import com.jaac.avoqado_tpv.core.printer.QrDelRecibo
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayAuthState
import com.jaac.avoqado_tpv.features.payment.presentation.angelpay.AngelPayAuthBanner
import com.jaac.avoqado_tpv.features.tables.data.MESA_COBRO_SIN_SINCRONIZAR
import com.jaac.avoqado_tpv.features.tables.data.MESA_COBRO_POR_REVISAR
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_REGISTRANDOSE
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_SUBIENDOSE
import com.jaac.avoqado_tpv.features.tables.data.TARJETA_SIN_REGISTRAR
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.data.SaldoSinRed
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.domain.EsperaDeMesa
import com.jaac.avoqado_tpv.features.tables.domain.NivelDeEspera
import com.jaac.avoqado_tpv.features.tables.domain.model.AvailableDiscount
import com.jaac.avoqado_tpv.features.tables.domain.model.AvailableServiceCharge
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.JuntadaCon
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuProduct
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailModifier
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDiscountLine
import com.jaac.avoqado_tpv.features.tables.domain.model.RenglonDeLaTarjeta
import com.jaac.avoqado_tpv.features.tables.domain.model.SIN_MESA
import com.jaac.avoqado_tpv.features.tables.domain.model.SaldoDeLaCuenta
import com.jaac.avoqado_tpv.features.tables.domain.model.TarjetaDeLaCuenta
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.math.BigDecimal

/** hz:9a3fa1e1:D4 (22-dic): el plano, la lista y la ventana de la mesa, pintados de verdad a 360 × 640 dp: qué se lee y qué responde al dedo. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28], qualifiers = TAMANO_DE_LA_TERMINAL)
class MesasEnPantallaTest {

    @After
    fun cerrar() = cerrarPantallas()

    private fun cuenta(id: String, total: String = "124.00", nombre: String? = null) =
        OpenCheckSummary(id = id, covers = 4, total = BigDecimal(total), itemCount = 2, name = nombre, waiterName = "Luis")

    private val m1 = DiningTable(id = "m1", number = "M1", areaId = "barra", areaName = "Barra", positionX = 0.1f, positionY = 0.2f, openOrders = listOf(cuenta("c1")))
    private val sinLugar = DiningTable(id = "m3", number = "M3", areaId = "barra", areaName = "Barra")
    private val enSalon = DiningTable(id = "m10", number = "M10", areaId = "salon", areaName = "Salón", positionX = 0.5f, positionY = 0.5f)
    private val deJuan = DiningTable(id = "b1", number = "Barra 1", isTabSlot = true, openOrders = listOf(cuenta("c2", nombre = "Juan")))
    private val lugarLibre = DiningTable(id = "b2", number = "Barra 2", isTabSlot = true)

    private fun pantalla(
        modo: TableViewMode,
        area: String? = null,
        mesas: List<DiningTable> = listOf(m1, sinLugar, enSalon, deJuan, lugarLibre),
        onArea: (String?) -> Unit = {},
        onMesa: (DiningTable) -> Unit = {},
        sinConexion: Boolean = false,
        avisa: Boolean = false,
        cargando: Boolean = false,
    ) = nodos {
        TablesScreenContent(
            uiState = TablesUiState(isLoading = cargando, tables = mesas, selectedAreaId = area, isOffline = sinConexion),
            avisaDelPlano = avisa,
            viewMode = modo,
            onNavigateBack = {},
            onViewModeChange = {},
            onAreaFilterChange = onArea,
            onRetry = {},
            onTableClick = onMesa,
            esperaDe = { if (it.hasOpenCheck) EsperaDeMesa(83, NivelDeEspera.NARANJA) else null },
        )
    }

    @Test
    fun D4_el_plano_ensena_las_mesas_de_su_area_y_abajo_las_que_el_dueno_no_ha_acomodado() {
        val plano = pantalla(TableViewMode.CANVAS)

        assertThat(plano.textos()).containsAtLeast("Barra", "Salón", "Sin mesa", "M1", "Sin acomodar", "M3")
        assertThat(plano.textos()).containsNoneOf("Todas", "M10", "Barra 1", "Barra 2")
        assertThat(plano.queSeTocan().single { it.elegido() && it.dice("Barra") }).isNotNull()
    }

    @Test
    fun D4_tocar_un_area_o_una_mesa_avisa_cual() {
        var area: String? = null
        var mesa: DiningTable? = null
        val plano = pantalla(TableViewMode.CANVAS, onArea = { area = it }, onMesa = { mesa = it })

        plano.queSeTocan().single { it.dice("Salón") }.tocar()
        plano.queSeTocan().single { it.dice("M1") }.tocar()

        assertThat(area).isEqualTo("salon")
        assertThat(mesa).isEqualTo(m1)
    }

    @Test
    fun D4_las_cuentas_sin_mesa_salen_por_su_nombre_y_los_lugares_libres_de_la_barra_no_salen() {
        var mesa: DiningTable? = null
        val sinMesa = pantalla(TableViewMode.CANVAS, area = SIN_MESA, onMesa = { mesa = it })

        assertThat(sinMesa.textos()).containsAtLeast("Abrir cuenta", "Juan", " · Barra 1", "Luis · 4 personas · 1 h 23")
        assertThat(sinMesa.textos()).containsNoneOf("M1", "Barra 2")
        sinMesa.queSeTocan().single { it.dice("Abrir cuenta") }.tocar()
        assertThat(mesa).isEqualTo(lugarLibre)
    }

    /** N86, 23-dic: la caja cobró la mesa con la ventana abierta en la del mesero, y «¿Cuántas personas?» quedó donde estaba «Cobrar». */
    @Test
    fun D4_la_ventana_de_una_mesa_que_otro_aparato_cobro_se_cierra_y_no_ofrece_abrirla() {
        val libre = m1.copy(openOrders = emptyList())
        fun plano(vararg mesas: DiningTable) = TablesUiState(isLoading = false, tables = mesas.toList())

        assertThat(mesaDeLaVentana(m1, plano(libre))).isNull()
        assertThat(mesaDeLaVentana(deJuan, plano(deJuan.copy(openOrders = emptyList()), lugarLibre))).isNull()
        // Lo de siempre: con su cuenta sigue al día, la libre que alguien ocupó lo dice, y «Abrir cuenta» pasa al siguiente lugar.
        val conOtra = m1.copy(openOrders = listOf(cuenta("c9")))
        assertThat(mesaDeLaVentana(m1, plano(conOtra))).isEqualTo(conOtra)
        assertThat(mesaDeLaVentana(libre, plano(m1))).isEqualTo(m1)
        assertThat(mesaDeLaVentana(lugarLibre, plano(lugarLibre.copy(openOrders = listOf(cuenta("c3"))), deJuan))).isNull()
        assertThat(mesaDeLaVentana(m1, TablesUiState(isLoading = true))).isEqualTo(m1)
        // Mientras abre no se mueve: esa cuenta es la suya.
        val siguiente = lugarLibre.copy(id = "b9", number = "Barra 9")
        val yaAbierta = plano(lugarLibre.copy(openOrders = listOf(cuenta("c3"))), siguiente)
        assertThat(mesaDeLaVentana(lugarLibre, yaAbierta)).isEqualTo(siguiente)
        assertThat(mesaDeLaVentana(lugarLibre, yaAbierta, abriendo = true)).isEqualTo(lugarLibre)
    }

    /** N86, 23-dic: puesto por fuera del botón, al número lo cortaban la orilla de la pantalla y el botón de al lado. */
    @Test
    fun D4_el_numero_del_triangulo_rojo_va_dentro_de_su_boton() {
        val boton = nodos { QuarantineBadgeButton(count = 3, onClick = {}) }.queSeTocan().single()
        assertThat(boton.dice("3")).isTrue()
        assertThat(boton.seLlama("3 acciones rechazadas — toca para revisar")).isTrue()
    }

    /** N86 con internet lento, 23-dic: al tocar uno, toda la lista se apagaba ~3 s sin decir cuál se estaba poniendo. */
    @Test
    fun D4_el_descuento_o_el_cargo_que_se_toco_dice_que_va_en_camino() {
        fun revisa(hoja: @Composable (guardando: Boolean, onSelect: (String) -> Unit) -> Unit) {
            val guardando = mutableStateOf(false)
            val antes = nodos(enVentana = true) { hoja(guardando.value) { guardando.value = true } }
            antes.queSeTocan().single { it.dice("Uno") }.tocar()
            val textos = laVentanaAhora().textos()
            assertThat(textos).containsAtLeast("Uno", "Dos", "20%")
            assertThat(textos).doesNotContain("10%")
        }
        val porCiento = listOf("Uno" to BigDecimal("10"), "Dos" to BigDecimal("20"))
        val descuentos = porCiento.map { (n, valor) ->
            AvailableDiscount(n, n, "PERCENTAGE", valor, requiresApproval = false, estimatedSavings = BigDecimal.ZERO)
        }
        val cargos = porCiento.map { (n, valor) -> AvailableServiceCharge(n, n, "PERCENTAGE", valor, taxable = true, autoApplyMinCovers = null) }

        revisa { guardando, alTocar ->
            DiscountPickerSheet(descuentos, isLoading = false, isApplying = guardando, onDismiss = {}, onSelect = alTocar, onRetry = {}, onApplyCoupon = {})
        }
        revisa { guardando, alTocar ->
            ServiceChargePickerSheet(cargos, isLoading = false, isApplying = guardando, onDismiss = {}, onSelect = alTocar, onRetry = {})
        }
    }

    /** hz:3f9045b4:D3: un negocio que sólo da cupones tiene la lista vacía, y el botón tiene que seguir ahí. */
    @Test
    fun D3_sin_ningun_descuento_el_cupon_sigue_a_la_mano_y_abre_su_campo() {
        val hoja = nodos(enVentana = true) {
            DiscountPickerSheet(emptyList(), isLoading = false, isApplying = false, onDismiss = {}, onSelect = {}, onRetry = {}, onApplyCoupon = {})
        }
        hoja.queSeTocan().single { it.dice("Cupón") }.tocar()
        assertThat(laVentanaAhora().textos()).containsAtLeast("Código del cupón", "Aplicar cupón")
    }

    /** hz:3f9045b4:D3 (auditoría r1): el panel deja crear códigos con guion bajo; el campo no se lo puede comer. */
    @Test
    fun D3_el_campo_del_cupon_deja_escribir_todo_lo_que_el_panel_deja_crear() {
        var mandado: String? = null
        nodos(enVentana = true) {
            DiscountPickerSheet(emptyList(), isLoading = false, isApplying = false, onDismiss = {}, onSelect = {}, onRetry = {}, onApplyCoupon = { mandado = it })
        }.queSeTocan().single { it.dice("Cupón") }.tocar()
        laVentanaAhora().single { it.config.getOrNull(SemanticsActions.SetText) != null }.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("verano_20-a"))
        laVentanaAhora().queSeTocan().single { it.dice("Aplicar cupón") }.tocar()
        assertThat(mandado).isEqualTo("verano_20-a")
    }

    @Test
    fun D4_sin_cuentas_sin_mesa_se_dice() {
        assertThat(pantalla(TableViewMode.LIST, area = SIN_MESA, mesas = listOf(m1, lugarLibre)).textos()).contains("No hay cuentas sin mesa")
    }

    @Test
    fun D4_la_lista_pone_primero_las_que_tienen_gente_y_cada_area_con_su_titulo() {
        val lista = pantalla(TableViewMode.LIST, mesas = listOf(sinLugar, m1, enSalon))

        assertThat(lista.queSeTocan().single { it.elegido() && it.dice("Todas") }).isNotNull()
        assertThat(lista.textos().filter { it in listOf("Mesa M1", "M3", "M10") }).containsExactly("Mesa M1", "M3", "M10").inOrder()
        assertThat(lista.textos()).containsAtLeast("Luis · 4 personas · 1 h 23", "$124.00")
    }

    /** N86, 23-dic, con la letra más grande del aparato: el renglón perdía al mesero («. · 3 personas · 10 h 01»). */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun D4_con_la_letra_grande_la_lista_dice_quien_atiende() {
        conLetraGrande()

        pantalla(TableViewMode.LIST, mesas = listOf(m1.copy(openOrders = listOf(cuenta("c1", total = "12540.00").copy(waiterName = "Guadalupe Hernández")))))

        assertThat(textosPintados().map { it.first }.textos()).contains("Guadalupe H. · 4 personas · 1 h 23")
        assertThat(textosCortados()).isEmpty()
    }

    /** Ningún precio se leía. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun D4_con_la_letra_grande_se_lee_el_precio_de_cada_producto() {
        conLetraGrande()

        val productos = listOf("Hamburguesa de Pollo", "Tacos de Carne Asada").map { MenuProduct(id = it, name = it, price = BigDecimal("119.00")) }
        nodos { ProductGrid(productos.map { EntradaDeCatalogo.Suelto(it) }, mapOf("Tacos de Carne Asada" to 2), "", {}, {}, LazyGridState()) }

        assertThat(textosPintados().map { it.first }.textos()).containsAtLeast("$119.00", "2")
        assertThat(textosCortados()).isEmpty()
    }

    /** Al encabezado le faltaba la orilla de abajo y el botón decía «Agrega / r». */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun D4_con_la_letra_grande_la_cuenta_no_corta_el_encabezado_ni_parte_el_boton() {
        conLetraGrande()

        cuentaDe(OrderDetail(id = "orden-1", items = listOf(cafe), covers = 4, total = BigDecimal("7540.00"), amountLeft = BigDecimal("7540.00")))

        assertThat(textosPintados().single { it.first.dice("Agregar") }.second.lineCount).isEqualTo(1)
        assertThat(textosPintados().map { it.first }.textos()).contains("4 personas")
        assertThat(textosCortados()).isEmpty()
    }

    @Test
    fun D4_con_una_sola_area_no_hay_pestanas() {
        val plano = pantalla(TableViewMode.CANVAS, mesas = listOf(m1))

        assertThat(plano.textos()).doesNotContain("Barra")
        assertThat(plano.textos()).contains("M1")
    }

    @Test
    fun D4_sin_conexion_el_encabezado_dice_que_es_el_ultimo_plano_y_no_sale_otra_franja() {
        val arriba = pantalla(TableViewMode.CANVAS, sinConexion = true).textos()
        assertThat(arriba).contains("Último plano guardado")
        assertThat(arriba).containsNoneOf("Mostrando el último plano guardado", "Reintentar", "2 libres · 1 ocupada")

        val conAviso = pantalla(TableViewMode.CANVAS, sinConexion = true, avisa = true).textos()
        assertThat(conAviso).containsAtLeast("Mostrando el último plano guardado", "Reintentar", "2 libres · 1 ocupada")
    }

    @Test
    fun D4_mientras_llega_el_plano_se_ven_las_mesas_guardadas_y_el_encabezado_lo_dice() {
        val textos = pantalla(TableViewMode.CANVAS, cargando = true).textos()

        assertThat(textos).containsAtLeast("Actualizando…", "M1")
        assertThat(textos).doesNotContain("Cargando plano de mesas…")
    }

    private var nombreAlAbrir: String? = null

    private fun ventana(mesa: DiningTable, aviso: String? = null, cobrar: String? = null, agregar: Boolean = true, onAbrir: (Int) -> Unit = {}) =
        nodos(enVentana = true) {
            TableSheet(
                table = mesa,
                isMySession = false,
                onDismiss = {},
                onOpenTable = { personas, nombre -> onAbrir(personas); nombreAlAbrir = nombre },
                onAgregar = if (agregar) ({}) else null,
                avisoAjena = aviso,
                textoDeCobrar = cobrar,
            )
        }

    @Test
    fun D4_en_una_mesa_libre_un_toque_en_las_personas_la_abre() {
        var personas = 0
        val libre = ventana(enSalon, onAbrir = { personas = it })

        assertThat(libre.textos()).containsAtLeast("Mesa M10", "Salón · Libre", "¿Cuántas personas?", "1", "20")
        libre.queSeTocan().single { it.seLlama("4 personas") }.tocar()
        assertThat(personas).isEqualTo(4)
    }

    /** hz:d5513640:D2: como «+ Abrir cuenta» del POS; sin escribir nada, un toque la abre igual que antes. */
    @Test
    fun D2_una_cuenta_sin_mesa_pide_su_nombre_y_una_mesa_no() {
        fun campo(hoja: List<SemanticsNode>) = hoja.filter { it.config.getOrNull(SemanticsActions.SetText) != null }
        assertThat(campo(ventana(enSalon))).isEmpty()

        val barra = enSalon.copy(number = "Barra 1", isTabSlot = true, areaName = null)
        ventana(barra).queSeTocan().single { it.seLlama("2 personas") }.tocar()
        assertThat(nombreAlAbrir).isNull()

        val hoja = ventana(barra)
        campo(hoja).single().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("  " + "Juan Pérez de la mesa del fondo y sus amigos"))
        laVentanaAhora().queSeTocan().single { it.seLlama("2 personas") }.tocar()
        assertThat(nombreAlAbrir).isEqualTo("Juan Pérez de la mesa del fo")
    }

    /** Al apagar el campo el teclado se guardaba, la hoja bajaba y el segundo toque caía en lo oscuro: se abría la cuenta y el mesero se quedaba en el plano. */
    @Test
    fun D2_mientras_abre_el_campo_no_suelta_el_teclado_ni_pierde_el_nombre_si_cambia_de_lugar() {
        val lugar = mutableStateOf(lugarLibre)
        val abriendo = mutableStateOf(false)
        nodos(enVentana = true) { TableSheet(lugar.value, isMySession = false, onDismiss = {}, isOpening = abriendo.value) }
        fun campo() = laVentanaAhora().single { it.config.getOrNull(SemanticsActions.SetText) != null }
        campo().tocar()
        campo().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("Juan"))
        assertThat(campo().config[SemanticsProperties.Focused]).isTrue()

        abriendo.value = true
        lugar.value = lugarLibre.copy(id = "b3", number = "Barra 3") // otro aparato ocupó el 2

        assertThat(campo().config[SemanticsProperties.Focused]).isTrue()
        // Y lo que se escriba ahora ya no va con la cuenta: no se enseña como si fuera.
        campo().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("Juan Carlos"))
        assertThat(campo().config[SemanticsProperties.EditableText].text).isEqualTo("Juan")
    }

    /** Mandaba los dos siempre: sin internet eran los de antes, y regresaba el nombre viejo o dejaba la cuenta con 1 persona. */
    @Test
    fun D2_Nombre_y_personas_manda_solo_lo_que_se_cambio() {
        val mandado = mutableListOf<Pair<String?, Int?>>()
        var cerrada = 0
        nodos(enVentana = true) {
            EditDetailsSheet(initialName = "Juan", initialCovers = null, isSaving = false, onDismiss = { cerrada++ }, onConfirm = { n, p -> mandado += n to p })
        }
        fun guardar() = laVentanaAhora().queSeTocan().single { it.dice("Guardar") }.tocar()

        guardar()
        assertThat(mandado).isEmpty()
        assertThat(cerrada).isEqualTo(1)
        laVentanaAhora().queSeTocan().single { it.seLlama("Una persona más") }.tocar()
        guardar()
        laVentanaAhora().single { it.config.getOrNull(SemanticsActions.SetText) != null }.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(""))
        guardar()
        assertThat(mandado).containsExactly(null to 2, "" to 2).inOrder()
    }

    /** Sin internet dos aparatos toman el mismo lugar, y al subir quedan las dos: decía «Barra 1 · 2 cuentas» y no de quién. */
    @Test
    fun D2_dos_cuentas_en_el_mismo_lugar_de_barra_dicen_los_dos_nombres() {
        val dos = deJuan.copy(openOrders = listOf(cuenta("c2", nombre = "Juan"), cuenta("c4", nombre = "Ana"), cuenta("c5", nombre = "Juan")))

        assertThat(pantalla(TableViewMode.CANVAS, area = SIN_MESA, mesas = listOf(dos, lugarLibre)).textos()).containsAtLeast("Juan · Ana", " · Barra 1")
        assertThat(dos.copy(openOrders = listOf(cuenta("c2"), cuenta("c4"))).nombre()).isEqualTo("Barra 1")
        assertThat(m1.copy(openOrders = dos.openOrders).nombre()).isEqualTo("Mesa M1")
    }

    /** 380 dp es lo que deja el teclado en una pantalla de 640. El aviso de un rechazo iba debajo de las personas, donde el teclado lo tapaba. */
    @Test
    @Config(qualifiers = "w360dp-h380dp-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun D2_con_el_teclado_y_la_letra_grande_se_ven_el_nombre_las_personas_y_por_que_no_se_abrio() {
        conLetraGrande()
        val rechazo = mutableStateOf<String?>(null)
        nodos(enVentana = true) { TableSheet(lugarLibre, isMySession = false, onDismiss = {}, openError = rechazo.value) }
        fun seVeCompleto(cual: (SemanticsNode) -> Boolean) = laVentanaAhora().last(cual).let { it.size.height > 0 && it.boundsInRoot.height >= it.size.height - 1 }

        assertThat(seVeCompleto { it.config.getOrNull(SemanticsActions.SetText) != null }).isTrue()
        assertThat(seVeCompleto { it.seLlama("1 persona") }).isTrue()
        rechazo.value = "Ese lugar de barra ya lo ocupa otra cuenta. Actualiza y elige otro."
        assertThat(seVeCompleto { it.dice(rechazo.value!!) }).isTrue()
    }

    /** Al salir el teclado la hoja sube: el segundo toque sobre «Nombre» abría la cuenta con las personas que quedaron bajo el dedo. */
    @Test
    fun D2_al_salir_o_guardarse_el_teclado_el_segundo_toque_no_entra_en_lo_que_quedo_ahi() {
        var toques = 0
        val donde = nodos(enVentana = true) {
            HojaDeMesas(titulo = "Abrir cuenta", onDismiss = {}) { Box(Modifier.fillMaxSize().clickable { toques++ }) { Text("4") } }
        }.queSeTocan().single { it.dice("4") }.boundsInRoot.topCenter + Offset(0f, 100f)
        tocarConElDedo(donde, enVentana = true)
        esperar()

        for (altoDelTeclado in listOf(520, 0)) {
            tocarConElDedo(donde, enVentana = true)
            val antes = toques
            elTecladoTapa(altoDelTeclado)
            tocarConElDedo(donde, enVentana = true)
            assertThat(toques).isEqualTo(antes)
            esperar()
            tocarConElDedo(donde, enVentana = true)
            assertThat(toques).isEqualTo(antes + 1)
        }
    }

    @Test
    fun D4_con_una_cuenta_la_ventana_dice_lo_que_se_debe_y_ofrece_cobrar_agregar_y_verla() {
        val conCuenta = ventana(m1, cobrar = "Cobrar $124.00")

        assertThat(conCuenta.textos()).containsAtLeast("Mesa M1", "Barra\n4 personas · Atiende Luis", "Total", "$124.00")
        assertThat(conCuenta.queSeTocan().flatMap { listOf(it).textos() }).containsExactly("Cobrar $124.00", "Agregar productos", "Ver cuenta").inOrder()
    }

    @Test
    fun D4_con_algo_sin_subir_la_lista_y_el_plano_lo_dicen_y_la_ventana_explica_el_total() {
        val conAbono = cuenta("c1").copy(saldo = SaldoDeLaCuenta(total = BigDecimal("124.00"), pagado = BigDecimal("24.00"), restante = BigDecimal("100.00")), faltaSubir = true)
        val mesa = m1.copy(openOrders = listOf(conAbono))

        for (modo in TableViewMode.entries) {
            val textos = pantalla(modo, mesas = listOf(mesa)).textos().joinToString("\n")
            assertThat(textos).contains("Sin subir")
            assertThat(textos).doesNotContain("Restante")
        }
        val abierta = ventana(mesa, cobrar = conAbono.textoDeCobrar(importeAlDia = true))
        assertThat(abierta.textos()).containsAtLeast("Total", "$124.00", "Restante", "$100.00", "El total no incluye lo que está por sincronizar.", "Cobrar")
    }

    @Test
    fun D4_la_cuenta_de_otro_mesero_se_ve_dice_por_que_y_no_ofrece_agregar() {
        val ajena = ventana(m1, aviso = "Cuenta de Luis. Sólo puedes verla.", agregar = false)

        assertThat(ajena.textos()).contains("Cuenta de Luis. Sólo puedes verla.")
        assertThat(ajena.queSeTocan().flatMap { listOf(it).textos() }).containsExactly("Ver cuenta")
    }

    @Test
    fun D4_una_mesa_reservada_dice_como_se_abre_en_vez_de_un_boton_apagado() {
        val reservada = ventana(enSalon.copy(status = "RESERVED"))

        assertThat(reservada.textos()).containsAtLeast("Salón · Reservada", "Mesa reservada — se abre desde el check-in de la reservación.")
        assertThat(reservada.queSeTocan().flatMap { listOf(it).textos() }).isEmpty()
    }

    @Test
    fun D4_con_dos_cuentas_cada_una_es_un_renglon() {
        val dos = ventana(m1.copy(openOrders = listOf(cuenta("c1", "119.00", "Ana"), cuenta("c3", "50.00", "Beto"))))

        assertThat(dos.textos()).containsAtLeast("Barra · 2 cuentas · $169.00", "Ana", "$119.00", "Beto", "$50.00", "Toca la cuenta que quieres ver o cobrar.")
        assertThat(dos.queSeTocan().filter { it.dice("Ana") || it.dice("Beto") }).hasSize(2)
    }

    /** PAX, 23-dic: el tiempo salía a veces flotando a la derecha y a veces abajo. Va siempre junto al nombre de la mesa. */
    @Test
    fun D4_la_ventana_dice_el_tiempo_junto_al_nombre_de_la_mesa() {
        val abierta = nodos(enVentana = true) {
            TableSheet(
                table = m1, isMySession = true, onDismiss = {}, onAgregar = {}, textoDeCobrar = "Cobrar $124.00",
                espera = EsperaDeMesa(32, NivelDeEspera.NORMAL),
            )
        }
        assertThat(abierta.textos().take(4)).containsExactly("Mesa M1", "32 min", "Tu mesa", "Barra\n4 personas · Atiende Luis").inOrder()
    }

    /** N86, 23-dic: una cuenta sin mesa y sin nombre decía «Barra 1» dos veces, arriba y abajo. */
    @Test
    fun D4_la_ventana_de_una_cuenta_sin_mesa_dice_su_lugar_una_sola_vez() {
        val sinNombre = lugarLibre.copy(openOrders = listOf(cuenta("c3")))
        assertThat(ventana(sinNombre).textos().filter { "Barra 2" in it }).containsExactly("Barra 2")
        assertThat(ventana(deJuan).textos()).containsAtLeast("Juan", "Barra 1\n4 personas · Atiende Luis")
        assertThat(ventana(lugarLibre).textos()).contains("Barra 2")
    }

    /** N86, 23-dic: el porqué de «no se pudo separar la cuenta», en tres renglones, se iba a los 4 segundos. */
    @Test
    fun D4_un_aviso_largo_dura_mas_y_lo_nuevo_quita_lo_anterior() = runTest(UnconfinedTestDispatcher()) {
        val avisos = SnackbarHostState()
        val largo = launch { avisos.avisar("Quita los descuentos (o la recompensa) antes de separar la cuenta: su monto se calculó sobre la cuenta completa.") }
        assertThat(avisos.currentSnackbarData!!.visuals.duration).isEqualTo(SnackbarDuration.Long)

        val corto = launch { avisos.avisar("Ronda enviada a cocina") }
        assertThat(largo.isCompleted).isTrue()
        assertThat(avisos.currentSnackbarData!!.visuals.message).isEqualTo("Ronda enviada a cocina")
        assertThat(avisos.currentSnackbarData!!.visuals.duration).isEqualTo(SnackbarDuration.Short)
        corto.cancel()
    }

    /** N86, 23-dic: en «Forma de pago» el aviso iba en amarillo sobre amarillo y decía «selecciona merchant». */
    @Test
    fun D4_el_aviso_de_angelpay_se_lee_y_no_habla_en_tecnico() {
        listOf(
            AngelPayAuthState.SelectingMerchant(emptyList(), "t") to "AngelPay: elige la cuenta de cobro",
            AngelPayAuthState.ConfigMismatchBanner(setOf(1), emptySet()) to "AngelPay: una cuenta de cobro no coincide con el panel",
            AngelPayAuthState.ConfigMismatchBanner(setOf(1), setOf(2)) to "AngelPay: 2 cuentas de cobro no coinciden con el panel",
        ).forEach { (estado, texto) ->
            var letra = Color.Unspecified
            nodos { letra = MaterialTheme.colorScheme.onSurface; AngelPayAuthBanner(estado, activeMerchantName = null) }
            val (nodo, medida) = textosPintados().single()
            assertThat(listOf(nodo).textos()).containsExactly(texto)
            assertThat(medida.layoutInput.style.color).isEqualTo(letra)
        }
    }

    private fun cuentaDe(
        check: OrderDetail?,
        cargando: Boolean = false,
        porActualizar: Boolean = false,
        totalPorCambiar: Boolean = false,
        porEnviar: List<PendingRoundCart.Line> = emptyList(),
        enLaCola: List<PendingRoundCart.Line> = emptyList(),
        recienEnviadas: List<PendingRoundCart.Line> = emptyList(),
        conInternet: Boolean = true,
    ) = nodos {
        TableOrderScreenContent(
            session = TableSession.Active(tableId = "m10", tableNumber = "M10", areaName = "Salón", orderId = "orden-1", nombre = "Comida de Luis"),
            check = check, isLoadingCheck = cargando, checkLoadFailed = false, isSending = false, sendTakingLong = false,
            pendingLines = porEnviar, queuedLines = enLaCola, recienEnviadas = recienEnviadas, porActualizar = porActualizar,
            totalPorCambiar = totalPorCambiar, isOnline = conInternet,
            readOnly = false, readOnlyForPayment = false, lockOwnerName = null, snackbarHostState = SnackbarHostState(),
            onNavigateBack = {}, onAddProducts = {}, onSendRound = {}, onRetryLoad = {}, onNavigateToCheckout = {},
        )
    }

    /** Una mesa abierta sin internet en esta terminal: [mandados], lo que ya se envió; [reabierta], la app se reinició y ya no los puede listar. */
    private fun abiertaAqui(
        saldo: SaldoSinRed,
        mandados: List<PendingRoundCart.Line> = emptyList(),
        porEnviar: List<PendingRoundCart.Line> = emptyList(),
        reabierta: Boolean = false,
    ) = nodos {
        TableOrderScreenContent(
            session = TableSession.Active(tableId = "m10", tableNumber = "M10", areaName = "Salón", orderId = "local-1", isProvisional = true),
            check = null, isLoadingCheck = false, checkLoadFailed = false, isSending = false, sendTakingLong = false,
            pendingLines = porEnviar, queuedLines = mandados, rondaSinSubir = reabierta || mandados.isNotEmpty(), saldoSinRed = saldo,
            readOnly = false, readOnlyForPayment = false, lockOwnerName = null, snackbarHostState = SnackbarHostState(), isOnline = false,
            onNavigateBack = {}, onAddProducts = {}, onSendRound = {}, onRetryLoad = {}, onNavigateToCheckout = {},
        )
    }.textos()

    /** hz:2eb4740a:D14: con «$10 menos», una crema de $8 deja la mesa en $0.00: no hay qué cobrar y el pie no decía por qué. */
    @Test
    fun D14_la_mesa_abierta_sin_internet_que_sus_descuentos_dejaron_en_cero_dice_cuando_se_cierra() {
        val diezMenos = AutomaticoDelRenglon("r1", "Cremas", 0.0, "firma", "2026-12-29T18:00:00Z", montoCents = 1000)
        val crema = PendingRoundCart.Line(productId = "p", name = "Crema de manos", unitPrice = BigDecimal("8.00"), automatico = diezMenos)
        val corte = PendingRoundCart.Line(productId = "c", name = "Corte", unitPrice = BigDecimal("50.00"), quantity = 3, automatico = diezMenos)
        fun saldo(rondas: String, cobrado: String = "0.00") = SaldoSinRed.Conocido(BigDecimal(rondas), BigDecimal(cobrado))

        val mesas = mapOf(
            "en cero" to abiertaAqui(saldo("0.00"), listOf(crema)),
            "en cero, con otra ronda en cero" to abiertaAqui(saldo("0.00"), listOf(crema, crema.copy(lineId = "otra"))),
            "en cero, tras reiniciar la app" to abiertaAqui(saldo("0.00"), reabierta = true),
            "en cero, con algo por enviar" to abiertaAqui(saldo("0.00"), listOf(crema), porEnviar = listOf(corte)),
            "sin nada enviado" to abiertaAqui(saldo("0.00")),
            "ya pagada" to abiertaAqui(saldo("120.00", cobrado = "120.00"), listOf(corte)),
            "recién enviada: el saldo todavía es el de antes de esa ronda" to abiertaAqui(saldo("0.00"), listOf(crema, corte)),
            "en gris" to abiertaAqui(SaldoSinRed.EnGris(MESA_COBRO_POR_REVISAR), listOf(crema)),
            "con saldo" to abiertaAqui(saldo("120.00"), listOf(corte)),
        )

        assertThat(mesas.queDicenCuandoSeCierran())
            .containsExactly("en cero", "en cero, con otra ronda en cero", "en cero, tras reiniciar la app")
        assertThat(mesas.filterValues { textos -> textos.any { it.startsWith("Cobrar") || it == "Cerrar cuenta" } }.keys).containsExactly("con saldo")
        assertThat(mesas.getValue("en gris")).contains(MESA_COBRO_POR_REVISAR)
    }

    private fun Map<String, List<String>>.queDicenCuandoSeCierran() =
        filterValues { "Esta cuenta está en \$0.00: ciérrala cuando vuelva la conexión." in it }.keys

    /** Codex código r1 #3 (hz:2eb4740a:D14): la mesa se abrió con internet, su cuenta quedó en $0.00 y se cayó la red. */
    @Test
    fun D14_la_cuenta_en_cero_del_SERVIDOR_no_pide_cerrarla_mientras_le_falte_sumar_algo() {
        val regalada = OrderDetail(id = "orden-1", items = listOf(cafe), total = BigDecimal.ZERO, amountLeft = BigDecimal.ZERO)
        val corte = listOf(PendingRoundCart.Line(productId = "c", name = "Corte", unitPrice = BigDecimal("50.00")))
        val enCero = corte.map { it.copy(unitPrice = BigDecimal("0.00")) }

        val mesas = mapOf(
            "sin nada por enviar" to cuentaDe(regalada, conInternet = false),
            "otra ronda en cero en la cola" to cuentaDe(regalada, enLaCola = enCero, conInternet = false),
            "algo por enviar" to cuentaDe(regalada, porEnviar = corte, conInternet = false),
            "algo en la cola" to cuentaDe(regalada, enLaCola = corte, conInternet = false),
            "algo que el SERVIDOR ya recibió y la cuenta no trae" to cuentaDe(regalada, recienEnviadas = corte, conInternet = false),
        ).mapValues { it.value.textos() }

        assertThat(mesas.queDicenCuandoSeCierran()).containsExactly("sin nada por enviar", "otra ronda en cero en la cola")
    }

    /** Con internet lento, tras una cortesía la cuenta se queda ~3 s con el importe de antes: el botón no lo promete. */
    @Test
    fun D4_tras_una_cortesia_el_boton_no_promete_el_importe_de_antes() {
        val deAntes = deTres.copy(customerName = "Comida de Luis", total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00"))

        assertThat(cuentaDe(deAntes).textos()).contains("Cobrar $100.00")
        assertThat(cuentaDe(deAntes, cargando = true, porActualizar = true).textos()).doesNotContain("Cobrar $100.00")
        assertThat(cuentaDe(deAntes, porActualizar = true).textos()).contains("Cobrar") // no se pudo volver a leer: no se queda girando
    }

    /** N86 sin internet, 23-dic: la lista decía «Sin subir» y la ventana «Cobrar» a secas; la cuenta seguía con «Cobrar $107.10». */
    @Test
    fun D4_con_una_cortesia_sin_subir_la_cuenta_lo_dice_y_el_boton_no_promete_importe() {
        val textos = cuentaDe(deTres.copy(total = BigDecimal("100.00"), amountLeft = BigDecimal("100.00")), totalPorCambiar = true).textos()

        assertThat(textos).containsAtLeast(TOTAL_SIN_LO_DE_LA_COLA, "Cobrar")
        assertThat(textos).doesNotContain("Cobrar $100.00")
    }

    /** N86, 23-dic: la caja cobró la cuenta que el mesero tenía abierta: no lo decía y dejaba capturar productos que el SERVIDOR rechaza. */
    @Test
    fun D4_la_cuenta_que_otro_aparato_cerro_dice_por_que_y_solo_ofrece_volver_a_mesas() {
        fun cerrada(check: OrderDetail): List<String> {
            val pantalla = cuentaDe(check)
            assertThat(pantalla.textos()).contains("Volver a Mesas")
            assertThat(pantalla.textos()).containsNoneOf("Agregar productos", "Agregar", "Todavía no hay nada en esta cuenta.")
            assertThat(pantalla.queSeTocan().filter { it.seLlama("Más acciones") }).isEmpty()
            return pantalla.textos()
        }

        assertThat(cerrada(deTres.copy(status = "COMPLETED", paymentStatus = "PAID"))).contains("Esta cuenta ya está cobrada.")
        assertThat(cerrada(OrderDetail(id = "orden-1", status = "CANCELLED"))).contains("Esta cuenta se canceló.")
        assertThat(cerrada(OrderDetail(id = "orden-1", status = "CANCELLED", mergedIntoOrderId = "orden-2"))).contains("Esta cuenta se juntó con otra.")
        val juntada = OrderDetail(id = "orden-1", status = "CANCELLED", mergedIntoOrderId = "orden-2", juntadaCon = JuntadaCon("orden-2", "A-102"))
        assertThat(cerrada(juntada)).contains("Esta cuenta ya se juntó con otra. Búscala en el plano de mesas y sigue ahí.")
        // Cerrada sin cobrarse: la ronda la reabre, así que todavía se le agrega.
        assertThat(cuentaDe(deTres.copy(status = "COMPLETED", paymentStatus = "PENDING")).textos()).contains("Agregar productos")
    }

    @Test
    fun D4_en_cobrar_la_cuenta_que_otro_aparato_ya_cobro_solo_se_ve_y_se_vuelve_a_mesas() {
        var volver = 0
        val pagada = TableCheckoutState(isLoading = false, check = deTres.copy(paymentStatus = "PAID", total = BigDecimal("100.00")), remaining = BigDecimal.ZERO)

        val cerrada = cobrar(pagada) { volver++ }
        assertThat(cerrada.textos()).containsAtLeast("Esta cuenta ya está cobrada.", "Volver a Mesas")
        assertThat(cerrada.textos()).containsNoneOf("Descuento", "Cargo", "Cómo dividir el cobro", "Propina (opcional)", "Efectivo", "Tarjeta")
        cerrada.queSeTocan().single { it.dice("Volver a Mesas") }.tocar()
        assertThat(volver).isEqualTo(1)
        // El aviso del SERVIDOR puede llegar antes que la respuesta de un cobro hecho aquí: no se adelanta al recibo.
        assertThat(cobrar(pagada.copy(isProcessingCash = true)).textos()).doesNotContain("Volver a Mesas")
    }

    /**
     * N86, 23-dic, sin internet: «12.5» de propina quedó «1.52». La lista se recorría entre una cifra y otra, el campo se pintaba con el texto
     * de antes y el cursor se quedaba atrás. Aquí la pantalla recibe lo escrito un cuadro tarde.
     */
    @Test
    fun D4_la_propina_y_el_monto_quedan_como_se_teclean_aunque_la_pantalla_se_atrase() {
        fun escribir(estado: TableCheckoutState, conLoEscrito: TableCheckoutState.(String) -> TableCheckoutState): String {
            var state by mutableStateOf(estado)
            var llega = {}
            val alEscribir: (String) -> Unit = { texto -> llega = { state = state.conLoEscrito(texto) } }
            nodos { Cobro(state, alEscribir) }
            fun elCampo() = laPantallaAhora().first { it.config.getOrNull(SemanticsProperties.EditableText) != null }.config
            "12.5".forEach { cifra ->
                elCampo()[SemanticsActions.InsertTextAtCursor].action!!(AnnotatedString(cifra.toString()))
                esperar()
                llega()
            }
            return elCampo()[SemanticsProperties.EditableText].text
        }
        val porCobrar = TableCheckoutState(isLoading = false, check = deTres.copy(total = BigDecimal("100.00")), remaining = BigDecimal("100.00"))

        assertThat(escribir(porCobrar) { copy(tipInput = it) }).isEqualTo("12.5")
        assertThat(escribir(porCobrar.copy(splitType = CheckoutSplitType.CUSTOMAMOUNT)) { copy(customAmountInput = it) }).isEqualTo("12.5")
    }

    private fun cobrar(state: TableCheckoutState, onVolverAMesas: () -> Unit = {}) = nodos { Cobro(state, onVolverAMesas = onVolverAMesas) }

    @Composable
    private fun Cobro(
        state: TableCheckoutState,
        alEscribir: (String) -> Unit = {},
        onVolverAMesas: () -> Unit = {},
        onPayCash: () -> Unit = {},
        onDescuento: () -> Unit = {},
    ) = TableCheckoutScreenContent(
        session = TableSession.Active(tableId = "m10", tableNumber = "M10", areaName = "Salón", orderId = "orden-1"),
        state = state, chargeableAmount = state.remaining, snackbarHostState = SnackbarHostState(), onNavigateBack = {}, onRetryLoad = {},
        onSelectSplitType = {}, onCustomAmountChanged = alEscribir, onEqualPartsChanged = {}, onEqualPartsPayingForChanged = {}, onToggleItem = {},
        onTipChanged = alEscribir, onPayCash = onPayCash, onPayCard = {}, onAddDiscountClick = onDescuento, onVolverAMesas = onVolverAMesas,
    )

    /** N86, 23-dic, internet lento: ya decía «Descuento quitado» y el renglón viejo todavía dejaba tocar «Quitar». */
    @Test
    fun D4_quitar_espera_mientras_la_cuenta_se_vuelve_a_leer() {
        val conRebaja = TableCheckoutState(
            isLoading = false, remaining = BigDecimal("90.00"),
            check = deTres.copy(total = BigDecimal("90.00"), orderDiscounts = listOf(OrderDiscountLine("d1", "Cliente frecuente", BigDecimal("10.00")))),
        )
        fun quitar(state: TableCheckoutState) = cobrar(state).queSeTocan().single { it.dice("Quitar") }

        assertThat(quitar(conRebaja).apagado()).isFalse()
        assertThat(quitar(conRebaja.copy(lecturasALaVista = 1)).apagado()).isTrue()
    }

    /** hz:2eb4740a:D13: $75.00 de productos; el café trae su descuento de $10.00 y [otros] son de toda la cuenta. */
    private fun conHoraFeliz(itemId: String?, vararg otros: OrderDiscountLine) = deTres.copy(
        items = listOf(cafe.copy(chargedTotal = BigDecimal("35.00")), pan.copy(chargedTotal = BigDecimal("30.00"))),
        subtotal = BigDecimal("75.00"), discountAmount = BigDecimal("10.00"), total = BigDecimal("65.00"),
        orderDiscounts = listOf(OrderDiscountLine("d1", "Hora feliz", BigDecimal("10.00"), itemId = itemId), *otros),
    )

    private fun conTarjeta(cuenta: OrderDetail) = cuenta.copy(
        tarjeta = TarjetaDeLaCuenta(
            total = cuenta.total, restante = cuenta.total,
            renglones = cuenta.orderDiscounts.map { RenglonDeLaTarjeta("DESCUENTO", it.id, it.name, -it.amount) },
        ),
    )

    @Test
    fun D13_bajo_el_producto_enviado_sale_su_descuento_y_su_importe_sigue_completo() {
        val textos = cuentaDe(conHoraFeliz(itemId = "cafe")).textos()

        assertThat(textos).containsAtLeast("1× Café", "$45.00", "Hora feliz", "−$10.00", "1× Pan").inOrder()
        assertThat(textos.count { it == "Hora feliz" }).isEqualTo(1) // bajo el Pan, nada
        // El de toda la cuenta sólo sale en el resumen; el de un SERVIDOR de antes, igual.
        assertThat(cuentaDe(conHoraFeliz(itemId = null)).textos()).doesNotContain("−$10.00")
    }

    @Test
    fun D13_el_resumen_dice_de_que_producto_es_cada_descuento_y_conserva_su_quitar() {
        fun renglon(cuenta: OrderDetail): List<String> {
            val nodos = cobrar(TableCheckoutState(isLoading = false, remaining = cuenta.total, check = cuenta))
            assertThat(nodos.queSeTocan().count { it.dice("Quitar") }).isEqualTo(cuenta.orderDiscounts.size)
            return nodos.textos().filter { "Hora feliz" in it || it.startsWith("Cliente") }
        }
        val deLaCuenta = OrderDiscountLine("d2", "Cliente frecuente", BigDecimal("5.00"))

        for (forma in listOf<(OrderDetail) -> OrderDetail>({ it }, ::conTarjeta)) {
            assertThat(renglon(forma(conHoraFeliz(itemId = "cafe", deLaCuenta)))).containsExactly("Hora feliz · Café", "Cliente frecuente").inOrder()
            assertThat(renglon(forma(conHoraFeliz(itemId = null)))).containsExactly("Hora feliz")
            assertThat(renglon(forma(conHoraFeliz(itemId = "ya-no-esta")))).containsExactly("Hora feliz")
        }
    }

    /** Con varios «Hora feliz» en la cuenta, la pregunta dice cuál se va a quitar. */
    @Test
    fun D13_la_pregunta_de_quitar_dice_de_que_producto_es() {
        fun pregunta(itemId: String?) = preguntaDeQuitar(PorQuitar("d1", esCargo = false), conHoraFeliz(itemId))?.renglon

        assertThat(pregunta("cafe")).isEqualTo("Hora feliz · Café · -$10.00")
        assertThat(pregunta(null)).isEqualTo("Hora feliz · -$10.00")
    }

    /** Codex código r2 #2 (hz:2eb4740a:D14): dos «Promo · Dulce −$10.00» iguales, y quitar uno u otro no le cobra lo mismo a cada persona. */
    @Test
    fun D14_al_quitar_el_descuento_dos_productos_iguales_se_distinguen_por_sus_extras() {
        fun dulce(extra: String, precio: String) =
            OrderDetailItem(extra, productName = "Dulce", total = BigDecimal(precio), modifiers = listOf(OrderDetailModifier(id = extra, name = extra)))
        val deDos = deTres.copy(
            items = listOf(dulce("Fresa", "13.00"), dulce("Nuez", "18.00")),
            subtotal = BigDecimal("31.00"), discountAmount = BigDecimal("20.00"), total = BigDecimal("11.00"),
            orderDiscounts = listOf("Fresa", "Nuez").map { OrderDiscountLine("promo-$it", "Promo", BigDecimal("10.00"), itemId = it) },
        )
        for (forma in listOf<(OrderDetail) -> OrderDetail>({ it }, ::conTarjeta)) {
            var cuenta by mutableStateOf(deDos)
            val quitados = mutableListOf<String>()
            val resumen = nodos {
                CheckSummaryCard(forma(cuenta), cuenta.total, onRemoveDiscount = { id ->
                    quitados += id
                    cuenta = cuenta.copy(orderDiscounts = cuenta.orderDiscounts.filter { it.id != id })
                })
            }
            assertThat(resumen.textos().filter { "Dulce" in it }).containsExactly("Promo · Dulce (Fresa)", "Promo · Dulce (Nuez)").inOrder()

            val deFresa = resumen.single { it.dice("Promo · Dulce (Fresa)") }.boundsInRoot.center.y
            resumen.queSeTocan().filter { it.dice("Quitar") }.minBy { kotlin.math.abs(it.boundsInRoot.center.y - deFresa) }.tocar()
            assertThat(laVentanaAhora().textos()).contains("Promo · Dulce (Fresa) · -$10.00")
            laVentanaAhora().queSeTocan().single { it.dice("Quitar") }.tocar()

            assertThat(quitados).containsExactly("promo-Fresa")
            assertThat(laPantallaAhora().textos().filter { "Dulce" in it }).containsExactly("Promo · Dulce (Nuez)")
        }
    }

    /** Con muchos extras, el importe va al final de la pregunta: se baja hasta él. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun D14_con_muchos_extras_la_pregunta_de_quitar_se_desliza() {
        conLetraGrande()
        val extras = (1..25).map { OrderDetailModifier(id = "e$it", name = "Cubierta de temporada sin azúcar añadida número $it") }
        val cuenta = conHoraFeliz(itemId = "cafe").let { it.copy(items = it.items.map { item -> item.copy(modifiers = extras) }) }
        nodos { CheckSummaryCard(cuenta, cuenta.total) }.queSeTocan().first { it.dice("Quitar") }.tocar()

        val sePuedeBajar = laVentanaAhora().mapNotNull { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) }.map { it.maxValue() }
        assertThat(sePuedeBajar.singleOrNull() ?: 0f).isGreaterThan(0f)
    }

    /** hz:14c40593:D17: el pie ya dice que falta subir el cobro; un cambio de la cuenta le ganaría. */
    @Test
    fun D17_con_un_cobro_por_subir_no_se_ofrece_ni_descuento_ni_cargo_ni_quitar() {
        val conRebaja = TableCheckoutState(
            isLoading = false, remaining = BigDecimal("90.00"),
            check = deTres.copy(total = BigDecimal("90.00"), orderDiscounts = listOf(OrderDiscountLine("d1", "Cliente frecuente", BigDecimal("10.00")))),
        )
        fun apagados(state: TableCheckoutState) = cobrar(state).queSeTocan()
            .filter { boton -> listOf("Descuento", "Cargo", "Quitar").any { boton.dice(it) } }.map { it.apagado() }

        assertThat(apagados(conRebaja)).containsExactly(false, false, false)
        for (cobro in listOf(MESA_COBRO_SIN_SINCRONIZAR, MESA_COBRO_POR_REVISAR, TARJETA_REGISTRANDOSE, TARJETA_SUBIENDOSE, TARJETA_SIN_REGISTRAR)) {
            assertThat(apagados(conRebaja.copy(pendienteSinSubir = cobro))).containsExactly(true, true) // sin «Quitar»
        }
    }

    @Test
    fun D4_el_nombre_de_la_cuenta_se_ve_desde_que_abre() {
        assertThat(cuentaDe(check = null, cargando = true).textos()).contains("Mesa M10 · Comida de Luis")
        // Lo que manda es la cuenta: otro aparato le pudo quitar el nombre.
        assertThat(cuentaDe(deTres).textos()).contains("Mesa M10 · Salón")
    }

    @Test
    fun D4_en_partes_iguales_el_mas_y_el_menos_se_apagan_al_llegar_al_tope() {
        fun apagados(partes: Int, cobrando: Int) = nodos {
            EqualPartsPicker(partes, cobrando, faltan = false, perPart = BigDecimal("10.00"), enabled = true, onPartsChanged = {}, onPayingForChanged = {})
        }.filter { it.apagado() }.flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

        assertThat(apagados(partes = 2, cobrando = 1)).containsExactly("Una parte menos", "Cobrar una parte menos")
        assertThat(apagados(partes = 20, cobrando = 20)).containsExactly("Una parte más", "Cobrar una parte más")
        assertThat(apagados(partes = 3, cobrando = 2)).isEmpty()
    }

    private val cafe = OrderDetailItem(id = "cafe", productName = "Café", total = BigDecimal("45.00"))
    private val pan = OrderDetailItem(id = "pan", productName = "Pan", total = BigDecimal("30.00"))
    private val te = OrderDetailItem(id = "te", productName = "Té", total = BigDecimal("25.00"))
    private val deTres = OrderDetail(id = "orden-1", items = listOf(cafe, pan, te))

    @Test
    fun D4_la_cortesia_manda_solo_lo_que_sigue_en_la_cuenta() {
        val enPantalla = mutableStateOf(deTres)
        var regalados: Set<String>? = null
        val hoja = nodos(enVentana = true) {
            CompOrderSheet(
                enPantalla.value, isComping = false, isOnline = true, onDismiss = {}, onConfirmWhole = {}, onConfirmItems = { ids, _ -> regalados = ids },
            )
        }
        hoja.queSeTocan().filter { it.dice("1× Café") || it.dice("1× Pan") || it.dice("Error de entrada") }.forEach { it.tocar() }

        enPantalla.value = deTres.copy(items = listOf(cafe, te))
        laVentanaAhora().queSeTocan().single { it.dice("Aplicar cortesía · $45.00") }.tocar()

        assertThat(regalados).containsExactly("cafe")
    }

    /** hz:nube0000:na12cf2a: lo «Por sincronizar» se ve en la cuenta y también se regala: la hoja lo cuenta. */
    @Test
    fun la_cortesia_de_toda_la_cuenta_cuenta_tambien_lo_que_esta_por_sincronizar() {
        val deUno = OrderDetail(id = "orden-1", items = listOf(OrderDetailItem(id = "cafe", productName = "Café", total = BigDecimal("45.00"))))
        val conInternet = mutableStateOf(false)
        val hoja = nodos(enVentana = true) {
            CompOrderSheet(
                deUno, isComping = false, isOnline = conInternet.value, onDismiss = {}, onConfirmWhole = {}, onConfirmItems = { _, _ -> },
                porLlegar = listOf(PendingRoundCart.Line(productId = "te", name = "Té", unitPrice = BigDecimal("25.00"), quantity = 2)),
            )
        }
        assertThat(hoja.textos()).contains("Todo lo de esta cuenta (3 productos) queda en $0.00.")

        // Con internet la cortesía sale sin esperar a la cola: lo que no ha subido no se promete.
        conInternet.value = true
        assertThat(laVentanaAhora().textos()).contains("Todo lo de esta cuenta (1 producto) queda en $0.00.")
    }

    /** hz:2eb4740a:D13: se regala lo que el cliente iba a pagar, no el precio de lista. */
    @Test
    fun D13_la_cortesia_dice_lo_que_se_cobraba_por_cada_producto() {
        val hoja = nodos(enVentana = true) {
            CompOrderSheet(
                conHoraFeliz(itemId = "cafe"), isComping = false, isOnline = true, onDismiss = {}, onConfirmWhole = {}, onConfirmItems = { _, _ -> },
            )
        }
        assertThat(hoja.textos()).containsAtLeast("$35.00", "$30.00")
        assertThat(hoja.textos()).doesNotContain("$45.00")
        hoja.queSeTocan().filter { it.dice("1× Café") || it.dice("1× Pan") || it.dice("Error de entrada") }.forEach { it.tocar() }

        assertThat(laVentanaAhora().textos()).contains("Aplicar cortesía · $65.00")
    }

    /** Codex código r1 #2: un descuento de toda la cuenta se reparte otra vez al regalar un producto: el botón no promete un importe que cambia. */
    @Test
    fun D13_con_un_descuento_o_servicio_de_toda_la_cuenta_la_cortesia_no_promete_importe() {
        for (cuenta in listOf(conHoraFeliz(itemId = null), conHoraFeliz(itemId = "cafe").copy(serviceChargeAmount = BigDecimal("6.50")))) {
            val hoja = nodos(enVentana = true) {
                CompOrderSheet(cuenta, isComping = false, isOnline = true, onDismiss = {}, onConfirmWhole = {}, onConfirmItems = { _, _ -> })
            }
            hoja.queSeTocan().filter { it.dice("1× Café") || it.dice("Error de entrada") }.forEach { it.tocar() }

            assertThat(laVentanaAhora().textos()).contains("Aplicar cortesía")
            assertThat(laVentanaAhora().textos().filter { it.startsWith("Aplicar cortesía ·") }).isEmpty()
        }
    }

    /** Con muchos productos los motivos quedan abajo de la lista, fuera de la vista: «Elige el motivo» lleva ahí en vez de salir en gris. */
    @Test
    fun D4_elige_el_motivo_lleva_a_los_motivos_que_quedaron_abajo() {
        val deDoce = OrderDetail(id = "orden-1", items = (1..12).map { OrderDetailItem(id = "i$it", productName = "Té $it", total = BigDecimal("25.00")) })
        nodos(enVentana = true) { CompOrderSheet(deDoce, isComping = false, isOnline = true, onDismiss = {}, onConfirmWhole = {}, onConfirmItems = { _, _ -> }) }
        fun boton(texto: String) = laVentanaAhora().queSeTocan().single { it.dice(texto) }
        boton("1× Té 1").tocar()
        assertThat(laVentanaAhora().textos()).doesNotContain("Error de entrada")

        boton("Elige el motivo").tocar()
        esperar(2)

        boton("Error de entrada")
        assertThat(boton("Elige el motivo").apagado()).isTrue()
    }

    /** El motivo es opcional, y se guarda el mismo texto que manda el POS aunque aquí se lea «producto». */
    @Test
    fun D4_cancelar_la_cuenta_manda_el_motivo_que_se_toco_o_ninguno() {
        val motivos = mutableListOf<String?>()
        nodos(enVentana = true) { CancelOrderSheet(isCancelling = false, onDismiss = {}, onConfirm = { motivos += it }) }
        fun toca(texto: String) = laVentanaAhora().queSeTocan().single { it.dice(texto) }.tocar()

        toca("Sí, cancelar cuenta")
        toca("El producto ya no está disponible")
        toca("Sí, cancelar cuenta")
        toca("El producto ya no está disponible") // tocado otra vez, se quita
        toca("Sí, cancelar cuenta")
        toca("Otro")
        toca("Sí, cancelar cuenta")
        laVentanaAhora().firstNotNullOf { it.config.getOrNull(SemanticsActions.SetText)?.action }(AnnotatedString(" Se fueron "))
        toca("Sí, cancelar cuenta")

        assertThat(motivos).containsExactly(null, "El artículo ya no está disponible", null, null, "Se fueron").inOrder()
    }

    @Test
    fun D4_la_hoja_del_cambio_marca_el_billete_y_cobra_con_lo_que_dieron() {
        var recibido: BigDecimal? = null
        nodos(enVentana = true) { CalcularElCambioSheet(BigDecimal("149.00"), BigDecimal("12.50"), onDismiss = {}, onCobrar = { recibido = it }) }
        fun boton(texto: String) = laVentanaAhora().queSeTocan().single { it.dice(texto) }
        assertThat(boton("Cobrar $161.50").apagado()).isTrue()

        boton("$200").tocar()

        assertThat(laVentanaAhora().queSeTocan().filter { it.elegido() }.textos()).containsExactly("$200")
        assertThat(laVentanaAhora().textos()).contains("Cambio $38.50")
        boton("Cobrar $161.50").tocar()
        assertThat(recibido).isEqualToIgnoringScale(BigDecimal("200"))
    }

    /** Auditoría r1 #4: con «atrás», Material escondía la hoja que estaba guardando y su ventana transparente seguía tapando la pantalla. */
    @Test
    fun D4_con_atras_la_hoja_no_se_esconde_mientras_guarda() {
        val guardando = mutableStateOf(true)
        var cerradas = 0
        nodos(enVentana = true) { HojaDeMesas(titulo = "Separar cuenta", onDismiss = { cerradas++ }, ocupada = guardando.value) { Text("Café") } }
        fun atras() {
            ShadowDialog.getLatestDialog().onBackPressed()
            esperar(2)
        }

        atras()
        assertThat(cerradas).isEqualTo(0)

        guardando.value = false
        esperar()
        atras()
        assertThat(cerradas).isEqualTo(1)
    }

    private fun yaTeniaRato() {
        laPantallaQueda(alFrente = true)
        esperar()
    }

    /** Se toca una pantalla y sale otra. Devuelve el centro de [boton] en la que salió: ahí mismo cayó el primer toque. */
    private fun alTocarSale(boton: String, enVentana: Boolean = false, pantalla: @Composable () -> Unit): Offset {
        val lugar = nodos(enVentana) { pantalla() }.queSeTocan().single { it.dice(boton) }.boundsInRoot.center
        val salio = mutableStateOf(false)
        nodos { if (salio.value) pantalla() else Box(Modifier.fillMaxSize().sinDobleToque().clickable { salio.value = true }) }
        yaTeniaRato()
        tocarConElDedo(lugar)
        assertThat(salio.value).isTrue()
        return lugar
    }

    private val debe90 = TableCheckoutState(isLoading = false, check = OrderDetail(id = "orden-1", total = BigDecimal("90.00")), remaining = BigDecimal("90.00"))

    /** N86, 23-dic: con dos toques en «Cobrar $159.00» de la mesa, el segundo caía en «Efectivo» y la cobraba entera. */
    @Test
    fun D4_el_segundo_toque_no_cobra_en_la_pantalla_que_acaba_de_salir() {
        var cobros = 0
        var descuentos = 0
        val descuento = nodos { Cobro(debe90) }.queSeTocan().single { it.dice("Descuento") }.boundsInRoot.center
        val efectivo = alTocarSale("Efectivo") { Cobro(debe90, onPayCash = { cobros++ }, onDescuento = { descuentos++ }) }

        tocarConElDedo(efectivo)
        tocarConElDedo(efectivo)
        assertThat(cobros).isEqualTo(0)
        // En otro lugar entra desde ya, también dos veces seguidas; y ahí mismo, en cuanto pasa medio segundo.
        tocarConElDedo(descuento)
        tocarConElDedo(descuento)
        assertThat(descuentos).isEqualTo(2)
        esperar()
        tocarConElDedo(efectivo)
        assertThat(cobros).isEqualTo(1)
    }

    /** Auditoría r6 #1: con internet lento decía «Cargando cuenta…»; el toque impaciente caía en «Efectivo» en cuanto llegaba la cuenta. */
    @Test
    fun D4_el_toque_impaciente_no_cobra_en_cuanto_llega_la_cuenta() {
        var cobros = 0
        val efectivo = nodos { Cobro(debe90) }.queSeTocan().single { it.dice("Efectivo") }.boundsInRoot.center
        val pantalla = mutableStateOf(TableCheckoutState(isLoading = true))
        nodos { Cobro(pantalla.value, onPayCash = { cobros++ }) }
        yaTeniaRato()
        tocarConElDedo(efectivo)
        esperar(3)
        pantalla.value = debe90
        tocarConElDedo(efectivo)
        assertThat(cobros).isEqualTo(0)

        esperar()
        tocarConElDedo(efectivo)
        assertThat(cobros).isEqualTo(1)
    }

    /** N86, 23-dic: picando sin parar (uno cada medio segundo), el toque que caía pasado el medio segundo cobraba. Con una pausa, cobra (founder: «B»). */
    @Test
    fun D4_picar_sin_parar_no_cobra_aunque_pase_el_medio_segundo() {
        var cobros = 0
        val efectivo = nodos { Cobro(debe90) }.queSeTocan().single { it.dice("Efectivo") }.boundsInRoot.center
        val pantalla = mutableStateOf(TableCheckoutState(isLoading = true))
        nodos { Cobro(pantalla.value, onPayCash = { cobros++ }) }
        yaTeniaRato()
        repeat(16) { i ->
            if (i == 6) pantalla.value = debe90
            tocarConElDedo(efectivo)
            esperarMs(400)
        }
        assertThat(cobros).isEqualTo(0)

        esperar()
        tocarConElDedo(efectivo)
        assertThat(cobros).isEqualTo(1)
    }

    /** Lo que la pantalla no sabe que cambió (falta en su clave) lo sabe el botón: salió, se movió o se prendió debajo del dedo. */
    @Test
    fun D4_el_boton_que_sale_se_mueve_o_se_prende_no_toma_los_toques_que_ya_venian() {
        listOf("sale", "se mueve", "se prende").forEach { caso ->
            var cobros = 0
            val listo = mutableStateOf(false)
            val vista = nodos {
                Box(Modifier.sinDobleToque().fillMaxSize()) {
                    Box(Modifier.size(200.dp).clickable {})
                    val prendido = listo.value || caso != "se prende"
                    if (listo.value || caso != "sale") Box(
                        Modifier.offset(y = if (caso == "se mueve" && !listo.value) 300.dp else 0.dp).size(200.dp)
                            .sinToquesDeAntes(prendido).clickable(enabled = prendido) { cobros++ },
                    )
                }
            }
            val dedo = vista.queSeTocan().first().boundsInRoot.center
            yaTeniaRato()
            tocarConElDedo(dedo)
            esperarMs(300)
            listo.value = true
            repeat(5) {
                tocarConElDedo(dedo)
                esperarMs(400)
            }
            assertWithMessage(caso).that(cobros).isEqualTo(0)

            esperar()
            tocarConElDedo(dedo)
            assertWithMessage(caso).that(cobros).isEqualTo(1)
        }
    }

    /** Quien llega a un botón que ya estaba ahí no espera nada: el primer toque entra, y dos seguidos los resuelve quien cobra. */
    @Test
    fun D4_el_primer_toque_en_un_boton_que_ya_estaba_entra() {
        var cobros = 0
        val efectivo = nodos { Cobro(debe90, onPayCash = { cobros++ }) }.queSeTocan().single { it.dice("Efectivo") }.boundsInRoot.center
        yaTeniaRato()
        tocarConElDedo(efectivo)
        assertThat(cobros).isEqualTo(1)
    }

    /** Los que cobran, mandan la ronda o cancelan, separan (hz:14c40593:D5), regresan o juntan la cuenta. Uno nuevo que haga eso va aquí, con su seguro. */
    @Test
    fun D4_los_nueve_botones_delicados_llevan_su_seguro() {
        val carpeta = File("src/main/java/com/jaac/avoqado_tpv/features/tables/presentation")
        val conSeguro = carpeta.listFiles()!!.filter { it.name != "SinDobleToque.kt" }
            .associate { it.name to it.readText().split(".sinToquesDeAntes(").size - 1 }.filterValues { it > 0 }
        assertThat(conSeguro).containsExactly(
            "CalcularElCambio.kt", 1, "CancelOrderSheet.kt", 1, "TableMenuScreen.kt", 1, "TableOrderScreen.kt", 1, "TableCheckoutScreen.kt", 4,
            "SplitOrderSheet.kt", 1,
        )
    }

    /** N86, 23-dic: dos toques en «Propina» y el segundo caía en el «4» del teclado: $4 que nadie escribió. */
    @Test
    fun D4_el_segundo_toque_en_propina_no_escribe_una_cifra() {
        var propina = ""
        val campo = nodos { Cobro(debe90, alEscribir = { propina = it }) }.single { it.config.getOrNull(SemanticsActions.SetText) != null }
        yaTeniaRato()
        tocarConElDedo(campo.boundsInRoot.center)
        fun escribe(texto: String) = campo.config[SemanticsActions.SetText].action!!(AnnotatedString(texto))
        escribe("4")
        assertThat(propina).isEmpty()

        // Auditoría r9 #2: el campo se quedaba creyendo que ya había avisado ese «4», y al teclearlo otra vez no pasaba nada.
        esperar()
        escribe("4")
        assertThat(propina).isEqualTo("4")
    }

    /** Auditoría r9 #2: con el teclado ya abierto no hay teclado que salga debajo del dedo: quien pasa a la casilla y teclea de inmediato no pierde la cifra. */
    @Test
    fun D4_con_el_teclado_abierto_la_primera_cifra_entra_aunque_se_teclee_de_inmediato() {
        var propina = ""
        val campo = nodos { Cobro(debe90, alEscribir = { propina = it }) }.single { it.config.getOrNull(SemanticsActions.SetText) != null }
        yaTeniaRato()
        elTecladoMide(300)
        tocarConElDedo(campo.boundsInRoot.center)
        campo.config[SemanticsActions.SetText].action!!(AnnotatedString("4"))
        assertThat(propina).isEqualTo("4")
    }

    /** Auditoría r9 #4: con el pulgar que sostiene la terminal apoyado en la orilla, los toques de la otra mano contaban como uno solo y el botón no respondía. */
    @Test
    fun D4_con_otro_dedo_apoyado_el_boton_responde_tras_la_pausa() {
        var cobros = 0
        val listo = mutableStateOf(false)
        val vista = nodos {
            Box(Modifier.sinDobleToque().fillMaxSize()) {
                Box(Modifier.size(200.dp).clickable {})
                if (listo.value) Box(Modifier.size(200.dp).sinToquesDeAntes(true).clickable { cobros++ })
            }
        }
        val dedo = vista.queSeTocan().first().boundsInRoot.center
        yaTeniaRato()
        val laOrilla = vista.first().boundsInRoot.let { Offset(it.right - 20f, it.bottom - 20f) }
        conElPulgarApoyado(laOrilla) { toca ->
            toca(dedo)
            esperarMs(300)
            listo.value = true
            esperarMs(50)
            toca(dedo)
            assertThat(cobros).isEqualTo(0)
            esperar()
            toca(dedo)
            assertThat(cobros).isEqualTo(1)
        }
    }

    /** Auditoría r10 #3: el pulgar ya estaba apoyado en «Cargando cuenta…» y al llegar la cuenta «Efectivo» no respondía hasta levantarlo. */
    @Test
    fun D4_con_el_pulgar_apoyado_desde_antes_de_que_llegue_la_cuenta_Efectivo_responde() {
        var cobros = 0
        val vista = nodos { Cobro(debe90) }
        val efectivo = vista.queSeTocan().single { it.dice("Efectivo") }.boundsInRoot.center
        val laOrilla = vista.first().boundsInRoot.let { Offset(it.right - 4f, it.center.y) }
        val pantalla = mutableStateOf(TableCheckoutState(isLoading = true))
        nodos { Cobro(pantalla.value, onPayCash = { cobros++ }) }
        yaTeniaRato()
        conElPulgarApoyado(laOrilla) { toca ->
            esperar()
            pantalla.value = debe90
            esperar()
            toca(efectivo)
            assertThat(cobros).isEqualTo(1)
        }
    }

    /** Auditoría r10 #5: picando sin parar donde salió «Efectivo», un roce de la otra mano hacía que el siguiente toque contara como nuevo y cobraba. */
    @Test
    fun D4_un_roce_de_la_otra_mano_no_vuelve_nuevo_al_toque_impaciente() {
        var cobros = 0
        val listo = mutableStateOf(false)
        val vista = nodos {
            Box(Modifier.sinDobleToque().fillMaxSize()) {
                Box(Modifier.size(200.dp).clickable {})
                if (listo.value) Box(Modifier.size(200.dp).sinToquesDeAntes(true).clickable { cobros++ })
            }
        }
        val dedo = vista.queSeTocan().first().boundsInRoot.center
        val laOrilla = vista.first().boundsInRoot.let { Offset(it.right - 20f, it.bottom - 20f) }
        yaTeniaRato()
        tocarConElDedo(dedo)
        esperarMs(150)
        listo.value = true
        repeat(4) {
            esperarMs(150)
            conElPulgarApoyado(dedo) { roza -> roza(laOrilla) }
        }
        assertThat(cobros).isEqualTo(0)

        esperar()
        tocarConElDedo(dedo)
        assertThat(cobros).isEqualTo(1)
    }

    /** Auditoría r7 #1: el medio segundo se empezaba a contar después de pintar, y el toque que caía en ese mismo cuadro todavía cobraba. */
    @Test
    fun D4_el_toque_que_cae_justo_cuando_llega_la_cuenta_tampoco_cobra() {
        var cobros = 0
        val efectivo = nodos { Cobro(debe90) }.queSeTocan().single { it.dice("Efectivo") }.boundsInRoot.center
        val pantalla = mutableStateOf(TableCheckoutState(isLoading = true))
        nodos { Cobro(pantalla.value, onPayCash = { cobros++ }) }
        yaTeniaRato()
        tocarConElDedo(efectivo)
        esperar(3)
        pantalla.value = debe90
        justoCuandoDiga("\$90.00") // «Efectivo» ya lo decía, apagado, mientras cargaba
        tocarConElDedo(efectivo, yaMismo = true)
        assertThat(cobros).isEqualTo(0)
    }

    /** Auditoría r8 #1: el botón cobra al SOLTAR. El dedo ya estaba en el botón apagado, terminaba el cobro anterior y al levantarlo cobraba otra parte. */
    @Test
    fun D4_el_dedo_que_ya_estaba_abajo_cuando_termina_el_cobro_no_cobra_otra_parte() {
        var cobros = 0
        val pantalla = mutableStateOf(debe90.copy(isProcessingCash = true))
        val efectivo = nodos { Cobro(debe90) }.queSeTocan().single { it.dice("Efectivo") }.boundsInRoot.center
        nodos { Cobro(pantalla.value, onPayCash = { cobros++ }) }
        yaTeniaRato()
        pantalla.value = debe90
        tocarConElDedo(efectivo, yaMismo = true)
        assertThat(cobros).isEqualTo(0)

        esperar()
        tocarConElDedo(efectivo)
        assertThat(cobros).isEqualTo(1)
    }

    /** Auditoría r8 #2: dos toques en «Propina»; el teclado salía entre los dos y subía «Efectivo» hasta debajo del dedo. */
    @Test
    fun D4_el_boton_que_el_teclado_sube_debajo_del_dedo_no_toma_el_segundo_toque() {
        var propina = 0
        var efectivo = 0
        val vista = nodos {
            Column(Modifier.sinDobleToque().fillMaxSize().imePadding()) {
                Box(Modifier.weight(1f).fillMaxWidth().clickable { propina++ })
                Box(Modifier.height(100.dp).fillMaxWidth().clickable { efectivo++ })
            }
        }
        val dondeQueda = vista.queSeTocan().last().boundsInRoot.center.let { it.copy(y = it.y - 500) }
        yaTeniaRato()
        tocarConElDedo(dondeQueda)
        assertThat(propina).isEqualTo(1)
        elTecladoMide(500)
        tocarConElDedo(dondeQueda)
        assertThat(efectivo).isEqualTo(0)

        esperar()
        tocarConElDedo(dondeQueda)
        assertThat(efectivo).isEqualTo(1)
    }

    /** Auditoría r7 #4: en $0.00 no hay «Efectivo» y el toque impaciente cerraba la cuenta en cuanto llegaba. */
    @Test
    fun D4_el_toque_impaciente_no_cierra_la_cuenta_regalada_en_cuanto_llega() {
        val regalada = TableCheckoutState(
            isLoading = false, remaining = BigDecimal.ZERO,
            check = OrderDetail(id = "orden-1", total = BigDecimal.ZERO, items = deTres.items),
        )
        assertThat(regalada.cierraEnCero).isTrue()
        var cierres = 0
        val cerrar = nodos { Cobro(regalada) }.queSeTocan().single { it.dice("Cerrar cuenta (\$0.00)") }.boundsInRoot.center
        val pantalla = mutableStateOf(TableCheckoutState(isLoading = true))
        nodos { Cobro(pantalla.value, onPayCash = { cierres++ }) }
        yaTeniaRato()
        tocarConElDedo(cerrar)
        esperar(3)
        pantalla.value = regalada
        tocarConElDedo(cerrar)
        assertThat(cierres).isEqualTo(0)

        esperar()
        tocarConElDedo(cerrar)
        assertThat(cierres).isEqualTo(1)
    }

    /** Auditoría r7 #2: dos toques en la lupa del teclado; el primero lo guardaba y el segundo caía en «Enviar ronda», que estaba debajo. */
    @Test
    fun D4_lo_que_el_teclado_acaba_de_destapar_no_toma_el_toque_que_iba_al_teclado() {
        var arriba = 0
        var abajo = 0
        val (enLaLista, enElPie) = nodos {
            Column(Modifier.sinDobleToque().fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth().clickable { arriba++ })
                Box(Modifier.weight(1f).fillMaxWidth().clickable { abajo++ })
            }
        }.queSeTocan().map { it.boundsInRoot.center }
        yaTeniaRato()
        elTecladoMide(500)
        esperar()
        // Auditoría r8 #3: el teclado ya no toma toques y Android todavía no lo avisa.
        tocarConElDedo(enElPie)
        assertThat(abajo).isEqualTo(0)
        elTecladoMide(0)
        tocarConElDedo(enElPie)
        assertThat(abajo).isEqualTo(0)
        tocarConElDedo(enLaLista) // lo que ya se veía sí toma el toque
        assertThat(arriba).isEqualTo(1)

        esperar()
        tocarConElDedo(enElPie)
        assertThat(abajo).isEqualTo(1)
    }

    /** Auditoría r7 #3: dos «atrás» del aparato seguidos en «Cobrar» dejaban la cuenta en blanco o salían hasta el inicio. */
    @Test
    fun D4_mientras_la_pantalla_va_entrando_el_boton_fisico_no_regresa_otra() {
        val pantalla = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
        pantalla.lifecycle.currentState = Lifecycle.State.STARTED
        var salidas = 0
        nodos { CompositionLocalProvider(LocalLifecycleOwner provides pantalla) { AtrasDelAparato { salidas++ } } }
        atrasDelAparato()
        assertThat(salidas).isEqualTo(0)

        pantalla.lifecycle.currentState = Lifecycle.State.RESUMED
        atrasDelAparato()
        assertThat(salidas).isEqualTo(1)
        listOf("TablesScreen.kt" to "AtrasDelAparato(onNavigateBack)", "TableOrderScreen.kt" to "AtrasDelAparato(intentarSalir)").forEach { (archivo, uso) ->
            assertThat(File("src/main/java/com/jaac/avoqado_tpv/features/tables/presentation/$archivo").readText()).contains(uso)
        }
    }

    /** Auditoría r6 #3: el de abajo sube a su lugar, y un doble toque en «Quitar» se llevaba los dos sin preguntar. */
    @Test
    fun D4_un_doble_toque_en_Quitar_quita_un_solo_producto() {
        val porEnviar = mutableStateOf(listOf("Café", "Pan", "Té").map { PendingRoundCart.Line(productId = it, name = it, unitPrice = BigDecimal.TEN, quantity = 1) })
        val cuenta = nodos {
            TableOrderScreenContent(
                session = TableSession.Active(tableId = "m10", tableNumber = "M10", areaName = "Salón", orderId = "orden-1"),
                check = debe90.check, isLoadingCheck = false, checkLoadFailed = false, isSending = false, sendTakingLong = false,
                pendingLines = porEnviar.value, queuedLines = emptyList(), porActualizar = false, totalPorCambiar = false,
                readOnly = false, readOnlyForPayment = false, lockOwnerName = null, snackbarHostState = SnackbarHostState(),
                onNavigateBack = {}, onAddProducts = {}, onSendRound = {}, onRetryLoad = {}, onNavigateToCheckout = {},
                onCantidad = { id, cantidad -> if (cantidad == 0) porEnviar.value = porEnviar.value.filter { it.lineId != id } },
            )
        }
        val quitar = cuenta.queSeTocan().first { it.dice("Quitar") }.boundsInRoot.center
        yaTeniaRato()
        tocarConElDedo(quitar)
        tocarConElDedo(quitar)
        assertThat(porEnviar.value.map { it.name }).containsExactly("Pan", "Té").inOrder()

        esperar()
        tocarConElDedo(quitar)
        assertThat(porEnviar.value.map { it.name }).containsExactly("Té")
    }

    /** hz:2eb4740a:D13: «Quitar» se vuelve «Volver a poner» debajo del dedo; un doble toque lo dejaba como estaba. */
    @Test
    fun D13_un_doble_toque_en_quitar_el_descuento_no_lo_vuelve_a_poner() {
        val regla = AutomaticoDelRenglon("r1", "Hora feliz", 20.0, "firma-1", "2026-12-29T18:59:00Z")
        val porEnviar = mutableStateOf(listOf("Café", "Pan").map { PendingRoundCart.Line(productId = it, name = it, unitPrice = BigDecimal("50.00"), automatico = regla) })
        val cuenta = nodos {
            TableOrderScreenContent(
                session = TableSession.Active(tableId = "m10", tableNumber = "M10", areaName = "Salón", orderId = "orden-1"),
                check = debe90.check, isLoadingCheck = false, checkLoadFailed = false, isSending = false, sendTakingLong = false,
                pendingLines = porEnviar.value, queuedLines = emptyList(),
                readOnly = false, readOnlyForPayment = false, lockOwnerName = null, snackbarHostState = SnackbarHostState(),
                onNavigateBack = {}, onAddProducts = {}, onSendRound = {}, onRetryLoad = {}, onNavigateToCheckout = {},
                onQuitarAutomatico = { id, quitar -> porEnviar.value = porEnviar.value.map { if (it.lineId == id) it.copy(automaticoQuitado = quitar) else it } },
            )
        }
        val quitar = cuenta.queSeTocan().single { it.seLlama("Quitar Hora feliz de Café") }.boundsInRoot.center
        yaTeniaRato()
        tocarConElDedo(quitar)
        tocarConElDedo(quitar)
        assertThat(porEnviar.value.map { it.automaticoQuitado }).containsExactly(true, false).inOrder()

        esperar()
        tocarConElDedo(quitar)
        assertThat(porEnviar.value.map { it.automaticoQuitado }).containsExactly(false, false)
    }

    /** N86, 23-dic: dos toques en «Listo» del recibo cobraban en efectivo la parte que faltaba. */
    @Test
    fun D4_al_cerrarse_el_recibo_el_segundo_toque_no_cobra_lo_que_falta() {
        var cobros = 0
        val efectivo = nodos { Cobro(debe90, onPayCash = { cobros++ }) }.queSeTocan().single { it.dice("Efectivo") }.boundsInRoot.center
        yaTeniaRato()
        tocarConElDedo(efectivo)
        assertThat(cobros).isEqualTo(1) // sale el recibo…

        laPantallaQueda(alFrente = false)
        esperar(3)
        tocarConElDedo(efectivo) // …y se cierra justo antes del segundo toque
        assertThat(cobros).isEqualTo(1)

        esperar()
        tocarConElDedo(efectivo)
        assertThat(cobros).isEqualTo(2)

        // El que cae pasado el medio segundo, sin pausa desde «Listo», tampoco (founder: «B»). El primero va junto al botón: en el botón, su animación
        // se come 0.3 s de este reloj y ya sería una pausa.
        esperar()
        tocarConElDedo(efectivo + Offset(0f, 76f))
        laPantallaQueda(alFrente = false)
        laPantallaQueda(alFrente = true)
        esperarMs(450)
        tocarConElDedo(efectivo)
        assertThat(cobros).isEqualTo(2)

        esperar()
        tocarConElDedo(efectivo)
        assertThat(cobros).isEqualTo(3)
    }

    @Test
    fun D4_el_segundo_toque_tampoco_entra_en_el_plano_en_la_cuenta_ni_en_el_recibo() {
        var mesas = 0
        val m1 = alTocarSale("M1") {
            TablesScreenContent(
                uiState = TablesUiState(isLoading = false, tables = listOf(sinLugar.copy(number = "M1"))), avisaDelPlano = false, viewMode = TableViewMode.LIST,
                onNavigateBack = {}, onViewModeChange = {}, onAreaFilterChange = {}, onRetry = {}, onTableClick = { mesas++ },
            )
        }
        tocarConElDedo(m1)
        assertThat(mesas).isEqualTo(0)
        esperar()
        tocarConElDedo(m1)
        assertThat(mesas).isEqualTo(1)

        var cobrar = 0
        val botonCobrar = alTocarSale("Cobrar $90.00") {
            TableOrderScreenContent(
                session = TableSession.Active(tableId = "m10", tableNumber = "M10", areaName = "Salón", orderId = "orden-1"),
                check = debe90.check, isLoadingCheck = false, checkLoadFailed = false, isSending = false, sendTakingLong = false,
                pendingLines = emptyList(), queuedLines = emptyList(), porActualizar = false, totalPorCambiar = false,
                readOnly = false, readOnlyForPayment = false, lockOwnerName = null, snackbarHostState = SnackbarHostState(),
                onNavigateBack = {}, onAddProducts = {}, onSendRound = {}, onRetryLoad = {}, onNavigateToCheckout = { cobrar++ },
            )
        }
        tocarConElDedo(botonCobrar)
        assertThat(cobrar).isEqualTo(0)
        esperar()
        tocarConElDedo(botonCobrar)
        assertThat(cobrar).isEqualTo(1)

        // Con internet lento, el toque impaciente en «Efectivo» cerraba el recibo sin que nadie lo leyera.
        var cerrado = 0
        val listo = alTocarSale("Listo", enVentana = true) {
            ReciboDelEfectivo(cobro, falta = BigDecimal.ZERO, papel = EstadoDelPapel(), onImprimir = {}, onListo = { cerrado++ })
        }
        tocarConElDedo(listo, enVentana = true)
        assertThat(cerrado).isEqualTo(0)
        esperar()
        tocarConElDedo(listo, enVentana = true)
        assertThat(cerrado).isEqualTo(1)
    }

    /** N86, 23-dic: dos toques en una mesa ocupada abrían su ventana y la cerraban. */
    @Test
    fun D4_el_segundo_toque_no_cierra_la_hoja_que_acaba_de_abrirse() {
        var cerradas = 0
        val abierta = mutableStateOf(false)
        nodos {
            Box(Modifier.fillMaxSize().sinDobleToque().clickable { abierta.value = true })
            if (abierta.value) HojaDeMesas(titulo = "Mesa M4", onDismiss = { cerradas++ }) { Text("Total") }
        }
        yaTeniaRato()
        val arriba = Offset(360f, 200f)
        tocarConElDedo(arriba)
        tocarConElDedo(arriba, enVentana = true)
        esperar(2)
        assertThat(cerradas).isEqualTo(0)

        tocarConElDedo(arriba, enVentana = true)
        esperar(2)
        assertThat(cerradas).isEqualTo(1)
    }

    /** Auditoría r6 #5: con las animaciones apagadas quedaba escondida, tapando la pantalla. */
    @Test
    fun D4_la_X_cierra_la_hoja_aunque_acabe_de_salir() {
        var cerradas = 0
        val abierta = mutableStateOf(false)
        nodos { if (abierta.value) HojaDeMesas(titulo = "Mesa M4", onDismiss = { cerradas++ }) { Text("Total") } }
        abierta.value = true
        laPantallaQueda(alFrente = false) // 50 ms
        laVentanaAhora(espera = false).queSeTocan().single { it.seLlama("Cerrar") }.tocar()
        esperar(2)
        assertThat(cerradas).isEqualTo(1)
    }

    /** Auditoría r6 #2: lo que se toca en una ventana sin la pieza no cuenta como «el toque anterior», y la de abajo dejaba pasar el segundo. */
    @Test
    fun D4_toda_ventana_de_Mesas_lleva_sinDobleToque() {
        val carpeta = File("src/main/java/com/jaac/avoqado_tpv/features/tables/presentation")
        val sinLaPieza = carpeta.listFiles { f -> f.extension == "kt" }!!.flatMap { archivo ->
            Regex("""(?m)^\s*(AlertDialog|DropdownMenu|Dialog|Popup)\(""").findAll(archivo.readText())
                .filterNot { "sinDobleToque(" in archivo.readText().substring(it.range.first).take(260) }
                .map { "${archivo.name}: ${it.value.trim()}" }
        }
        assertThat(sinLaPieza).isEmpty()
    }

    private val cobro = CashReceiptSummary(
        amount = BigDecimal("90.00"), tipAmount = BigDecimal.ZERO, totalAmount = BigDecimal("90.00"), orderNumber = null, receiptUrl = null,
        autofacturaAvailable = false, queued = false, isSettlingPayment = true,
    )

    @Test
    fun D4_con_Opciones_de_ticket_apagado_el_recibo_sale_sin_QR_ni_Imprimir() {
        val recibo = nodos(enVentana = true) {
            ReciboDelEfectivo(
                cobro.copy(receiptUrl = "https://example.com/r/demo"), falta = BigDecimal.ZERO,
                papel = EstadoDelPapel(conTicket = false, hayImpresora = true), onImprimir = {}, onListo = {},
            )
        }.textos()

        assertThat(recibo).containsAtLeast("Cobro registrado", "$90.00", "Listo")
        assertThat(recibo).containsNoneOf("Imprimir ticket", QrDelRecibo.leyenda(false).trim())
    }

    @Test
    fun D4_mientras_sale_el_ticket_el_boton_lo_dice_y_Listo_sigue_a_la_mano() {
        val recibo = nodos(enVentana = true) {
            ReciboDelEfectivo(cobro, falta = BigDecimal.ZERO, papel = EstadoDelPapel(hayImpresora = true, imprimiendo = true), onImprimir = {}, onListo = {})
        }

        assertThat(recibo.queSeTocan().single { it.dice("Imprimiendo…") }.apagado()).isTrue()
        assertThat(recibo.queSeTocan().single { it.dice("Listo") }.apagado()).isFalse()
    }
}
