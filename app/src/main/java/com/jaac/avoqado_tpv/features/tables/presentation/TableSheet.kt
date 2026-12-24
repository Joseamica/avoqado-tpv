package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoButton
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoSecondaryButton
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.features.tables.domain.EsperaDeMesa
import com.jaac.avoqado_tpv.features.tables.domain.NivelDeEspera
import com.jaac.avoqado_tpv.features.tables.domain.etiquetaDeMesa
import com.jaac.avoqado_tpv.features.tables.domain.model.CuentaSaliendo
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.SaldoDeLaCuenta
import com.jaac.avoqado_tpv.features.tables.domain.model.personas
import com.jaac.avoqado_tpv.features.tables.domain.model.pesos

/**
 * La ventana que sale al tocar una mesa. Libre: cuántas personas son, y con ese toque se abre y entra al menú; una cuenta sin mesa pide
 * antes su nombre, que se puede dejar vacío. Con una cuenta: lo que se
 * debe y sus acciones; con varias, cuál. Todo sale del plano: se ve igual sin red.
 */
@Composable
fun TableSheet(
    table: DiningTable,
    isMySession: Boolean,
    onDismiss: () -> Unit,
    /** hz:d9cc7052:D2: lo que lleva abierta y su color; `null` = sin cuenta. */
    espera: EsperaDeMesa? = null,
    /** Con varias cuentas, lo que lleva cada una. */
    esperaDeLaCuenta: (OpenCheckSummary) -> EsperaDeMesa? = { null },
    onOpenTable: (covers: Int, nombre: String?) -> Unit = { _, _ -> },
    onViewCheck: (OpenCheckSummary) -> Unit = {},
    /** «Agregar productos», directo al menú. `null` = no se ofrece: es de otro mesero. */
    onAgregar: ((OpenCheckSummary) -> Unit)? = null,
    /** La cuenta es de otro mesero: qué sí se puede hacer aquí. `null` = no lo es. */
    avisoAjena: String? = null,
    /** hz:ad478f92:D3: «Ver cuenta en Mesa 2» de una cuenta que salió de esta mesa sin confirmar. */
    onVerCuentaTrasladada: (CuentaSaliendo) -> Unit = {},
    /** hz:d9cc7052:D2: «Cobrar $39.00» o «Cobrar»; `null` = no se ofrece (no falta nada, mesa ajena, ronda sin enviar, varias cuentas). */
    textoDeCobrar: String? = null,
    onCobrar: () -> Unit = {},
    isOpening: Boolean = false,
    openError: String? = null,
    modifier: Modifier = Modifier,
) {
    val status = table.displayStatus()
    val cuentas = table.openChecks

    HojaDeMesas(
        titulo = if (table.isTabSlot && table.isAvailable) "Abrir cuenta" else table.nombre(),
        onDismiss = onDismiss,
        modifier = modifier,
        loQueSeVe = openError, // el aviso empuja los números de «¿Cuántas personas?»
        pastillas = {
            espera?.let {
                val colores = coloresDeMesa(status, espera.nivel)
                Pastilla(espera.texto, fondo = colores.relleno, letra = colores.letra)
            }
            if (isMySession) {
                Pastilla("Tu mesa", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
            }
        },
        detalle = table.datosDeLaVentana(status).ifBlank { null },
    ) {
        if (table.isAvailable) {
            var nombre by remember { mutableStateOf("") }
            // Fijo y arriba: debajo de las personas lo tapaba el teclado, y parecía que no había pasado nada.
            openError?.let {
                Text(it, Modifier.padding(bottom = Spacing.Space2), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            // Con el teclado abierto no caben las cuatro filas: se deslizan.
            val filas = rememberScrollState()
            Column(Modifier.weight(1f, fill = false).desvanecidaSiSigue(filas).verticalScroll(filas)) {
                // No se apaga mientras abre: se guardaba el teclado, la hoja bajaba y el segundo toque en las personas la cerraba.
                // Lo que se escriba ya no va con la cuenta que se está abriendo: no se acepta.
                if (table.isTabSlot) NombreDeLaCuenta(nombre, onNombre = { if (!isOpening) nombre = it })
                CuantasPersonas(abriendo = isOpening, onElegir = { onOpenTable(it, nombre.trim().ifEmpty { null }) })
            }
            return@HojaDeMesas
        }
        // hz:ad478f92:D3: la cuenta que salió sin confirmar: no se abre otra aquí, se llega a la misma en su mesa nueva.
        table.saliendo.orEmpty().forEach { CuentaTrasladada(table.nombreDe(it.cuenta), it, onVer = { onVerCuentaTrasladada(it) }) }
        when {
            // Varias cuentas (D85): la que la terminal abrió sin red queda aparte junto a la de otro mesero, y una separada queda junto a
            // la original. Cada una con su renglón, como el selector de cuentas de ANDROID.
            cuentas.size > 1 -> VariasCuentas(cuentas, table::nombreDe, esperaDeLaCuenta, onViewCheck)
            cuentas.size == 1 -> UnaCuenta(
                cuenta = cuentas.single(),
                avisoAjena = avisoAjena,
                textoDeCobrar = textoDeCobrar,
                onCobrar = onCobrar,
                onAgregar = onAgregar,
                onVerCuenta = onViewCheck,
            )
            // Ni libre ni con cuenta ni moviéndose: reservada. El mismo texto que ANDROID; el SERVIDOR no la deja abrir de otra forma.
            !table.enTraslado -> Text(
                text = "Mesa reservada — se abre desde el check-in de la reservación.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** Cómo se llama en la lista y en su ventana: la mesa o, en un lugar de barra, su cuenta («Juan»). Sin internet dos aparatos toman el mismo lugar: «Juan · Ana». */
internal fun DiningTable.nombre(): String =
    openChecks.mapNotNull { it.name?.trim()?.ifBlank { null } }.distinct().takeIf { isTabSlot && it.isNotEmpty() }?.joinToString(" · ")
        ?: etiquetaDeMesa(number)

/** Debajo del nombre: dónde está y cómo se llama la cuenta; en otro renglón, cuántos son y quién la atiende (lo que haya). */
private fun DiningTable.datosDeLaVentana(status: TableDisplayStatus): String {
    val cuenta = openChecks.singleOrNull()
    val donde = listOfNotNull(
        etiquetaDeMesa(number).takeIf { it != nombre() || (isTabSlot && isAvailable) }, // libre, el título es «Abrir cuenta»
        areaName?.trim()?.ifBlank { null },
        cuenta?.name?.trim()?.ifBlank { null }?.takeIf { !isTabSlot },
        "${openChecks.size} cuentas".takeIf { openChecks.size > 1 },
        ((if (diceRestante) "Restante " else "") + openChecksTotalDisplay).takeIf { openChecks.size > 1 },
        status.label().takeIf { openChecks.isEmpty() && !enTraslado && !isTabSlot },
    )
    val quienes = listOfNotNull(
        cuenta?.covers?.takeIf { it > 0 }?.let { personas(it) },
        cuenta?.waiterName?.trim()?.ifBlank { null }?.let { "Atiende ${nombreCorto(it)}" },
    )
    return listOf(donde, quienes).filter { it.isNotEmpty() }.joinToString("\n") { it.joinToString(" · ") }
}

@Composable
private fun Pastilla(texto: String, fondo: Color, letra: Color) {
    Text(
        text = texto,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = letra,
        modifier = Modifier.background(fondo, RoundedCornerShape(50)).padding(horizontal = Spacing.Space2, vertical = 2.dp),
    )
}

/** hz:d5513640:D2: como «+ Abrir cuenta» del POS. Sin nombre, un bar lleno sólo veía «Barra 7», «Barra 8»… */
@Composable
private fun NombreDeLaCuenta(nombre: String, onNombre: (String) -> Unit) {
    OutlinedTextField(
        value = nombre,
        onValueChange = { onNombre(it.take(LARGO_DEL_NOMBRE)) },
        label = { Text("Nombre (opcional)") },
        placeholder = { Text("Juan") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.Space4),
    )
}

/** Un toque abre la mesa con esas personas. Si se equivocó, se corrige en «Ver cuenta» › ⋮ › «Nombre y personas». */
@Composable
private fun CuantasPersonas(abriendo: Boolean, onElegir: (Int) -> Unit) {
    var tocada by rememberSaveable { mutableStateOf<Int?>(null) }

    Text(text = if (abriendo) "Abriendo…" else "¿Cuántas personas?", style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(Spacing.Space2))
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Space2)) {
        (1..MAX_PERSONAS).chunked(5).forEach { renglon ->
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Space2)) {
                renglon.forEach { cuantas ->
                    val elegida = abriendo && cuantas == tocada
                    OpcionElegible(
                        elegida = elegida,
                        onClick = {
                            tocada = cuantas
                            onElegir(cuantas)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .alpha(if (abriendo && !elegida) 0.4f else 1f)
                            .semantics { contentDescription = personas(cuantas) },
                        enabled = !abriendo,
                    ) {
                        Box(contentAlignment = Alignment.Center) { Text("$cuantas", style = MaterialTheme.typography.titleMedium) }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnaCuenta(
    cuenta: OpenCheckSummary,
    avisoAjena: String?,
    textoDeCobrar: String?,
    onCobrar: () -> Unit,
    onAgregar: ((OpenCheckSummary) -> Unit)?,
    onVerCuenta: (OpenCheckSummary) -> Unit,
) {
    Surface(shape = CardDefaults.shape, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = Spacing.Space4, vertical = Spacing.Space3)) {
            // hz:d9cc7052:D2: con un abono, los mismos tres renglones de «Ver cuenta» (el Total es la cuenta completa; founder, 19-oct).
            // Aquí sí caben los números del SERVIDOR aunque falte subir algo: se dice abajo.
            val delServidor = cuenta.copy(faltaSubir = false)
            val saldo = cuenta.saldo?.takeIf { delServidor.diceRestante }
            if (saldo == null) {
                RenglonDelSaldo("Total", delServidor.porCobrarDisplay, destacado = true)
            } else {
                RenglonDelSaldo("Total", pesos(saldo.total))
                if (saldo.pagado.signum() > 0) RenglonDelSaldo("Ya pagado", "-${pesos(saldo.pagado)}")
                RenglonDelSaldo("Restante", pesos(saldo.restante), destacado = true)
            }
        }
    }
    listOfNotNull(TOTAL_SIN_LO_DE_LA_COLA.takeIf { cuenta.faltaSubir }, avisoAjena).forEach {
        Text(
            text = it,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Spacing.Space2),
        )
    }
    Spacer(Modifier.height(Spacing.Space3))
    // Una sola acción fuerte: «Cobrar»; si no se ofrece, la que sigue.
    if (textoDeCobrar != null) {
        AvoqadoButton(textoDeCobrar, onClick = onCobrar, fullWidth = true)
        Spacer(Modifier.height(Spacing.Space2))
    }
    // Del mismo alto aunque uno necesite dos renglones (letra grande).
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.Space2)) {
        val alto = Modifier.fillMaxHeight()
        onAgregar?.let {
            Boton("Agregar productos", fuerte = textoDeCobrar == null, onClick = { it(cuenta) }, modifier = alto.weight(1.35f))
        }
        Boton("Ver cuenta", fuerte = textoDeCobrar == null && onAgregar == null, onClick = { onVerCuenta(cuenta) }, modifier = alto.weight(1f))
    }
}

@Composable
private fun Boton(texto: String, fuerte: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (fuerte) AvoqadoButton(texto, onClick, modifier) else AvoqadoSecondaryButton(texto, onClick, modifier)
}

@Composable
private fun CuentaTrasladada(nombre: String, saliendo: CuentaSaliendo, onVer: () -> Unit) {
    val destino = etiquetaDeMesa(saliendo.destinoNumero)
    Text(text = nombre, style = MaterialTheme.typography.titleMedium)
    Text(
        text = if (saliendo.actualizando) "Actualizando mesas…" else "Se movió a $destino sin internet. Se confirma al volver la conexión.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    // Ya subió o se rechazó: hasta que llegue el plano no se sabe en cuál de las dos está (Codex B r1 H5).
    if (!saliendo.actualizando) {
        AvoqadoButton("Ver cuenta en $destino", onClick = onVer, modifier = Modifier.padding(top = Spacing.Space3), fullWidth = true)
    }
    Spacer(Modifier.height(Spacing.Space4))
}

@Composable
private fun RenglonDelSaldo(etiqueta: String, monto: String, destacado: Boolean = false) {
    val estilo = if (destacado) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyMedium
    val color = if (destacado) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    val peso = if (destacado) FontWeight.Bold else FontWeight.Normal
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(text = etiqueta, style = estilo, fontWeight = peso, color = color)
        Text(text = monto, style = estilo, fontWeight = peso, color = color, softWrap = false)
    }
}

/** La mesa con más de una cuenta abierta: un renglón tocable por cuenta. */
@Composable
private fun ColumnScope.VariasCuentas(
    cuentas: List<OpenCheckSummary>,
    nombreDe: (OpenCheckSummary) -> String,
    esperaDeLaCuenta: (OpenCheckSummary) -> EsperaDeMesa?,
    onViewCheck: (OpenCheckSummary) -> Unit,
) {
    Column(
        modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(Spacing.Space2),
    ) {
        cuentas.forEach { cuenta -> RenglonDeCuenta(nombreDe(cuenta), cuenta, esperaDeLaCuenta(cuenta), onClick = { onViewCheck(cuenta) }) }
    }
    Text(
        text = "Toca la cuenta que quieres ver o cobrar.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = Spacing.Space3),
    )
}

@Composable
private fun RenglonDeCuenta(nombre: String, cuenta: OpenCheckSummary, espera: EsperaDeMesa?, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CardDefaults.shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.Space4, vertical = Spacing.Space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(nombre, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                QuienYCuanto(
                    quien = cuenta.waiterName,
                    cuanto = listOfNotNull(cuenta.productosDisplay.ifEmpty { null }, espera?.texto),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(Spacing.Space2))
            Importe(cuenta.porCobrarDisplay, restante = cuenta.diceRestante, colorDelRotulo = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * «María González» → «María G.», igual en toda Mesas: junto a las personas y el tiempo, el nombre completo salía cortado («María Gonz…»).
 * Con un espacio que no se parte: la «G.» se quedaba sola en el renglón de abajo.
 */
internal fun nombreCorto(nombre: String): String {
    val partes = nombre.trim().split(Regex("\\s+"))
    return partes.first() + partes.getOrNull(1)?.let { "\u00A0${it.first()}." }.orEmpty()
}

/** «María G. · 4 personas · 2 h 41». Si no cabe en un renglón (la letra grande del aparato), se parte después de un «·», nunca a media palabra. */
@Composable
internal fun QuienYCuanto(quien: String?, cuanto: List<String>, color: Color) {
    val partes = listOfNotNull(quien?.trim()?.ifBlank { null }?.let(::nombreCorto)) + cuanto
    if (partes.isEmpty()) return
    Text(
        text = partes.joinToString("\u00A0· ") { it.replace(' ', '\u00A0') },
        style = MaterialTheme.typography.bodyMedium,
        color = color,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Lo que se debe, a la derecha de su renglón. hz:d9cc7052:D2: con un abono es lo que falta, y lo dice arriba. */
@Composable
internal fun Importe(monto: String, restante: Boolean, colorDelRotulo: Color) {
    Column(horizontalAlignment = Alignment.End) {
        if (restante) Text("Restante", style = MaterialTheme.typography.labelMedium, color = colorDelRotulo)
        Text(monto, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, softWrap = false)
    }
}

fun TableDisplayStatus.label(): String = when (this) {
    TableDisplayStatus.FREE -> "Libre"
    TableDisplayStatus.OCCUPIED -> "Ocupada"
    TableDisplayStatus.RESERVED -> "Reservada"
    TableDisplayStatus.NEEDS_ATTENTION -> "Atención"
}

private const val MAX_PERSONAS = 20

/** El SERVIDOR acepta de 1 a 30 letras. */
private const val LARGO_DEL_NOMBRE = 30

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

private fun cuentaDeMuestra(nombre: String?, mesero: String, total: String, saldo: SaldoDeLaCuenta? = null) = OpenCheckSummary(
    id = "cuenta-$nombre-$total",
    orderNumber = "ORD-1794768183221",
    covers = 4,
    total = total.toBigDecimal(),
    itemCount = 3,
    name = nombre,
    waiterName = mesero,
    saldo = saldo,
)

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "Mesa libre")
@Composable
private fun TableSheetLibrePreview() {
    AvoqadoTheme { TableSheet(DiningTable(id = "1", number = "M2", areaName = "Salón Principal"), isMySession = false, onDismiss = {}) }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "Con un abono")
@Composable
private fun TableSheetConAbonoPreview() {
    AvoqadoTheme {
        TableSheet(
            table = DiningTable(
                id = "m4",
                number = "M4",
                areaName = "Barra",
                status = "OCCUPIED",
                openOrders = listOf(
                    cuentaDeMuestra(
                        nombre = null,
                        mesero = "Fátima Flores",
                        total = "12540.00",
                        saldo = SaldoDeLaCuenta("12540.00".toBigDecimal(), "5000.00".toBigDecimal(), "7540.00".toBigDecimal()),
                    ),
                ),
            ),
            isMySession = true,
            onDismiss = {},
            espera = EsperaDeMesa(161, NivelDeEspera.ROJO),
            onAgregar = {},
            textoDeCobrar = "Cobrar $7,540.00",
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "Dos cuentas")
@Composable
private fun TableSheetDosCuentasPreview() {
    AvoqadoTheme {
        TableSheet(
            table = DiningTable(
                id = "m6",
                number = "M6",
                areaName = "Terraza",
                status = "OCCUPIED",
                openOrders = listOf(
                    cuentaDeMuestra("Cumpleaños de Ana", "María Fernanda González Rodríguez", "119.00"),
                    cuentaDeMuestra(null, "Luis Pérez", "50.00"),
                ),
            ),
            isMySession = false,
            onDismiss = {},
            espera = EsperaDeMesa(52, NivelDeEspera.NARANJA),
            esperaDeLaCuenta = { EsperaDeMesa(52, NivelDeEspera.NARANJA) },
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "Cuenta movida sin internet")
@Composable
private fun TableSheetTrasladoPreview() {
    AvoqadoTheme {
        TableSheet(
            table = DiningTable(
                id = "1",
                number = "1",
                status = "OCCUPIED",
                saliendo = listOf(CuentaSaliendo(cuentaDeMuestra(null, "Luis Pérez", "50.00"), destinoId = "2", destinoNumero = "2")),
            ),
            isMySession = false,
            onDismiss = {},
        )
    }
}
