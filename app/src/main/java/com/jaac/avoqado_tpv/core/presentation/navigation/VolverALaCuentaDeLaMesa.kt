package com.jaac.avoqado_tpv.core.presentation.navigation

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController

/**
 * 🪑 Mesas · D9 (encargo 49276c, 15-nov): de «Cobrar» de regreso a la cuenta de la mesa — «Continuar pagando» tras un
 * abono con tarjeta, o el botón atrás de «Cobrar» antes de cobrar.
 *
 * La pila al llegar aquí es `[…, Tables, TableOrder, TableCheckout, Payment]`. Antes se hacía
 * `navigate(TableOrder) { popUpTo(Payment, inclusive) }`, que sólo quitaba «Cobrar» y dejaba
 * `[…, Tables, TableOrder(viejo), TableCheckout(viejo), TableOrder(nuevo)]`: al tocar «atrás» en la cuenta nueva el
 * mesero caía en la «Cobrar mesa» VIEJA, que no se recarga al volver y seguía ofreciendo el saldo de ANTES de la
 * tarjeta; cobrar «Efectivo» ahí cobraba de más por lo que ya pagó la tarjeta.
 *
 * Ahora se quitan también la cuenta y el cobro viejos: la pila queda `[…, Tables, TableOrder(nuevo)]`, la cuenta nueva
 * lee el saldo fresco al nacer (su `loadCheck()`) y «atrás» regresa al plano de mesas.
 *
 * Siempre hay una `TableOrder` debajo: «Cobrar» con `entryPoint = "tables"` sólo lo abre `TableCheckout`, y a ésta se
 * llega desde `TableOrder` o con [abrirCobroDeLaMesa], que pone una debajo.
 */
internal fun NavController.volverALaCuentaDeLaMesa() {
    navigate(NavRoute.TableOrder.route) {
        popUpTo(NavRoute.TableOrder.route) { inclusive = true }
    }
}

/**
 * hz:d9cc7052:D2: «Cobrar» desde la ventana de la mesa, sin pasar por «Ver cuenta». La cuenta queda DEBAJO, en la misma pila de
 * siempre (`[…, Tables, TableOrder, TableCheckout]`): de ella dependen [volverALaCuentaDeLaMesa] y quien suelta la sesión de la mesa
 * al regresar al plano (`TableOrderViewModel.exitToFloor`). Sólo desde el plano: un doble toque no apila dos cobros.
 */
internal fun NavController.abrirCobroDeLaMesa() {
    if (currentDestination?.route != NavRoute.Tables.route) return
    navigate(NavRoute.TableOrder.route)
    navigate(NavRoute.TableCheckout.route)
}

/**
 * hz:9a3fa1e1:D4: una mesa recién abierta, o «Agregar productos» desde el plano: directo al menú. La cuenta queda DEBAJO, como en
 * [abrirCobroDeLaMesa]: «atrás» cae en ella y es quien manda la ronda.
 */
internal fun NavController.abrirMenuDeLaMesa() {
    if (currentDestination?.route != NavRoute.Tables.route) return
    navigate(NavRoute.TableOrder.route)
    navigate(NavRoute.TableMenu.route)
}

/**
 * hz:14c40593:D5: se separó una cuenta desde «Cobrar»: se vuelve a entrar para cobrar la nueva, sin propina ni nada de la anterior. Sólo si
 * ese «Cobrar» ([entrada]) sigue al frente: el que ya se está yendo no abre nada.
 */
internal fun NavController.volverAEntrarACobrar(entrada: NavBackStackEntry) {
    if (currentBackStackEntry != entrada) return
    navigate(NavRoute.TableCheckout.route) {
        popUpTo(NavRoute.TableCheckout.route) { inclusive = true }
    }
}

/**
 * hz:9a3fa1e1:D4 (N86, 23-dic): «atrás» de una pantalla de Mesas, sólo si [entrada] sigue al frente. Mientras se va (0.7 s) todavía recibe toques, y el
 * segundo de «Volver a Mesas» se salía hasta el inicio.
 */
internal fun NavController.regresarDe(entrada: NavBackStackEntry): Boolean = currentBackStackEntry == entrada && safePopBackStack()

/** «Ver cuenta» desde el plano. Sólo desde ahí: si «Cobrar» de la misma ventana ya abrió, no se pone encima (Codex código r1 #3). */
internal fun NavController.abrirCuentaDeLaMesa() {
    if (currentDestination?.route == NavRoute.Tables.route) navigate(NavRoute.TableOrder.route)
}
