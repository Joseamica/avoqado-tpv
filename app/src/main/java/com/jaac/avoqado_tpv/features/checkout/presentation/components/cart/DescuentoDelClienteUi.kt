package com.jaac.avoqado_tpv.features.checkout.presentation.components.cart

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Warning
import com.jaac.avoqado_tpv.features.checkout.presentation.AvisoDeAnticipo
import com.jaac.avoqado_tpv.features.checkout.presentation.AvisoDescuentoDelCliente

/** D1 · «Descuento (<nombre>)  −$10.00  Quitar»: el descuento que el negocio le asignó al cliente. */
@Composable
fun LineaDescuentoDelCliente(
    nombre: String,
    monto: String,
    onQuitar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Descuento ($nombre)",
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFFE61F6B),
            modifier = Modifier.weight(1f),
        )
        Text(text = monto, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFE61F6B))
        // TextButton ya respeta el área táctil mínima de 48dp.
        TextButton(onClick = onQuitar) { Text("Quitar") }
    }
}

/** D1 · por qué el descuento del cliente no está en la cuenta. Textos y valores los trae el ViewModel. */
@Composable
fun AvisoDescuentoDelClienteCard(
    aviso: AvisoDescuentoDelCliente,
    onPedirAutorizacion: () -> Unit,
    onUsarDescuento: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (texto, boton) = when (aviso) {
        is AvisoDescuentoDelCliente.SinPermiso ->
            "${aviso.nombre} tiene ${aviso.valor} de descuento. Tu puesto no puede aplicarlo." to
                ("Pedir autorización".takeIf { aviso.puedePedirPin }?.let { it to onPedirAutorizacion })
        is AvisoDescuentoDelCliente.YaHayOtro ->
            "${aviso.nombre} tiene ${aviso.valor} de descuento." to ("Usar el de ${aviso.nombre}" to onUsarDescuento)
        // El botón sigue para reintentar cuando vuelva la red.
        AvisoDescuentoDelCliente.SinRedParaPin ->
            "Sin conexión: no se puede pedir autorización ahora." to ("Pedir autorización" to onPedirAutorizacion)
    }
    CajaDeAviso(texto, modifier) {
        if (boton != null) {
            OutlinedButton(onClick = boton.second) { Text(boton.first) }
        }
    }
}

// La cuenta que abre una llegada sin mesa no sale en la terminal. Marcarla y contestar piden `reservations:update`: por eso «pide que…».
private const val QUE_HACER_CON_EL_ANTICIPO =
    "Si también cobran en tablet o en Windows, pide que marquen su llegada y cobra ahí su cuenta, ya con el anticipo descontado. Si sólo " +
        "cobran con la terminal, cóbrale lo que falta y pide que en el panel contesten «Le cobramos sólo lo que faltaba»."

/** hz:0e9fdf20:D1 · En la hoja, uno por cada cita de hoy con anticipo; qué hacer se dice una sola vez, en el último sin usar. */
@Composable
fun AvisosDeAnticipo(avisos: List<AvisoDeAnticipo>) {
    val ultimoSinUsar = avisos.indexOfLast { it.sinUsar }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        avisos.forEachIndexed { i, aviso ->
            CajaDeAviso(if (i == ultimoSinUsar) "${aviso.completo} $QUE_HACER_CON_EL_ANTICIPO" else aviso.completo)
        }
    }
}

@Composable
internal fun CajaDeAviso(texto: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE, boton: @Composable () -> Unit = {}) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, Warning),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = texto,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
            )
            boton()
        }
    }
}

@Preview(name = "Línea del descuento del cliente", widthDp = 360, showBackground = true)
@Composable
private fun LineaDescuentoDelClientePreview() {
    AvoqadoTheme { LineaDescuentoDelCliente(nombre = "Cliente frecuente", monto = "−$10.00", onQuitar = {}) }
}

@Preview(name = "Aviso · sin permiso", widthDp = 360, showBackground = true)
@Composable
private fun AvisoSinPermisoPreview() {
    AvoqadoTheme {
        AvisoDescuentoDelClienteCard(AvisoDescuentoDelCliente.SinPermiso("Ana", "10 %", true), {}, {})
    }
}

@Preview(name = "Aviso · ya hay otro", widthDp = 360, showBackground = true)
@Composable
private fun AvisoYaHayOtroPreview() {
    AvoqadoTheme { AvisoDescuentoDelClienteCard(AvisoDescuentoDelCliente.YaHayOtro("Ana", "10 %"), {}, {}) }
}

@Preview(name = "Aviso · sin red", widthDp = 360, showBackground = true)
@Composable
private fun AvisoSinRedPreview() {
    AvoqadoTheme { AvisoDescuentoDelClienteCard(AvisoDescuentoDelCliente.SinRedParaPin, {}, {}) }
}
