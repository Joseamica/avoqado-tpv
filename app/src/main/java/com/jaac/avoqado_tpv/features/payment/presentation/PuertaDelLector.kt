package com.jaac.avoqado_tpv.features.payment.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoBrandLoader
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.core.presentation.theme.Spacing
import com.jaac.avoqado_tpv.core.util.importeConDosDecimales
import com.jaac.avoqado_tpv.features.payment.domain.avisoAlConfirmarEfectivo
import com.jaac.avoqado_tpv.features.payment.domain.model.MerchantAccount
import com.jaac.avoqado_tpv.features.remote_command.presentation.LocalPantallaTapada
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import java.math.BigDecimal

/** Lo que dice la cuenta de la mesa justo antes de preparar el lector o de preguntar por el efectivo (`TableCheckoutViewModel.revisarAntesDelLector`). */
sealed interface RevisionDelLector {
    /** Nada cambió: se prepara el lector, o se pregunta por el efectivo. */
    data object Sigue : RevisionDelLector

    /** El SERVIDOR no contestó: no se prepara y el cobro se queda en «Método de Pago», donde el efectivo sigue sirviendo. */
    data class SinConfirmar(val aviso: String) : RevisionDelLector

    /** La cuenta ya no es la que se entregó: se vuelve a «Cobrar mesa», que ya trae este aviso y la propina escrita. */
    data class Regresa(val aviso: String) : RevisionDelLector
}

/**
 * hz:d9cc7052:D2 (bloque 2): el cobro de una mesa en la pantalla de la tarjeta. Lo arma `AppNavigation` sólo si el cobro viene de «Cobrar mesa»; en los
 * demás (POS, Pago rápido, Cobrar, folios, kiosco, reembolsos) es `null` y la puerta está siempre abierta.
 */
class CobroDeMesa(
    /** «Método de Pago» nunca se mostró en esta entrada: la forma de pago ya se eligió en «Cobrar mesa» y la tarjeta puede salir sola. */
    val saleSola: Boolean,
    /** hz:2c97a6ba:D2: con `efectivo`, la revisión no espera a la red (la misma regla que «Efectivo» de «Cobrar mesa»). */
    val revisar: suspend (efectivo: Boolean) -> RevisionDelLector,
    val regresar: (aviso: String) -> Unit,
    /** Si esta pantalla nunca intentó cobrar, vuelve a «Cobrar mesa» con su propina escrita. `false` = ya lo intentó: se sale como siempre. */
    val salirSinCobrar: () -> Boolean = { false },
    /** hz:59bd10f3:D2: lo que falta de la cuenta después de este cobro, mientras el SERVIDOR no lo haya contado. `null` = no se sabe. */
    val quedaPorPagar: () -> BigDecimal? = { null },
    /** hz:2c97a6ba:D2: otro aparato cambió esta cuenta. Si se está preguntando por un efectivo, se vuelve a revisar. */
    val cambios: Flow<Unit> = emptyFlow(),
)

/** hz:2c97a6ba:D2: un cobro en efectivo que NADIE ha confirmado. [registrar] sólo corre con «Confirmar». */
internal class EfectivoPorConfirmar(val total: String, val registrar: () -> Unit)

internal enum class SaleSola { SALE, ESPERA, NO }

/**
 * Si la tarjeta de una mesa puede salir sin pasar por «Método de Pago»: sólo si ahí no hay NADA que elegir. Con dos o más cuentas se espera
 * la regla de cuentas (puede dejar una sola); con una sola en la terminal no hay otra (una regla nunca deja la venta sin cuenta).
 */
internal fun decidirSiSaleSola(
    cuentas: Int,
    reglaContestada: Boolean,
    conMeses: Boolean,
    conCripto: Boolean,
    sinTarjeta: Boolean,
    tarjetaEncendida: Boolean,
): SaleSola = when {
    sinTarjeta || conCripto -> SaleSola.NO
    cuentas > 1 -> if (reglaContestada) SaleSola.NO else SaleSola.ESPERA
    conMeses -> SaleSola.NO
    cuentas == 1 && tarjetaEncendida -> SaleSola.SALE
    else -> SaleSola.ESPERA
}

/** Lo más que «Preparando la tarjeta…» espera para salir sola; después, «Método de Pago» de siempre. */
internal const val ESPERA_PARA_SALIR_SOLA_MS = 8_000L

/**
 * Si el botón «Tarjeta» de «Método de Pago» está encendido. UNA regla para el botón y para abrir el lector de una mesa (founder, 15-dic, A):
 * lo que apaga el botón tampoco deja abrir el lector.
 */
