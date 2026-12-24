package com.jaac.avoqado_tpv.core.data.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PermisoRequeridoTest {
    private fun cuerpo(required: String?, overridable: Boolean? = null): String {
        val r = required?.let { ""","required":"$it"""" } ?: ""
        val o = overridable?.let { ""","overridable":$it""" } ?: ""
        return """{"error":"Forbidden","message":"Permission required","userRole":"CASHIER"$r$o}"""
    }

    @Test
    fun `403_orders_comp_overridable`() {
        val e = permisoRequeridoDe(403, cuerpo("orders:comp", true), "antes")
        assertNotNull(e)
        assertEquals("orders:comp", e!!.required)
        assertTrue(e.overridable)
        assertEquals("Esta cortesía la da un gerente con su sesión", e.message)
    }

    @Test
    fun `403_discounts_apply_texto`() {
        val e = permisoRequeridoDe(403, cuerpo("discounts:apply"), "antes")!!
        assertFalse(e.overridable)
        assertEquals("Este descuento lo da alguien con permiso de descuentos", e.message)
        assertEquals(
            "Este cupón lo canjea alguien con permiso de cupones",
            textoDePermiso("coupons:redeem", "antes"),
        )
    }

    @Test
    fun `403_sin_required_conserva_texto_de_antes`() {
        val e = permisoRequeridoDe(403, cuerpo(null), "antes")!!
        assertNull(e.required)
        assertEquals("antes", e.message)
        assertEquals("antes", textoDePermiso("otra:cosa", "antes"))
    }

    @Test
    fun `no_403_es_null`() {
        assertNull(permisoRequeridoDe(500, cuerpo("orders:comp"), "antes"))
    }

    /** hz:9a3fa1e1:D4: al mesero le salía «Permission 'orders:merge' required». Un 403 que no es de permiso conserva su texto. */
    @Test
    fun `el_403_de_permiso_nunca_ensena_el_nombre_tecnico`() {
        fun texto(cuerpo: String) = parseBackendErrorMessage(cuerpo, "antes")
        assertEquals(SIN_ESTE_PERMISO, texto("""{"error":"Forbidden","message":"Permission 'orders:merge' required","required":"orders:merge"}"""))
        assertEquals(SIN_ESTE_PERMISO, texto("""{"error":"Forbidden","message":"One of these permissions required: a, b","required":["a","b"]}"""))
        assertEquals("Esta cortesía la da un gerente con su sesión", texto(cuerpo("orders:comp")))
        assertEquals("No tienes acceso a esta sucursal", texto("""{"error":"Forbidden","message":"No tienes acceso a esta sucursal"}"""))
        assertEquals("Falta un dato", texto("""{"error":"Bad Request","message":"Falta un dato","required":["nombre"]}"""))
    }

    @Test
    fun `cuerpo_no_json_no_truena`() {
        assertEquals("antes", permisoRequeridoDe(403, "<html>no</html>", "antes")!!.message)
        assertEquals("antes", permisoRequeridoDe(403, null, "antes")!!.message)
        assertEquals("antes", permisoRequeridoDe(403, "", "antes")!!.message)
    }
}
