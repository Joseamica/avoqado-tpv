package com.jaac.avoqado_tpv.features.onlineorders.presentation

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Warning
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors
import com.jaac.avoqado_tpv.core.util.CurrencyFormatter
import com.jaac.avoqado_tpv.features.onlineorders.domain.BeneficioDeFolio
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio
import com.jaac.avoqado_tpv.features.onlineorders.domain.ConteoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.EstadoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.Folio
import com.jaac.avoqado_tpv.features.onlineorders.domain.DesenlaceDeGuardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.FolioModificador
import com.jaac.avoqado_tpv.features.onlineorders.domain.Guardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.FolioProducto
import com.jaac.avoqado_tpv.features.onlineorders.domain.MarcaDeCierre
import com.jaac.avoqado_tpv.features.onlineorders.domain.Salida
import com.jaac.avoqado_tpv.features.onlineorders.domain.SeccionDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.TarjetaPorAbrir
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * «Pedidos por pagar» (mockups v2 §2b–2f): la lista con «Por pagar» y «Por entregar», y la pantalla de un folio con «Cobrar».
 * Al tocar «Cobrar» el ViewModel relee el folio; si sigue por pagar, [onCobrar] abre el cobro de siempre con lo que falta.
 * Sin red la lista se sigue leyendo, pero no se cobra ni se toca ningún folio. No hay botón de imprimir antes de pagar.
 */
