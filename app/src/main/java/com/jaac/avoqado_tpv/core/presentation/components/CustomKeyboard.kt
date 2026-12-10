package com.jaac.avoqado_tpv.core.presentation.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * CustomKeyboard - Teclado numérico reutilizable
 *
 * Diseño inspirado en AvoqadoPOS pero adaptado al dark theme.
 *
 * Layout (con toggle):
 * 1 2 3   [Backspace]
 * 4 5 6   [  $/%    ]
 * 7 8 9   [  Check  ]
 * C 0 .   [         ]
 *
 * Layout (sin toggle):
 * 1 2 3   [Backspace]
 * 4 5 6   [          ]
 * 7 8 9   [  Check   ]
 * C 0 .   [          ]
 *
 * Callbacks:
 * - onNumberClick: (Int) -> Unit - Números 0-9
 * - onDecimalClick: () -> Unit - Punto decimal
 * - onClearClick: () -> Unit - Botón "C" (clear)
 * - onBackspaceClick: () -> Unit - Borrar último dígito
 * - onConfirmClick: () -> Unit - Confirmar entrada
 * - onToggleClick: (() -> Unit)? - Toggle entre $ y % (null = no mostrar botón)
 */
@Composable
fun CustomKeyboard(
    modifier: Modifier = Modifier,
    showToggle: Boolean = false,
    onNumberClick: (Int) -> Unit,
    onDecimalClick: () -> Unit,
    onClearClick: () -> Unit,
    onBackspaceClick: () -> Unit,
    onConfirmClick: () -> Unit,
    onToggleClick: (() -> Unit)? = null
) {
    val sizes = rememberResponsiveSizes()
    val btnSize = sizes.keyboardButtonSize
    val actionWidth = sizes.keyboardActionWidth
    val gap = sizes.keyboardSpacing
    val fontSize = sizes.keyboardFontSize

    val keys = listOf(
        listOf(1, 2, 3),
        listOf(4, 5, 6),
        listOf(7, 8, 9),
        listOf(-1, 0, -2) // -1 = C, -2 = .
    )

    // Si no cabe el alto completo (hoja de propina en la N86, hz:870855c7:D2), las cuatro filas se reparten el que hay:
    // con alto fijo, Compose le quitaba todo lo que faltaba a la última («C 0 .»).
    BoxWithConstraints(modifier = modifier) {
        val keyHeight = if (constraints.hasBoundedHeight) minOf(btnSize, (maxHeight - gap * 3) / 4) else btnSize

        Row(
            horizontalArrangement = Arrangement.spacedBy(gap)
        ) {
            // Left side: number grid
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(gap)
            ) {
                keys.forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        row.forEach { key ->
                            when (key) {
                                -1 -> KeyboardButton(
                                    modifier = Modifier.size(btnSize, keyHeight),
                                    text = "C",
                                    fontSize = fontSize,
                                    onClick = onClearClick
                                )
                                -2 -> KeyboardButton(
                                    modifier = Modifier.size(btnSize, keyHeight),
                                    text = ".",
                                    fontSize = fontSize,
                                    onClick = onDecimalClick
                                )
                                else -> KeyboardButton(
                                    modifier = Modifier.size(btnSize, keyHeight),
                                    text = key.toString(),
                                    fontSize = fontSize,
                                    onClick = { onNumberClick(key) }
                                )
                            }
                        }
                    }
                }
            }

            // Right side: action buttons (backspace + toggle? + confirm)
            Column(
                verticalArrangement = Arrangement.spacedBy(gap)
            ) {
                // Backspace button
                KeyboardButton(
                    modifier = Modifier
                        .height(keyHeight)
                        .width(actionWidth),
                    icon = Icons.AutoMirrored.Filled.Backspace,
                    onClick = onBackspaceClick
                )

                // Toggle button ($ / %) - only if showToggle = true
                if (showToggle && onToggleClick != null) {
                    KeyboardButton(
                        modifier = Modifier
                            .height(keyHeight)
                            .width(actionWidth),
                        text = "$/%",
                        // En 360 dp (N86) esta columna queda en ~48 dp: con la letra de los números se partía en «$/» y «%».
                        fontSize = fontSize - 6,
                        onClick = onToggleClick
                    )
                }

                // Confirm button - fills remaining height
                // Total height: 4 rows * keyHeight + 3 gaps
                val totalHeight = keyHeight * 4 + gap * 3
                val confirmHeight = if (showToggle && onToggleClick != null) {
                    totalHeight - keyHeight * 2 - gap * 2
                } else {
                    totalHeight - keyHeight - gap
                }

                KeyboardButton(
                    modifier = Modifier
                        .width(actionWidth)
                        .height(confirmHeight),
                    icon = Icons.Default.Check,
                    isConfirm = true,
                    onClick = onConfirmClick
                )
            }
        }
    }
}

/**
 * KeyboardButton - Botón individual del teclado
 *
 * Adaptado al dark theme de Avoqado TPV:
 * - Fondo: surface (#2A2A2A)
 * - Texto: onSurface (#FAFAFA)
 * - Borde: outline (#383838)
 * - Confirm: primary (#E8E8E8) con texto dark
 */
/**
 * ⚡ Performance: Use Surface + clickable instead of Button
 * Material3 Button has heavy ripple/state handling that causes frame drops on 1GB RAM devices
 * Surface with clickable is ~50% lighter
 */
@Composable
private fun KeyboardButton(
    modifier: Modifier = Modifier,
    text: String? = null,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    isConfirm: Boolean = false,
    fontSize: Int = 24,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .border(
                width = if (isConfirm) 0.dp else 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.8f),
                shape = RoundedCornerShape(12.dp)
            ),
        shape = RoundedCornerShape(12.dp),
        color = if (isConfirm)
            MaterialTheme.colorScheme.primary
        else
            MaterialTheme.colorScheme.surface
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            text?.let {
                Text(
                    text = it,
                    maxLines = 1,
                    softWrap = false,
                    fontSize = fontSize.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isConfirm)
                        MaterialTheme.colorScheme.onPrimary
                    else
                        MaterialTheme.colorScheme.onSurface
                )
            }
            icon?.let {
                Icon(
                    imageVector = it,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = if (isConfirm)
                        MaterialTheme.colorScheme.onPrimary
                    else
                        MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Preview(name = "Teclado básico (sin toggle)", showBackground = true, backgroundColor = 0xFF1C1C1C)
@Composable
private fun CustomKeyboardPreview() {
    com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme {
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(16.dp)
        ) {
            Text(
                text = "Teclado Numérico (sin toggle)",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(bottom = 16.dp)
            )

            CustomKeyboard(
                onNumberClick = {},
                onDecimalClick = {},
                onClearClick = {},
                onBackspaceClick = {},
                onConfirmClick = {}
            )
        }
    }
}

@Preview(name = "Teclado con toggle $/% (propina)", showBackground = true, backgroundColor = 0xFF1C1C1C)
@Composable
private fun CustomKeyboardWithTogglePreview() {
    com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme {
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(16.dp)
        ) {
            Text(
                text = "Teclado con Toggle $/% (propina personalizada)",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(bottom = 16.dp)
            )

            CustomKeyboard(
                showToggle = true,
                onNumberClick = {},
                onDecimalClick = {},
                onClearClick = {},
                onBackspaceClick = {},
                onConfirmClick = {},
                onToggleClick = {}
            )
        }
    }
}
