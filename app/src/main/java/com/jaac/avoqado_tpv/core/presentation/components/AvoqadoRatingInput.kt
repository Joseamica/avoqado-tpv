package com.jaac.avoqado_tpv.core.presentation.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors

/**
 * Cinco estrellas que se tocan de una en una. [rating] 0 = todavía ninguna. Con [enabled] = false sólo se ven.
 */
@Composable
fun AvoqadoRatingInput(
    rating: Int,
    onRatingChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (star in 1..5) {
            val isFilled = star <= rating
            Icon(
                imageVector = if (isFilled) Icons.Filled.Star else Icons.Outlined.StarBorder,
                contentDescription = if (star == 1) "1 estrella" else "$star estrellas",
                tint = if (isFilled) MaterialTheme.avoqadoColors.statusWarning else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .then(if (enabled) Modifier.clickable { onRatingChange(star) } else Modifier)
                    .size(48.dp)
                    .padding(4.dp),
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun AvoqadoRatingInputPreview() {
    MaterialTheme {
        Column {
            listOf(0, 3, 5).forEach { AvoqadoRatingInput(rating = it, onRatingChange = {}) }
        }
    }
}
