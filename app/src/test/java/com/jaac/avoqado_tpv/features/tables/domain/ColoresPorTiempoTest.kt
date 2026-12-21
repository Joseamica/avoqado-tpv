package com.jaac.avoqado_tpv.features.tables.domain

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.features.tables.data.api.dto.TablesResponse
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import com.jaac.avoqado_tpv.features.tables.domain.model.OpenCheckSummary
import com.jaac.avoqado_tpv.features.tables.domain.model.TableOrder
import com.jaac.avoqado_tpv.features.tables.domain.model.TableTimeColors
import org.junit.Test
import java.time.Instant

/** hz:d9cc7052:D2 (bloque 4): cuánto lleva la mesa y de qué color va. Misma regla que `ColoresPorTiempoTest` de avoqado-android. */
class ColoresPorTiempoTest {

    private val ahora = Instant.parse("2026-12-16T20:00:00Z").toEpochMilli()
    private fun hace(minutos: Long) = Instant.ofEpochMilli(ahora - minutos * 60_000L).toString()
    private val ajuste = TableTimeColors(enabled = true, orangeMinutes = 45, redMinutes = 90)

    private fun cuenta(id: String, minutos: Long) = OpenCheckSummary(id = id, createdAt = hace(minutos))
    private fun mesa(vararg cuentas: OpenCheckSummary, status: String = "OCCUPIED") =
        DiningTable(id = "t1", number = "1", status = status, openOrders = cuentas.toList())

    private fun espera(mesa: DiningTable, a: TableTimeColors? = ajuste) = mesa.espera(a, ahora)

    @Test
    fun `los limites son inclusivos`() {
        assertThat(espera(mesa(cuenta("o", 44)))).isEqualTo(EsperaDeMesa(44, NivelDeEspera.NORMAL))
        assertThat(espera(mesa(cuenta("o", 45)))).isEqualTo(EsperaDeMesa(45, NivelDeEspera.NARANJA))
        assertThat(espera(mesa(cuenta("o", 89)))).isEqualTo(EsperaDeMesa(89, NivelDeEspera.NARANJA))
        assertThat(espera(mesa(cuenta("o", 90)))).isEqualTo(EsperaDeMesa(90, NivelDeEspera.ROJO))
    }

    @Test
    fun `los minutos del dueno mandan`() {
        val corto = TableTimeColors(enabled = true, orangeMinutes = 10, redMinutes = 20)
        assertThat(espera(mesa(cuenta("o", 12)), corto)?.nivel).isEqualTo(NivelDeEspera.NARANJA)
        assertThat(espera(mesa(cuenta("o", 20)), corto)?.nivel).isEqualTo(NivelDeEspera.ROJO)
    }

    @Test
    fun `con los colores apagados o un servidor viejo se ve el tiempo sin color`() {
        assertThat(espera(mesa(cuenta("o", 200)), null)).isEqualTo(EsperaDeMesa(200, NivelDeEspera.NORMAL))
        assertThat(espera(mesa(cuenta("o", 200)), ajuste.copy(enabled = false))).isEqualTo(EsperaDeMesa(200, NivelDeEspera.NORMAL))
    }

    @Test
    fun `una mesa sin cuenta no espera aunque este reservada y una reservada con cuenta si`() {
        assertThat(espera(mesa(status = "AVAILABLE"))).isNull()
        assertThat(espera(mesa(status = "RESERVED"))).isNull()
        assertThat(espera(mesa(cuenta("o", 95), status = "RESERVED"))?.nivel).isEqualTo(NivelDeEspera.ROJO)
    }

    @Test
    fun `manda la cuenta mas vieja`() {
        assertThat(espera(mesa(cuenta("nueva", 2), cuenta("vieja", 100)))).isEqualTo(EsperaDeMesa(100, NivelDeEspera.ROJO))
    }

    @Test
    fun `una hora ilegible no dice nada y no tapa a la otra cuenta`() {
        val ilegible = OpenCheckSummary(id = "x", createdAt = "ayer")
        assertThat(espera(mesa(ilegible))).isNull()
        assertThat(espera(mesa(OpenCheckSummary(id = "x", createdAt = null)))).isNull()
        assertThat(espera(mesa(ilegible, cuenta("o", 50)))).isEqualTo(EsperaDeMesa(50, NivelDeEspera.NARANJA))
    }

    @Test
    fun `una hora en el futuro cuenta como recien abierta`() {
        assertThat(espera(mesa(cuenta("o", -10)))).isEqualTo(EsperaDeMesa(0, NivelDeEspera.NORMAL))
    }

    @Test
    fun `sin lista de cuentas usa la principal`() {
        val soloPuntero = DiningTable(id = "t1", number = "1", status = "OCCUPIED",
            currentOrder = TableOrder(id = "o", orderNumber = "1", createdAt = hace(60)))
        assertThat(espera(soloPuntero)).isEqualTo(EsperaDeMesa(60, NivelDeEspera.NARANJA))
    }

    @Test
    fun `el tiempo se lee de un vistazo`() {
        fun texto(minutos: Int) = EsperaDeMesa(minutos, NivelDeEspera.NORMAL).texto
        assertThat(texto(0)).isEqualTo("0 min")
        assertThat(texto(52)).isEqualTo("52 min")
        assertThat(texto(60)).isEqualTo("1 h 00")
        assertThat(texto(95)).isEqualTo("1 h 35")
        assertThat(texto(23 * 60 + 59)).isEqualTo("23 h 59")
        // Una mesa que nadie cerró en días se nota: no «116 h 03».
        assertThat(texto(4 * 24 * 60 + 20 * 60 + 5)).isEqualTo("4 d 20 h")
    }

    @Test
    fun `el ajuste y la hora de la cuenta llegan como los manda el servidor`() {
        val sobre = Gson().fromJson(
            """{"success":true,"data":[{"id":"t1","number":"1","status":"OCCUPIED","openOrders":[{"id":"o","createdAt":"${hace(50)}"}]}],
               "settings":{"enforceTableOwnership":false,"tableTimeColors":{"enabled":true,"orangeMinutes":30,"redMinutes":40}}}""",
            TablesResponse::class.java,
        )
        assertThat(sobre.settings?.tableTimeColors).isEqualTo(TableTimeColors(enabled = true, orangeMinutes = 30, redMinutes = 40))
        assertThat(sobre.data.single().espera(sobre.settings?.tableTimeColors, ahora)?.nivel).isEqualTo(NivelDeEspera.ROJO)

        val viejo = Gson().fromJson("""{"success":true,"data":[],"settings":{"enforceTableOwnership":true}}""", TablesResponse::class.java)
        assertThat(viejo.settings?.tableTimeColors).isNull()
    }
}
