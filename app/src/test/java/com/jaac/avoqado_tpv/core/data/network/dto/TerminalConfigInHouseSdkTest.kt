package com.jaac.avoqado_tpv.core.data.network.dto

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import org.junit.Test

/** La bandera del motor propio la manda el SERVIDOR en la raiz de `data` de `/config`. */
class TerminalConfigInHouseSdkTest {

    private val gson = Gson()

    @Test
    fun `terminal config lee la bandera del motor en la raiz`() {
        val response = gson.fromJson(json("\"inHouseSdkEnabled\":true,"), TerminalConfigResponse::class.java)

        assertThat(response.data.inHouseSdkEnabled).isTrue()
    }

    @Test
    fun `sin la bandera queda ausente`() {
        val response = gson.fromJson(json(), TerminalConfigResponse::class.java)

        assertThat(response.data.inHouseSdkEnabled).isNull()
    }

    private fun json(raiz: String = ""): String =
        """
        {
          "success": true,
          "data": {
            $raiz
            "terminal": {
              "id": "term-1",
              "serialNumber": "SN-001",
              "name": "Terminal 1",
              "type": "TPV_ANDROID",
              "status": "ACTIVE",
              "venueId": "venue-1",
              "venue": null
            },
            "merchantAccounts": [],
            "tpvSettings": null
          }
        }
        """.trimIndent()
}
