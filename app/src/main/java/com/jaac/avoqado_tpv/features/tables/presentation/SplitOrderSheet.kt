package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoButton
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.features.tables.data.CuentaParaSeparar
import com.jaac.avoqado_tpv.features.tables.data.RenglonDeCuenta
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailModifier
import com.jaac.avoqado_tpv.features.tables.domain.model.loQueSeCobra
import com.jaac.avoqado_tpv.features.tables.domain.model.pesos
import java.math.BigDecimal

/** «3 productos»: las piezas, no los renglones («2× Café» son dos). */
internal fun contarProductos(items: List<OrderDetailItem>, otros: Int = 0): String =
    (items.sumOf { it.quantity } + otros).let { if (it == 1) "1 producto" else "$it productos" }

/** Lo que pagan en total los [items]; lo regalado, nada. */
internal fun sumaDe(items: List<OrderDetailItem>): BigDecimal =
    items.fold(BigDecimal.ZERO) { suma, item -> if (item.isCortesia) suma else suma + item.loQueSeCobra }

/** Lo que enseña [SplitOrderSheet]: la cuenta como está ahora ([cuenta]) y cómo va la separación. */
data class HojaDeSeparar(
    val cuenta: CuentaParaSeparar,
    val separando: Boolean = false,
    /** La última vez que se supo, el SERVIDOR no contestaba. */
    val sinRed: Boolean = false,
    /** Por qué no se separó. Se lee aquí y se puede corregir lo elegido. */
    val fallo: String? = null,
) {
    /** La hoja con la cuenta como se leyó [ahora]. Mientras se separa no cambia: esa lectura ya puede venir sin lo que se está yendo. */
    fun alDia(ahora: CuentaParaSeparar?): HojaDeSeparar = if (separando || ahora == null) this else copy(cuenta = ahora)
}

internal const val SE_MOVIO_UN_PRODUCTO = "Otro aparato movió un producto que habías elegido."
internal const val SEPARAR_SIN_RED = "Sin internet: se cobra en efectivo y se sube sola al volver la conexión."

/**
 * «Separar cuenta» (`SPLIT_ORDER`): los productos ya enviados que se van a una cuenta nueva de la misma mesa, que se abre para cobrarla. Es la
 * misma hoja en «Ver cuenta» y en «Cobrar». Todo-o-nada es garantía del SERVIDOR (ver
 * [TablesRepository.separarCuenta][com.jaac.avoqado_tpv.features.tables.data.TablesRepository.separarCuenta]): aquí sólo se manda la selección.
 *
 * [productos] = la cuenta que se leyó, para los extras, la cortesía y el precio de los que no traen su parte.
 */
@Composable
fun SplitOrderSheet(
    hoja: HojaDeSeparar,
    productos: List<OrderDetailItem>,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var elegidos by remember { mutableStateOf(emptySet<String>()) }
    val renglones = hoja.cuenta.renglones
    // Con la separación en la cola la cuenta se suelta y los extras desaparecían: mientras se separa, los de cuando se tocó.
    val leidos = remember(productos.takeUnless { hoja.separando }) { productos.associateBy { it.id } }
    // Otro aparato pudo quitar uno ya elegido: sólo va lo que dice el botón.
    val seVan = renglones.filter { it.id in elegidos }
    val partes = seVan.mapNotNull { it.parteCents }
    val sePuede = seVan.isNotEmpty() && seVan.size < renglones.size
    HojaDeMesas(
        titulo = "Separar cuenta",
        explicacion = if (hoja.separando) "Separando la cuenta…" else "Elige qué productos se van a una cuenta nueva, en esta misma mesa.",
        onDismiss = onDismiss,
        modifier = modifier,
        ocupada = hoja.separando,
        loQueSeVe = renglones.map { it.id }, // otro aparato quita uno y los demás se recorren
        boton = {
            AvoqadoButton(
                text = when {
                    seVan.isEmpty() -> "Elige qué productos"
                    seVan.size == renglones.size -> "Deja al menos uno en esta cuenta"
                    partes.size < seVan.size -> "Separar y cobrar"
                    else -> "Separar y cobrar ${pesos(BigDecimal.valueOf(partes.sum(), 2))}"
                },
                onClick = { onConfirm(seVan.mapTo(mutableSetOf()) { it.id }) },
                modifier = Modifier.sinToquesDeAntes(sePuede && !hoja.separando),
                enabled = sePuede,
                loading = hoja.separando,
                fullWidth = true,
            )
        },
    ) {
        ListaQueSeDesliza {
            items(renglones, key = { it.id }) { renglon ->
                // Sin lectura, lo guardado al separar: sus extras ya vienen juntos en un solo texto.
                val item = leidos[renglon.id] ?: OrderDetailItem(
                    id = renglon.id, productName = renglon.nombre, quantity = renglon.cantidad,
                    modifiers = listOfNotNull(renglon.extras?.let { OrderDetailModifier(name = it) }),
                )
                SelectableItemRow(
                    item = item,
                    precio = renglon.parteCents?.let { BigDecimal.valueOf(it, 2) } ?: item.loQueSeCobra,
                    selected = renglon.id in elegidos,
                    cortesiaSeElige = true,
                    onToggle = {
                        // Un combo se va completo: el SERVIDOR no lo parte.
                        val juntos = renglones.filter { it.id == renglon.id || it.combo != null && it.combo == renglon.combo }.map { it.id }.toSet()
                        val vigentes = seVan.map { it.id }.toSet()
                        if (!hoja.separando) elegidos = if (renglon.id in elegidos) vigentes - juntos else vigentes + juntos
                    },
                )
            }
        }
        if (elegidos.size > seVan.size) Nota(SE_MOVIO_UN_PRODUCTO)
        val algunoRebajado = leidos.values.any { !it.isCortesia && it.loQueSeCobra.compareTo(it.total) != 0 }
        if ((algunoRebajado || !hoja.cuenta.sinAjustes) && renglones.all { it.parteCents != null }) Nota("Con descuentos y servicio incluidos.")
        if (hoja.sinRed) Nota(SEPARAR_SIN_RED)
        hoja.fallo?.let { Nota(it, MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun Nota(texto: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(texto, style = MaterialTheme.typography.bodyMedium, color = color, modifier = Modifier.padding(top = Spacing.Space2))
}

// ══════════════════════════════════════════════════════════════════════
// PREVIEWS
// ══════════════════════════════════════════════════════════════════════

@Preview(showBackground = true, widthDp = 360, heightDp = 640, name = "360×640")
@Composable
private fun SplitOrderSheetPreview() {
    AvoqadoTheme {
        SplitOrderSheet(
            hoja = HojaDeSeparar(
                CuentaParaSeparar(
                    renglones = listOf(
                        RenglonDeCuenta("i1", "Café americano", 2, 8_100),
                        RenglonDeCuenta("i2", "Croissant", 1, 4_950),
                        RenglonDeCuenta("i3", "Agua mineral", 2, 0),
                    ),
                    sinAjustes = false,
                    cobrable = true,
                ),
            ),
            productos = emptyList(),
            onDismiss = {},
            onConfirm = {},
        )
    }
}
