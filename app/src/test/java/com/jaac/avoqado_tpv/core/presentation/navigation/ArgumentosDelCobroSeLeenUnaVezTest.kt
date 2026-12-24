package com.jaac.avoqado_tpv.core.presentation.navigation

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 🔴 D.7 (2026-09-11). Las dos pantallas de cobro (Blumon y AngelPay) leían sus argumentos del
 * `previousBackStackEntry` EN CADA RECOMPOSICIÓN. Ese valor se calcula contra el TOPE actual del
 * NavController, no contra la entrada que lanzó el cobro, así que:
 *
 *  - **Camino 1:** cuando una solicitud remota B tapa la pantalla ya resuelta de A, el colector
 *    escribe los argumentos de B en el handle de Home y empuja otra entrada; la pantalla de A que
 *    va saliendo se recompone, lee los de B y se los pasa a SU ViewModel.
 *  - **Camino 2:** si un cobro remoto se abrió sobre Cobrar o Mesas y se sale con el botón atrás
 *    del sistema, nadie limpia sus argumentos; el siguiente cobro LOCAL desde esa pantalla nace
 *    remoto, con la propina y (en venta rápida) la orden de la solicitud anterior.
 *
 * Esta prueba es ESTÁTICA a propósito, como la de los botones de turnos: no comprueba un valor,
 * comprueba que nadie vuelva a leer los argumentos del lanzador fuera de
 * [congelarArgumentosDeCobro] (que los copia UNA vez a la entrada propia y los borra del lanzador).
 * El comportamiento del congelado se prueba en [PaymentNavigationStateTest].
 */
class ArgumentosDelCobroSeLeenUnaVezTest {

    private val navegacion = File(
        "src/main/java/com/jaac/avoqado_tpv/core/presentation/navigation/AppNavigation.kt",
    ).readText()

    private fun cuerpoDe(ruta: String): String {
        val inicio = navegacion.indexOf("composable($ruta)")
        require(inicio >= 0) { "No encontré composable($ruta) en AppNavigation.kt" }
        val fin = navegacion.indexOf("composable(", inicio + 1)
        return navegacion.substring(inicio, if (fin < 0) navegacion.length else fin)
    }

    private val relecturaDelLanzador = Regex("""previousBackStackEntry\?\.savedStateHandle\?\.get""")

    @Test
    fun `P1 la pantalla de cobro Blumon no relee los argumentos del lanzador`() {
        val cuerpo = cuerpoDe("NavRoute.Payment.route")
        assertEquals(
            "La pantalla de cobro Blumon volvió a leer sus argumentos del previousBackStackEntry: la " +
                "pantalla que sale se lleva los del cobro siguiente. Léelos del handle congelado.",
            0,
            relecturaDelLanzador.findAll(cuerpo).count(),
        )
        assertTrue(
            "La pantalla de cobro Blumon debe congelar sus argumentos con congelarArgumentosDeCobro(...).",
            cuerpo.contains("congelarArgumentosDeCobro("),
        )
    }

    @Test
    fun `P1 la pantalla de cobro AngelPay no relee los argumentos del lanzador`() {
        val cuerpo = cuerpoDe("NavRoute.AngelPayPayment.route")
        assertEquals(
            "La pantalla de cobro AngelPay volvió a leer sus argumentos del previousBackStackEntry: la " +
                "pantalla que sale se lleva los del cobro siguiente. Léelos del handle congelado.",
            0,
            relecturaDelLanzador.findAll(cuerpo).count(),
        )
        assertTrue(
            "La pantalla de cobro AngelPay debe congelar sus argumentos con congelarArgumentosDeCobro(...).",
            cuerpo.contains("congelarArgumentosDeCobro("),
        )
    }

