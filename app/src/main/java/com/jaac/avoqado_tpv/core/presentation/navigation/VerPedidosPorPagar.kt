package com.jaac.avoqado_tpv.core.presentation.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController

/**
 * D661 (ronda 4): el «Ver» de la banda de los pedidos pagados en línea abre «Pedidos por pagar».
 *
 * Desde el cobro con tarjeta (su recibo o su rechazo, donde la banda también sale) primero sale al Inicio, como toda otra salida del
 * cobro (`popUpTo(Home)`, igual que «Nuevo pago» o «Ver en Pagos»). El ViewModel del cobro es de SU entrada: vivo debajo de «Pedidos
 * por pagar», el cobro siguiente (el «Cobrar» de un folio o uno que manda el POS) empujaba otro, y los dos escribían las banderas de
 * `PaymentStateHolder`, que tienen un solo escritor: el viejo podía apagar las de la venta nueva.
 *
 * [ventaEnCurso] se lee al tocar: la banda tarda hasta 250 ms en esconderse cuando arranca una venta, y un toque en ese rato no le quita
 * la pantalla al cobro (las otras salidas sólo existen con el cobro resuelto). Desde cualquier otra pantalla, como antes: «Pedidos por
 * pagar» encima y «atrás» regresa a donde estaba.
 *
 * Ruling 106: lo mismo en la confirmación de una devolución (también está en `RUTAS_DEL_COBRO_CON_TARJETA`). En la Nexgo, AngelPay
 * devuelve ahí, en el scope de esa pantalla: con AngelPay contestando, [ventaEnCurso] (`isCharging()` incluye la devolución en curso)
 * deja el toque sin efecto, y la devolución se registra. Antes de la llamada no salió dinero; después, el registro es `NonCancellable`.
 */
internal fun NavController.verPedidosPorPagar(ventaEnCurso: Boolean) {
    val desdeElCobro = currentDestination?.route in NavRoute.RUTAS_DEL_COBRO_CON_TARJETA
    if (desdeElCobro && ventaEnCurso) return
    navigate(NavRoute.PorPagar.route) {
        if (desdeElCobro) popUpTo(NavRoute.Home.route) { inclusive = false }
        launchSingleTop = true
    }
}

/**
 * Abre en «Pagos» ([ruta]) el cobro que la caja pide reembolsar. Si ya había una confirmación abierta se quita con todo lo que tenga encima, que ya acabó
 * (con algo en curso la solicitud se rechaza antes): con «Atrás» regresaba ella, o el «Reintentar» de su tarjeta, con un importe que la caja ya había
 * cambiado (hz:15ec4b14:D7, Codex r2 #2 y r3 #1).
 */
internal fun NavController.abrirReembolsoDeLaCaja(ruta: String) = navigate(ruta) {
    popUpTo(NavRoute.RefundConfirmation.route) { inclusive = true }
    launchSingleTop = true
}

/**
 * Sale de la confirmación de una devolución de la Nexgo ([entrada]) al terminar de registrarla; [refrescarPagos] pide a «Pagos» recargar.
 *
 * D661 · Ruling 116: sólo si [entrada] sigue arriba. El registro puede tardar hasta 25 s después de que AngelPay contestó, ya sin la
 * bandera de devolución en curso; en ese rato «Ver» o un cobro del POS ponen otra pantalla, y antes se sacaba ésa. La que se queda
 * debajo la cierra [cerrarSiYaSeDevolvio] al volver a ella.
 *
 * Sale aunque el freno de 300 ms de `safePopBackStack` esté corriendo (el «Atrás» que canceló ese cobro lo prende y se tragaba la salida): con
 * la revisión de arriba no puede sacar dos. Lo sigue prendiendo, para que un «Atrás» impaciente no saque también «Pagos».
 */
internal fun NavController.salirDeLaDevolucion(entrada: NavBackStackEntry, refrescarPagos: Boolean) {
    if (currentBackStackEntry !== entrada) return
    if (refrescarPagos) previousBackStackEntry?.savedStateHandle?.set("refreshAfterRefund", true)
    if (!safePopBackStack()) popBackStack()
}

private const val YA_SE_DEVOLVIO = "yaSeDevolvio"

/** AngelPay ya devolvió el dinero de esta confirmación: se anota en cuanto contesta, antes de registrarla, porque desde ahí otra pantalla puede taparla. */
internal fun NavBackStackEntry.anotarQueYaSeDevolvio() = savedStateHandle.set(YA_SE_DEVOLVIO, true)

/**
 * hz:736a17d8:D5 · Al volver a una confirmación que un cobro del POS tapó, regresa a «Pagos» y no pinta «Confirmar reembolso» otra vez, de algo que ya se
 * devolvió. `true`: no hay nada que pintar. Se lee al entrar y no en vivo: la que sigue arriba mientras se registra sale como siempre, con su aviso.
 */
@Composable
internal fun NavController.cerrarSiYaSeDevolvio(entrada: NavBackStackEntry): Boolean {
    val ya = remember(entrada) { entrada.savedStateHandle.get<Boolean>(YA_SE_DEVOLVIO) == true }
    if (ya) LaunchedEffect(entrada) { salirDeLaDevolucion(entrada, refrescarPagos = true) }
    return ya
}
