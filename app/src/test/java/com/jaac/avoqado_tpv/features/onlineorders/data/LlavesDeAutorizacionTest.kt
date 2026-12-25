package com.jaac.avoqado_tpv.features.onlineorders.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Permisos 4d-2 (hz:a3cf9914:D28): las llaves del PIN del gerente en «Por pagar». Mismo texto exacto que arma el SERVIDOR
 * (`llavesDeAutorizacion.ts`): si difieren, el PIN que pide la terminal no sirve en la ruta.
 */
class LlavesDeAutorizacionTest {
    private val orden = "cmn3a6xr8000kn227eg8zeh50"
    private val guardado = "cmo9b1zz2000ab12cd34ef567"

    @Test
    fun `folio - una llave por accion y pedido`() {
        assertEquals("pedido-en-linea:listo:$orden", LlavesDeAutorizacion.deFolio(AccionDeFolio.LISTO, orden))
        assertEquals("pedido-en-linea:entregado:$orden", LlavesDeAutorizacion.deFolio(AccionDeFolio.ENTREGADO, orden))
        assertEquals("pedido-en-linea:cancelar:$orden", LlavesDeAutorizacion.deFolio(AccionDeFolio.CANCELAR, orden))
        assertEquals("pedido-en-linea:preparar:$orden", LlavesDeAutorizacion.deFolio(AccionDeFolio.PREPARAR, orden))
        // hz:be9ff982:D1: «Ya llegó» de uno que ya se pagó en línea va por su cuenta, sin total ni beneficios.
        assertEquals("pedido-en-linea:ya-llego:$orden", LlavesDeAutorizacion.deFolio(AccionDeFolio.YA_LLEGO, orden))
    }

    @Test
    fun `guardado - cancelar`() {
        assertEquals("pedido-guardado:cancelar:$guardado", LlavesDeAutorizacion.deGuardado(guardado))
    }

    @Test
    fun `ya llego sin cuerpo`() {
        assertEquals("pedido-guardado:ya-llego:$guardado:t-:q-", LlavesDeAutorizacion.deYaLlego(guardado, null, null))
    }

    @Test
    fun `ya llego con el total en centavos y los beneficios ordenados y sin repetir`() {
        assertEquals(
            "pedido-guardado:ya-llego:$guardado:t12550:qCUPON+PUNTOS",
            LlavesDeAutorizacion.deYaLlego(guardado, "125.5", listOf("PUNTOS", "CUPON", "PUNTOS")),
        )
        assertEquals("pedido-guardado:ya-llego:$guardado:t0:q-", LlavesDeAutorizacion.deYaLlego(guardado, "0", emptyList()))
        assertEquals("pedido-guardado:ya-llego:$guardado:t18000:q-", LlavesDeAutorizacion.deYaLlego(guardado, "180.00", null))
    }
}