    /**
     * 💵 D2 «Cobrar sin red» (21-oct-2026): la ruta Blumon decidía esperar al lector ANTES de leer sus
     * argumentos, así que no podía saber que el cobro iba en sólo efectivo. Ahora congela primero y la
     * compuerta respeta `soloEfectivo`.
     */
    @Test
    fun `D2 la ruta Blumon congela sus argumentos antes de la compuerta del lector y respeta soloEfectivo`() {
        assertTrue("\"soloEfectivo\" debe estar en CLAVES_DE_COBRO", "soloEfectivo" in CLAVES_DE_COBRO)
        val cuerpo = cuerpoDe("NavRoute.Payment.route")
        val congela = cuerpo.indexOf("congelarArgumentosDeCobro(")
        val compuerta = cuerpo.indexOf("awaitPaxPaymentReady(")
        assertTrue("No encontré la compuerta del lector en la ruta Blumon", compuerta >= 0)
        assertTrue(
            "La ruta Blumon espera al lector antes de leer sus argumentos: no puede saber que el cobro es sólo efectivo.",
            congela in 0 until compuerta,
        )
        assertTrue(
            "La compuerta del lector de la ruta Blumon debe decidirse con rutaDePagoEsperaAlLector(…, soloEfectivo) " +
                "(su comportamiento se prueba en SoloEfectivoSinRedTest).",
            cuerpo.contains("rutaDePagoEsperaAlLector(") && cuerpo.contains("soloEfectivo = soloEfectivo"),
        )
    }

    /**
     * 🧾 hz:nube0000:na572d47 (24-nov): la compuerta se revisa en cada dibujo y la renovación diaria del SDK puede apagar «lector
     * listo» con el recibo «Total pagado» a la vista. Antes de cobrar sigue igual; con un cobro hecho en la entrada ya no vuelve: el
     * estado se lee del ViewModel de la pantalla antes de la compuerta (sólo si ya se mostró, para no crearlo antes) y queda guardado
     * por entrada.
     */
    @Test
    fun `la compuerta del lector de la ruta Blumon nunca tapa una pantalla que ya cobro`() {
        val cuerpo = cuerpoDe("NavRoute.Payment.route")
        val mostrada = cuerpo.indexOf("var pantallaYaMostrada by remember { mutableStateOf(false) }")
        val guardado = cuerpo.indexOf("var cobroHechoEnEstaEntrada by remember { mutableStateOf(false) }")
        val lee = cuerpo.indexOf("val cobroHechoAhora = if (pantallaYaMostrada) {")
        val actual = cuerpo.indexOf("vmDeLaPantalla.state.value.yaCobro() || entregado.yaCobro()")
        val fija = cuerpo.indexOf("SideEffect { if (cobroHechoAhora) cobroHechoEnEstaEntrada = true }")
        assertTrue("El estado del cobro debe leerse en su valor actual además de la suscripción", actual in lee until fija)
        val pasa = cuerpo.indexOf("yaCobro = cobroHechoEnEstaEntrada || cobroHechoAhora,")
        val espera = cuerpo.indexOf("awaitPaxPaymentReady(")
        // hz:80ad6cb1:D2 (Codex c-r9 #4): la marca también queda en la entrada, para una pantalla que se vuelve a dibujar.
        val marca = cuerpo.indexOf(
            "pantallaYaMostrada = true\n                backStackEntry.savedStateHandle[CLAVE_PANTALLA_DE_PAGO_YA_MOSTRADA] = true",
        )
        assertTrue("Faltan las marcas guardadas por entrada antes de la compuerta", mostrada >= 0 && guardado >= 0 && maxOf(mostrada, guardado) < lee)
        assertTrue("El estado del cobro debe leerse y fijarse antes de la compuerta", lee in 0 until fija && fija < pasa)
        assertTrue("La compuerta debe recibir yaCobro antes de esperar al lector", pasa in 0 until espera)
        assertTrue("La pantalla mostrada se marca al dibujarla, después de la compuerta", marca > espera)
    }

