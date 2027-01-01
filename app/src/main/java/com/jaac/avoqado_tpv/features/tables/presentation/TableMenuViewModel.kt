package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.core.data.local.CatalogoGuardado
import com.jaac.avoqado_tpv.core.data.local.ProductoGuardado
import com.jaac.avoqado_tpv.core.domain.automaticos.AutomaticoDelRenglon
import com.jaac.avoqado_tpv.core.domain.automaticos.PonAutomaticos
import com.jaac.avoqado_tpv.core.domain.variantes.EntradaDeCatalogo
import com.jaac.avoqado_tpv.core.domain.variantes.Familia
import com.jaac.avoqado_tpv.features.tables.domain.avisoDeCambioDePrecio
import com.jaac.avoqado_tpv.features.tables.domain.enCentavosLong
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifier
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifierGroup
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.data.TableSession
import com.jaac.avoqado_tpv.features.tables.data.TablesRepository
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuCategory
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuProduct
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.IOException
import javax.inject.Inject

data class TableMenuUiState(
    val isLoading: Boolean = true,
    val products: List<MenuProduct> = emptyList(),
    val categories: List<MenuCategory> = emptyList(),
    val selectedCategoryId: String? = null,
    val errorMessage: String? = null,
    /**
     * Las familias de variantes (talla/color) del catálogo COMPLETO, por `groupId`, calculadas UNA vez cuando llega un catálogo (en el
     * mismo `update` que [products]: nunca hay una ventana en que no coincidan). Cambiar de categoría no las recalcula; la categoría sólo
     * decide en qué lugar de la lista sale el botón de cada una.
     */
    val familias: Map<String, Familia<MenuProduct>> = emptyMap(),
    /** El menú que se ve es el guardado en la terminal: el del SERVIDOR todavía no llega, o no llegó. */
    val esElGuardado: Boolean = false,
    /** D86: el menú guardado se queda porque el del SERVIDOR no llegó; `null` = no hay nada que decir. */
    val avisoCatalogo: String? = null,
) {
    fun productsForSelectedCategory(): List<MenuProduct> =
        if (selectedCategoryId == null) enElOrdenDelMenu() else products.filter { it.categoryId == selectedCategoryId }

    /** Lo que pinta la cuadrícula: la categoría elegida o, buscando, lo que coincida de TODO el menú. */
    fun entradas(busqueda: String = ""): List<EntradaDeCatalogo<MenuProduct>> =
        reglasDeMesas.entradasParaMostrar(if (busqueda.isBlank()) productsForSelectedCategory() else enElOrdenDelMenu(), familias, busqueda)

    /** hz:9a3fa1e1:D4: por categoría, en el orden de los botones de arriba; el SERVIDOR los manda revueltos y el menú guardado traía otro orden. */
    private fun enElOrdenDelMenu(): List<MenuProduct> {
        val lugar = categories.withIndex().associate { (indice, categoria) -> categoria.id to indice }
        return products.sortedBy { lugar[it.categoryId] ?: Int.MAX_VALUE }
    }
}

/**
 * `TableMenuScreen` (Plan C, Task 7) — catálogo + alta al carrito de la ronda.
 * Pantalla PROPIA de Mesas (regla dura del plan: no importa de
 * `features/ordering/`) — consume [TablesRepository.getProducts]/
 * [TablesRepository.getCategories] (`tpv/venues/{venueId}/products|categories`,
 * verificados 2026-07-29) y escribe en el mismo [PendingRoundCart] singleton
 * que lee [TableOrderViewModel] — dos `hiltViewModel()` de dos entradas
 * distintas del back stack, mismo estado compartido.
 */
