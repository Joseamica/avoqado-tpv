package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.features.tables.domain.EsperaDeMesa
import com.jaac.avoqado_tpv.features.tables.domain.NivelDeEspera
import com.jaac.avoqado_tpv.features.tables.domain.acomodarMesas
import com.jaac.avoqado_tpv.features.tables.domain.cuadricula
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.FloorElement
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.personas
import com.jaac.avoqado_tpv.features.tables.domain.ordenDeMesas

/** Cuántas fichas van en un renglón cuando no tienen un lugar en el plano. */
internal const val FICHAS_POR_RENGLON = 4

/**
 * hz:9a3fa1e1:D4: el plano de UN área, como la acomodó el DUEÑO en el DASHBOARD. De sólo lectura. Las mesas nunca se enciman
 * ([acomodarMesas]) y, si no caben, se desliza. Las que el dueño no ha acomodado van debajo: ninguna se queda sin salir.
 */
@Composable
internal fun PlanoDeMesas(
    mesas: List<DiningTable>,
    elementos: List<FloorElement>,
    activeSessionTableId: String?,
    esperaDe: (DiningTable) -> EsperaDeMesa?,
    onTableClick: (DiningTable) -> Unit,
    modifier: Modifier = Modifier,
) {
    val (conLugar, sinLugar) = remember(mesas) {
        mesas.sortedWith(compareBy(ordenDeMesas) { it.number }).partition { it.hasPosition }
    }
    val cuadros = cuadricula(mesas.firstNotNullOfOrNull { it.areaFloorShape })
    BoxWithConstraints(modifier) {
        val ancho = maxWidth - Spacing.Space2 * 2
        // Si hay mesas sin acomodar, se asoman abajo: así se ve que falta deslizar.
        val alto = (maxHeight - Spacing.Space2 * 2 - (if (sinLugar.isEmpty()) 0.dp else 96.dp)).coerceAtLeast(200.dp)
        // Sólo lo que cambia el lugar: un importe o un tiempo nuevos no vuelven a acomodar nada.
        val lugares = conLugar.map { listOf(it.id, it.positionX, it.positionY, it.shape, it.rotation, it.width, it.height, it.areaFloorShape) }
        val acomodo = remember(lugares, ancho, alto) { acomodarMesas(conLugar, ancho.value, alto.value) }

        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.Space2)) {
            if (conLugar.isNotEmpty()) {
                Box(Modifier.fillMaxWidth().height(acomodo.alto.dp)) {
                    ElementosDelPlano(elementos, cuadros, Modifier.fillMaxWidth().height(alto))
                    conLugar.forEach { mesa ->
                        val lugar = acomodo.lugares.getValue(mesa.id)
                        TableChip(
                            table = mesa,
                            isMySession = mesa.id == activeSessionTableId,
                            espera = esperaDe(mesa),
                            onClick = { onTableClick(mesa) },
                            modifier = Modifier.offset(lugar.x.dp, lugar.y.dp).size(lugar.ancho.dp, lugar.alto.dp),
                            redonda = mesa.shape == "ROUND",
                        )
                    }
                }
            }
            if (sinLugar.isNotEmpty()) {
                if (conLugar.isNotEmpty()) TituloDeGrupo("Sin acomodar")
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.Space2)) {
                    sinLugar.chunked(FICHAS_POR_RENGLON).forEach { RenglonDeFichas(it, 64.dp, activeSessionTableId, esperaDe, onTableClick) }
                }
            }
        }
    }
}

@Composable
internal fun TituloDeGrupo(texto: String) {
    Text(
        text = texto,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = Spacing.Space2, bottom = Spacing.Space1),
    )
}

/** Hasta [FICHAS_POR_RENGLON] fichas del mismo ancho: las libres en la lista y las que el DUEÑO no ha acomodado en el plano. */
@Composable
internal fun RenglonDeFichas(
    mesas: List<DiningTable>,
    alto: Dp,
    activeSessionTableId: String?,
    esperaDe: (DiningTable) -> EsperaDeMesa?,
    onTableClick: (DiningTable) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Space2)) {
        mesas.forEach { mesa ->
            TableChip(mesa, mesa.id == activeSessionTableId, esperaDe(mesa), { onTableClick(mesa) }, Modifier.weight(1f).height(alto))
        }
        repeat(FICHAS_POR_RENGLON - mesas.size) { Spacer(Modifier.weight(1f)) }
    }
}