    @Test
    fun `D2 Cobrar usa las reglas puras para no esperar al lector en solo efectivo`() {
        val cuerpo = cuerpoDe("NavRoute.Checkout.route")
        // D671: la espera del lector y la escritura de los argumentos viven en abrirUnSoloCobro / escribirArgumentosDeCobrar.
        assertTrue(
            "La entrada desde Cobrar debe decidir con cobrarSaltaElLector(…) y la regla de la tarjeta tarjetaSinRed(…) " +
                "(su comportamiento se prueba en SoloEfectivoSinRedTest), y saltarse awaitPaxPaymentReady con soloEfectivo.",
            cuerpo.contains("cobrarSaltaElLector(") && cuerpo.contains("tarjetaSinRed(") &&
                cuerpo.contains("lectorListo = {") && cuerpo.contains("awaitPaxPaymentReady(context, initializationManager, \"Checkout payment\")") &&
                cuerpoDeLaFuncion("internal fun abrirUnSoloCobro(").contains("if (!soloEfectivo && !lectorListo()) return@launch"),
        )
        assertTrue(
            "La entrada desde Cobrar debe pasarle \"soloEfectivo\" a la pantalla de cobro.",
            cuerpo.contains("escribirArgumentosDeCobrar(handle, payload, soloEfectivo)") &&
                cuerpoDeLaFuncion("internal fun escribirArgumentosDeCobrar(").contains("set(\"soloEfectivo\", soloEfectivo)"),
        )
    }

    /** Su ruta va con nombre (`route = …`): desde ahí hasta la siguiente pantalla. */
    private fun confirmacionDelReembolso(): String =
        navegacion.substringAfter("route = NavRoute.RefundConfirmation.route,").substringBefore("composable(")

    /** D671: el cuerpo de una función de nivel superior de AppNavigation.kt (hasta la llave que la cierra en la columna 0). */
    private fun cuerpoDeLaFuncion(firma: String): String {
        val inicio = navegacion.indexOf(firma)
        require(inicio >= 0) { "No encontré «$firma» en AppNavigation.kt" }
        return navegacion.substring(inicio, navegacion.indexOf("\n}\n", inicio))
    }

    /**
     * 💵 D7 (19-nov-2026): tras abrir la app sin red en la PAX, «Pago rápido» esperaba al lector de Blumon (que sin red no
     * termina) y no dejaba cobrar ni en efectivo. Sus dos entradas (el monto del Inicio y la pantalla de monto) deciden
     * igual que Cobrar: sin red y con el lector sin preparar, sólo efectivo y sin esperar; con red, esperan como siempre.
     */
    @Test
    fun `D7 Pago rapido desde la pantalla de monto no espera al lector en solo efectivo`() {
        val cuerpo = cuerpoDe("NavRoute.FastPaymentEntry.route")
        assertTrue(
            "La pantalla de monto de Pago rápido debe decidir con pagoRapidoVaEnSoloEfectivo() y saltarse awaitPaxPaymentReady " +
                "con soloEfectivo, y pasarlo al abrir el cobro (EnvioDePagoRapido.abrir → prepareManualPaymentArgs, D667).",
            cuerpo.contains("pagoRapidoVaEnSoloEfectivo()") &&
                cuerpo.contains("!soloEfectivo && !awaitPaxPaymentReady(") &&
                cuerpo.contains(".abrir(turno, navController, getPaymentRoute(), amount, soloEfectivo)"),
        )
    }

    @Test
    fun `D7 Pago rapido desde el Inicio no espera al lector en solo efectivo`() {
        val inicio = navegacion.indexOf("onStartPaymentWithAmount = { amount ->")
        require(inicio >= 0) { "No encontré onStartPaymentWithAmount en AppNavigation.kt" }
        val cuerpo = navegacion.substring(inicio, navegacion.indexOf("onNavigateToShifts", inicio))
        assertTrue(
            "El Pago rápido del Inicio debe decidir con pagoRapidoVaEnSoloEfectivo() y saltarse awaitPaxPaymentReady " +
                "con soloEfectivo, y pasarlo al abrir el cobro (EnvioDePagoRapido.abrir → prepareManualPaymentArgs, D667).",
            cuerpo.contains("pagoRapidoVaEnSoloEfectivo()") &&
                cuerpo.contains("!soloEfectivo && !awaitPaxPaymentReady(") &&
                cuerpo.contains(".abrir(turno, navController, getPaymentRoute(), amount, soloEfectivo)"),
        )
    }

