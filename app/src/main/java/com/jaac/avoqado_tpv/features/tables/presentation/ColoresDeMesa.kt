package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoColors
import com.jaac.avoqado_tpv.core.presentation.theme.avoqadoColors
import com.jaac.avoqado_tpv.features.tables.domain.NivelDeEspera

/** Los mismos del POS (`EsperaNaranja` y `EsperaRoja` de avoqado-android), en claro y en oscuro, con letra blanca. */
private val ESPERA_NARANJA = Color(0xFFC2410C)
private val ESPERA_ROJA = Color(0xFFB91C1C)

/** [letra] es la del número de la mesa; [letraChica], la de lo demás. */
internal data class ColoresDeMesa(val relleno: Color, val letra: Color, val letraChica: Color, val borde: Color)

/**
 * hz:d9cc7052:D2: cómo se pinta una mesa en el plano, la lista y su ventana, como en el POS. Libre = contorno gris; ocupada = sólida e
 * invertida (clara en oscuro, oscura en claro), naranja o roja según [nivel]. Reservada y «Atención» conservan su color de siempre.
 */
internal fun coloresDeMesa(status: TableDisplayStatus, nivel: NivelDeEspera, esquema: ColorScheme, avoqado: AvoqadoColors): ColoresDeMesa {
    fun solida(relleno: Color, letra: Color, letraChica: Color = letra) = ColoresDeMesa(relleno, letra, letraChica, borde = relleno)
    fun conContorno(borde: Color, tinte: Float = 0f) = ColoresDeMesa(
        relleno = if (tinte == 0f) esquema.surfaceContainerHigh else borde.copy(alpha = tinte).compositeOver(esquema.surfaceContainerHigh),
        letra = esquema.onSurface,
        letraChica = if (tinte == 0f) esquema.onSurfaceVariant else esquema.onSurface,
        borde = borde,
    )
    return when (status) {
        TableDisplayStatus.FREE -> conContorno(esquema.onSurfaceVariant)
        TableDisplayStatus.RESERVED -> conContorno(avoqado.tableReserved, tinte = 0.22f)
        TableDisplayStatus.NEEDS_ATTENTION -> conContorno(avoqado.statusWarning, tinte = 0.22f)
        TableDisplayStatus.OCCUPIED -> when (nivel) {
            NivelDeEspera.NORMAL -> solida(esquema.onSurface, esquema.surface, letraChica = esquema.surface.copy(alpha = 0.75f))
            NivelDeEspera.NARANJA -> solida(ESPERA_NARANJA, Color.White)
            NivelDeEspera.ROJO -> solida(ESPERA_ROJA, Color.White)
        }
    }
}

@Composable
internal fun coloresDeMesa(status: TableDisplayStatus, nivel: NivelDeEspera?): ColoresDeMesa =
    coloresDeMesa(status, nivel ?: NivelDeEspera.NORMAL, MaterialTheme.colorScheme, MaterialTheme.avoqadoColors)

/** La letra chica de una ficha del plano: en la más angosta caben 9 letras de 11 sp; un renglón más largo («$12,000.00») se achica, no se corta. */
internal fun letraDeLaFicha(texto: String): TextUnit = (99f / texto.lines().maxOf { it.length }.coerceAtLeast(9)).sp

/** El número de la mesa en su ficha: uno largo («Terraza 12») se achica hasta caber, como en el plano del DASHBOARD. */
internal fun letraDelNumero(numero: String): TextUnit = (96f / numero.length.coerceAtLeast(6)).sp
