package com.jaac.avoqado_campo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.jaac.avoqado_campo.checada.ChecadaContenido
import com.jaac.avoqado_campo.checada.EstadoChecada
import com.jaac.avoqado_campo.copia.SimEnCopia
import com.jaac.avoqado_campo.custodia.AccionesDeMisSims
import com.jaac.avoqado_campo.custodia.Correccion
import com.jaac.avoqado_campo.custodia.EstadoFila
import com.jaac.avoqado_campo.custodia.EstadoMisSims
import com.jaac.avoqado_campo.custodia.FilaSim
import com.jaac.avoqado_campo.custodia.MisSimsContenido
import com.jaac.avoqado_campo.custodia.PantallaDeCorreccion
import com.jaac.avoqado_campo.pendientes.Accion
import com.jaac.avoqado_campo.pendientes.Boton
import com.jaac.avoqado_campo.pendientes.CorreccionDeEvidencia
import com.jaac.avoqado_campo.pendientes.EstadoPendientes
import com.jaac.avoqado_campo.pendientes.FilaPendiente
import com.jaac.avoqado_campo.pendientes.PantallaDeCorreccion
import com.jaac.avoqado_campo.pendientes.PendientesContenido
import com.jaac.avoqado_campo.ui.tema.TemaCampo
import com.jaac.avoqado_campo.venta.AccionesDeVenta
import com.jaac.avoqado_campo.venta.EstadoVenta
import com.jaac.avoqado_campo.venta.VentaContenido
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * hz:f04f51bf:D8: el aviso de «no se guardó» salía hasta arriba de la pantalla y el botón está abajo: en un celular chico, quien ya había bajado
 * no veía por qué (visto cortado en la SAMSUNG).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
class ElErrorSeVeTest {
    @get:Rule val compose = createComposeRule()
    private var error by mutableStateOf<String?>(null)

    private fun seVeTrasBajarA(boton: String, pantalla: @Composable () -> Unit) {
        compose.setContent { TemaCampo { CompositionLocalProvider(LocalBanda provides SIN_SENAL) { pantalla() } } }
        compose.onAllNodesWithText(boton).onLast().performScrollTo()
        error = "No se guardó. El celular no tiene espacio"
        compose.onNodeWithText("No se guardó. El celular no tiene espacio").assertIsDisplayed()
    }

    private fun sim(serie: String, estado: String) = SimEnCopia(serie, estado, 1, "Prepago", "150.00", null, null, null, null, emptyList(), null)

    @Test fun `al vender`() = seVeTrasBajarA("📷 Tomar la foto") {
        VentaContenido(EstadoVenta(sim = sim("8952020012345678901F", "PROMOTER_HELD"), portabilidad = true, error = error), AccionesDeVenta({}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}))
    }

    @Test fun `al aceptar un lote`() = seVeTrasBajarA("Aceptar todas") {
        val lote = (10..21).map { FilaSim(sim("89520200123456789${it}F", "PROMOTER_PENDING"), EstadoFila.POR_DECIDIR) }
        MisSimsContenido(EstadoMisSims(porAceptar = lote, sinCopia = false, error = error), AccionesDeMisSims({}, {}, {}, { _, _ -> }, {}, {}))
    }

    @Test fun `al quitar una venta`() = seVeTrasBajarA("Quitar de mi celular") {
        val filas = (1L..12L).map { FilaPendiente(it, "Venta de SIM $it", "Esta SIM ya se vendió.", true, listOf(Boton(Accion.QUITAR, "Quitar de mi celular"))) }
        PendientesContenido(filas, EstadoPendientes(error = error), {}, { _, _ -> })
    }

    // r1 #3: «Corregir evidencia», desde «Mis ventas» y desde «Ventas pendientes».
    // Más baja que un celular chico: en la prueba las letras miden poco y a 640 el aviso cabía también en su lugar viejo (r2 #3).
    @Config(qualifiers = "w360dp-h480dp")
    @Test fun `al corregir desde Mis ventas`() = seVeTrasBajarA("Tomar otra foto") {
        val f = FilaSim(sim("8952020012345678904F", "SOLD"), EstadoFila.REVISAR, "La foto está borrosa y el número no coincide con el de la SIM")
        PantallaDeCorreccion(EstadoMisSims(vendidas = listOf(f), sinCopia = false, error = error), Correccion(f.sim.serialNumber, "Vinculacion", foto = "f.jpg"), {}, {}, {}, {})
    }

    @Config(qualifiers = "w360dp-h480dp")
    @Test fun `al corregir desde Ventas pendientes`() = seVeTrasBajarA("Tomar otra foto") {
        PantallaDeCorreccion(EstadoPendientes(error = error), CorreccionDeEvidencia(1, "Vinculacion", pideFoto = true, foto = "f.jpg"), {}, {}, {}, {}, {})
    }

    @Config(qualifiers = "w360dp-h480dp")
    @Test fun `al checar`() = seVeTrasBajarA("Permitir la ubicación") {
        ChecadaContenido(EstadoChecada(error = error), conUbicacion = false, {}, {}, {}, {})
    }

    // Visto en la SAMSUNG: el teclado tapaba lo que contesta la búsqueda.
    @Test fun `al buscar una SIM escrita se quita el teclado`() {
        compose.setContent { TemaCampo { VentaContenido(EstadoVenta(), AccionesDeVenta({}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {})) } }
        val campo = compose.onNode(hasSetTextAction())
        campo.performTextInput("89520200")
        campo.assertIsFocused()
        compose.onNodeWithText("Buscar").performClick()
        campo.assertIsNotFocused()
    }
}
