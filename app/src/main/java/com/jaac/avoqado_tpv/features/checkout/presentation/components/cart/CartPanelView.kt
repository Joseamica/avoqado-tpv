package com.jaac.avoqado_tpv.features.checkout.presentation.components.cart

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.features.checkout.presentation.AvisoDescuentoDelCliente
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItem
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartItemType
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState

/**
 * Bottom bar of the Checkout screen — collapses to a single pill button.
 *
 * Empty cart: button reads "Cobrar" (disabled). Has items: "Cobrar $X.XX"
 * (enabled). Tap fires [onTap] — `CheckoutScreen` then opens the
 * [CartDetailsSheet] modal with customer / items / totals / kebab actions.
 *
 * Rationale: at PAX A910S (640dp tall) the previous inline bottom panel
 * ate ~150dp and pushed the product grid off-screen. One deliberate tap on
 * Cobrar opens a full-context summary — Square iOS pattern.
 */
@Composable
fun CartPanelView(
    cartState: CartState,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    avisoDescuentoDelCliente: AvisoDescuentoDelCliente? = null,
    onQuitarDescuentoDelCliente: (() -> Unit)? = null,
    onPedirAutorizacionDescuento: () -> Unit = {},
    onUsarDescuentoDelCliente: () -> Unit = {},
    avisosDeAnticipo: List<String> = emptyList(),
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        HorizontalDivider()
        // Aquí cabe un solo aviso: con los dos, las teclas del teclado quedan en 12 dp. Gana el del anticipo («No le cobres aquí»);
        // el del descuento sale con su botón en la hoja que abre «Cobrar».
        if (avisoDescuentoDelCliente != null && avisosDeAnticipo.isEmpty()) {
            AvisoDescuentoDelClienteCard(
                aviso = avisoDescuentoDelCliente,
                onPedirAutorizacion = onPedirAutorizacionDescuento,
                onUsarDescuento = onUsarDescuentoDelCliente,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
            )
        }
        if (avisosDeAnticipo.isNotEmpty()) {
            // Con tope: uno cabe entero y las teclas no bajan de 44 dp; con varios se desliza, y en la hoja salen completos.
            AvisosDeAnticipo(
                avisos = avisosDeAnticipo,
                modifier = Modifier
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp)
                    .heightIn(max = 108.dp)
                    .verticalScroll(rememberScrollState()),
            )
        }
        if (cartState.descuentoEsDelCliente && cartState.orderDiscount != null && cartState.discountCents > 0 && onQuitarDescuentoDelCliente != null) {
            LineaDescuentoDelCliente(
                nombre = cartState.orderDiscount.name,
                monto = "−${cartState.discountDisplay}",
                onQuitar = onQuitarDescuentoDelCliente,
                modifier = Modifier.padding(start = 16.dp, end = 4.dp),
            )
        }
        Button(
            onClick = onTap,
            enabled = !cartState.isEmpty,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .height(52.dp),
            shape = RoundedCornerShape(26.dp),
            colors = if (cartState.isEmpty) {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                ButtonDefaults.buttonColors()
            },
        ) {
            Text(
                text = if (cartState.isEmpty) "Cobrar" else "Cobrar ${cartState.totalDisplay}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Preview(name = "Cart bar - Empty", widthDp = 360, heightDp = 90, showBackground = true)
@Composable
private fun CartBarEmptyPreview() {
    AvoqadoTheme {
        CartPanelView(cartState = CartState(), onTap = {})
    }
}

@Preview(name = "Cart bar - With items", widthDp = 360, heightDp = 90, showBackground = true)
@Composable
private fun CartBarWithItemsPreview() {
    AvoqadoTheme {
        CartPanelView(
            cartState = CartState(
                items = listOf(
                    CartItem(type = CartItemType.ProductItem("p-1"), name = "Corte", unitPriceCents = 25000),
                ),
            ),
            onTap = {},
        )
    }
}

/** En la PAX (640 dp de alto), los dos avisos a la vez: «Cobrar» sigue abajo y arriba queda lugar para los productos. */
@Preview(name = "Cart bar - Descuento y anticipo", widthDp = 360, heightDp = 640, showBackground = true)
@Composable
private fun CartBarConDosAvisosPreview() {
    AvoqadoTheme {
        CartPanelView(
            cartState = CartState(
                items = listOf(CartItem(type = CartItemType.ProductItem("p-1"), name = "Corte", unitPriceCents = 25000)),
            ),
            onTap = {},
            avisoDescuentoDelCliente = AvisoDescuentoDelCliente.YaHayOtro("Ana", "10 %"),
            avisosDeAnticipo = listOf(
                "Ana trae $300.00 de anticipo (cita de hoy, 4:00 p. m.). No le cobres aquí: marca su llegada en el panel o la tablet y su " +
                    "cuenta sale con el anticipo descontado.",
            ),
        )
    }
}