internal fun tarjetaEncendida(motivoSinTarjeta: String?, moviendoLaCuenta: Boolean, cuenta: MerchantAccount?): Boolean =
    motivoSinTarjeta == null && !moviendoLaCuenta && cuenta != null

/**
 * La única puerta del lector en un cobro de una mesa: aquí pasan «Tarjeta» (tocada o sola), «Reintentar» y el efectivo. Un pedido a la vez,
 * tomado ANTES de esperar a la red: revisa la cuenta y deja la respuesta en [contestada]. No abre nada ella misma: la pantalla la aplica en su
 * siguiente pintada ([AplicarLaRevision]), con lo que en ese momento sabe el botón «Tarjeta». Si la pantalla deja el frente, o el mesero toca
 * «atrás» u otro botón, el pedido se acaba (Codex plan-r1 #2, plan-r2 #3, código-r1 a r3). Sólo «la cuenta cambió» no se tira (r3 #2, r4):
 * espera a estar al frente y regresa a «Cobrar mesa», porque quedarse ofrecería el importe de antes. Todo corre en el hilo de la pantalla.
 *
 * hz:2c97a6ba:D2 (founder, 17-dic: «b», revisar ANTES de preguntar; `docs/audit/2026-12-17-tpv-por-producto-y-efectivo/direccion.md`): el
 * efectivo cobraba el importe de antes si otra caja abonó mientras el cliente elegía propina. Ahora «Efectivo» revisa la cuenta, luego pregunta
 * «¿Confirmas $X?» ([porConfirmar]) y «Confirmar» registra en el acto. No al revés: lo que interrumpiera la revisión perdería dinero recibido.
 */
