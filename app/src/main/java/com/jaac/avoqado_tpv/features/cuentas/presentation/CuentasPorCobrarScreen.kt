package com.jaac.avoqado_tpv.features.cuentas.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.util.CurrencyFormatter
import com.jaac.avoqado_tpv.features.cuentas.data.CuentaPorCobrar
import com.jaac.avoqado_tpv.features.cuentas.data.CuentaPorSubir
import com.jaac.avoqado_tpv.features.onlineorders.presentation.AvisoSinConexion
import com.jaac.avoqado_tpv.features.onlineorders.presentation.Buscador
import com.jaac.avoqado_tpv.features.onlineorders.presentation.Cargando
import com.jaac.avoqado_tpv.features.onlineorders.presentation.NoSePudoCargar
import com.jaac.avoqado_tpv.features.onlineorders.presentation.Tarjeta
import com.jaac.avoqado_tpv.features.onlineorders.presentation.Vacio
import com.jaac.avoqado_tpv.features.onlineorders.presentation.cuandoSale
import com.jaac.avoqado_tpv.features.payment.domain.model.OrderNumberFormatter
import com.jaac.avoqado_tpv.features.permissions.presentation.rememberMotivoSinPermisoDeCobrar
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * hz:0e9fdf20:D11: «Cuentas por cobrar» (Inicio). Un renglón por cuenta con lo que falta; «Cobrar» la relee y abre el cobro de siempre.
 * Mientras se ve, la lista se mantiene al día sola; al volver del cobro se lee otra vez.
 */
@Composable
fun CuentasPorCobrarScreen(
    onBack: () -> Unit,
    /** Abre el cobro de siempre; suspende hasta que el lector está listo («Cobrar» sigue ocupado mientras). */
    onCobrar: suspend (CuentaPorCobrar) -> Unit,
    /** Abre «Cobrar», que restaura la venta que regresó. */
    onRegresarACobrar: () -> Unit,
    viewModel: CuentasPorCobrarViewModel = hiltViewModel(),
) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val cicloDeVida = LocalLifecycleOwner.current
    LaunchedEffect(cicloDeVida) { cicloDeVida.repeatOnLifecycle(Lifecycle.State.RESUMED) { viewModel.mantenerAlDia() } }
    CuentasPorCobrarContenido(
        ui = ui,
        ahora = Instant.now(),
        zona = remember { viewModel.zona },
        cosa = remember { viewModel.cosa },
        sinPermiso = rememberMotivoSinPermisoDeCobrar(),
        onBack = onBack,
        onBuscar = viewModel::buscar,
        onReintentar = { viewModel.cargar() },
        onCobrar = { cuenta -> scope.launch { viewModel.cobrar(cuenta, onCobrar) } },
        onCerrarAviso = viewModel::cerrarAviso,
        onRegresar = { cuenta -> scope.launch { viewModel.regresarACobrar(cuenta, onRegresarACobrar) } },
        onEntendida = viewModel::entendida,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CuentasPorCobrarContenido(
    ui: CuentasUi,
    ahora: Instant,
    zona: ZoneId,
    /** «cita» o «reserva», según el giro. */
    cosa: String,
    /** Por qué quien tiene la sesión no puede empezar un cobro; null = sí puede. */
    sinPermiso: String?,
    onBack: () -> Unit,
    onBuscar: (String) -> Unit,
    onReintentar: () -> Unit,
    onCobrar: (CuentaPorCobrar) -> Unit,
    onCerrarAviso: () -> Unit,
    onRegresar: (CuentaPorSubir) -> Unit = {},
    onEntendida: (CuentaPorSubir) -> Unit = {},
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(TextosDeCuentas.TITULO, fontWeight = FontWeight.Medium) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Atrás")
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner)) {
            val sinConexion = ui.falla == TextosDeCuentas.SIN_CONEXION
            if (sinConexion) AvisoSinConexion(TextosDeCuentas.SIN_CONEXION, TextosDeCuentas.SIN_CONEXION_TITULO)
            Buscador(ui.busqueda, onBuscar, TextosDeCuentas.BUSCAR, KeyboardCapitalization.Words)
            val cuentas = ui.cuentas
            val lista = rememberLazyListState()
            // La que acaba de subir entra hasta arriba, y la lista conserva el renglón que se veía: quedaba escondida y parecía perdida (N86, 29-dic).
            SideEffect { if (lista.firstVisibleItemIndex == 0 && lista.firstVisibleItemScrollOffset == 0) lista.requestScrollToItem(0) }
            LazyColumn(Modifier.fillMaxSize(), lista, contentPadding = PaddingValues(bottom = 16.dp)) {
                items(ui.delAparato, key = { "aparato-${it.llave}" }) { c -> RenglonDelAparato(c, ui.abriendo, ahora, zona, onRegresar, onEntendida) }
                when {
                    // Una falla que no es la red tapa la lista: puede estar vieja y no hay aviso que lo diga.
                    ui.falla != null && (cuentas == null || !sinConexion) ->
                        item(key = "falla") { NoSePudoCargar(onReintentar, if (sinConexion) TextosDeCuentas.NO_SE_PUDO_CARGAR else ui.falla) }
                    cuentas == null -> item(key = "leyendo") { Cargando(TextosDeCuentas.LEYENDO) }
                    cuentas.isEmpty() && ui.busqueda.isNotBlank() -> item(key = "sin-resultados") {
                        Vacio(TextosDeCuentas.sinResultados(ui.busqueda.trim()), TextosDeCuentas.SIN_RESULTADOS_AYUDA)
                    }
                    cuentas.isEmpty() -> if (ui.delAparato.isEmpty()) {
                        item(key = "vacio") { Vacio(TextosDeCuentas.VACIO, TextosDeCuentas.vacioAyuda(cosa)) }
                    }
                    else -> {
                        sinPermiso?.let { item(key = "sin-permiso") { Nota(it) } }
                        items(cuentas, key = { it.id }) { c -> Renglon(c, ui.abriendo, sinPermiso == null && !sinConexion, ahora, zona, cosa, onCobrar) }
                        if (ui.total > cuentas.size) item(key = "hay-mas") { Nota(TextosDeCuentas.hayMas(cuentas.size, ui.total)) }
                    }
                }
            }
        }
    }
    ui.aviso?.let { aviso ->
        AlertDialog(
            onDismissRequest = onCerrarAviso,
            title = { Text(aviso.titulo) },
            text = { Text(aviso.cuerpo) },
            confirmButton = { TextButton(onClick = onCerrarAviso, modifier = Modifier.heightIn(min = 48.dp)) { Text("Entendido") } },
        )
    }
}

