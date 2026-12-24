package com.jaac.avoqado_tpv.core.presentation.navigation

import android.app.Application
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavGraph
import androidx.navigation.NavGraphNavigator
import androidx.navigation.NavHostController
import androidx.navigation.Navigator
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * D9 (encargo 49276c, 15-nov). Mesa → «Pagar» → «Tarjeta» con un abono → aprobado → «Continuar pagando» dejaba la
 * pila `[Tables, TableOrder(viejo), TableCheckout(viejo), TableOrder(nuevo)]`: «atrás» en la cuenta nueva caía en la
 * «Cobrar mesa» vieja, con el saldo de ANTES de la tarjeta, y su «Efectivo» cobraba de más.
 *
 * Se prueba con un NavController real (Robolectric) y destinos de mentira con las MISMAS rutas de la app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class VolverALaCuentaDeLaMesaTest {

    @Navigator.Name("prueba")
    private class NavegadorDePrueba : Navigator<NavDestination>() {
        override fun createDestination(): NavDestination = NavDestination(this)
    }

    private fun controladorEnElCobroDeLaMesa(): NavHostController = controladorEnElPlano().apply {
        // El camino real: Mesas → cuenta de la mesa → «Cobrar mesa» → «Cobrar» (tarjeta).
        navigate(NavRoute.TableOrder.route)
        navigate(NavRoute.TableCheckout.route)
        navigate(NavRoute.Payment.route)
    }

    private fun controladorEnElPlano(): NavHostController {
        val nav = NavHostController(ApplicationProvider.getApplicationContext())
        val navegador = NavegadorDePrueba()
        nav.navigatorProvider.addNavigator(navegador)
        val grafo = NavGraph(nav.navigatorProvider.getNavigator(NavGraphNavigator::class.java))
        // Sin `NavRoute.Home`: si es la PRIMERA ruta que se toca en el proceso, el companion de NavRoute (que lee
        // `Home.route`) se inicializa con `Home` todavía en null y truena (ExceptionInInitializerError, CI del PR #52).
        // La pila empieza en el plano de mesas, que es lo que importa aquí.
        listOf(NavRoute.Tables, NavRoute.TableOrder, NavRoute.TableMenu, NavRoute.TableCheckout, NavRoute.Payment)
            .forEach { ruta -> grafo.addDestination(navegador.createDestination().apply { route = ruta.route }) }
        grafo.setStartDestination(NavRoute.Tables.route)
        nav.graph = grafo
        return nav
    }

    private fun NavController.tiene(ruta: NavRoute): Boolean =
        runCatching { getBackStackEntry(ruta.route) }.isSuccess

    @Test
    fun `P1 tras continuar pagando no queda ningun cobro de mesa viejo en la pila`() {
        val nav = controladorEnElCobroDeLaMesa()

        nav.volverALaCuentaDeLaMesa()

        assertEquals(NavRoute.TableOrder.route, nav.currentDestination?.route)
        assertFalse("«Cobrar» sigue en la pila", nav.tiene(NavRoute.Payment))
        assertFalse(
            "La «Cobrar mesa» vieja sigue en la pila: «atrás» ofrecería el saldo de antes de la tarjeta",
            nav.tiene(NavRoute.TableCheckout),
        )
    }

    @Test
    fun `P1 atras desde la cuenta nueva regresa al plano de mesas`() {
        val nav = controladorEnElCobroDeLaMesa()

        nav.volverALaCuentaDeLaMesa()
        assertTrue(nav.popBackStack())

        assertEquals(
            "«Atrás» desde la cuenta nueva debe llevar al plano de mesas, no a la cuenta ni al cobro viejos",
            NavRoute.Tables.route,
            nav.currentDestination?.route,
        )
    }

    @Test
    fun `D2 cobrar desde la ventana deja la cuenta debajo, como el camino de siempre`() {
        val nav = controladorEnElPlano()

        nav.abrirCobroDeLaMesa()

        assertEquals(NavRoute.TableCheckout.route, nav.currentDestination?.route)
        assertTrue(nav.popBackStack())
        assertEquals(NavRoute.TableOrder.route, nav.currentDestination?.route)
        assertTrue(nav.popBackStack())
        assertEquals(NavRoute.Tables.route, nav.currentDestination?.route)
    }

    @Test
    fun `D2 un doble toque en Cobrar no apila dos cobros`() {
        val nav = controladorEnElPlano()

        nav.abrirCobroDeLaMesa()
        nav.abrirCobroDeLaMesa()

        nav.popBackStack()
        nav.popBackStack()
        assertEquals(NavRoute.Tables.route, nav.currentDestination?.route)
    }

    @Test
    fun `D2 Cobrar y Ver cuenta casi a la vez abren solo lo primero`() {
        // Codex código r1 #3: la ventana tiene dos botones; el segundo toque no pone «Ver cuenta» encima de «Cobrar mesa».
        val nav = controladorEnElPlano()

        nav.abrirCobroDeLaMesa()
        nav.abrirCuentaDeLaMesa()

        assertEquals(NavRoute.TableCheckout.route, nav.currentDestination?.route)
    }

    @Test
    fun `D4 abrir una mesa entra al menu y atras cae en la cuenta, no en el plano`() {
        // Quien manda la ronda y pregunta por lo que falta de enviar es la cuenta: tiene que estar debajo.
        val nav = controladorEnElPlano()

        nav.abrirMenuDeLaMesa()
        nav.abrirMenuDeLaMesa() // un doble toque no apila dos menús

        assertEquals(NavRoute.TableMenu.route, nav.currentDestination?.route)
        assertTrue(nav.popBackStack())
        assertEquals(NavRoute.TableOrder.route, nav.currentDestination?.route)
        assertTrue(nav.popBackStack())
        assertEquals(NavRoute.Tables.route, nav.currentDestination?.route)
    }

    /** N86, 23-dic: el segundo toque de «Volver a Mesas» caía en la cuenta, que todavía se estaba yendo, y se salía hasta el inicio. */
    @Test
    fun `D4 un doble toque en atras regresa una sola pantalla`() {
        val nav = controladorEnElPlano()
        nav.abrirCobroDeLaMesa()
        val cobrar = nav.currentBackStackEntry!!

        SafeNavigationHelper.resetForTesting()
        assertTrue(nav.regresarDe(cobrar))
        SafeNavigationHelper.resetForTesting() // medio segundo después: el candado de 300 ms ya no lo detiene
        assertFalse(nav.regresarDe(cobrar))

        assertEquals(NavRoute.TableOrder.route, nav.currentDestination?.route)
    }

    @Test
    fun `D2 tras continuar pagando desde el atajo tampoco queda un cobro viejo`() {
        val nav = controladorEnElPlano()
        nav.abrirCobroDeLaMesa()
        nav.navigate(NavRoute.Payment.route)

        nav.volverALaCuentaDeLaMesa()

        assertEquals(NavRoute.TableOrder.route, nav.currentDestination?.route)
        assertFalse(nav.tiene(NavRoute.TableCheckout))
    }

    @Test
    fun `D5 al separar se vuelve a entrar a Cobrar sin dejar debajo el de la cuenta anterior`() {
        // hz:14c40593:D5: «atrás» caía en el cobro de la cuenta original, con lo que debía antes de separarla.
        val nav = controladorEnElPlano()
        nav.abrirCobroDeLaMesa()
        val anterior = nav.currentBackStackEntry!!

        nav.volverAEntrarACobrar(anterior)

        assertEquals(NavRoute.TableCheckout.route, nav.currentDestination?.route)
        assertFalse("Es la misma pantalla, con la propina de la otra cuenta", nav.currentBackStackEntry?.id == anterior.id)
        assertTrue(nav.popBackStack())
        assertEquals(NavRoute.TableOrder.route, nav.currentDestination?.route)
        assertTrue(nav.popBackStack())
        assertEquals(NavRoute.Tables.route, nav.currentDestination?.route)

        // El MESERO ya se salió: el cobro que se iba no lo regresa.
        nav.volverAEntrarACobrar(anterior)
        assertEquals(NavRoute.Tables.route, nav.currentDestination?.route)
    }

    @Test
    fun `P1 continuar pagando en Mesas usa volverALaCuentaDeLaMesa`() {
        val navegacion = File(
            "src/main/java/com/jaac/avoqado_tpv/core/presentation/navigation/AppNavigation.kt",
        ).readText()
        val inicio = navegacion.indexOf("onNavigateToOrder = { continueOrderId, continueTableId ->")
        require(inicio >= 0) { "No encontré onNavigateToOrder del cobro Blumon en AppNavigation.kt" }
        val ramaDeMesas = navegacion.substring(
            navegacion.indexOf("} else if (cameFromTables) {", inicio),
            navegacion.indexOf("} else {", navegacion.indexOf("} else if (cameFromTables) {", inicio)),
        )
        assertTrue(
            "La rama de Mesas de «Continuar pagando» debe regresar con volverALaCuentaDeLaMesa(): sólo quitar " +
                "«Cobrar» deja la «Cobrar mesa» vieja debajo",
            ramaDeMesas.contains("volverALaCuentaDeLaMesa()"),
        )
    }
}