@Stable
internal class PuertaDelLector(
    private val mesa: CobroDeMesa?,
    private val alcance: CoroutineScope,
) {
    val esDeMesa: Boolean = mesa != null

    /** Hay un pedido revisándose: la pantalla enseña «Preparando la tarjeta…» y no acepta otro. */
    var ocupada by mutableStateOf(false)
        private set

    /** La respuesta de la revisión, esperando a que la pantalla la aplique. */
    var contestada by mutableStateOf<RevisionDelLector?>(null)
        private set

    /** Todavía puede salir sola. Se gasta una vez y no vuelve. */
    var puedeSalirSola by mutableStateOf(mesa?.saleSola == true)
        private set

    var aviso by mutableStateOf<String?>(null)
        private set

    /** La pantalla ya terminó de entrar y nadie la tapa. Mientras va entrando es `false`: todavía no sale sola. */
    var alFrente by mutableStateOf(false)
        private set

    private var efectivo by mutableStateOf<EfectivoPorConfirmar?>(null)

    /** El pedido vigente es de efectivo: no lo frena que «Tarjeta» esté en gris, y la pantalla no habla de la tarjeta. */
    val esEfectivo: Boolean get() = efectivo != null

    /** El efectivo con la cuenta ya revisada: la pantalla pregunta con [ConfirmarEfectivo]. */
    val porConfirmar: EfectivoPorConfirmar? get() = efectivo.takeIf { !ocupada }

    /** El número del pedido vigente: uno cancelado que termina tarde ya no manda ni libera el de después. */
    private var pedido = 0
    private var trabajo: Job? = null
    private var preparar: () -> Unit = {}
    private var sinConfirmar: () -> Unit = {}

    /** [sinConfirmar]: lo que hace la pantalla si el SERVIDOR no contestó, además del [aviso]. */
    fun abrir(sinConfirmar: () -> Unit = {}, preparar: () -> Unit) {
        if (mesa == null) return preparar()
        if (ocupada) return
        efectivo = null
        this.preparar = preparar
        this.sinConfirmar = sinConfirmar
        revisar(mesa)
    }

    /** [total] es lo que dice la pregunta. Fuera de Mesas no hay cuenta que revisar: pregunta de una vez. */
    fun cobrarEnEfectivo(total: String, sinConfirmar: () -> Unit = {}, registrar: () -> Unit) {
        if (ocupada) return
        efectivo = EfectivoPorConfirmar(total, registrar)
        this.sinConfirmar = sinConfirmar
        if (mesa != null) revisar(mesa)
    }

    private fun revisar(mesa: CobroDeMesa) {
        puedeSalirSola = false
        ocupada = true
        aviso = null
        val este = ++pedido
        trabajo = alcance.launch {
            try {
                val revision = mesa.revisar(esEfectivo)
                if (este == pedido) contestada = revision
            } finally {
                if (este == pedido && contestada == null) tirar()
            }
        }
    }

    /** «Confirmar»: registra una sola vez. */
    fun confirmar() {
        val confirmado = porConfirmar ?: return
        efectivo = null
        confirmado.registrar()
    }

    /** Otro aparato cambió la cuenta: un efectivo sin confirmar se revisa otra vez, y mientras no hay qué confirmar. La tarjeta no cambia. */
    fun laCuentaCambio() {
        val mesa = mesa ?: return
        val sinConfirmarse = efectivo ?: return
        // Ya contestó otra cosa que «sigue igual», o ya va de regreso: eso manda. Un «sigue igual» sin pintar todavía sí se revisa (Codex r3 #1).
        if (ocupada && trabajo?.isActive != true && contestada != RevisionDelLector.Sigue) return
        tirar()
        efectivo = sinConfirmarse
        revisar(mesa)
    }

    /**
     * [tarjeta]: si el botón que pidió la tarjeta sigue encendido en lo que se acaba de pintar; `null` = la pantalla ya está en otra cosa.
     */
    fun aplicar(tarjeta: Boolean?) {
        // La pregunta es del paso que la pidió: con «atrás» en ese instante quedaba encima de «Propina» (Codex r4 #1).
        if (tarjeta == null && porConfirmar != null) return soltar()
        val revision = contestada ?: return
        if (!alFrente) return
        if (tarjeta == null) return tirar()
        contestada = null
        when (revision) {
            RevisionDelLector.Sigue -> {
                ocupada = false
                when {
                    esEfectivo -> Unit  // dejar de estar ocupada ya es preguntar: [porConfirmar]
                    tarjeta -> preparar()
                    else -> Timber.i("🪑 [Puerta del lector] «Tarjeta» se apagó mientras se revisaba la cuenta: no abre")
                }
            }
            is RevisionDelLector.SinConfirmar -> {
                ocupada = false
                aviso = revision.aviso
                efectivo = null
                sinConfirmar()
            }
            // Se queda en «Preparando la tarjeta…»: la pantalla ya se va y no enseña «Método de Pago» un instante.
            is RevisionDelLector.Regresa -> mesa?.regresar?.invoke(revision.aviso)
        }
    }

    /** Cada vez que cambia lo que la pantalla sabe. Sale a lo más una vez. */
    fun salirSola(decision: SaleSola, preparar: () -> Unit) {
        if (!puedeSalirSola) return
        when {
            decision == SaleSola.NO -> puedeSalirSola = false
            alFrente && decision == SaleSola.SALE -> abrir(preparar = preparar)
        }
    }

    /** Se acabó la espera, el mesero tocó otra cosa o la pantalla dejó el frente: queda lo que haya debajo, esperando un toque. */
    fun soltar() {
        puedeSalirSola = false
        if (contestada !is RevisionDelLector.Regresa) tirar()
    }

    private fun tirar() {
        pedido++
        contestada = null
        efectivo = null
        ocupada = false
        trabajo?.cancel()
    }

    fun llegoAlFrente() {
        alFrente = true
    }

    fun dejoElFrente() {
        alFrente = false
        if (esDeMesa) soltar()
    }
}

/** [antesDeRegresar]: lo que la pantalla hace siempre antes de salir (`resetPayment`). */
@Composable
internal fun rememberPuertaDelLector(cobroDeMesa: CobroDeMesa?, antesDeRegresar: () -> Unit): PuertaDelLector {
    val alcance = rememberCoroutineScope()
    val antes = rememberUpdatedState(antesDeRegresar)
    val puerta = remember(cobroDeMesa) {
        PuertaDelLector(cobroDeMesa?.let { CobroDeMesa(it.saleSola, it.revisar, regresar = { aviso -> antes.value(); it.regresar(aviso) }) }, alcance)
    }
    LaunchedEffect(puerta) { cobroDeMesa?.cambios?.collect { puerta.laCuentaCambio() } }
    // El bloqueo y el mantenimiento remotos tapan la pantalla sin pausarla: cuentan como dejar el frente (como en «Cobrar mesa»).
    val tapada = LocalPantallaTapada.current
    LifecycleResumeEffect(puerta, tapada) {
        if (!tapada) puerta.llegoAlFrente()
        onPauseOrDispose { puerta.dejoElFrente() }
    }
    return puerta
}

/**
 * Aplica la respuesta de la revisión con lo que se acaba de pintar ([tarjeta], ver [PuertaDelLector.aplicar]). Va en un `SideEffect`: corre
 * justo después de pintar, y después de que [rememberPuertaDelLector] suelte el pedido si en esa misma pintada la terminal quedó tapada.
 */