@Composable
private fun Nota(texto: String) = Text(
    texto,
    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    fontSize = 14.sp,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun Renglon(
    c: CuentaPorCobrar, abriendo: String?, sePuedeCobrar: Boolean, ahora: Instant, zona: ZoneId, cosa: String,
    onCobrar: (CuentaPorCobrar) -> Unit,
) {
    Tarjeta(onClick = null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                c.nombre ?: TextosDeCuentas.sinNombre(OrderNumberFormatter.display(c.orderNumber) ?: c.orderNumber),
                Modifier.weight(1f),
                fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(CurrencyFormatter.format(c.falta), fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            detalleDeCuenta(c, ahora, zona, cosa),
            Modifier.padding(top = 4.dp, bottom = 8.dp),
            fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
            onClick = { onCobrar(c) },
            enabled = sePuedeCobrar && abriendo == null && c.falta.signum() > 0,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("cobrar-${c.id}"),
        ) { Text(if (abriendo == c.id) TextosDeCuentas.ABRIENDO else "Cobrar ${CurrencyFormatter.format(c.falta)}", fontSize = 16.sp) }
    }
}

/** hz:ec8ddb18:D3: una de «Pagar después» que sigue en la terminal. No se cobra desde aquí: todavía no está en el SERVIDOR. */
@Composable
private fun RenglonDelAparato(
    c: CuentaPorSubir, abriendo: String?, ahora: Instant, zona: ZoneId,
    onRegresar: (CuentaPorSubir) -> Unit, onEntendida: (CuentaPorSubir) -> Unit,
) {
    Tarjeta(onClick = null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(c.nombre, Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(CurrencyFormatter.format(BigDecimal(c.totalCents).movePointLeft(2)), fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            "Abierta ${cuandoSale(Instant.ofEpochMilli(c.creadaEn), ahora, zona)}",
            Modifier.padding(top = 4.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(TextosDeCuentas.delAparato(c, ahora), Modifier.padding(top = 4.dp), fontSize = 14.sp, fontWeight = FontWeight.Medium)
        when (c.estado) {
            CuentaPorSubir.Estado.POR_SUBIR -> Unit
            CuentaPorSubir.Estado.REVISAR -> BotonDelAparato(TextosDeCuentas.ENTENDIDO, abriendo == null) { onEntendida(c) }
            CuentaPorSubir.Estado.RECHAZADA, CuentaPorSubir.Estado.CERRADA ->
                BotonDelAparato(if (abriendo == c.llave) TextosDeCuentas.REGRESANDO else TextosDeCuentas.REGRESAR, abriendo == null) { onRegresar(c) }
        }
    }
}

@Composable
private fun BotonDelAparato(texto: String, habilitado: Boolean, onClick: () -> Unit) = OutlinedButton(
    onClick = onClick, enabled = habilitado, modifier = Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(min = 48.dp),
) { Text(texto, fontSize = 16.sp) }

// Vistas previas (N86 y PAX A910S, 360×640)

private val PREVIA = listOf(
    CuentaPorCobrar("1", "ORD-1", "Ana López", Instant.parse("2026-12-25T22:30:00Z"), listOf("Corte", "Tinte"), 3, BigDecimal("1350.00"), Instant.EPOCH),
    CuentaPorCobrar("2", "ORD-1766689123456", null, null, listOf("Café americano"), 1, BigDecimal("45.00"), Instant.parse("2026-12-24T18:10:00Z")),
)

@Composable
private fun Previa(ui: CuentasUi) = AvoqadoTheme {
    CuentasPorCobrarContenido(ui, Instant.parse("2026-12-25T18:30:00Z"), ZoneOffset.ofHours(-6), "cita", null, {}, {}, {}, {}, {})
}

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PreviaLista() = Previa(CuentasUi(cuentas = PREVIA, total = 63))

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PreviaSinConexion() = Previa(CuentasUi(cuentas = PREVIA, total = 2, falla = TextosDeCuentas.SIN_CONEXION))

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PreviaVacia() = Previa(CuentasUi(cuentas = emptyList()))
