package com.jaac.avoqado_tpv.features.cobropropio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.motorlab.AvisoDelLector
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoTopBar
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Size
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop

/**
 * Lo más que un mismo aviso se queda alto y sonando: con el sensor trabado, la pantalla de abajo vuelve a verse. Se cuenta en la
 * actividad: si Android la recrea con el aviso puesto, la franja alta y el pitido vuelven a empezar.
 */
private const val TOPE_MS = 60_000L
private const val CADA_PITIDO_MS = 2_000L

/**
 * Bloque 2 (N37): lo que el lector le pide al cliente, encima de toda la app. El de retirar la tarjeta y el de meterla otra vez salen ALTOS
 * su primer minuto; los demás, y ésos después, en la franja normal, debajo de la barra, que se sigue viendo y tocando. La alta tapa a
 * propósito lo que haya en el tercio de arriba, también la barra, y en el recibo «Inicio» y «Nuevo Pago»: ahí se sale con «atrás» o sacando
 * la tarjeta. Ninguna cubre la pantalla completa ni se queda con los toques de lo que no tapa.
 */
@Composable
internal fun FranjaDelLector(aviso: AvisoDelLector) {
    val texto = textoDeLaFranja(aviso) ?: return
    var alta by remember(aviso) { mutableStateOf(saleAlta(aviso)) }
    LaunchedEffect(aviso) {
        delay(TOPE_MS)
        alta = false
    }
    Surface(
        modifier = (if (alta) Modifier.fillMaxHeight(0.33f) else Modifier.padding(top = Size.TopBarHeight))
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.inverseSurface,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = Spacing.Space4, vertical = if (alta) Spacing.Space4 else Spacing.Space2),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (alta) Icon(Icons.Default.CreditCard, contentDescription = null, modifier = Modifier.size(Size.IconExtraLarge))
            Text(
                text = texto.grande,
                style = if (alta) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            texto.chica?.let { Text(text = it, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center) }
        }
    }
}

internal fun saleAlta(aviso: AvisoDelLector): Boolean = when (aviso) {
    is AvisoDelLector.RetiraLaTarjeta, is AvisoDelLector.MeteOtraVez -> true
    is AvisoDelLector.RetiraLaAnterior, is AvisoDelLector.PideNip, is AvisoDelLector.NoRetiresLaTarjeta, AvisoDelLector.Nada -> false
}

/**
 * Cuántas veces suena cada aviso. El de retirar la tarjeta, su minuto entero. El de la anterior y el de meterla otra vez, sólo una: siguen
 * puestos después de sacarla, y repetir el pitido diría que sigue adentro.
 */
private fun pitidos(aviso: AvisoDelLector): Int = when (aviso) {
    is AvisoDelLector.RetiraLaTarjeta -> (TOPE_MS / CADA_PITIDO_MS).toInt()
    is AvisoDelLector.RetiraLaAnterior, is AvisoDelLector.MeteOtraVez -> 1
    is AvisoDelLector.PideNip, is AvisoDelLector.NoRetiresLaTarjeta, AvisoDelLector.Nada -> 0
}

/** Pide un pitido al aparecer un aviso y otro cada 2 s hasta completar los suyos ([pitidos]); se calla en cuanto cambia. */
internal suspend fun pitarMientrasPidaRetirar(aviso: Flow<AvisoDelLector>, sonar: () -> Unit) = aviso.collectLatest {
    repeat(pitidos(it)) {
        sonar()
        delay(CADA_PITIDO_MS)
    }
}

/** Quien la trae en la mano la acerca antes; más tarde, ya la insertó o no leyó la pantalla. */
private const val RECORDAR_MS = 6_000L

/**
 * hz:c833ea6b:D3: el reembolso del motor sólo se lee acercando, y con la tarjeta insertada el lector no se entera. A propósito no se consulta la ranura:
 * habría que cerrarla en la siguiente venta con chip, que podría no salir. En vez de eso, si la antena lleva 6 s [esperando] y nadie la acercó, se dice.
 * Se quita en cuanto la antena deja de esperar (la sintió, se acabó la espera o cancelaron).
 */
internal suspend fun recordarQueSeAcerca(esperando: StateFlow<Boolean>, nadieLaAcerco: (Boolean) -> Unit) = esperando.collectLatest {
    nadieLaAcerco(false)
    if (it) {
        delay(RECORDAR_MS)
        nadieLaAcerco(esperando.value) // la acercaron justo a los 6 s: el apagado puede venir en camino
    }
}

/** Suena cuando el recordatorio APARECE. El que ya estaba puesto al empezar a mirar (Android recreó la actividad) ya sonó. */
internal suspend fun pitarSiNadieLaAcerca(nadieLaAcerco: StateFlow<Boolean>, sonar: () -> Unit) =
    nadieLaAcerco.drop(1).collect { if (it) sonar() }

@Composable
private fun SobreElCobro(aviso: AvisoDelLector, oscuro: Boolean) = AvoqadoTheme(darkTheme = oscuro) {
    Box(Modifier.fillMaxSize()) {
        Surface(Modifier.fillMaxSize()) { Column { AvoqadoTopBar("Pago con Tarjeta", onNavigationClick = {}) } }
        FranjaDelLector(aviso)
    }
}

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun FranjaAltaOscura() = SobreElCobro(AvisoDelLector.RetiraLaTarjeta(AttemptId.nuevo()), oscuro = true)

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun FranjaAltaClara() = SobreElCobro(AvisoDelLector.RetiraLaTarjeta(AttemptId.nuevo()), oscuro = false)

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun FranjaAltaConDosTextos() = SobreElCobro(AvisoDelLector.MeteOtraVez(AttemptId.nuevo()), oscuro = false)

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun FranjaNormalOscura() = SobreElCobro(AvisoDelLector.PideNip(AttemptId.nuevo(), n = 1), oscuro = true)

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun FranjaNormalClara() = SobreElCobro(AvisoDelLector.RetiraLaAnterior(AttemptId.nuevo()), oscuro = false)