@Composable
internal fun AplicarLaRevision(puerta: PuertaDelLector, tarjeta: Boolean?) {
    if ((puerta.contestada != null && puerta.alFrente) || puerta.porConfirmar != null) SideEffect { puerta.aplicar(tarjeta) }
}

/** En «Método de Pago»: si no hay nada que elegir, la tarjeta de la mesa sale sola; si no se puede en [ESPERA_PARA_SALIR_SOLA_MS], se toca. */
@Composable
internal fun SalirSolaSiNoHayNadaQueElegir(puerta: PuertaDelLector, decision: SaleSola, preparar: () -> Unit) {
    if (!puerta.puedeSalirSola) return
    LaunchedEffect(puerta, decision, puerta.alFrente) { puerta.salirSola(decision, preparar) }
    LaunchedEffect(puerta) {
        delay(ESPERA_PARA_SALIR_SOLA_MS)
        puerta.soltar()
    }
}

/**
 * «¿Confirmas que el cliente pagará $X en efectivo?» de [PuertaDelLector.porConfirmar]. En una mesa sale cuando termina la revisión, quizá
 * debajo de un dedo que sigue tocando: «Confirmar» se enciende al segundo, como los toques de la lista de cuentas (D20).
 * [tarjeta]: lo mismo que [AplicarLaRevision]; con `null` la pantalla ya va en otro paso y no se enseña ni una pintada.
 */
@Composable
internal fun ConfirmarEfectivo(puerta: PuertaDelLector, tarjeta: Boolean?) {
    val efectivo = puerta.porConfirmar?.takeIf { tarjeta != null } ?: return
    var encendido by remember(efectivo) { mutableStateOf(!puerta.esDeMesa) }
    LaunchedEffect(efectivo) {
        delay(SeleccionDeCuenta.IGNORAR_TOQUES_AL_ABRIR_MS)
        encendido = true
    }
    AlertDialog(
        onDismissRequest = puerta::soltar,
        title = {
            Text(
                text = "Confirmar pago en efectivo",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column {
                Text(
                    text = "¿Confirmas que el cliente pagará $${importeConDosDecimales(efectivo.total)} en efectivo?",
                    style = MaterialTheme.typography.bodyLarge
                )
                avisoAlConfirmarEfectivo(rememberConexionCompleta())?.let { aviso ->
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = aviso,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = { Button(onClick = puerta::confirmar, enabled = encendido) { Text("Confirmar") } },
        dismissButton = { TextButton(onClick = puerta::soltar) { Text("Cancelar") } },
    )
}

/** «Consumo $100.00 · Propina $15.00»; sin propina, el total ya lo dice todo. */
internal fun desgloseDelCobro(consumo: String, propina: String): String? =
    if ((propina.toBigDecimalOrNull()?.signum() ?: 0) > 0) {
        "Consumo $${importeConDosDecimales(consumo)} · Propina $${importeConDosDecimales(propina)}"
    } else {
        null
    }

/** Lo que dice la pantalla mientras [PuertaDelLector] revisa la cuenta. */
internal fun textoDeLaRevision(efectivo: Boolean) = if (efectivo) "Revisando la cuenta…" else "Preparando la tarjeta…"

/** El título mientras [PuertaDelLector] revisa la cuenta. */
internal fun tituloDeLaRevision(efectivo: Boolean) = if (efectivo) "Pago en Efectivo" else "Pago con Tarjeta"

/** Lo que el CLIENTE ve entre la propina y el lector (o la pregunta del efectivo): cuánto va a pagar, mientras se revisa la cuenta. */
@Composable
internal fun PreparandoLaTarjeta(total: String, consumo: String, propina: String, modifier: Modifier = Modifier, efectivo: Boolean = false) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(Spacing.Space5),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "$${importeConDosDecimales(total)}",
            style = MaterialTheme.typography.displayLarge,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        desgloseDelCobro(consumo, propina)?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(Spacing.Space5))
        AvoqadoBrandLoader(size = 72.dp)
        Spacer(Modifier.height(Spacing.Space3))
        Text(text = textoDeLaRevision(efectivo), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    }
}

@Preview(widthDp = 360, heightDp = 640, showBackground = true)
@Composable
private fun PreparandoLaTarjetaPreview() {
    AvoqadoTheme { PreparandoLaTarjeta(total = "82.23", consumo = "71.50", propina = "10.73") }
}