/** Una mesa: su número y, abajo, lo que debe y lo que lleva o, si está libre, para cuántas personas es. */
@Composable
internal fun TableChip(
    table: DiningTable,
    isMySession: Boolean,
    espera: EsperaDeMesa?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    redonda: Boolean = false,
) {
    val status = table.displayStatus()
    val colores = coloresDeMesa(status, espera?.nivel)
    val shape = if (redonda) CircleShape else RoundedCornerShape(10.dp)

    // La letra no crece con la del aparato: la ficha tampoco, y el tiempo (el último renglón) quedaría fuera.
    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1f)) {
        Column(
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = modifier
                .then(if (isMySession) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
                // 1 dp libre: dos mesas pegadas del mismo color no se ven como una sola, ni el aro de «Tu mesa» se pierde en una mesa clara.
                .padding(if (isMySession) 3.dp else 1.dp)
                .clip(shape)
                .background(colores.relleno)
                .border(2.5.dp, colores.borde, shape)
                .clickable(role = Role.Button, onClick = onClick),
        ) {
            Text(
                text = table.number,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = letraDelNumero(table.number), lineHeight = 18.sp),
                fontWeight = FontWeight.Bold,
                color = colores.letra,
                softWrap = false,
                overflow = TextOverflow.Visible,
            )
            val cuenta = table.primaryCheck
            val importe = when {
                // hz:ad478f92:D3: una cuenta salió de aquí sin confirmar: dice a dónde se fue, también si queda otra (Codex B r2 #7).
                table.enTraslado -> table.avisoDeTraslado()?.replaceFirst(" ", "\n")
                // Con más de una (la que la terminal abrió sin red queda aparte, D85), el total de una sola escondía la otra.
                table.openChecks.size > 1 -> "${table.openChecks.size} cuentas"
                // hz:d9cc7052:D2: con un abono, lo que falta, en dos renglones (no caben en uno).
                cuenta != null && cuenta.diceRestante -> "Restante\n${cuenta.porCobrarDisplay}"
                cuenta != null -> cuenta.porCobrarDisplay
                status == TableDisplayStatus.FREE -> null
                else -> status.label()
            }
            val textoChico = listOfNotNull(importe, espera?.texto).joinToString("\n")
            if (textoChico.isEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clearAndSetSemantics { contentDescription = "Libre, para ${personas(table.capacity)}" },
                ) {
                    Icon(Icons.Default.Groups, contentDescription = null, tint = colores.letraChica, modifier = Modifier.size(16.dp))
                    Text(" ${table.capacity}", style = MaterialTheme.typography.labelMedium, color = colores.letraChica)
                }
            } else {
                Text(
                    text = textoChico,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = letraDeLaFicha(textoChico), lineHeight = 12.sp, letterSpacing = 0.sp),
                    color = colores.letraChica,
                    textAlign = TextAlign.Center,
                    softWrap = false,
                    // El renglón se dibuja completo aunque mida un pixel más que su caja: el último dígito nunca sale mordido.
                    overflow = TextOverflow.Visible,
                )
            }
        }
    }
}

/**
 * Paredes, barras, zonas, puertas y letreros, debajo de las mesas y con los tonos del POS de ANDROID. Se estiran con el área, igual que los
 * lugares de las mesas. No se tocan ni se leen en voz alta.
 */