    @Test
    fun `D7 la regla de Pago rapido es la misma de Cobrar sin orden`() {
        val inicio = navegacion.indexOf("val pagoRapidoVaEnSoloEfectivo")
        require(inicio >= 0) { "No encontré pagoRapidoVaEnSoloEfectivo en AppNavigation.kt" }
        val cuerpo = navegacion.substring(inicio, inicio + 1200)
        assertTrue(
            "pagoRapidoVaEnSoloEfectivo debe usar cobrarSaltaElLector(…) con tarjetaSinRed(…, esCobro = true, …), " +
                "la regla de un cobro de Cobrar sin orden (su comportamiento se prueba en SoloEfectivoSinRedTest).",
            cuerpo.contains("cobrarSaltaElLector(") && cuerpo.contains("tarjetaSinRed(") &&
                cuerpo.contains("esCobro = true"),
        )
    }

    /**
     * 💵 C2b «Cobrar» sin red (21-oct-2026): la venta local va SIEMPRE en sólo efectivo (sin esperar al lector de Blumon, que sin red no
     * termina) y lleva su venta guardada en `"ventaLocalJson"`, que se congela con los demás argumentos del cobro.
     */
    @Test
    fun `C2b la venta local de Cobrar va en sólo efectivo y lleva su venta en ventaLocalJson`() {
        assertTrue("\"ventaLocalJson\" debe estar en CLAVES_DE_COBRO", "ventaLocalJson" in CLAVES_DE_COBRO)
        val cuerpo = cuerpoDe("NavRoute.Checkout.route")
        assertTrue(
            "Una venta local de Cobrar debe ir en sólo efectivo aunque haya lector listo o red: " +
                "`val soloEfectivo = payload is …VentaLocal || cobrarSaltaElLector(…)`.",
            Regex("""val soloEfectivo = payload is [\w.]*PaymentNavigationPayload\.VentaLocal \|\|\s*cobrarSaltaElLector\(""")
                .containsMatchIn(cuerpo),
        )
        assertTrue(
            "La entrada desde Cobrar debe pasarle la venta guardada a la pantalla de cobro en \"ventaLocalJson\".",
            cuerpoDeLaFuncion("internal fun escribirArgumentosDeCobrar(").contains("set(\"ventaLocalJson\", payload.ventaLocalJson)"),
        )
        val limpieza = navegacion.substring(navegacion.indexOf("fun clearPaymentArgs("))
        assertTrue(
            "clearPaymentArgs debe quitar \"ventaLocalJson\": un cobro rápido nuevo no puede heredar la venta guardada de otro.",
            limpieza.substring(0, limpieza.indexOf("\n}")).contains("handle.remove<String>(\"ventaLocalJson\")"),
        )
    }