@Composable
fun PorPagarScreen(
    onBack: () -> Unit,
    /** Abre el cobro de siempre; suspende hasta que el lector está listo («Cobrar» sigue ocupado mientras). */
    onCobrar: suspend (AperturaDeCobro) -> Boolean,
    /** Parte 2 (P2): abre «Saldo o tarjeta de regalo» con lo que falta AHORA (el folio ya se releyó, como en «Cobrar»). */
    onUsarSaldo: suspend (AperturaDeCobro) -> Unit = {},
    viewModel: PorPagarViewModel = hiltViewModel(),
) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val zona = remember { viewModel.zona }
    // Reloj de la pantalla: «Vence en N min» y «(de hace N min)» se mueven solos.
    val ahoraMs by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(15_000)
            value = System.currentTimeMillis()
        }
    }
    BackHandler(enabled = ui.seleccionado != null) { viewModel.cerrarFolio() }
    // Cada vez que vuelve a verse (también al regresar de un cobro), la lista se pide ya.
    LifecycleResumeEffect(Unit) {
        viewModel.pantallaVisible()
        onPauseOrDispose { }
    }
    PorPagarContenido(
        ui = ui,
        ahoraMs = ahoraMs,
        zona = zona,
        onBack = { if (ui.seleccionado != null) viewModel.cerrarFolio() else onBack() },
        onBuscar = viewModel::buscar,
        onAbrir = viewModel::abrir,
        onCobrar = { folio -> scope.launch { viewModel.cobrar(folio) { onCobrar(it) } } },
        onUsarSaldo = { folio -> scope.launch { viewModel.cobrar(folio, onUsarSaldo) } },
        onCancelar = viewModel::cancelar,
        onListo = viewModel::listo,
        onEntregado = viewModel::entregado,
        onPrepararYa = viewModel::prepararYa,
        onCargarMas = viewModel::cargarMas,
        onReintentar = viewModel::reintentar,
        onCerrarAviso = viewModel::cerrarAviso,
        onToastMostrado = viewModel::toastMostrado,
        onAbrirYCobrar = viewModel::abrirYCobrar,
        // «Se prepara al llegar»: cada cobro que nace abre el mismo cobro de hoy (`onCobrar`), también tras un cancelar que dice «ya llegó».
        onYaLlego = { g -> scope.launch { viewModel.yaLlego(g, onCobrar) } },
        onCancelarGuardado = { g -> viewModel.cancelarGuardado(g, onCobrar) },
        onCargarMasAlLlegar = viewModel::cargarMasAlLlegar,
        // El diálogo manda el cambio que ENSEÑA: si ya no es el pendiente, no se confirma nada.
        onCobrarConElTotalNuevo = { mostrado -> scope.launch { viewModel.cobrarConElTotalNuevo(mostrado, onCobrar) } },
        onNoCobrarElTotalNuevo = viewModel::noCobrarElTotalNuevo,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PorPagarContenido(
    ui: PorPagarUi,
    ahoraMs: Long,
    zona: ZoneId,
    onBack: () -> Unit,
    onBuscar: (String) -> Unit,
    onAbrir: (Folio) -> Unit,
    onCobrar: (Folio) -> Unit,
    onUsarSaldo: (Folio) -> Unit,
    onCancelar: (Folio) -> Unit,
    onListo: (Folio) -> Unit,
    onEntregado: (Folio) -> Unit,
    onCargarMas: (SeccionDeFolios) -> Unit,
    onReintentar: () -> Unit,
    /** `true` = el botón principal del aviso; `false` = sólo cerrarlo. */
    onCerrarAviso: (Boolean) -> Unit,
    onToastMostrado: () -> Unit,
    /** D661: «Abrir y cobrar» un pagado en línea (lo cobra el SERVIDOR). Sin default: una acción de dinero no se pierde en silencio. */
    onAbrirYCobrar: (TarjetaPorAbrir) -> Unit,
    onYaLlego: (Guardado) -> Unit,
    onCancelarGuardado: (Guardado) -> Unit,
    onCargarMasAlLlegar: () -> Unit,
    onCobrarConElTotalNuevo: (CambioPendiente) -> Unit,
    onNoCobrarElTotalNuevo: () -> Unit,
    /** hz:a5bfc2b4:D1: «Preparar ya», ya confirmado en su diálogo. */
    onPrepararYa: (Folio) -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(ui.toast) {
        val texto = ui.toast ?: return@LaunchedEffect
        snackbar.showSnackbar(texto)
        onToastMostrado()
    }
    // «Vence en» se cuenta con la hora del SERVIDOR (la del aparato puede ir corrida).
    val ahora = Instant.ofEpochMilli(ahoraMs + ui.folios.desfaseDelServidorMs)
    val folio = ui.seleccionado

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(folio?.let { TextosPorPagar.tituloFolio(it.folio) } ?: TextosPorPagar.TITULO, fontWeight = FontWeight.Medium) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Atrás")
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner)) {
            if (folio != null) {
                FolioDetalle(folio, ui, ahora, zona, onCobrar, onUsarSaldo, onCancelar, onListo, onEntregado, onPrepararYa)
            } else {
                Lista(
                    ui, ahora, ahoraMs, zona, onBuscar, onAbrir, onListo, onEntregado, onPrepararYa, onCargarMas, onReintentar, onAbrirYCobrar,
                    onYaLlego, onCancelarGuardado, onCargarMasAlLlegar,
                )
            }
        }
    }

    ui.aviso?.let { aviso ->
        // Los de pagados salen uno tras otro con los botones en el mismo lugar: un toque doble cerraba el segundo sin que se leyera.
        val tocar = sinToqueRepetido(aviso)
        val cerrar = { ver: Boolean -> if (ui.avisoDePagado) tocar { onCerrarAviso(ver) } else onCerrarAviso(ver) }
        AlertDialog(
            // El de un pagado llega cuando el SERVIDOR contesta: con toques seguidos, uno fuera lo cerraba sin que se leyera.
            onDismissRequest = { if (!ui.avisoDePagado) onCerrarAviso(true) },
            title = { Text(aviso.titulo) },
            text = { Text(aviso.cuerpo) },
            // «Ver en «Por entregar»» deja la lista en ese folio: con más gente llegando, «Entendido» la deja donde iba.
            dismissButton = if (!ui.avisoDePagado || !aviso.irAPorEntregar) null else {
                { TextButton(onClick = { cerrar(false) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(TextosPorPagar.ENTENDIDO) } }
            },
            confirmButton = {
                // Un solo botón para los demás, también «No se pudo confirmar si ya llegó…» (Rumbo A: sin «Revisar»).
                TextButton(onClick = { cerrar(true) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(aviso.boton) }
            },
        )
    }

    // «Cambió desde la noche»: nunca se cobra otro total sin que la cajera lo confirme.
    ui.cambioDeTotal?.let { pendiente ->
        val sinRed = ui.folios.sinConexion
        // Llega cuando el SERVIDOR contesta: el toque que se repite en «Ya llegó» cobraría el total nuevo sin que se leyera.
        val tocar = sinToqueRepetido(pendiente)
        AlertDialog(
            onDismissRequest = onNoCobrarElTotalNuevo,
            title = { Text(TextosPorPagar.tituloFolio(pendiente.guardado.folio)) },
            text = { Text(textoDeCambioDeTotal(pendiente.cambio)) },
            dismissButton = {
                TextButton(onClick = onNoCobrarElTotalNuevo, modifier = Modifier.heightIn(min = 48.dp).testTag("cambio-de-total-no")) {
                    Text(TextosPorPagar.NO_COBRAR)
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(
                        onClick = { tocar { onCobrarConElTotalNuevo(pendiente) } },
                        enabled = !sinRed && !yaLlegoEnVuelo(ui),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("cambio-de-total-cobrar"),
                    ) { Text(TextosPorPagar.cobrar(pesosDelServidor(pendiente.cambio.ahora))) }
                    if (sinRed) Text(TextosPorPagar.NECESITA_CONEXION, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
        )
    }
}

// region — la lista

@Composable
private fun Lista(
    ui: PorPagarUi,
    ahora: Instant,
    ahoraMs: Long,
    zona: ZoneId,
    onBuscar: (String) -> Unit,
    onAbrir: (Folio) -> Unit,
    onListo: (Folio) -> Unit,
    onEntregado: (Folio) -> Unit,
    onPrepararYa: (Folio) -> Unit,
    onCargarMas: (SeccionDeFolios) -> Unit,
    onReintentar: () -> Unit,
    onAbrirYCobrar: (TarjetaPorAbrir) -> Unit,
    onYaLlego: (Guardado) -> Unit,
    onCancelarGuardado: (Guardado) -> Unit,
    onCargarMasAlLlegar: () -> Unit,
) {
    val e = ui.folios
    // hz:24d26862:D4: otro cada vez que algo mueve los botones de la lista: lo que se pinta arriba de ellos o la lista misma.
    val lugar = remember(ui.busqueda, e.sinConexion, e.desactualizado, ui.alLlegar, ui.tarjetasPorAbrir, ui.porPagar, ui.porEntregar) { Any() }
    Column(Modifier.fillMaxSize()) {
        when {
            e.sinConexion -> AvisoSinConexion(cuerpoSinConexion(ui))
            e.desactualizado -> AvisoSinActualizar(onReintentar)
        }
        Buscador(ui.busqueda, onBuscar)
        val actualizado = e.actualizadoEnMs
        // Sin red, la lista es la última que llegó: se dice de cuándo es.
        val deCuando = if (e.sinConexion && actualizado != null) " " + deHace(actualizado, ahoraMs) else ""
        when {
            actualizado == null && !e.sinConexion && !e.desactualizado -> Cargando()
            // Arrancó sin red y sin ninguna lista: la sección de guardados no se puede ver (con «Reintentar»).
            actualizado == null && ui.alLlegarSinLista -> NoSePudoCargar(onReintentar, TextosPorPagar.SIN_CONEXION_NO_SE_PUEDE_VER)
            actualizado == null -> NoSePudoCargar(onReintentar)
            muestraVacio(ui) ->
                Vacio(TextosPorPagar.VACIO, TextosPorPagar.VACIO_AYUDA)
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                // «Se prepara al llegar»: arriba de «Por pagar» y de los pagados en línea; nunca suena.
                if (ui.alLlegar.isNotEmpty() || (ui.seccionAlLlegar && !ui.buscando)) {
                    val n = if (ui.buscando) ui.coincidenciasAlLlegar ?: ui.alLlegar.size else ui.numeroAlLlegar
                    item(key = "al-llegar-titulo") {
                        Column(Modifier.testTag("seccion-al-llegar")) {
                            Encabezado(TextosPorPagar.seccionAlLlegar(n))
                            notasAlLlegar(ui.alLlegar).forEach { nota ->
                                Text(
                                    nota,
                                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    items(ui.alLlegar, key = { it.clave }) { FilaAlLlegar(it, ui, ahora, zona, lugar, onYaLlego, onCancelarGuardado) }
                    if (ui.hayMasAlLlegar) item(key = "mas-al-llegar") {
                        OutlinedButton(
                            onClick = onCargarMasAlLlegar,
                            enabled = !e.sinConexion,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 48.dp),
                        ) { Text(TextosPorPagar.CARGAR_MAS) }
                    }
                }
                // D661: lo primero, lo que suena: pagados con tarjeta en línea que esperan que una caja los abra (abrir = cobrar).
                if (ui.tarjetasPorAbrir.isNotEmpty()) {
                    item { Encabezado(TextosPorPagar.SECCION_PAGADOS_EN_LINEA) }
                    item { TextoDeSeccion(TextosPorPagar.PAGADO_EN_LINEA_AYUDA) }
                    items(ui.tarjetasPorAbrir, key = { "t-" + it.orderId }) { FilaPagadoEnLinea(it, ui, zona, lugar, onAbrirYCobrar) }
                }
                val filaPorPagar: @Composable (Folio) -> Unit = {
                    FilaPorPagar(
                        it, ahora, e.sinConexion, zona, marcaDeSaldo = marcaDeSaldo(ui, it.orderId),
                        yaEsSuHora = e.comandasSinSalir.any { c -> c.orderId == it.orderId }, onAbrir = onAbrir,
                    )
                }
                val filaPorEntregar: @Composable (Folio) -> Unit = {
                    FilaPorEntregar(it, ui, ahora, zona, lugar, onAbrir, onListo, onEntregado, onPrepararYa)
                }
                // hz:a5bfc2b4:D1: los pagados que esperan la hora de su salida no son trabajo pendiente: van aparte y abajo.
                fun salenSolos(n: Int) {
                    if (n == 0 && ui.salenSolos.isEmpty()) return
                    item(key = "salen-solos-titulo") { Encabezado("${TextosPorPagar.SALEN_SOLOS} · $n") }
                    items(ui.salenSolos, key = { "e-" + it.orderId }) { filaPorEntregar(it) }
                }
                if (ui.buscando) {
                    val n = ui.porPagar.size + ui.porEntregar.size
                    // Si la única coincidencia es un guardado, ya se ve arriba: sin «No encontramos».
                    if (muestraSinResultados(ui)) {
                        item { SinResultados(ui.busqueda.trim(), hayMas = e.nextCursors.isNotEmpty()) }
                    } else if (n > 0) {
                        item { Encabezado(TextosPorPagar.resultados(n) + deCuando) }
                    }
                    items(ui.porPagar, key = { "p-" + it.orderId }) { filaPorPagar(it) }
                    items(ui.yaTocaEntregar, key = { "e-" + it.orderId }) { filaPorEntregar(it) }
                    salenSolos(ui.salenSolos.size)
                    cargarMas(e, SeccionDeFolios.POR_PAGAR, onCargarMas)
                    cargarMas(e, SeccionDeFolios.POR_ENTREGAR, onCargarMas)
                } else {
                    item { Encabezado("${TextosPorPagar.POR_PAGAR} · ${ui.numeroPorPagar}$deCuando") }
                    if (ui.porPagar.isEmpty()) item { TextoDeSeccion(TextosPorPagar.VACIO) }
                    items(ui.porPagar, key = { "p-" + it.orderId }) { filaPorPagar(it) }
                    cargarMas(e, SeccionDeFolios.POR_PAGAR, onCargarMas)
                    item { Encabezado("${TextosPorPagar.POR_ENTREGAR} · ${ui.numeroPorEntregar}") }
                    // Con la página llena de los que esperan, «Nada por entregar» sólo si el conteo también lo dice.
                    if (ui.porEntregar.isEmpty() || (ui.yaTocaEntregar.isEmpty() && ui.numeroPorEntregar == 0)) {
                        item { TextoDeSeccion(TextosPorPagar.NADA_POR_ENTREGAR) }
                    }
                    items(ui.yaTocaEntregar, key = { "e-" + it.orderId }) { filaPorEntregar(it) }
                    salenSolos(ui.numeroEnEspera)
                    cargarMas(e, SeccionDeFolios.POR_ENTREGAR, onCargarMas)
                }
                if (e.errorAlCargarMas) item { TextoDeSeccion(TextosPorPagar.NO_SE_PUDIERON_CARGAR_MAS) }
            }
        }
    }
}

private fun LazyListScope.cargarMas(e: EstadoDeFolios, seccion: SeccionDeFolios, onCargarMas: (SeccionDeFolios) -> Unit) {
    if (seccion !in e.nextCursors) return
    item(key = "mas-" + seccion.clave) {
        OutlinedButton(
            onClick = { onCargarMas(seccion) },
            enabled = !e.sinConexion,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 48.dp),
        ) { Text(TextosPorPagar.CARGAR_MAS) }
    }
}

@Composable
private fun FilaPorPagar(
    folio: Folio, ahora: Instant, sinConexion: Boolean, zona: ZoneId, marcaDeSaldo: String?, yaEsSuHora: Boolean, onAbrir: (Folio) -> Unit,
) {
    Tarjeta(onClick = { onAbrir(folio) }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            FolioYNombre(folio, Modifier.weight(1f))
            // La cifra grande es lo que hay que cobrar: con abono, lo que falta.
            Text(dinero(folio.falta), fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            if (folio.tieneAbono) {
                Text(TextosPorPagar.faltaDe(dinero(folio.falta), dinero(folio.total)), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(TextosPorPagar.yaPago(dinero(folio.abono)), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(TextosPorPagar.productos(cuantos(folio)), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                vencimiento(folio, ahora, sinConexion, zona)?.let { TextoDeVencimiento(it) }
            }
        }
        LineaDeSalida(folio.salida, ahora, zona)
        // hz:a5bfc2b4:D1: se cobró aquí sin red (el SERVIDOR todavía lo ve por pagar) y ya es su hora.
        if (yaEsSuHora) {
            Text(
                TextosPorPagar.ES_SU_HORA_SIN_RED, Modifier.padding(top = 4.dp), fontSize = 14.sp, color = Warning, fontWeight = FontWeight.SemiBold,
            )
        }
        // Parte 2 (S14): «Con cuenta: Ana L. · Premio −$45.00» cuando el SERVIDOR lo manda; sin eso, como hoy.
        LineaDeLaCuenta(folio, Modifier.padding(top = 4.dp), maxLines = 1)
        // Full-testing H2: que la cajera lo vea antes de abrirlo.
        marcaDeSaldo?.let { marca ->
            Text(
                "● $marca",
                Modifier.padding(top = 4.dp),
                fontSize = 13.sp,
                color = Warning,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/**
 * Un guardado: folio y nombre, total a la derecha, renglones en UNA línea («2 × Café, 1 × Pan»; la PAX/N86 es chica) y «Ya llegó».
 * «Venció» y «Cancelado» no traen botones. «Cancelar pedido» va en la misma tarjeta (sin pantalla aparte) y pregunta antes.
 * hz:be9ff982:D1: uno ya pagado en línea dice «Pagado» o «Confirmando el pago» y sólo trae «Ya llegó»: ni se cobra ni se cancela aquí.
 */
@Composable
private fun FilaAlLlegar(
    g: Guardado,
    ui: PorPagarUi,
    ahora: Instant,
    zona: ZoneId,
    lugar: Any,
    onYaLlego: (Guardado) -> Unit,
    onCancelarGuardado: (Guardado) -> Unit,
) {
    val apagado = MaterialTheme.colorScheme.onSurfaceVariant
    val sinRed = ui.folios.sinConexion
    // El «Ya llegó» de un guardado en vuelo apaga los botones de TODAS las tarjetas (sólo la suya dice «Abriendo…»); el de uno pagado y un
    // cancelar, sólo los de la suya.
    val ocupado = guardadoOcupado(g, ui)
    var confirmar by remember(g.clave) { mutableStateOf(false) }
    Tarjeta(onClick = null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(g.folio, fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.08.em)
                Spacer(Modifier.width(8.dp))
                Text(g.nombre.orEmpty(), fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(8.dp))
            Text(dinero(g.total), fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            g.productos.joinToString(", ") { "${it.cantidad} × ${it.nombre}" },
            Modifier.padding(top = 4.dp),
            fontSize = 14.sp,
            color = apagado,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        LineaDeSalida(g.salida, ahora, zona)
        val enLinea = g.orderId != null
        if (enLinea) MarcaListo(Modifier.padding(top = 6.dp), if (g.pagado) TextosPorPagar.PAGADO else TextosPorPagar.CONFIRMANDO_PAGO_EN_LINEA)
        when (g.desenlace) {
            // Vencido y sin confirmar, manda «Confirmando el pago»: quién lo resuelve se dice cuando el banco conteste.
            DesenlaceDeGuardado.VENCIDO ->
                if (!enLinea) MarcaListo(Modifier.padding(top = 6.dp), TextosPorPagar.VENCIO)
                else if (g.pagado) Text(TextosPorPagar.VENCIO_PAGADO, Modifier.padding(top = 6.dp), fontSize = 14.sp, color = apagado)
            DesenlaceDeGuardado.CANCELADO -> MarcaListo(Modifier.padding(top = 6.dp), TextosPorPagar.CANCELADO)
            // Permisos 4d-2: se ven sin el permiso; al tocarlos, un gerente pone su PIN (el diálogo global de la app).
            null -> {
                val tocar = sinToqueRepetido(lugar)
                Button(
                    onClick = { tocar { onYaLlego(g) } },
                    enabled = !ocupado && !sinRed,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.padding(top = 10.dp).fillMaxWidth().height(48.dp).testTag("ya-llego-${g.guardadoId ?: g.orderId}"),
                ) { Text(textoDeYaLlego(g, ui), fontWeight = FontWeight.Bold) }
                if (enLinea) {
                    if (sinRed) Text(TextosPorPagar.YA_LLEGO_SIN_CONEXION, Modifier.padding(top = 6.dp), fontSize = 13.sp, color = apagado)
                } else TextButton(
                    onClick = { confirmar = true },
                    enabled = !ocupado && !sinRed,
                    modifier = Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(min = 48.dp).testTag("cancelar-guardado-${g.guardadoId}"),
                ) {
                    Text(
                        if (sinRed) TextosPorPagar.NECESITA_CONEXION else TextosPorPagar.CANCELAR_PEDIDO,
                        color = if (sinRed || ocupado) apagado else MaterialTheme.colorScheme.error,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
    if (confirmar) {
        val tocar = sinToqueRepetido(g.clave)
        AlertDialog(
            onDismissRequest = { confirmar = false },
            text = { Text(TextosPorPagar.cancelarGuardadoPregunta(g.folio, g.nombre)) },
            dismissButton = {
                TextButton(onClick = { confirmar = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text(TextosPorPagar.NO_CANCELAR) }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(
                        // Lee el estado al TOCAR: si la red cayó con el diálogo abierto, el botón ya está en gris.
                        onClick = {
                            tocar {
                                confirmar = false
                                onCancelarGuardado(g)
                            }
                        },
                        enabled = !sinRed,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(TextosPorPagar.CANCELAR_PEDIDO, color = if (sinRed) apagado else MaterialTheme.colorScheme.error) }
                    if (sinRed) Text(TextosPorPagar.NECESITA_CONEXION, fontSize = 13.sp, color = apagado)
                }
            },
        )
    }
}

@Composable
private fun FilaPorEntregar(
    folio: Folio,
    ui: PorPagarUi,
    ahora: Instant,
    zona: ZoneId,
    lugar: Any,
    onAbrir: (Folio) -> Unit,
    onListo: (Folio) -> Unit,
    onEntregado: (Folio) -> Unit,
    onPrepararYa: (Folio) -> Unit,
) {
    val sale = saleSoloALas(folio)
    Tarjeta(onClick = { onAbrir(folio) }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            FolioYNombre(folio, Modifier.weight(1f))
            Text(dinero(folio.total), fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        if (estaListo(folio)) MarcaListo(Modifier.padding(top = 6.dp))
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            // El que espera lo dice abajo: «Pagado · sale sola mañana a las 08:45» no cabe junto a «1 producto».
            if (sale == null) Text(textoDePago(folio, ahora, zona).orEmpty(), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(TextosPorPagar.productos(cuantos(folio)), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        sale?.let { EstadoDeLaEspera(it, ui.folios, ahora, zona, Modifier.padding(top = 6.dp)) }
        LineaDeSalida(folio.salida, ahora, zona)
        // hz:a5bfc2b4:D1: en su nota vienen los avisos («Clase cancelada…», «La barra ya habrá cerrado…»): completa y desde la lista.
        if (folio.esperaSuHora) folio.nota?.let {
            Text("${TextosPorPagar.NOTA} $it", Modifier.padding(top = 4.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AccionesDeEntrega(folio, ui, ahora, zona, lugar, onListo, onEntregado, onPrepararYa, Modifier.padding(top = 12.dp))
    }
}

/**
 * D661: un pedido pagado con tarjeta en línea que espera que una caja lo abra. El botón cobra (lo hace el SERVIDOR); sin red, sin
 * permiso o si otra caja lo está cobrando, lo dice en vez de cobrar.
 */
@Composable
private fun FilaPagadoEnLinea(t: TarjetaPorAbrir, ui: PorPagarUi, zona: ZoneId, lugar: Any, onAbrirYCobrar: (TarjetaPorAbrir) -> Unit) {
    val apagado = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(t.folio, fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.08.em)
                Spacer(Modifier.width(8.dp))
                Text(t.nombre.orEmpty(), fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(dinero(t.total), fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        t.creadoEn?.let { Text(TextosPorPagar.pidioALas(hora(it, zona)), Modifier.padding(top = 4.dp), fontSize = 14.sp, color = apagado) }
        val boton = botonDeAbrir(t, ui)
        if (boton == null) {
            Text(TextosPorPagar.PAGADOS_EN_LINEA_SIN_PERMISO, Modifier.padding(top = 10.dp), fontSize = 14.sp, color = apagado)
        } else {
            val tocar = sinToqueRepetido(lugar)
            Button(
                onClick = { tocar { onAbrirYCobrar(t) } },
                enabled = boton.activo,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.padding(top = 10.dp).fillMaxWidth().height(48.dp),
            ) { Text(boton.texto, fontWeight = FontWeight.Bold) }
        }
    }
}

/** P6: la marca de un folio que ya está «Listo» (READY). Con los colores del tema, nunca en rojo: no es un error. */
@Composable
private fun MarcaListo(modifier: Modifier = Modifier, texto: String = TextosPorPagar.LISTO) {
    Text(
        texto,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 10.dp, vertical = 3.dp),
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

/**
 * «Listo» con borde y «Entregado» relleno, en ese orden; un folio que ya está «Listo» (READY, P6) sólo trae «Entregado». Sin red,
 * el aviso de que vuelven con la conexión. [lugar]: lo que los mueve o los cambia ([sinToqueRepetido]).
 */
@Composable
private fun AccionesDeEntrega(
    folio: Folio,
    ui: PorPagarUi,
    ahora: Instant,
    zona: ZoneId,
    lugar: Any,
    onListo: (Folio) -> Unit,
    onEntregado: (Folio) -> Unit,
    onPrepararYa: (Folio) -> Unit,
    modifier: Modifier,
) {
    // D661 (Ruling 70): el pedido abierto que la lista ya no trae se está releyendo: ni «Listo» ni «Entregado» hasta saber cómo quedó.
    if (ui.seleccionadoActualizando && folio.orderId == ui.seleccionado?.orderId) {
        Text(TextosPorPagar.ACTUALIZANDO, modifier, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    // D661 (Ruling 36): «Devuelto», «Devolviendo…» o «No lo recogió»: se dice y no se entrega (ni «Listo» ni «Entregado»).
    // hz:a5bfc2b4:D1: uno pagado que espera su hora tampoco: sólo se puede adelantar.
    if (!sePuedeEntregar(folio)) {
        val marca = folio.marca
        if (marca != null) MarcaListo(modifier, texto = marca.texto) else BotonPrepararYa(folio, ui, ahora, zona, lugar, onPrepararYa, modifier)
        return
    }
    val sinConexion = ui.folios.sinConexion
    when {
        // Permisos 4d-2: sin `orders:update` también se ven; el toque pide el PIN de un gerente.
        muestraListoYEntregado(sinConexion) -> {
            val ocupado = folio.orderId in ui.ocupados
            val tocar = sinToqueRepetido(lugar)
            Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (muestraBotonListo(folio, sinConexion)) OutlinedButton(
                    onClick = { tocar { onListo(folio) } },
                    enabled = !ocupado,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f).height(48.dp),
                ) { Text(TextosPorPagar.LISTO, fontWeight = FontWeight.Bold) }
                Button(
                    onClick = { tocar { onEntregado(folio) } },
                    enabled = !ocupado,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f).height(48.dp),
                ) { Text(TextosPorPagar.ENTREGADO, fontWeight = FontWeight.Bold) }
            }
        }
        sinConexion ->
            Text(TextosPorPagar.ENTREGA_SIN_RED, modifier, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** hz:a5bfc2b4:D1: a qué hora sale solo uno que espera; null si no espera, o si se devolvió o se está devolviendo (lo dice su marca). */
private fun saleSoloALas(folio: Folio): Instant? = folio.salida?.sale?.takeIf { folio.marca == null }

/** hz:a5bfc2b4:D1: «Pagado · sale sola a las 08:45»; sin poder leer la lista y ya pasada su hora, que se prepare si no ha salido en otra caja. */
@Composable
private fun EstadoDeLaEspera(sale: Instant, e: EstadoDeFolios, ahora: Instant, zona: ZoneId, modifier: Modifier) {
    if (yaEsSuHoraSinRed(sale, e, ahora)) {
        Text(TextosPorPagar.ES_SU_HORA_SIN_RED, modifier, fontSize = 14.sp, color = Warning, fontWeight = FontWeight.SemiBold)
    } else {
        MarcaListo(modifier, TextosPorPagar.saleSola(cuandoSale(sale, ahora, zona)))
    }
}

/** hz:a5bfc2b4:D1: «Preparar ya» pregunta antes de mandarlo. Sin red no se ofrece y lo dice (salvo que ya diga que es su hora). */
@Composable
private fun BotonPrepararYa(
    folio: Folio, ui: PorPagarUi, ahora: Instant, zona: ZoneId, lugar: Any, onPrepararYa: (Folio) -> Unit, modifier: Modifier,
) {
    val salida = folio.salida ?: return
    val sale = salida.sale ?: return
    if (ui.folios.sinConexion) {
        if (!yaEsSuHoraSinRed(sale, ui.folios, ahora)) {
            Text(TextosPorPagar.PREPARAR_SIN_RED, modifier, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    var confirmar by remember(folio.orderId) { mutableStateOf(false) }
    // El segundo toque de «Preparar ya» tampoco contesta la pregunta que acaba de salir.
    val tocar = sinToqueRepetido(confirmar to lugar)
    OutlinedButton(
        onClick = { tocar { confirmar = true } },
        enabled = folio.orderId !in ui.ocupados,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.fillMaxWidth().height(48.dp).testTag("preparar-ya-${folio.orderId}"),
    ) { Text(TextosPorPagar.PREPARAR_YA, fontWeight = FontWeight.Bold) }
    if (confirmar) {
        AlertDialog(
            onDismissRequest = { confirmar = false },
            title = { Text(TextosPorPagar.prepararTitulo(folio.folio)) },
            text = { Text(TextosPorPagar.prepararCuerpo(diaDeLaSalida(salida, ahora, zona))) },
            dismissButton = {
                TextButton(onClick = { confirmar = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text(TextosPorPagar.NO) }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        tocar {
                            confirmar = false
                            onPrepararYa(folio)
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(TextosPorPagar.SI_PREPARAR) }
            },
        )
    }
}

// endregion

// region — el folio

@Composable
private fun FolioDetalle(
    folio: Folio,
    ui: PorPagarUi,
    ahora: Instant,
    zona: ZoneId,
    onCobrar: (Folio) -> Unit,
    onUsarSaldo: (Folio) -> Unit,
    onCancelar: (Folio) -> Unit,
    onListo: (Folio) -> Unit,
    onEntregado: (Folio) -> Unit,
    onPrepararYa: (Folio) -> Unit,
) {
    val sinConexion = ui.folios.sinConexion
    val pagado = folio.falta.signum() == 0
    // Parte 2: mientras se comprueba un cobro con saldo guardado, el folio no se toca.
    val comprobando = folio.orderId in ui.comprobandoSaldo
    // Full-testing H2: un cobro con saldo guardado sin desenlace (con o sin red).
    val saldoEnDuda = ui.saldoEnDuda(folio.orderId)
    // D12 r3: no se sabe por el almacén ilegible (no hay una solicitud de ESTE folio que comprobar).
    val saldoIlegible = saldoEnDuda && folio.orderId !in ui.saldoSinConfirmar
    val ocupado = folioOcupado(folio, ui) || comprobando
    val apagado = MaterialTheme.colorScheme.onSurfaceVariant
    // Dos toques en su renglón: el segundo cae aquí abajo, en «Cobrar» o en «Listo».
    val tocar = sinToqueRepetido(folio)
    var confirmarCancelar by remember(folio.orderId) { mutableStateOf(false) }
    // D12 r4: si el folio queda en duda con el diálogo abierto (volvió de segundo plano, se comprobó), el diálogo se cierra.
    LaunchedEffect(saldoEnDuda) { if (saldoEnDuda) confirmarCancelar = false }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            item {
                Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp)) {
                    Text(folio.nombre.orEmpty(), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    if (estaListo(folio)) MarcaListo(Modifier.padding(top = 6.dp))
                    val cuando = if (pagado) textoDePago(folio, ahora, zona)?.let { Vencimiento(it, pronto = false) } else vencimiento(folio, ahora, sinConexion, zona)
                    Row(Modifier.padding(top = 4.dp)) {
                        folio.creadoEn?.let { Text(TextosPorPagar.pidioALas(hora(it, zona)), fontSize = 14.sp, color = apagado) }
                        if (folio.creadoEn != null && cuando != null) Text(" · ", fontSize = 14.sp, color = apagado)
                        cuando?.let { TextoDeVencimiento(it) }
                    }
                    // hz:a5bfc2b4:D1: uno que espera su hora dice cuándo sale solo y para qué salida es.
                    saleSoloALas(folio)?.let { sale ->
                        EstadoDeLaEspera(sale, ui.folios, ahora, zona, Modifier.padding(top = 6.dp))
                        LineaDeSalida(folio.salida, ahora, zona)
                    }
                    // Mockup 2c·2: la clienta ya viene ligada (S14); la cajera no tiene que buscarla.
                    folio.cliente?.let { nombre ->
                        Text(
                            "● " + TextosPorPagar.conCuenta(nombre),
                            Modifier.padding(top = 6.dp),
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.tertiary,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
            items(folio.productos) { Renglon(it) }
            // Mockup 2c·2: si pidió latte y shake y el total es $69, aquí se ve por qué (en verde).
            items(folio.beneficios) { b ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(b.nombre, Modifier.weight(1f), fontSize = 15.sp, color = MaterialTheme.colorScheme.tertiary)
                    Text("−" + dinero(b.monto), fontSize = 15.sp, color = MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.SemiBold)
                }
            }
            (folio.beneficiosTotal - folio.beneficios.size).takeIf { it > 0 }?.let { mas ->
                item { Text(TextosPorPagar.yMas(mas), Modifier.padding(horizontal = 20.dp, vertical = 4.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.tertiary) }
            }
            folio.nota?.let { nota ->
                item {
                    Text(
                        buildAnnotatedString {
                            withStyle(SpanStyle(color = apagado, fontWeight = FontWeight.SemiBold)) { append(TextosPorPagar.NOTA) }
                            append(" ")
                            append(nota)
                        },
                        modifier = Modifier
                            .padding(horizontal = 20.dp, vertical = 10.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        fontSize = 14.sp,
                    )
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(TextosPorPagar.TOTAL, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(dinero(folio.total), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (folio.tieneAbono) {
                item {
                    Column(Modifier.padding(horizontal = 20.dp)) {
                        Text(TextosPorPagar.faltaDe(dinero(folio.falta), dinero(folio.total)), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(TextosPorPagar.yaPago(dinero(folio.abono)), fontSize = 14.sp, color = apagado)
                    }
                }
            }
        }

        val saldo = botonDeSaldo(ui.puedeUsarSaldo, sinConexion, pagado)
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (comprobando) {
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(TextosPorPagar.COMPROBANDO_SALDO, fontSize = 15.sp, color = apagado)
                }
            } else if (saldoEnDuda && !sinConexion && !pagado) {
                Text(
                    if (saldoIlegible) TextosPorPagar.SALDO_ILEGIBLE.cuerpo else TextosPorPagar.SALDO_SIN_CONFIRMAR.cuerpo,
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    fontSize = 14.sp,
                    color = Warning,
                    textAlign = TextAlign.Center,
                )
            }
            when {
                pagado -> AccionesDeEntrega(folio, ui, ahora, zona, lugar = folio, onListo, onEntregado, onPrepararYa, Modifier)
                // Sin red se ve lo que pidió para cobrarlo en «Cobrar», pero no hay botón de cobrar el folio.
                sinConexion -> {
                    Text(
                        textoDelFolioSinRed(saldoEnDuda, ilegible = saldoIlegible),
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        fontSize = 15.sp,
                        color = if (saldoEnDuda) Warning else apagado,
                        fontWeight = if (saldoEnDuda) FontWeight.SemiBold else FontWeight.Normal,
                        textAlign = TextAlign.Center,
                    )
                    saldo?.let { BotonDeSaldoDelFolio(it, ocupado = true, onClick = {}) }
                }
                else -> {
                    Button(
                        onClick = { tocar { onCobrar(folio) } },
                        enabled = !ocupado,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                    ) {
                        if (ocupado) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        } else {
                            Text(TextosPorPagar.cobrar(dinero(folio.falta)), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    // Parte 2 (P2): «Saldo o tarjeta de regalo», con `giftCards:redeem`.
                    saldo?.let { BotonDeSaldoDelFolio(it, ocupado = ocupado, onClick = { tocar { onUsarSaldo(folio) } }) }
                    // Lejos de «Cobrar» (20 dp) y siempre pregunta; no existe en un folio con dinero ni con un saldo sin confirmar.
                    if (muestraCancelarFolio(folio, sinConexion, saldoEnDuda = saldoEnDuda)) {
                        Spacer(Modifier.height(20.dp))
                        TextButton(
                            onClick = { tocar { confirmarCancelar = true } },
                            enabled = !ocupado,
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                        ) {
                            Text(TextosPorPagar.CANCELAR_FOLIO, color = MaterialTheme.colorScheme.error, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }

    if (confirmarCancelar) {
        val confirmar = sinToqueRepetido(folio.orderId)
        AlertDialog(
            onDismissRequest = { confirmarCancelar = false },
            title = { Text(TextosPorPagar.cancelarTitulo(folio.folio)) },
            text = { Text(TextosPorPagar.cancelarCuerpo(folio.nombre)) },
            dismissButton = {
                TextButton(onClick = { confirmarCancelar = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text(TextosPorPagar.NO) }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmar {
                            confirmarCancelar = false
                            onCancelar(folio)
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(TextosPorPagar.SI_CANCELAR, color = MaterialTheme.colorScheme.error) }
            },
        )
    }
}

@Composable
private fun Renglon(p: FolioProducto) {
    val apagado = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            Text("${p.cantidad} × ${p.nombre}", fontSize = 16.sp)
            p.extras.forEach { x -> Text(if (x.cantidad > 1) "${x.cantidad} × ${x.nombre}" else x.nombre, fontSize = 13.sp, color = apagado) }
            p.nota?.let { Text("${TextosPorPagar.NOTA} $it", fontSize = 13.sp, color = apagado) }
        }
        // R76: el precio del renglón sólo si el SERVIDOR lo manda.
        p.precioDelRenglon?.let { Text(dinero(it), fontSize = 16.sp) }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
}

// endregion

// region — piezas

/**
 * hz:24d26862:D4: quien repite un toque no acciona lo que quedó debajo de su dedo. La acción sale tras medio segundo sin toques desde que el botón SE VE
 * así: [seVeAsi] es lo que lo cambia o lo mueve; también cuenta desde que se quita la ventana que lo tapaba, y un toque ignorado lo reinicia (hay quien
 * toca en ráfaga). El botón no se apaga: parpadearía. Uso: `val tocar = sinToqueRepetido(…)` y `onClick = { tocar { … } }`.
 */
@Composable
private fun sinToqueRepetido(seVeAsi: Any): (accion: () -> Unit) -> Unit {
    val desde = remember(seVeAsi, LocalWindowInfo.current.isWindowFocused) { longArrayOf(SystemClock.uptimeMillis()) }
    return { accion ->
        val ahora = SystemClock.uptimeMillis()
        if (ahora - desde[0] >= 500) accion() else desde[0] = ahora
    }
}

/** Parte 2 (P2): el segundo botón del folio; sin red, en gris y con «Necesita conexión» debajo. */
@Composable
private fun BotonDeSaldoDelFolio(boton: BotonDeSaldo, ocupado: Boolean, onClick: () -> Unit) {
    Spacer(Modifier.height(10.dp))
    OutlinedButton(
        onClick = onClick,
        enabled = boton.activo && !ocupado,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth().height(52.dp),
    ) { Text(TextosPorPagar.SALDO_O_TARJETA, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
    boton.nota?.let {
        Text(
            it,
            Modifier.fillMaxWidth().padding(top = 4.dp),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** S14: la línea de la cuenta de la clienta, en verde; nada si el SERVIDOR no la manda. */
@Composable
private fun LineaDeLaCuenta(folio: Folio, modifier: Modifier, maxLines: Int = Int.MAX_VALUE) {
    val linea = lineaDeLaCuenta(folio) ?: return
    Text(linea, modifier, fontSize = 13.sp, color = MaterialTheme.colorScheme.tertiary, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

/** hz:a5bfc2b4:D1: para qué salida de clase es el pedido; nada en uno que no es de salida. */
@Composable
private fun LineaDeSalida(salida: Salida?, ahora: Instant, zona: ZoneId) {
    if (salida == null) return
    Text(
        lineaDeSalida(salida, ahora, zona),
        Modifier.padding(top = 4.dp),
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Full-testing H5 (mockup 2e·3): «Falta» arriba del monto de «Método de pago» cuando la cuenta ya tiene un abono. */
@Composable
fun FaltaDelCobro(folio: ComandaDeFolio?, modifier: Modifier = Modifier) {
    if (folio == null || !muestraFalta(folio)) return
    Text(TextosPorPagar.FALTA, modifier, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Mockup 2d: «Folio W7K3P · Ana» bajo el monto de «Método de pago» (PAX y Nexgo), con el folio espaciado (R61). 2e·3: «· ya pagó $X con saldo». */
@Composable
fun FolioDelCobro(folio: ComandaDeFolio, modifier: Modifier = Modifier) {
    val texto = TextosPorPagar.folioDelCobro(folio.orderNumber, folio.nombre, folio.pagadoConSaldo, folio.yaPago)
    val inicio = "Folio ".length
    Text(
        buildAnnotatedString {
            append(texto)
            addStyle(SpanStyle(letterSpacing = 0.08.em, fontWeight = FontWeight.SemiBold), inicio, inicio + folio.orderNumber.length)
        },
        modifier = modifier,
        fontSize = 15.sp,
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** El folio primero, grande y espaciado (es lo que dice la clienta); luego su nombre. */
@Composable
private fun FolioYNombre(folio: Folio, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(folio.folio, fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.08.em)
        Spacer(Modifier.width(8.dp))
        Text(folio.nombre.orEmpty(), fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TextoDeVencimiento(v: Vencimiento) {
    Text(
        v.texto,
        fontSize = 14.sp,
        // Ámbar con 5 min o menos; nunca rojo.
        color = if (v.pronto) Warning else MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = if (v.pronto) FontWeight.SemiBold else FontWeight.Normal,
    )
}

@Composable
internal fun Tarjeta(onClick: (() -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        content = content,
    )
}

@Composable
internal fun Buscador(
    texto: String,
    onBuscar: (String) -> Unit,
    pista: String = TextosPorPagar.BUSCAR,
    // El folio va en mayúsculas y números («W7K3P»).
    mayusculas: KeyboardCapitalization = KeyboardCapitalization.Characters,
) {
    val foco = LocalFocusManager.current
    OutlinedTextField(
        value = texto,
        onValueChange = onBuscar,
        singleLine = true,
        placeholder = { Text(pista) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = if (texto.isEmpty()) null else {
            { IconButton(onClick = { onBuscar("") }, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.Close, contentDescription = "Borrar búsqueda") } }
        },
        keyboardOptions = KeyboardOptions(capitalization = mayusculas, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { foco.clearFocus() }),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** El aviso del diseño (§11) tal cual. La lista de abajo se sigue leyendo: nada se pone en gris. */
@Composable
internal fun AvisoSinConexion(cuerpo: String, titulo: String = TextosPorPagar.SIN_CONEXION_TITULO) {
    Row(
        Modifier
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Filled.CloudOff, contentDescription = null, tint = MaterialTheme.avoqadoColors.offlineOrange, modifier = Modifier.size(22.dp))
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)) {
                    append(titulo)
                }
                append(" ")
                append(cuerpo)
            },
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AvisoSinActualizar(onReintentar: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            TextosPorPagar.SIN_ACTUALIZAR,
            Modifier.weight(1f),
            fontSize = 14.sp,
            color = MaterialTheme.avoqadoColors.offlineOrange,
        )
        TextButton(onClick = onReintentar, modifier = Modifier.heightIn(min = 48.dp)) { Text(TextosPorPagar.REINTENTAR) }
    }
}

@Composable
private fun Encabezado(texto: String) {
    Text(
        texto,
        Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun TextoDeSeccion(texto: String) {
    Text(
        texto,
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        fontSize = 15.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun Vacio(titulo: String, ayuda: String) {
    Column(Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, top = 60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(titulo, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(ayuda, fontSize = 15.sp, lineHeight = 22.sp, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SinResultados(texto: String, hayMas: Boolean) =
    Vacio(TextosPorPagar.sinResultados(texto), if (hayMas) TextosPorPagar.PUEDE_HABER_MAS else TextosPorPagar.SIN_RESULTADOS_AYUDA)

@Composable
internal fun Cargando(texto: String = TextosPorPagar.LEYENDO) {
    Column(Modifier.fillMaxWidth().padding(top = 100.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text(texto, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun NoSePudoCargar(onReintentar: () -> Unit, texto: String = TextosPorPagar.NO_SE_PUDO_CARGAR) {
    Column(Modifier.fillMaxWidth().padding(top = 80.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(texto, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onReintentar, modifier = Modifier.heightIn(min = 48.dp)) { Text(TextosPorPagar.REINTENTAR) }
    }
}

private fun dinero(monto: BigDecimal): String = CurrencyFormatter.format(monto)

private fun cuantos(folio: Folio): Int = folio.productos.sumOf { it.cantidad }

// endregion

// region — vistas previas (PAX A910S, 360×640)

private val AHORA_PREVIA = Instant.parse("2026-11-06T16:30:00Z")

private fun folioDePrueba(id: String, nombre: String, total: String, falta: String = total, minutos: Long = 22, pagado: Boolean = false) = Folio(
    orderId = id, onlineOrderId = null, folio = id, estado = if (pagado) "ACCEPTED" else "PENDING_ACCEPTANCE", nombre = nombre,
    telefono = null, nota = "sin azúcar, por favor", creadoEn = AHORA_PREVIA.minusSeconds(600), venceEn = AHORA_PREVIA.plusSeconds(minutos * 60),
    pagadoEn = if (pagado) AHORA_PREVIA.minusSeconds(1500) else null, total = BigDecimal(total), falta = BigDecimal(falta),
    estadoDePago = null, necesitaImprimir = false,
    productos = listOf(
        FolioProducto("Latte", 1, null, listOf(FolioModificador("Leche de almendra", 1)), total = BigDecimal("65.00")),
        FolioProducto("Shake de proteína", 1, null, emptyList(), total = BigDecimal("69.00")),
    ),
)

private fun uiDePrueba(sinConexion: Boolean = false, seleccionado: Folio? = null): PorPagarUi {
    val porPagar = listOf(
        folioDePrueba("W9D5F", "Pau", "95.00", minutos = 3),
        folioDePrueba("W4R9T", "Sofía", "185.00", falta = "85.00"),
        folioDePrueba("W7K3P", "Ana", "134.00"),
    )
    val porEntregar = listOf(folioDePrueba("W8M2C", "Leo", "69.00", falta = "0.00", pagado = true))
    return PorPagarUi(
        folios = EstadoDeFolios(
            showTile = true, counts = ConteoDeFolios(3, 1), porPagar = porPagar, porEntregar = porEntregar,
            sinConexion = sinConexion, actualizadoEnMs = AHORA_PREVIA.toEpochMilli() - 120_000,
        ),
        porPagar = porPagar, porEntregar = porEntregar, numeroPorPagar = 3, numeroPorEntregar = 1,
        puedeEntregar = true, seleccionado = seleccionado,
    )
}

@Composable
private fun Previa(ui: PorPagarUi) = AvoqadoTheme(darkTheme = true) {
    PorPagarContenido(
        ui, AHORA_PREVIA.toEpochMilli(), ZoneOffset.ofHours(-6), {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        onAbrirYCobrar = {}, onYaLlego = {}, onCancelarGuardado = {}, onCargarMasAlLlegar = {},
        onCobrarConElTotalNuevo = { _ -> }, onNoCobrarElTotalNuevo = {}, onPrepararYa = {},
    )
}

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PreviaLista() = Previa(uiDePrueba())

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PreviaSinRed() = Previa(uiDePrueba(sinConexion = true))

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PreviaFolio() = Previa(uiDePrueba(seleccionado = folioDePrueba("W7K3P", "Ana", "134.00")))

/** Mockup 2c·2: un folio con premio, con «Saldo o tarjeta de regalo». */
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PreviaFolioConPremio() = Previa(
    uiDePrueba(
        seleccionado = folioDePrueba("W7K3P", "Ana López", "69.00").copy(
            cliente = "Ana L.",
            beneficios = listOf(BeneficioDeFolio("Café gratis (premio de Ana)", BigDecimal("65.00"))),
            beneficiosTotal = 1,
        ),
    ).copy(puedeUsarSaldo = true),
)

/** D661: suena un pagado en línea (arriba, con «Abrir y cobrar»; otro lo cobra otra caja) y uno de «Por entregar» se está devolviendo. */
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PreviaPagadosEnLinea() {
    val base = uiDePrueba()
    Previa(
        base.copy(
            tarjetasPorAbrir = listOf(
                TarjetaPorAbrir("t1", "W5GZD", "Ana N.", BigDecimal("250.50"), AHORA_PREVIA.minusSeconds(120), cobrando = false),
                TarjetaPorAbrir("t2", "W6H2J", "Luis", BigDecimal("89.00"), AHORA_PREVIA.minusSeconds(60), cobrando = true),
            ),
            porEntregar = base.porEntregar.map { it.copy(marca = MarcaDeCierre.DEVOLVIENDO) },
        ),
    )
}

/** hz:be9ff982:D1: los ya pagados en línea (pagado, sin confirmar, vencido y vencido sin confirmar) y uno guardado, en la PAX (360×640). */
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PreviaPagadosAlLlegar() {
    fun g(folio: String, nombre: String, orderId: String?, pagado: Boolean = false, d: DesenlaceDeGuardado? = null) = Guardado(
        guardadoId = if (orderId == null) "g1" else null, folio = folio, nombre = nombre, total = BigDecimal("84.00"),
        productos = listOf(FolioProducto("Café americano", 2, null, emptyList())),
        valeHasta = null, abrimos = null, creadoEn = null, desenlace = d, orderId = orderId, pagado = pagado,
    )
    Previa(
        uiDePrueba().copy(
            alLlegar = listOf(
                g("W4K7", "Ana", "o1", pagado = true), g("W5M2", "Leo", "o2"),
                g("W6P3", "Sofía", "o3", pagado = true, d = DesenlaceDeGuardado.VENCIDO),
                g("W7Q9", "Luz", "o4", d = DesenlaceDeGuardado.VENCIDO), g("W8R4", "Eva", null),
            ),
            numeroAlLlegar = 5, seccionAlLlegar = true,
        ),
    )
}

/** «Se prepara al llegar»: un pedido por llegar, uno vencido y uno cancelado (360×640, con su nota). */
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PreviaAlLlegar() {
    fun g(id: String, nombre: String, d: DesenlaceDeGuardado? = null) = Guardado(
        guardadoId = "g$id", folio = id, nombre = nombre, total = BigDecimal("84.00"),
        productos = listOf(FolioProducto("Café americano", 2, null, emptyList()), FolioProducto("Pan", 1, null, emptyList())),
        valeHasta = null, abrimos = null, creadoEn = null, desenlace = d,
    )
    Previa(
        uiDePrueba().copy(
            alLlegar = listOf(g("W4K7", "Ana"), g("W5M2", "Leo", DesenlaceDeGuardado.VENCIDO), g("W6P3", "Sofía", DesenlaceDeGuardado.CANCELADO)),
            numeroAlLlegar = 1, seccionAlLlegar = true,
        ),
    )
}

/** hz:a5bfc2b4:D1: para la salida de su clase, por llegar y por pagar (sin «Vence en…» si falta más de media hora), en la PAX (360×640). */
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PreviaDeSalida() {
    val salida = Salida(AHORA_PREVIA.plusSeconds(81_000), "Pilates reformer para principiantes")
    val base = uiDePrueba()
    Previa(
        base.copy(
            porPagar = listOf(folioDePrueba("W7K3P", "Ana", "134.00", minutos = 90).copy(esDeSalida = true, salida = salida)),
            alLlegar = listOf(
                Guardado(
                    guardadoId = "g1", folio = "W4K7", nombre = "Leo", total = BigDecimal("84.00"),
                    productos = listOf(FolioProducto("Shake de proteína", 1, null, emptyList())),
                    valeHasta = null, abrimos = null, creadoEn = null, desenlace = null, salida = salida,
                ),
            ),
            numeroPorPagar = 1, numeroAlLlegar = 1, seccionAlLlegar = true,
        ),
    )
}

/** hz:a5bfc2b4:D1: «Salen solos a su hora» debajo de «Por entregar», con su nota completa, en la PAX (360×640). */
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PreviaSalenSolos() {
    val base = uiDePrueba()
    val espera = folioDePrueba("W7K3P", "Ana", "69.00", falta = "0.00", pagado = true).copy(
        nota = "Clase cancelada: pregúntale si lo quiere. Sin azúcar, por favor", esDeSalida = true,
        salida = Salida(AHORA_PREVIA.plusSeconds(5_400), "Pilates reformer para principiantes", sale = AHORA_PREVIA.plusSeconds(4_500)),
    )
    Previa(base.copy(porPagar = emptyList(), numeroPorPagar = 0, porEntregar = base.porEntregar + espera, numeroEnEspera = 1))
}

/** Rumbo A: «Ya llegó» que no se pudo confirmar, en la PAX (360×640): el texto largo parte en renglones y sólo trae «Entendido». */
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PreviaLlegadaSinConfirmar() = Previa(uiDePrueba().copy(aviso = TextosPorPagar.noSePudoConfirmarLlegada("W4K7")))

/** Sin red: «Saldo o tarjeta de regalo» en gris con «Necesita conexión». */
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PreviaFolioSinRedClara() = AvoqadoTheme(darkTheme = false) {
    PorPagarContenido(
        uiDePrueba(sinConexion = true, seleccionado = folioDePrueba("W7K3P", "Ana", "134.00")).copy(puedeUsarSaldo = true),
        AHORA_PREVIA.toEpochMilli(), ZoneOffset.ofHours(-6), {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        onAbrirYCobrar = {}, onYaLlego = {}, onCancelarGuardado = {}, onCargarMasAlLlegar = {},
        onCobrarConElTotalNuevo = { _ -> }, onNoCobrarElTotalNuevo = {}, onPrepararYa = {},
    )
}

// endregion
