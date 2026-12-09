package com.jaac.avoqado_tpv.features.payment.data.repository

import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.jaac.avoqado_tpv.features.cobropropio.tarjetaDelAprobado
import com.jaac.avoqado_tpv.features.payment.data.api.PaymentApiService
import com.jaac.avoqado_tpv.features.payment.data.dto.PaymentData
import com.jaac.avoqado_tpv.features.payment.data.dto.PaymentResponse
import com.jaac.avoqado_tpv.features.payment.domain.model.PaymentContext
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import timber.log.Timber
import java.math.BigDecimal

/**
 * Task 7 (corrección #22): `/fast` no imprime el cuerpo de la petición. El volcado de Gson llevaba el `maskedPan` (BIN y
 * últimos 4) al log de la terminal en cada registro. La tarjeta es la sintética de [LecturasDePrueba], armada como la arma el
 * registrador del motor ([tarjetaDelAprobado]); la prueba sólo afirma que NO sale.
 */
class FastSinTarjetaEnElLogTest {

    @Test fun `fast no imprime la tarjeta ni el cuerpo`() = runBlocking {
        val lectura = LecturasDePrueba.visaPlasticoVenta()
        val bin = requireNotNull(lectura.bin())
        val ultimos4 = requireNotNull(lectura.ultimos4())
        val tarjeta = tarjetaDelAprobado(lectura.kernel, bin, ultimos4)
        val api = mockk<PaymentApiService>()
        coEvery { api.recordFastPayment(any(), any()) } returns Response.success(
            PaymentResponse(
                success = true,
                data = PaymentData(
                    id = "pago-prueba", amount = BigDecimal("100.00"), tipAmount = BigDecimal.ZERO,
                    authorizationNumber = "AUT42", referenceNumber = "ref-prueba", digitalReceipt = null,
                ),
            ),
        )
        val contexto = PaymentContext.FastPayment(
            venueId = "venue-prueba", staffId = "staff-prueba", amount = BigDecimal("100.00"), merchantAccountId = "cuenta-prueba",
            deviceSerialNumber = "serie-prueba", idempotencyKey = "folio-prueba", shiftMembership = "NO_SHIFT_SYSTEM",
        )

        val impreso = StringBuffer()
        val arbol = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                impreso.append(message).append('\n')
                if (t != null) impreso.append(t.toString()).append('\n')
            }
        }
        Timber.plant(arbol)
        try {
            assertTrue(FastPaymentRecorder(api).recordPayment(contexto, tarjeta, "AUT42", "ref-prueba").isSuccess)
        } finally {
            Timber.uproot(arbol)
        }

        val texto = impreso.toString()
        assertTrue("el árbol sí vio el log del registro", texto.contains("pago-prueba"))
        assertFalse("el log no trae el PAN enmascarado", texto.contains(tarjeta.maskedPan))
        assertFalse("el log no trae el BIN", texto.contains(bin))
        assertFalse("el log no trae los últimos 4", texto.contains(ultimos4))
        assertFalse("el log no trae el campo maskedPan", texto.contains("maskedPan"))
    }
}