    /**
     * 🧾 Tienda híbrida (P3, 6-nov-2026): el cobro de un folio lleva su comanda en `"folio"`. Se congela con los demás
     * argumentos, la leen las DOS pantallas de cobro (PAX y Nexgo) y `clearPaymentArgs` la quita: un cobro rápido nuevo no puede
     * nacer como el folio de otro. Y un folio nunca vuelve al Inicio sin pasar por sus folios («Órdenes», que dejaba imprimir su comanda sin pagar, ya no existe: D34).
     */
    @Test
    fun `P3 la llave folio se congela, la leen las dos pantallas de cobro y clearPaymentArgs la quita`() {
        assertTrue("\"folio\" debe estar en CLAVES_DE_COBRO", "folio" in CLAVES_DE_COBRO)
        listOf("NavRoute.Payment.route", "NavRoute.AngelPayPayment.route").forEach { ruta ->
            assertTrue(
                "composable($ruta) debe leer la comanda del folio: argumentosDelCobro.get<ComandaDeFolio>(\"folio\").",
                cuerpoDe(ruta).contains("argumentosDelCobro.get<ComandaDeFolio>(\"folio\")"),
            )
        }
        val limpieza = navegacion.substring(navegacion.indexOf("fun clearPaymentArgs("))
        assertTrue(
            "clearPaymentArgs debe quitar \"folio\".",
            limpieza.substring(0, limpieza.indexOf("\n}")).contains("handle.remove<ComandaDeFolio>(\"folio\")"),
        )
        val alPedido = cuerpoDe("NavRoute.Payment.route").substringAfter("onNavigateToOrder = {")
        assertTrue(
            "En la ruta Blumon, volver «al pedido» de un folio debe regresar a la lista de folios antes que al Inicio (D34).",
            alPedido.indexOf("volverALosFolios(") in 0 until alPedido.indexOf("popAlInicio("),
        )
    }

    /**
     * 🧾 Hito 3 (24-dic): con la referencia del cobro el motor propio encuentra su venta en la terminal, y con lo ya reembolsado sabe que no
     * puede cancelarla completa. Sin una de las dos, reembolsaría a ciegas o no reembolsaría.
     */
    @Test
    fun `el reembolso lleva la referencia del cobro y lo ya reembolsado hasta la pantalla de cobro`() {
        val confirma = confirmacionDelReembolso()
        val paga = cuerpoDe("NavRoute.Payment.route")
        val limpieza = navegacion.substring(navegacion.indexOf("fun clearPaymentArgs(")).let { it.substring(0, it.indexOf("\n}")) }
        for ((clave, origen) in mapOf(
            "originalReferenceNumber" to "paymentHandle?.get<String>(\"referenceNumber\")",
            "alreadyRefundedAmount" to "refundedAmount.toString()",
        )) {
            assertTrue("la confirmación escribe $clave", confirma.contains("set(\"$clave\", $origen)"))
            assertTrue("la pantalla de cobro lee $clave", paga.contains("argumentosDelCobro.get<String>(\"$clave\")"))
            assertTrue("$clave está en CLAVES_DE_COBRO", clave in CLAVES_DE_COBRO)
            assertTrue("clearPaymentArgs quita $clave", limpieza.contains("handle.remove<String>(\"$clave\")"))
        }
    }

    /** Blumon sólo cancela la venta completa por la vía del motor; con el lector del SDK la confirmación sigue ofreciendo una parte. */
    @Test
    fun `solo con el motor propio el reembolso es de la venta completa`() {
        val confirma = confirmacionDelReembolso()
        assertTrue(confirma.contains("val devuelveUnaParte = BuildConfig.ENABLE_PAX_SDK && !initializationManager.lectorDelMotor()"))
        assertTrue(confirma.contains("allowPartialRefund = devuelveUnaParte,"))
        assertTrue(confirma.contains("supportsSaleOnlyRefund = devuelveUnaParte,"))
    }

    @Test
    fun `toda clave que leen las pantallas de cobro se congela`() {
        val leidas = Regex("""argumentosDelCobro\.get<.+?>\("([^"]+)"\)""")
        listOf("NavRoute.Payment.route", "NavRoute.AngelPayPayment.route").forEach { ruta ->
            val claves = leidas.findAll(cuerpoDe(ruta)).map { it.groupValues[1] }.toList()
            assertTrue("No encontré lecturas de argumentos en composable($ruta)", claves.isNotEmpty())
            assertEquals(
                "composable($ruta) lee claves que congelarArgumentosDeCobro no copia: llegarían siempre nulas.",
                emptyList<String>(),
                claves.filterNot { it in CLAVES_DE_COBRO },
            )
        }
    }
}
