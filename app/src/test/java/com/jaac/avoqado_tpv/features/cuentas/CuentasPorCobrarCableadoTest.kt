package com.jaac.avoqado_tpv.features.cuentas

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/** hz:0e9fdf20:D11: cómo se conecta «Cuentas por cobrar» con el cobro de siempre, en la PAX y en la Nexgo. */
class CuentasPorCobrarCableadoTest {

    private val navegacion = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/navigation/AppNavigation.kt").readText()

    private fun cuerpoDe(ruta: String) = navegacion.substringAfter("composable(NavRoute.$ruta.route)").substringBefore("composable(")

    @Test fun `el cobro lleva lo que falta y nunca la llave que lo volvería venta de una SIM`() {
        val abre = cuerpoDe("CuentasPorCobrar")
        assertThat(abre).contains("clearPaymentArgs(handle)")
        assertThat(abre).contains("handle[\"initialAmount\"] = cuenta.falta.toPlainString()")
        assertThat(abre).contains("handle[\"entryPoint\"] = ENTRADA_CUENTAS")
        assertThat(abre).doesNotContain("handle[\"skipLocalOrderValidation\"]")
    }

    @Test fun `cobrada o no, se vuelve a la lista en las dos terminales`() {
        listOf("Payment", "AngelPayPayment").forEach { ruta ->
            assertThat(Regex("volverALasCuentas\\(navController\\)").findAll(cuerpoDe(ruta)).count()).isEqualTo(2)
            assertThat(cuerpoDe(ruta)).contains("if (cameFromCuentas) \"Cuentas por cobrar\"")
        }
    }
}
