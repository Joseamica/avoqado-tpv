package com.jaac.avoqado_tpv.features.tables.presentation

import com.jaac.avoqado_tpv.features.checkout.sinAutomaticos
import com.jaac.avoqado_tpv.soltarMain
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticoDelRenglon
import com.jaac.avoqado_tpv.core.domain.automaticos.PonAutomaticos
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.features.checkout.diezPesosOVeintePorCiento
import com.jaac.avoqado_tpv.features.checkout.preciosQueNoCabenEnUnInt
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuCategory
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuProduct
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.math.BigDecimal

/** `TableMenuScreen` (Plan C, Task 7) — catálogo + alta al [PendingRoundCart]. */
@OptIn(ExperimentalCoroutinesApi::class)
class TableMenuViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val repository = mockk<TablesRepository>()
    private val deviceInfoManager = mockk<DeviceInfoManager>()
    private lateinit var tableSession: TableSession
    private lateinit var pendingCart: PendingRoundCart

    private val venueId = "venue-1"

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        clearMocks(repository, deviceInfoManager)
        tableSession = TableSession()
        pendingCart = PendingRoundCart()
        every { deviceInfoManager.getVenueId() } returns venueId
    }

    @After
    fun tearDown() {
        soltarMain()
    }

    private fun createViewModel(ponAutomaticos: PonAutomaticos = this.ponAutomaticos): TableMenuViewModel = TableMenuViewModel(
        repository = repository,
        tableSession = tableSession,
        pendingCart = pendingCart,
        deviceInfoManager = deviceInfoManager,
        catalogoGuardado = catalogoGuardado,
        conexion = conexion,
        ponAutomaticos = ponAutomaticos,
    )

    private val ponAutomaticos = sinAutomaticos()

    private val conexion = ConnectionStateManager()

    private val catalogoGuardado = io.mockk.mockk<com.jaac.avoqado_tpv.core.data.local.CatalogoGuardado>().also {
        io.mockk.coEvery { it.disponibles(any()) } returns emptyList()
        io.mockk.coEvery { it.refrescar(any()) } returns Result.success(emptyList())
    }

    // hz:5fad4f26:D12 (Codex r1 #1): con red, Mesas también pone al día el menú guardado, para que sin red no venda con reglas viejas.
    @Test
    fun D12_con_red_pone_al_dia_el_menu_guardado_y_sin_red_no() = runTest {
        coEvery { repository.getProducts(venueId) } returns Result.success(listOf(MenuProduct(id = "p1", name = "Café", price = BigDecimal("45.00"))))
        coEvery { repository.getCategories(venueId) } returns Result.success(emptyList())
        createViewModel()
        io.mockk.coVerify(exactly = 1) { catalogoGuardado.refrescar(venueId) }

        coEvery { repository.getProducts(venueId) } returns Result.failure(IOException("sin red"))
        coEvery { repository.getCategories(venueId) } returns Result.failure(IOException("sin red"))
        createViewModel()
        io.mockk.coVerify(exactly = 1) { catalogoGuardado.refrescar(venueId) }
    }

    @Test
    fun D12_si_poner_al_dia_el_menu_guardado_falla_la_pantalla_sigue_igual() = runTest {
        io.mockk.coEvery { catalogoGuardado.refrescar(any()) } throws IllegalStateException("Room ocupado")
        coEvery { repository.getProducts(venueId) } returns Result.success(listOf(MenuProduct(id = "p1", name = "Café", price = BigDecimal("45.00"))))
        coEvery { repository.getCategories(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        assertThat(vm.uiState.value.products).hasSize(1)
        assertThat(vm.uiState.value.errorMessage).isNull()
    }

    @Test
    fun load_exitoso_llena_productos_y_categorias() = runTest {
        coEvery { repository.getProducts(venueId) } returns Result.success(
            listOf(MenuProduct(id = "p1", name = "Café", price = BigDecimal("45.00"), categoryId = "c1")),
        )
        coEvery { repository.getCategories(venueId) } returns Result.success(listOf(MenuCategory(id = "c1", name = "Bebidas")))

        val viewModel = createViewModel()

        assertThat(viewModel.uiState.value.isLoading).isFalse()
        assertThat(viewModel.uiState.value.products).hasSize(1)
        assertThat(viewModel.uiState.value.categories).hasSize(1)
        assertThat(viewModel.uiState.value.errorMessage).isNull()
    }

    @Test
    fun sin_red_en_frio_sin_catalogo_previo_marca_error() = runTest {
        coEvery { repository.getProducts(venueId) } returns Result.failure(IOException("sin red"))
        coEvery { repository.getCategories(venueId) } returns Result.failure(IOException("sin red"))

        val viewModel = createViewModel()

        assertThat(viewModel.uiState.value.products).isEmpty()
        assertThat(viewModel.uiState.value.errorMessage).isNotNull()
    }

    @Test
    fun catalogo_ya_cargado_se_sigue_mostrando_si_un_refresco_posterior_falla() = runTest {
        // Offline-first de lectura (mismo criterio que TablesViewModel): un
        // catálogo YA cargado nunca se tapa con una pantalla de error solo
        // porque el siguiente refresco (p.ej. load() llamado de nuevo) no
        // tuvo red — el grid sigue mostrando lo último bueno.
        coEvery { repository.getProducts(venueId) } returns Result.success(
            listOf(MenuProduct(id = "p1", name = "Café", price = BigDecimal("45.00"))),
        )
        coEvery { repository.getCategories(venueId) } returns Result.success(emptyList())
        val viewModel = createViewModel()
        assertThat(viewModel.uiState.value.products).hasSize(1)

        coEvery { repository.getProducts(venueId) } returns Result.failure(IOException("sin red"))
        viewModel.load()

        assertThat(viewModel.uiState.value.products).hasSize(1)
        assertThat(viewModel.uiState.value.errorMessage).isNull()
    }

    @Test
    fun productsForSelectedCategory_filtra_por_categoria() = runTest {
        coEvery { repository.getProducts(venueId) } returns Result.success(
            listOf(
                MenuProduct(id = "p1", name = "Café", price = BigDecimal("45.00"), categoryId = "c1"),
                MenuProduct(id = "p2", name = "Sandwich", price = BigDecimal("80.00"), categoryId = "c2"),
            ),
        )
        coEvery { repository.getCategories(venueId) } returns Result.success(emptyList())
        val viewModel = createViewModel()

        viewModel.selectCategory("c1")

        assertThat(viewModel.uiState.value.productsForSelectedCategory()).hasSize(1)
        assertThat(viewModel.uiState.value.productsForSelectedCategory().first().id).isEqualTo("p1")
    }

    /** hz:9a3fa1e1:D4: el SERVIDOR los ordena todos juntos por su número, sin importar la categoría: «Todos» salía revuelto. */
    @Test
    fun D4_Todos_va_por_categoria_en_el_orden_de_los_botones() {
        val estado = TableMenuUiState(
            products = listOf(producto("pay", "postres"), producto("agua", "bebidas"), producto("suelto", null), producto("flan", "postres"), producto("te", "bebidas")),
            categories = listOf(MenuCategory(id = "bebidas", name = "Bebidas"), MenuCategory(id = "postres", name = "Postres")),
        )

        assertThat(estado.enPantalla()).containsExactly("agua", "te", "pay", "flan", "suelto").inOrder()
        assertThat(estado.copy(selectedCategoryId = "postres").enPantalla()).containsExactly("pay", "flan").inOrder()
    }

    @Test
    fun D4_se_busca_en_todo_el_menu_y_sin_acentos_aunque_haya_una_categoria_elegida() {
        val estado = TableMenuUiState(
            products = listOf(producto("Café de olla", "bebidas"), producto("Pay de limón", "postres"), producto("CAFÉ helado", "bebidas")),
            categories = listOf(MenuCategory(id = "bebidas", name = "Bebidas"), MenuCategory(id = "postres", name = "Postres")),
            selectedCategoryId = "postres",
        )

        assertThat(estado.enPantalla("cafe")).containsExactly("Café de olla", "CAFÉ helado").inOrder()
        assertThat(estado.enPantalla(" LIMON ")).containsExactly("Pay de limón")
        assertThat(estado.enPantalla("pizza")).isEmpty()
        // Todavía no escribe nada: se queda en su categoría.
        assertThat(estado.enPantalla("  ")).containsExactly("Pay de limón")
    }

    private fun producto(nombre: String, categoria: String?) = MenuProduct(id = nombre, name = nombre, price = BigDecimal("45.00"), categoryId = categoria)

    private fun TableMenuUiState.enPantalla(busqueda: String = "") =
        entradas(busqueda).map { (it as com.jaac.avoqado_tpv.core.domain.variantes.EntradaDeCatalogo.Suelto).producto.name }

    @Test
    fun addSimple_escribe_en_el_carrito_compartido() = runTest {
        coEvery { repository.getProducts(venueId) } returns Result.success(emptyList())
        coEvery { repository.getCategories(venueId) } returns Result.success(emptyList())
        val viewModel = createViewModel()
        val product = MenuProduct(id = "p1", name = "Café", price = BigDecimal("45.00"))

        viewModel.addSimple(product)

        assertThat(pendingCart.lines.value).hasSize(1)
        assertThat(pendingCart.lines.value.first().productId).isEqualTo("p1")
    }

    // region — D86: sin red, el menú guardado en la terminal

    @Test
    fun D86_sin_red_y_sin_menu_en_memoria_usa_el_guardado() = runTest {
        val catalogo = mockk<com.jaac.avoqado_tpv.core.data.local.CatalogoGuardado>()
        coEvery { catalogo.disponibles("venue-1") } returns listOf(
            com.jaac.avoqado_tpv.core.data.local.ProductoGuardado(
                id = "p1", nombre = "Agua", precio = BigDecimal("20.00"), categoriaId = "cat-1", categoriaNombre = "Bebidas",
                categoriaColor = null, imagenUrl = null, familia = null,
                grupos = listOf(
                    com.jaac.avoqado_tpv.core.data.local.ProductoGuardado.Grupo(
                        "g1", "Hielo", "SINGLE_CHOICE", true, listOf(com.jaac.avoqado_tpv.core.data.local.ProductoGuardado.Extra("m1", "Con hielo", BigDecimal("0.50"))),
                    ),
                ),
            ),
        )
        coEvery { repository.getProducts(any()) } returns Result.failure(IOException("sin red"))
        coEvery { repository.getCategories(any()) } returns Result.failure(IOException("sin red"))

        val vm = TableMenuViewModel(repository = repository, tableSession = tableSession, pendingCart = pendingCart, deviceInfoManager = deviceInfoManager, catalogoGuardado = catalogo, conexion = conexion, ponAutomaticos = ponAutomaticos)

        val estado = vm.uiState.value
        assertThat(estado.products.map { it.id }).containsExactly("p1")
        val producto = estado.products.single()
        assertThat(producto.price).isEqualTo(BigDecimal("20.00"))
        assertThat(producto.modifierGroups.single().isSingleChoice).isTrue()
        assertThat(producto.modifierGroups.single().modifiers.single().price).isEqualTo(BigDecimal("0.50"))
        assertThat(estado.categories.map { it.name }).containsExactly("Bebidas")
        assertThat(estado.avisoCatalogo).isEqualTo(AVISO_CATALOGO_GUARDADO)
        assertThat(estado.errorMessage).isNull()
    }

    /** hz:9a3fa1e1:D4 (N86, 23-dic): con la red de vuelta seguía «Sin conexión: menú guardado…» hasta salir y volver a entrar. */
    @Test
    fun D4_al_volver_la_red_el_menu_se_pone_al_dia_solo_y_con_red_no_se_pide_de_mas() = runTest {
        coEvery { catalogoGuardado.disponibles(venueId) } returns listOf(guardado("Agua", "20.00"))
        coEvery { repository.getProducts(venueId) } returns Result.failure(IOException("sin red"))
        coEvery { repository.getCategories(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        assertThat(vm.uiState.value.avisoCatalogo).isEqualTo(AVISO_CATALOGO_GUARDADO)

        coEvery { repository.getProducts(venueId) } returns Result.success(emptyList())
        conexion.updateState(hasInternet = true, hasServer = false)
        assertThat(vm.uiState.value.avisoCatalogo).isEqualTo(AVISO_CATALOGO_GUARDADO)
        conexion.updateState(hasInternet = true, hasServer = true)
        conexion.updateState(hasInternet = true, hasServer = true)

        assertThat(vm.uiState.value.avisoCatalogo).isNull()
        assertThat(vm.uiState.value.esElGuardado).isFalse()
        io.mockk.coVerify(exactly = 2) { repository.getProducts(venueId) }
    }

    /** hz:9a3fa1e1:D4 (N86 con red lenta, 23-dic): 6 s de «Cargando menú…» en cada mesa con el mismo menú ya guardado en la terminal. */
    @Test
    fun D4_el_menu_guardado_se_ve_ya_y_el_del_servidor_lo_releva() = runTest {
        coEvery { catalogoGuardado.disponibles(venueId) } returns listOf(guardado("Agua", "20.00"))
        val servidor = CompletableDeferred<Result<List<MenuProduct>>>()
        coEvery { repository.getProducts(venueId) } coAnswers { servidor.await() }
        coEvery { repository.getCategories(venueId) } returns Result.success(listOf(MenuCategory(id = "cat-1", name = "Bebidas")))

        val vm = createViewModel()

        assertThat(vm.uiState.value.isLoading).isFalse()
        assertThat(vm.uiState.value.products.single().price).isEqualTo(BigDecimal("20.00"))
        assertThat(vm.uiState.value.avisoCatalogo).isNull()
        io.mockk.coVerify(exactly = 1) { repository.getCategories(venueId) } // no espera a que lleguen los productos

        servidor.complete(Result.success(listOf(MenuProduct(id = "Agua", name = "Agua", price = BigDecimal("22.00"), categoryId = "cat-1"))))
        assertThat(vm.uiState.value.products.single().price).isEqualTo(BigDecimal("22.00"))
        assertThat(vm.uiState.value.avisoCatalogo).isNull()
    }

    @Test
    fun D4_al_llegar_el_menu_del_servidor_ningun_boton_cambia_de_lugar() = runTest {
        coEvery { catalogoGuardado.disponibles(venueId) } returns listOf(guardado("Agua", "20.00"), guardado("Taco", "30.00", "cat-2"))
        val servidor = CompletableDeferred<Result<List<MenuProduct>>>()
        coEvery { repository.getProducts(venueId) } coAnswers { servidor.await() }
        coEvery { repository.getCategories(venueId) } returns Result.success(
            listOf(MenuCategory(id = "cat-1", name = "Bebidas"), MenuCategory(id = "vacia", name = "Postres"), MenuCategory(id = "cat-2", name = "Comida")),
        )
        val vm = createViewModel()
        val antes = vm.uiState.value

        servidor.complete(Result.success(listOf(producto("Taco", "cat-2"), producto("Agua", "cat-1"))))
        val despues = vm.uiState.value

        assertThat(despues.esElGuardado).isFalse()
        assertThat(despues.enPantalla()).isEqualTo(antes.enPantalla())
        assertThat(despues.categories.map { it.id }).isEqualTo(antes.categories.map { it.id })
    }

    /** Auditoría r4 #3: el DUEÑO apaga el aguachile y la mesera lo alcanza a tocar en el menú guardado. */
    @Test
    fun D4_lo_que_se_toco_del_menu_guardado_y_el_del_servidor_ya_no_trae_sale_de_la_ronda_y_se_dice() = runTest {
        coEvery { catalogoGuardado.disponibles(venueId) } returns listOf(guardado("Agua", "20.00"), guardado("Aguachile", "180.00", "cat-2"))
        val servidor = CompletableDeferred<Result<List<MenuProduct>>>()
        coEvery { repository.getProducts(venueId) } coAnswers { servidor.await() }
        coEvery { repository.getCategories(venueId) } returns Result.success(listOf(MenuCategory(id = "cat-1", name = "Bebidas")))
        val vm = createViewModel()
        vm.selectCategory("cat-2")
        vm.addSimple(vm.productoVigente("Agua")!!)
        vm.addWithModifiers(vm.productoVigente("Aguachile")!!, 2, emptyList())

        servidor.complete(Result.success(listOf(producto("Agua", "cat-1").copy(price = BigDecimal("22.00")))))

        assertThat(pendingCart.lines.value.map { it.name to it.unitPrice }).containsExactly("Agua" to BigDecimal("22.00"))
        assertThat(vm.uiState.value.avisoCatalogo).isEqualTo(
            "Aguachile ya no está disponible: se quitó de la ronda.\nAgua cambió de precio: ahora cuesta $22.00.",
        )
        // Su categoría se fue con él: a «Todos», no a una cuadrícula vacía.
        assertThat(vm.uiState.value.selectedCategoryId).isNull()
        assertThat(vm.uiState.value.enPantalla()).isNotEmpty()

        vm.avisarQueYaNoEsta("Tostada")
        assertThat(vm.uiState.value.avisoCatalogo).endsWith("ahora cuesta $22.00. Tostada ya no está disponible.")
    }

    @Test
    fun D4_lo_capturado_con_el_menu_del_servidor_no_sale_de_la_ronda_y_una_respuesta_vacia_no_quita_nada() = runTest {
        coEvery { repository.getCategories(venueId) } returns Result.success(emptyList())
        coEvery { repository.getProducts(venueId) } returns Result.success(listOf(producto("Aguachile", "cat-1")))
        val vm = createViewModel()
        vm.addSimple(vm.productoVigente("Aguachile")!!)
        coEvery { repository.getProducts(venueId) } returns Result.success(listOf(producto("Agua", "cat-1")))
        vm.load()
        assertThat(pendingCart.lines.value.map { it.name }).containsExactly("Aguachile")

        coEvery { catalogoGuardado.disponibles(venueId) } returns listOf(guardado("Agua", "20.00"))
        val servidor = CompletableDeferred<Result<List<MenuProduct>>>()
        coEvery { repository.getProducts(venueId) } coAnswers { servidor.await() }
        val otra = createViewModel()
        otra.addSimple(otra.productoVigente("Agua")!!)
        servidor.complete(Result.success(emptyList()))
        assertThat(pendingCart.lines.value.map { it.name }).containsExactly("Aguachile", "Agua")
        assertThat(otra.uiState.value.avisoCatalogo).isNull()
    }

    @Test
    fun D4_si_el_servidor_contesta_con_error_se_vende_con_el_guardado_y_se_dice() = runTest {
        coEvery { catalogoGuardado.disponibles(venueId) } returns listOf(guardado("Agua", "20.00"))
        coEvery { repository.getProducts(venueId) } returns Result.failure(IllegalStateException("500"))
        coEvery { repository.getCategories(venueId) } returns Result.failure(IllegalStateException("500"))

        val vm = createViewModel()

        assertThat(vm.uiState.value.products).hasSize(1)
        assertThat(vm.uiState.value.errorMessage).isNull()
        assertThat(vm.uiState.value.avisoCatalogo).isEqualTo(AVISO_CATALOGO_SIN_ACTUALIZAR)
    }

    private fun guardado(nombre: String, precio: String, categoria: String = "cat-1") = com.jaac.avoqado_tpv.core.data.local.ProductoGuardado(
        id = nombre, nombre = nombre, precio = BigDecimal(precio), categoriaId = categoria, categoriaNombre = categoria,
        categoriaColor = null, imagenUrl = null, familia = null, grupos = emptyList(),
    )

    @Test
    fun D86_sin_red_y_sin_menu_guardado_lo_dice() = runTest {
        coEvery { repository.getProducts(any()) } returns Result.failure(IOException("sin red"))
        coEvery { repository.getCategories(any()) } returns Result.failure(IOException("sin red"))

        val vm = createViewModel()

        assertThat(vm.uiState.value.products).isEmpty()
        assertThat(vm.uiState.value.errorMessage).contains("sin menú guardado")
    }

    // endregion

    /** hz:nube0000:na9926fa: sin internet el precio sale del menú guardado, con la hora en que se guardó; al volver, un toque más es otro renglón. */
    @Test
    fun el_renglon_guarda_el_precio_y_la_hora_del_menu_que_se_estaba_viendo() = runTest {
        coEvery { catalogoGuardado.disponibles(venueId) } returns listOf(guardado("Agua", "20.00").copy(catalogAt = "2026-12-24T18:00:00.000Z"))
        val servidor = CompletableDeferred<Result<List<MenuProduct>>>()
        coEvery { repository.getProducts(venueId) } coAnswers { servidor.await() }
        coEvery { repository.getCategories(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        vm.addSimple(vm.productoVigente("Agua")!!)

        servidor.complete(Result.success(listOf(producto("Agua", "cat-1").copy(price = BigDecimal("22.00"), catalogAt = "2026-12-25T18:00:00.000Z"))))
        vm.addSimple(vm.productoVigente("Agua")!!)
        vm.addWithModifiers(vm.productoVigente("Agua")!!, 1, emptyList())

        assertThat(pendingCart.lines.value.map { it.unitPrice.toInt() to it.catalogAt }).containsExactly(
            20 to "2026-12-24T18:00:00.000Z", 22 to "2026-12-25T18:00:00.000Z", 22 to "2026-12-25T18:00:00.000Z",
        ).inOrder()
    }

    private val feliz = AutomaticoDelRenglon("r1", "Hora feliz", 20.0, "firma-1", "2026-12-29T18:59:00Z")

    /** hz:2eb4740a:D13: con la hora del menú de ESE producto, no con la que se le quede al renglón. */
    @Test
    fun D13_el_producto_entra_con_el_descuento_de_su_menu_y_la_cuadricula_sigue_con_su_precio() = runTest {
        val hora = "2026-12-29T18:00:00.000Z"
        every { ponAutomaticos.para("Agua", "cat-1", 4500, hora, null) } returns feliz
        coEvery { repository.getProducts(venueId) } returns Result.success(listOf(producto("Agua", "cat-1").copy(catalogAt = hora), producto("Pan", "cat-1")))
        coEvery { repository.getCategories(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()

        vm.addSimple(vm.productoVigente("Agua")!!)
        vm.addSimple(vm.productoVigente("Pan")!!)

        assertThat(pendingCart.lines.value.map { it.automatico }).containsExactly(feliz, null).inOrder()
        assertThat(vm.productoVigente("Agua")!!.priceDisplay).isEqualTo("$45.00")
    }

    /** hz:2eb4740a:D13: la hoja se abrió a las 18:59 y se tocó «Agregar» a las 19:01, o al revés. */
    @Test
    fun D13_de_la_hoja_de_extras_entra_lo_que_enseno_aunque_ya_sea_otra_hora() = runTest {
        coEvery { repository.getProducts(venueId) } returns Result.success(listOf(producto("Agua", "cat-1")))
        coEvery { repository.getCategories(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()
        val agua = vm.productoVigente("Agua")!!

        vm.addWithModifiers(agua, 1, emptyList(), automatico = feliz)
        every { ponAutomaticos.para(any(), any(), any(), any(), any()) } returns feliz
        vm.addWithModifiers(agua, 1, emptyList(), automatico = null)

        assertThat(pendingCart.lines.value.map { it.automatico }).containsExactly(feliz, null).inOrder()
    }

    /** hz:2eb4740a:D14: con la hora de «Agregar» (19:05), al quitar al cliente se perdería la hora feliz con que se abrió la hoja (18:59). */
    @Test
    fun D14_lo_que_entra_por_la_hoja_lleva_la_hora_de_la_hoja_y_no_la_de_Agregar() = runTest {
        coEvery { repository.getProducts(venueId) } returns Result.success(listOf(producto("Agua", "cat-1")))
        coEvery { repository.getCategories(venueId) } returns Result.success(emptyList())
        val vm = createViewModel()

        vm.addWithModifiers(vm.productoVigente("Agua")!!, 1, emptyList(), automatico = feliz)

        assertThat(pendingCart.lines.value.single().agregadoEn).isEqualTo("2026-12-29T18:59:00Z")
    }

    /** hz:2eb4740a:D14: con las reglas de antes no hacía falta preguntar; la primera de un grupo llega con este menú. */
    @Test
    fun D14_si_la_regla_de_un_grupo_llega_con_el_menu_ahi_pregunta_de_quien_es_la_cuenta() = runTest {
        var hay = false
        every { ponAutomaticos.hayDeGrupo() } answers { hay }
        coEvery { repository.getProducts(venueId) } coAnswers { hay = true; Result.success(emptyList()) }
        coEvery { repository.getCategories(venueId) } returns Result.success(emptyList())
        coEvery { repository.getOrder(venueId, "o1") } returns Result.success(deAlguienDelGrupoA)
        tableSession.start(cuentaO1)

        createViewModel()

        assertThat(pendingCart.grupo.value).isEqualTo("A")
        io.mockk.coVerify(exactly = 1) { repository.getOrder(any(), any()) }
    }

    @Test
    fun D14_de_quien_es_la_cuenta_se_lee_una_sola_vez_y_otra_si_fallo() = runTest {
        every { ponAutomaticos.hayDeGrupo() } returns true
        coEvery { repository.getProducts(venueId) } returns Result.success(emptyList())
        coEvery { repository.getCategories(venueId) } returns Result.success(emptyList())
        coEvery { repository.getOrder(venueId, "o1") } returns Result.failure(IOException("sin respuesta")) andThen Result.success(deAlguienDelGrupoA)
        tableSession.start(cuentaO1)

        val vm = createViewModel() // la primera falla; al llegar el menú, la repite
        assertThat(pendingCart.grupo.value).isEqualTo("A")
        vm.load()

        io.mockk.coVerify(exactly = 2) { repository.getOrder(any(), any()) }
    }

    private val cuentaO1 = TableSession.Active(tableId = "t1", tableNumber = "4", orderId = "o1", version = 1)
    private val deAlguienDelGrupoA = OrderDetail(id = "o1", customerGroup = JsonParser.parseString("""{"id":"A","name":"Grupo A"}"""))

    @Test
    fun D14_con_un_precio_que_no_cabe_en_32_bits_gana_el_mismo_que_en_el_SERVIDOR() = runTest {
        coEvery { repository.getProducts(venueId) } returns Result.success(emptyList())
        coEvery { repository.getCategories(venueId) } returns Result.success(emptyList())
        val vm = createViewModel(diezPesosOVeintePorCiento())

        val ganan = preciosQueNoCabenEnUnInt.map { vm.automaticoDe(producto("Collar", "cat-1").copy(price = it))?.id }

        assertThat(ganan).containsExactly("veinte", "veinte")
    }
}