@Composable
private fun ElementosDelPlano(elementos: List<FloorElement>, cuadros: Pair<Int, Int>, modifier: Modifier) {
    if (elementos.isEmpty()) return
    val medidor = rememberTextMeasurer()
    val tinta = MaterialTheme.colorScheme.onSurfaceVariant
    val fondoDeZona = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
    val letra = MaterialTheme.typography.labelMedium.copy(color = tinta)
    Canvas(modifier.clearAndSetSemantics {}) {
        val cuadro = Size(size.width / cuadros.first, size.height / cuadros.second)
        val contorno = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
        val linea = tinta.copy(alpha = 0.5f)
        fun deTipo(tipo: String) = elementos.filter { it.type == tipo }
        fun cajaDe(elemento: FloorElement) =
            elemento.enCuadros(cuadros).let { Rect(it.left * cuadro.width, it.top * cuadro.height, it.right * cuadro.width, it.bottom * cuadro.height) }

        deTipo("SERVICE_AREA").forEach {
            val caja = cajaDe(it)
            drawRoundRect(fondoDeZona, caja.topLeft, caja.size, CornerRadius(8.dp.toPx()))
            drawRoundRect(linea, caja.topLeft, caja.size, CornerRadius(8.dp.toPx()), contorno)
        }
        // Todas en un solo trazo: donde dos barras se cruzan no se ve más oscuro.
        drawPath(Path().apply { deTipo("BAR_COUNTER").forEach { addRect(cajaDe(it)) } }, tinta.copy(alpha = 0.28f))
        (deTipo("SERVICE_AREA") + deTipo("BAR_COUNTER")).forEach { zona ->
            zona.label?.trim()?.ifBlank { null }?.let { nombreAlCentro(medidor.measure(it, letra, softWrap = false), cajaDe(zona)) }
        }
        deTipo("WALL").forEach {
            drawLine(
                color = tinta.copy(alpha = 0.55f),
                start = Offset(it.positionX * size.width, it.positionY * size.height),
                end = Offset((it.endX ?: it.positionX) * size.width, (it.endY ?: it.positionY) * size.height),
                strokeWidth = 4.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
        deTipo("DOOR").forEach { puerta ->
            // Acostada: la bisagra abajo a la izquierda y la hoja sube. Parada: la bisagra arriba a la izquierda y la hoja sale a la derecha.
            val lados = puerta.enCuadros(cuadros).size
            val acostada = lados.width >= lados.height
            val hoja = Size(lados.maxDimension * cuadro.width, lados.maxDimension * cuadro.height)
            val caja = cajaDe(puerta)
            val bisagra = if (acostada) caja.bottomLeft else caja.topLeft
            rotate(if (puerta.rotation.mod(360) >= 180) 180f else 0f, caja.center) {
                drawLine(linea, bisagra, bisagra + if (acostada) Offset(0f, -hoja.height) else Offset(hoja.width, 0f), 2.dp.toPx())
                drawArc(
                    color = linea,
                    startAngle = if (acostada) -90f else 0f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = bisagra - Offset(hoja.width, hoja.height),
                    size = hoja * 2f,
                    style = contorno,
                )
            }
        }
        deTipo("LABEL").forEach { letrero ->
            letrero.label?.trim()?.ifBlank { null }?.let {
                drawText(medidor.measure(it, letra, softWrap = false), topLeft = Offset(letrero.positionX * size.width, letrero.positionY * size.height))
            }
        }
    }
}

/** Dónde va un elemento con tamaño, en cuadros del editor. Con un cuarto de vuelta, los lados se intercambian sobre el mismo centro. */
private fun FloorElement.enCuadros(cuadros: Pair<Int, Int>): Rect {
    val suyos = Size((width ?: 0.1f) * cuadros.first, (height ?: 0.1f) * cuadros.second)
    val lados = if (rotation.mod(180) == 90) Size(suyos.height, suyos.width) else suyos
    val esquina = Offset(positionX * cuadros.first, positionY * cuadros.second)
    return Rect(esquina + Offset((suyos.width - lados.width) / 2, (suyos.height - lados.height) / 2), lados)
}

/** El nombre de una barra o una zona, en un renglón: se achica hasta caber y, en una parada y angosta, va de lado. */
private fun DrawScope.nombreAlCentro(nombre: TextLayoutResult, caja: Rect) {
    val mide = Size(nombre.size.width.toFloat(), nombre.size.height.toFloat())
    val derecho = minOf(1f, caja.width * 0.9f / mide.width, caja.height / mide.height)
    val deLado = minOf(1f, caja.height * 0.9f / mide.width, caja.width / mide.height)
    val girar = derecho < 0.8f && deLado > derecho
    val escala = if (girar) deLado else derecho
    if (escala < 0.5f) return // no se alcanzaría a leer
    withTransform({
        rotate(if (girar) -90f else 0f, caja.center)
        scale(escala, escala, caja.center)
    }) { drawText(nombre, topLeft = caja.center - Offset(mide.width / 2, mide.height / 2)) }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 532, name = "Plano de un área")
@Composable
private fun PlanoDeMesasPreview() {
    fun cuenta(total: String) = listOf(OpenCheckSummary(id = total, total = total.toBigDecimal()))
    AvoqadoTheme {
        PlanoDeMesas(
            mesas = listOf(
                DiningTable(id = "1", number = "M1", positionX = 0.1f, positionY = 0.2f, openOrders = cuenta("124.00")),
                DiningTable(id = "3", number = "M3", positionX = 0.5f, positionY = 0.2f, openOrders = cuenta("1191.00")),
                DiningTable(id = "4", number = "M4", positionX = 0.7f, positionY = 0.2f, shape = "ROUND", openOrders = cuenta("12540.00")),
                DiningTable(id = "9", number = "M9", capacity = 6, positionX = 0.4f, positionY = 0.8f, shape = "RECTANGLE", rotation = 90),
                DiningTable(id = "13", number = "M13", capacity = 8, positionX = 0.85f, positionY = 0.3f, shape = "RECTANGLE", status = "RESERVED"),
                DiningTable(id = "t", number = "Terraza 12"),
            ),
            elementos = listOf(
                FloorElement(id = "b", type = "BAR_COUNTER", positionX = 0.05f, positionY = 0.55f, width = 0.05f, height = 0.4f, label = "Barra"),
                FloorElement(id = "c", type = "SERVICE_AREA", positionX = 0.6f, positionY = 0.6f, width = 0.35f, height = 0.2f, label = "Cocina"),
                FloorElement(id = "w", type = "WALL", positionX = 0.02f, positionY = 0.02f, endX = 0.98f, endY = 0.02f),
                FloorElement(id = "d", type = "DOOR", positionX = 0.7f, positionY = 0.9f, width = 0.075f, height = 0.04f),
            ),
            activeSessionTableId = "1",
            esperaDe = { if (it.hasOpenCheck) EsperaDeMesa(83, NivelDeEspera.NARANJA) else null },
            onTableClick = {},
        )
    }
}
