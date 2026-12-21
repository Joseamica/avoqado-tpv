package com.jaac.avoqado_tpv.core.presentation.navigation

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import com.jaac.avoqado_tpv.features.payment.presentation.CobroDeMesa
import com.jaac.avoqado_tpv.features.payment.presentation.RevisionDelLector
import com.jaac.avoqado_tpv.features.tables.presentation.SALISTE_DE_LA_CUENTA
import com.jaac.avoqado_tpv.features.tables.presentation.TableCheckoutViewModel
import kotlinx.coroutines.flow.emptyFlow
import timber.log.Timber

/**
 * hz:d9cc7052:D2 (bloque 2): el cobro con tarjeta de «Cobrar mesa», para la PAX y la Nexgo. Quien revisa la cuenta antes del lector es la
 * MISMA «Cobrar mesa» que entregó la tarjeta: sigue viva debajo en la pila, también tras «Abrir caja» (que sólo reemplaza esta entrada).
 *
 * Sale sola sólo la primera vez que se muestra esta venta: la marca vive en la entrada, así que una pantalla recreada, o la que vuelve de
 * «Abrir caja» (la copia `irATurnosDesdeElCobro`), piden el toque de siempre. `null` si el cobro no es de una mesa.
 */
@Composable
internal fun rememberCobroDeMesa(
    navController: NavController,
    entrada: NavBackStackEntry,
    yaSeIntentoCobrar: () -> Boolean,
): CobroDeMesa? {
    if (entrada.savedStateHandle.get<String>("entryPoint") != "tables") return null
    val context = LocalContext.current
    val deLaMesa = remember(entrada) { runCatching { navController.getBackStackEntry(NavRoute.TableCheckout.route) }.getOrNull() }
    val cobrarMesa: TableCheckoutViewModel? = deLaMesa?.let { hiltViewModel(it) }
    val cobro = remember(entrada, cobrarMesa) {
        CobroDeMesa(
            saleSola = entrada.savedStateHandle.get<Boolean>(CLAVE_PANTALLA_DE_PAGO_YA_MOSTRADA) != true,
            revisar = { efectivo -> cobrarMesa?.revisarAntesDelLector(yaSeIntentoCobrar(), efectivo) ?: RevisionDelLector.Regresa(SALISTE_DE_LA_CUENTA) },
            regresar = { aviso ->
                Timber.i("🪑 [Mesas] El lector no se abrió: %s", aviso)
                // Sin mesa activa «Cobrar mesa» salta al plano y su aviso no se alcanza a ver.
                if (aviso == SALISTE_DE_LA_CUENTA) Toast.makeText(context, aviso, Toast.LENGTH_LONG).show()
                if (navController.currentBackStackEntry?.id == entrada.id &&
                    !navController.popBackStack(NavRoute.TableCheckout.route, inclusive = false)
                ) {
                    navController.popBackStack()
                }
            },
            salirSinCobrar = {
                (!yaSeIntentoCobrar() && cobrarMesa != null && navController.popBackStack(NavRoute.TableCheckout.route, inclusive = false))
                    .also { volvio -> if (volvio) cobrarMesa?.cobroConTarjetaNoSeIntento() }
            },
            quedaPorPagar = { cobrarMesa?.quedaDespuesDeLoEntregado() },
            cambios = cobrarMesa?.cambiosDeLaCuenta ?: emptyFlow(),
        )
    }
    SideEffect { entrada.savedStateHandle[CLAVE_PANTALLA_DE_PAGO_YA_MOSTRADA] = true }
    return cobro
}