@HiltViewModel
class TableMenuViewModel @Inject constructor(
    private val repository: TablesRepository,
    val tableSession: TableSession,
    val pendingCart: PendingRoundCart,
    private val deviceInfoManager: DeviceInfoManager,
    /** D86: el catálogo que la terminal ya guarda, para pedir sin red. */
    private val catalogoGuardado: CatalogoGuardado,
    private val conexion: ConnectionStateManager,
    private val ponAutomaticos: PonAutomaticos,
) : ViewModel() {

    private val _uiState = MutableStateFlow(TableMenuUiState())
    val uiState: StateFlow<TableMenuUiState> = _uiState.asStateFlow()

    /** hz:9a3fa1e1:D4: lo que se agregó viendo el menú guardado; se revisa al llegar el del SERVIDOR ([revisarLoDelGuardado]). */
    private val delGuardado = mutableSetOf<String>()

    /** La cuenta de la que ya se preguntó de quién es ([leerDeQuienEs]). */
    private var preguntada: String? = null

    init {
        tableSession.current()?.let { pendingCart.ensureOrder(it) }
        load()
        // hz:9a3fa1e1:D4 (N86, 23-dic): con la red de vuelta seguía «Sin conexión: menú guardado…» hasta salir y volver a entrar.
        viewModelScope.launch {
            conexion.latido.drop(1).collect { latido ->
                if (latido.contesto && _uiState.value.run { errorMessage != null || esElGuardado && avisoCatalogo != null }) load()
            }
        }
    }

    fun load() {
        val vId = deviceInfoManager.getVenueId()
        if (vId == null) {
            _uiState.update { it.copy(isLoading = false, errorMessage = "No hay sucursal configurada en esta terminal.") }
            return
        }
        leerDeQuienEs(vId)
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = it.products.isEmpty()) }
            // hz:9a3fa1e1:D4: el menú guardado se ve ya, y el del SERVIDOR lo releva al llegar. Antes cada mesa y cada ronda esperaban dos
            // viajes, uno tras otro, en «Cargando menú…» (6 s con red lenta).
            if (_uiState.value.products.isEmpty()) mostrarElGuardado(vId)

            val (productsResult, categoriesResult) = coroutineScope {
                val productos = async { repository.getProducts(vId) }
                val categorias = async { repository.getCategories(vId) }
                productos.await() to categorias.await()
            }

            productsResult.fold(
                onSuccess = { products ->
                    leerDeQuienEs(vId)
                    // Fuera del `update`: éste puede reintentarse si otro hilo escribe a la vez.
                    val familias = reglasDeMesas.familiasDe(products)
                    val conProductos = products.mapTo(mutableSetOf()) { it.categoryId }
                    val aviso = revisarLoDelGuardado(products)
                    _uiState.update { current ->
                        // Una categoría vacía no sirve para pedir, y el menú guardado no la trae: aparecería a media captura.
                        val categorias = categoriesResult.getOrElse { current.categories }.filter { it.id in conProductos }
                        current.copy(
                            isLoading = false,
                            products = products,
                            familias = familias,
                            categories = categorias,
                            // Si la elegida ya no viene, a «Todos»: la cuadrícula se quedaba vacía.
                            selectedCategoryId = current.selectedCategoryId?.takeIf { id -> categorias.any { it.id == id } },
                            errorMessage = null,
                            esElGuardado = false,
                            avisoCatalogo = aviso,
                        )
                    }
                    refrescarMenuGuardado(vId)
                },
                onFailure = { e ->
                    if (e is CancellationException) throw e
                    _uiState.update { current ->
                        if (current.products.isNotEmpty()) {
                            // Offline-first de lectura: el catálogo ya cargado se
                            // sigue mostrando — nunca se tapa un grid que
                            // funcionaba con una pantalla de error.
                            Timber.w(e, "⚠️ [TableMenu] Refresco de catálogo falló — mostrando el último cargado")
                            val aviso = if (e is IOException) AVISO_CATALOGO_GUARDADO else AVISO_CATALOGO_SIN_ACTUALIZAR
                            current.copy(isLoading = false, avisoCatalogo = aviso.takeIf { current.esElGuardado })
                        } else {
                            Timber.e(e, "❌ [TableMenu] Sin catálogo en memoria y el refresco falló")
                            current.copy(
                                isLoading = false,
                                errorMessage = if (e is IOException) {
                                    // D86: la terminal no tiene un catálogo guardado de este negocio.
                                    "Sin conexión y sin menú guardado en esta terminal. Verifica tu red e intenta de nuevo."
                                } else {
                                    "No se pudo cargar el menú."
                                },
                            )
                        }
                    }
                },
            )
        }
    }

    /**
     * hz:2eb4740a:D14: «Agregar productos» en el plano entra aquí sin pasar por «Ver cuenta», que al abrirse manda la ronda antes de leer nada:
     * saldría sin el descuento del cliente que puso la tablet. Se intenta al entrar y al llegar el menú, que puede traer la primera regla de un
     * grupo; si falla, vale el de la última lectura.
     */
    private fun leerDeQuienEs(venueId: String) {
        val cuenta = tableSession.current()?.takeUnless { it.isProvisional }?.orderId ?: return
        if (cuenta == preguntada || !ponAutomaticos.hayDeGrupo()) return
        preguntada = cuenta
        viewModelScope.launch {
            repository.getOrder(venueId, cuenta)
                .onSuccess { pendingCart.alLeerLaCuenta(cuenta, it, ponAutomaticos) }
                .onFailure { preguntada = null }
        }
    }

    private suspend fun mostrarElGuardado(venueId: String) {
        val guardados = leerCatalogoGuardado(venueId).ifEmpty { return }
        val productos = guardados.map { it.aMenuDeMesas() }
        val familias = reglasDeMesas.familiasDe(productos)
        _uiState.update {
            it.copy(
                isLoading = false,
                products = productos,
                familias = familias,
                categories = categoriasDe(guardados),
                errorMessage = null,
                esElGuardado = true,
            )
        }
    }

    /**
     * D86 (Codex r0 #3): sólo lo que se puede vender — lo activo, también sin existencia, como con red (hz:9a3fa1e1:D4) — y de una
     * categoría activa. Lo inactivo nunca aparece: Mesas no lo deshabilita en la cuadrícula, sólo no lo muestra.
     */
    private suspend fun leerCatalogoGuardado(venueId: String): List<ProductoGuardado> = try {
        // Room: las consultas `suspend` ya corren fuera del hilo principal.
        catalogoGuardado.disponibles(venueId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.w(e, "⚠️ [TableMenu] No se pudo leer el catálogo guardado")
        emptyList()
    }

    /**
     * hz:5fad4f26:D12 (Codex r1 #1): con red, Mesas también pone al día el menú guardado en la terminal. Sin esto, la copia guardada
     * podía seguir con las reglas de antes (p. ej. «Salsas» con mínimo 1 y sin «repetir») después de que Mesas ya enseñó las nuevas, y
     * al quedarse sin red el mesero mandaba un grupo incompleto que el SERVIDOR cobra tal cual. En segundo plano y sin bloquear la
     * pantalla; si falla, la copia queda como estaba (`CatalogoGuardado.refrescar` sólo escribe con una respuesta buena).
     */
    private fun refrescarMenuGuardado(venueId: String) {
        viewModelScope.launch {
            try {
                catalogoGuardado.refrescar(venueId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "⚠️ [TableMenu] No se pudo poner al día el menú guardado")
            }
        }
    }

    /**
     * hz:9a3fa1e1:D4: con el menú guardado se alcanza a tocar algo que el DUEÑO ya apagó, y a cocina le llegaba sin que nadie lo dijera. Al
     * llegar el del SERVIDOR eso sale de la ronda y se avisa; lo demás queda al más bajo de los dos precios, y si no es el que se mostró, se dice. Sólo sale lo que se agregó en
     * ese rato: lo de antes ya salió de un menú del SERVIDOR. Una respuesta vacía no quita nada.
     */
    private fun revisarLoDelGuardado(vigentes: List<MenuProduct>): String? {
        if (vigentes.isEmpty()) return null
        val alDia = pendingCart.ponerAlDia(delGuardado, vigentes)
        delGuardado.clear()
        val salieron = when (alDia.salieron.size) {
            0 -> null
            1 -> "${alDia.salieron.single()} ya no está disponible: se quitó de la ronda."
            else -> "Ya no están disponibles y se quitaron de la ronda: ${alDia.salieron.joinToString()}."
        }
        // El total cambiaba solo y nadie decía por qué (hz:nube0000:na9926fa, Codex código r1 #3).
        return listOfNotNull(salieron, avisoDeCambioDePrecio(alDia.cambios)).joinToString("\n").ifEmpty { null }
    }

    /** Se tocó con el menú guardado y, al elegir su talla o sus extras, el del SERVIDOR ya no lo trae: no se agregó. */
    fun avisarQueYaNoEsta(nombre: String) {
        _uiState.update { it.copy(avisoCatalogo = listOfNotNull(it.avisoCatalogo, "$nombre ya no está disponible.").joinToString(" ")) }
    }

    fun selectCategory(categoryId: String?) {
        _uiState.update { it.copy(selectedCategoryId = categoryId) }
    }

    /**
     * El producto con este `id` en el catálogo de AHORA (`null` si ya no está). La hoja de tallas puede llevar abierta una copia vieja:
     * al elegir, la variante se resuelve aquí por `id` y se decide con [accionAlElegirEnMesas].
     */
    fun productoVigente(id: String): MenuProduct? = _uiState.value.products.firstOrNull { it.id == id }

    /** El descuento que se le pone solo a [product] en este momento (hz:2eb4740a:D13). La hoja de extras lo pide UNA vez, al abrirse. */
    fun automaticoDe(product: MenuProduct, grupoId: String? = pendingCart.grupo.value): AutomaticoDelRenglon? =
        ponAutomaticos.para(product.id, product.categoryId, product.price.enCentavosLong(), product.catalogAt, grupoId)

    /** Tap simple — solo para productos SIN grupos de modificadores. */
    fun addSimple(product: MenuProduct) {
        if (_uiState.value.esElGuardado) delGuardado += product.id
        val automatico = automaticoDe(product)
        pendingCart.addSimple(
            productId = product.id,
            name = product.name,
            unitPrice = product.price,
            catalogAt = product.catalogAt,
            automatico = automatico,
            categoryId = product.categoryId,
            agregadoEn = horaDe(automatico),
        )
    }

    /**
     * Alta desde el sheet de modificadores, con el descuento que esa hoja enseñó ([automatico]) aunque su hora ya haya pasado, y con el grupo con
     * que lo decidió ([grupoId]): si la cuenta ya es de otro, la siguiente lectura lo corrige.
     */
    fun addWithModifiers(
        product: MenuProduct,
        quantity: Int,
        selected: List<PendingRoundCart.Modifier>,
        automatico: AutomaticoDelRenglon? = automaticoDe(product),
        grupoId: String? = pendingCart.grupo.value,
    ) {
        if (_uiState.value.esElGuardado) delGuardado += product.id
        pendingCart.addWithModifiers(
            productId = product.id,
            name = product.name,
            unitPrice = product.price,
            quantity = quantity,
            modifiers = selected,
            catalogAt = product.catalogAt,
            automatico = automatico,
            categoryId = product.categoryId,
            agregadoEn = horaDe(automatico),
            grupoId = grupoId,
        )
    }

    /** hz:2eb4740a:D14: con la hoja abierta a las 6:59, la hora del producto es la de su descuento, no la de «Agregar». */
    private fun horaDe(automatico: AutomaticoDelRenglon?): String = automatico?.agregadoEn ?: ponAutomaticos.horaDeAgregar()
}

