package com.jaac.avoqado_campo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfiguracionDelModuloTest {
    @Test fun `la app de campo tiene su propio id`() {
        assertEquals("com.jaac.avoqado_tpv.campo", BuildConfig.APPLICATION_ID)
    }

    @Test fun `el almacenamiento sigue al tipo de build`() {
        assertEquals(if (BuildConfig.DEBUG) "dev" else "prod", BuildConfig.STORAGE_ENV)
    }

    @Test fun `la URL del servidor termina en api v1`() {
        assertTrue(BuildConfig.API_BASE_URL.endsWith("/api/v1/"))
    }

    @Test fun `la version es la 7 (0_6_1)`() {
        assertEquals(7, BuildConfig.VERSION_CODE)
        assertTrue(BuildConfig.VERSION_NAME.startsWith("0.6.1"))
    }

    @Test fun `el carril de versiones sigue al versionName`() {
        // debug = «0.6.1-sandbox» → SANDBOX; release = «0.6.1» → PRODUCTION (como decide el alta del SERVIDOR).
        assertEquals(if (BuildConfig.VERSION_NAME.contains("sandbox")) "SANDBOX" else "PRODUCTION", BuildConfig.AMBIENTE_DE_VERSIONES)
    }
}
