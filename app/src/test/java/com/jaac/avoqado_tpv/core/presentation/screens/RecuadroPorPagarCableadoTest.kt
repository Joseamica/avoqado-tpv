package com.jaac.avoqado_tpv.core.presentation.screens

import com.google.common.truth.Truth.assertThat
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
        val llamada = inicio.substringAfter("recuadroPorPagar(estadoDeFolios, canOperate, canWork, motivoSinTurno)?.let", "")
        assertThat(llamada).isNotEmpty()
        val boton = llamada.substringBefore("onClick = onNavigateToFolios")
        assertThat(boton).contains("label = \"Pedidos por pagar\"")
        assertThat(boton).contains("subtitle = r.subtitulo")
        assertThat(boton).contains("enabled = r.habilitado")
    }
}
