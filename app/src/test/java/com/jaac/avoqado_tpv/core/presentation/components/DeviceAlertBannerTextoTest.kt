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