/** D86: el aviso de «Agregar productos» cuando el menú es el guardado en la terminal. */
internal const val AVISO_CATALOGO_GUARDADO = "Sin conexión: menú guardado en la terminal. La ronda se guarda y se sube sola."

/** El SERVIDOR contestó con un error y se sigue vendiendo con el menú guardado. */
internal const val AVISO_CATALOGO_SIN_ACTUALIZAR = "No se pudo actualizar el menú: es el guardado en la terminal."

/** D86: un producto del catálogo guardado (el de «Cobrar» rápido) visto como producto de Mesas. */
internal fun ProductoGuardado.aMenuDeMesas(): MenuProduct = MenuProduct(
    id = id,
    name = nombre,
    price = precio,
    categoryId = categoriaId,
    imageUrl = imagenUrl,
    color = categoriaColor,
    active = true,
    modifierGroups = grupos.map { g ->
        MenuModifierGroup(
            id = g.id, name = g.nombre, type = g.tipo, required = g.obligatorio,
            modifiers = g.extras.map { MenuModifier(it.id, it.nombre, it.precio, it.tope) },
            minSelections = g.minimo, maxSelections = g.maximo, allowMultiple = g.varias, allowRepeat = g.repetir,
        )
    },
    familia = familia,
    catalogAt = catalogAt,
)

/** D86: las categorías del catálogo guardado, en el orden en que llegaron (sin duplicados). */
internal fun categoriasDe(guardados: List<ProductoGuardado>): List<MenuCategory> =
    guardados.distinctBy { it.categoriaId }.mapIndexed { indice, p ->
        MenuCategory(id = p.categoriaId, name = p.categoriaNombre, displayOrder = indice, color = p.categoriaColor, active = true)
    }
