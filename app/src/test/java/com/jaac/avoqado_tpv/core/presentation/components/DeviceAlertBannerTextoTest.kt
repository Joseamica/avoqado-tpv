package com.jaac.avoqado_tpv.core.presentation.components

import androidx.compose.ui.graphics.luminance
import com.jaac.avoqado_tpv.core.presentation.viewmodels.AlertColor
import com.jaac.avoqado_tpv.core.presentation.viewmodels.ConnectionRetryState
import com.jaac.avoqado_tpv.core.presentation.viewmodels.DeviceAlert
import com.jaac.avoqado_tpv.core.presentation.viewmodels.getAlertColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceAlertBannerTextoTest {
    @Test fun `P2 el texto del wifi sin salida no lo tapa el reintento`() {
        assertEquals(
            "El WiFi de esta terminal no está pasando datos" to "Apaga y prende el WiFi de la terminal, o usa el chip",
            textoDelBanner(DeviceAlert.WifiSinSalida(reiniciando = false), ConnectionRetryState.Failed),
        )
        assertEquals(
            "El WiFi de esta terminal no está pasando datos" to "Reiniciando el WiFi…",
            textoDelBanner(DeviceAlert.WifiSinSalida(reiniciando = true), ConnectionRetryState.Retrying),
        )
    }

    @Test fun `al reintentar sólo cambia el título - lo de abajo sigue y la franja no cambia de alto`() {
        val abajo = "Lo cobrado se guarda y sube solo"
        assertEquals("Sin internet" to abajo, textoDelBanner(DeviceAlert.NoInternet, ConnectionRetryState.Idle))
        assertEquals("Sin conexión con Avoqado" to abajo, textoDelBanner(DeviceAlert.ServerDown, ConnectionRetryState.Idle))
        for (aviso in listOf(DeviceAlert.NoInternet, DeviceAlert.ServerDown)) {
            assertEquals("Reconectando…" to abajo, textoDelBanner(aviso, ConnectionRetryState.Retrying))
            assertEquals("No se pudo conectar" to abajo, textoDelBanner(aviso, ConnectionRetryState.Failed))
        }
    }

    /** hz:15ec4b14:D11: al salir de «Cobro aprobado», lo único que quedaba era «Lo cobrado se guarda y sube solo», y se cobraba otra vez. */
    @Test fun `con una tarjeta aprobada por subir, la franja lo dice en lugar de lo de siempre`() {
        val aprobado = "Cobro aprobado de $20.00 por subir: no lo cobres otra vez"
        val reposo = ConnectionRetryState.Idle
        assertEquals("Sin internet" to aprobado, textoDelBanner(DeviceAlert.NoInternet, reposo, aprobado))
        assertEquals("Sin conexión con Avoqado" to aprobado, textoDelBanner(DeviceAlert.ServerDown, reposo, aprobado))
        assertEquals("Reconectando…" to aprobado, textoDelBanner(DeviceAlert.ServerDown, ConnectionRetryState.Retrying, aprobado))
        assertEquals("1 pago pendiente" to aprobado, textoDelBanner(DeviceAlert.PendingPayments(1, 0, sonLoCobrado = true), reposo, aprobado))
        assertEquals("Falta subir lo cobrado" to aprobado, textoDelBanner(DeviceAlert.PendingPayments(0, 1, sonLoCobrado = true), reposo, aprobado))
        assertEquals("Subiendo lo cobrado" to aprobado, textoDelBanner(DeviceAlert.AprobadoPorSubir, reposo, aprobado))
        // Lo que hay que hacer con el WiFi no se pierde.
        assertEquals(
            "El WiFi de esta terminal no está pasando datos" to "$aprobado\nApaga y prende el WiFi de la terminal, o usa el chip",
            textoDelBanner(DeviceAlert.WifiSinSalida(reiniciando = false), reposo, aprobado),
        )
        // El fallo de OTRO cobro y un reembolso rechazado conservan su propio aviso, y la batería no habla de dinero (Codex código r1 #3).
        assertEquals("1 pago fallido" to "Todavía no llegan a Avoqado", textoDelBanner(DeviceAlert.PendingPayments(0, 1), reposo, aprobado))
        assertEquals("Revísalos en Caja antes de cerrar la caja", textoDelBanner(DeviceAlert.PendingPayments(1, 0, failedRefundCount = 1), reposo, aprobado).second)
        assertEquals("Conecta el cargador pronto", textoDelBanner(DeviceAlert.BatteryLow(15), reposo, aprobado).second)
    }

    @Test fun `internet lento no enseña la latencia ni ofrece un reintento que no hace nada`() {
        val lento = DeviceAlert.SlowConnection(latencyMs = 0)
        assertEquals("Internet lento" to "Los cobros pueden tardar más", textoDelBanner(lento, ConnectionRetryState.Idle))
        assertEquals(false, lento.isRetryable)
    }

    @Test fun `uno se dice en singular`() {
        assertEquals("1 pago pendiente", DeviceAlert.PendingPayments(pendingCount = 1, failedCount = 0).message)
        assertEquals("1 pago fallido", DeviceAlert.PendingPayments(pendingCount = 0, failedCount = 1).message)
    }

    @Test fun `sin conexión no es una falla - naranja, nunca rojo`() {
        for (aviso in listOf(DeviceAlert.NoInternet, DeviceAlert.ServerDown, DeviceAlert.WifiSinSalida(reiniciando = false))) {
            assertEquals(AlertColor.WARNING, aviso.getAlertColor())
        }
        assertEquals(AlertColor.WARNING, DeviceAlert.AprobadoPorSubir.getAlertColor())
        assertEquals(AlertColor.OK, DeviceAlert.Conectado.getAlertColor())
        assertEquals(AlertColor.CRITICAL, DeviceAlert.BatteryCritical(5).getAlertColor())
    }

    @Test fun `la letra se lee sobre cada color`() {
        for (color in AlertColor.entries) {
            val (fondo, letra) = coloresDeLaFranja(color)
            val claro = maxOf(fondo.luminance(), letra.luminance())
            val oscuro = minOf(fondo.luminance(), letra.luminance())
            assertTrue("$color", (claro + 0.05f) / (oscuro + 0.05f) >= 4.5f)
        }
    }
}
