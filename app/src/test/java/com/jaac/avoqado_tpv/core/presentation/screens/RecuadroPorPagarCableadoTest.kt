package com.jaac.avoqado_tpv.core.presentation.screens

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * «Pedir sin caja prendida»: el Inicio pinta «Pedidos por pagar» con el estado del vigía TAL CUAL (ahí viaja la marca
 * `recuadroVistoAntes` del arranque sin red, sin parámetro nuevo). `VigiaDeFoliosTest.inicioSinRedConMarcaEnseñaElRecuadro` prueba que
 * ese estado da el recuadro; aquí sólo el cableado, que en estas pruebas no se puede ejecutar (`createComposeRule` sólo está en
 * `androidTest` y `WelcomeScreenContent` pide Hilt): se lee la fuente, como en `AvisosDeLaTiendaCableadoTest`.
 */
class RecuadroPorPagarCableadoTest {
    private val inicio = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/screens/WelcomeScreen.kt").readText()

    @Test
    fun `el Inicio pasa el estado del vigia tal cual y lo pinta como Pedidos por pagar`() {
        val llamada = inicio.substringAfter("recuadroPorPagar(estadoDeFolios, canOperate, motivoSinEntrada, motivoSinTurno)?.let", "")
        assertThat(llamada).isNotEmpty()
        val boton = llamada.substringBefore("onClick = onNavigateToFolios")
        assertThat(boton).contains("label = \"Pedidos por pagar\"")
        assertThat(boton).contains("subtitle = r.subtitulo")
        assertThat(boton).contains("enabled = r.habilitado")
    }

    /** hz:784afc7f:D1: cada botón de venta dice el motivo de `motivoDeAsistencia`; con el texto escrito aquí, en descanso volvería a mentir. */
    @Test
    fun `ningun boton del Inicio escribe por su cuenta el motivo de la asistencia`() {
        assertThat(inicio).contains("val motivoSinEntrada = motivoDeAsistencia(currentTimeEntry?.status, requireClockInToLogin, leyendo = isAttendanceLoading)")
        assertThat(inicio).contains("val canWork = motivoSinEntrada == null")
        assertThat(inicio).doesNotContain("\"Registra tu entrada\"")
        for ((boton, insignia) in mapOf(
            "\"Vender\"" to "motivoSinEntrada", "\"Alta de Productos\"" to "when {", "\"Pago rápido\"" to "quickPayBadge", "\"Mesas\"" to "tablesBadge",
            "\"Cobrar\"" to "checkoutBadge", "\"Cuentas por cobrar\"" to "checkoutBadge", "\"Pedidos por pagar\"" to "r.badge",
        )) {
            val suBoton = Regex("label = [^\n]*" + Regex.escape(boton)).findAll(inicio).map { inicio.substring(it.range.first).substringBefore("onClick") }.toList()
            assertWithMessage(boton).that(suBoton).hasSize(1)
            assertWithMessage(boton).that(suBoton.single()).contains("badge = $insignia")
        }
        // «Alta de Productos», Pago rápido, Mesas y Cobrar (también el de Cuentas por cobrar) eligen entre varios motivos.
        assertThat(Regex("!canWork -> motivoSinEntrada").findAll(inicio).count()).isEqualTo(4)
    }

    /** Con el sondeo de cada 30 s, a quien entraba le salía en la banda el descanso de quien estaba antes. */
    @Test
    fun `al entrar otra persona el vigia pregunta en ese momento`() {
        val navegacion = File("src/main/java/com/jaac/avoqado_tpv/core/presentation/navigation/AppNavigation.kt").readText()
        val alEntrar = navegacion.substringAfter("onLoginSuccess = {", "").substringBefore("navController.navigate(NavRoute.Home.route)")
        assertThat(alEntrar).containsMatch("(?m)^\\s*vigiaDeFolios\\.entroAlguien\\(\\)")
    }
}
