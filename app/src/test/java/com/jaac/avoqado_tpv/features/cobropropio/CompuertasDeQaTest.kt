package com.jaac.avoqado_tpv.features.cobropropio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Bloque 2 · T22: las fallas a propósito son sólo de un APK depurable. En el de los negocios no hay archivo que las prenda. */
class CompuertasDeQaTest {
    @get:Rule val carpeta = TemporaryFolder()

    private fun qa(depurable: Boolean = true) = CompuertasDeQa(carpeta.root, depurable)

    @Test fun `q1 sin depurable nunca lee los archivos aunque existan`() {
        val puestos = listOf("qa-vigia-corto", "qa-respuesta-perdida").map { carpeta.newFile(it) }
        val negocio = qa(depurable = false)
        assertFalse("vigía corto", negocio.vigiaCorto)
        assertFalse("respuesta perdida", negocio.perderLaRespuesta())
        assertTrue("los archivos siguen ahí", puestos.all { it.exists() })
    }

    @Test fun `q2 respuesta perdida se consume una vez`() {
        val qa = qa()
        assertFalse("sin el archivo no pierde nada", qa.perderLaRespuesta())
        carpeta.newFile("qa-respuesta-perdida")
        assertEquals("vale una venta", listOf(true, false), List(2) { qa.perderLaRespuesta() })
    }

    @Test fun `q3 vigia corto se lee al crearla`() {
        val sinArchivo = qa()
        val archivo = carpeta.newFile("qa-vigia-corto")
        assertFalse("ponerlo después no la cambia", sinArchivo.vigiaCorto)
        val conArchivo = qa()
        assertTrue(archivo.delete())
        assertTrue("quitarlo tampoco", conArchivo.vigiaCorto)
    }
}
