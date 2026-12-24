package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.Identidad
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.network.dto.MerchantAccountDto
import com.jaac.avoqado_tpv.core.data.network.dto.TerminalConfigData
import com.jaac.avoqado_tpv.core.data.network.dto.TerminalDto
import org.junit.Test
import java.io.File

class ReglasDelMotorTest {

    private fun cuenta(
        id: String = "cm1caja0001",
        provider: String? = "BLUMON",
        serie: String? = "SERIE00099",
        posId: String? = "4321",
        activa: Boolean = true,
    ) = MerchantAccountDto(
        id = id,
        displayName = "Caja",
        providerCode = provider,
        serialNumber = serie,
        posId = posId,
        environment = "SANDBOX",
        merchantId = null,
        credentials = null,
        providerConfig = null,
        isActive = activa,
    )

    private fun config(bandera: Boolean?, vararg cuentas: MerchantAccountDto) = TerminalConfigData(
        terminal = TerminalDto(
            id = "term-1", serialNumber = "SN-001", name = "Terminal 1", type = "TPV_ANDROID",
            status = "ACTIVE", venueId = "venue-1", venue = null,
        ),
        merchantAccounts = cuentas.toList(),
        tpvSettings = null,
        inHouseSdkEnabled = bandera,
    )

    private val buena = config(true, cuenta())
    private val af = AfiliacionDelMotor("cm1caja0001", "SERIE00099", "4321")

    @Test
    fun `sin bandera no hay motor`() {
        assertThat(afiliacionDelMotor(null, "BLUMON", true)).isNull()
        assertThat(afiliacionDelMotor(config(null, cuenta()), "BLUMON", true)).isNull()
        assertThat(afiliacionDelMotor(config(false, cuenta()), "BLUMON", true)).isNull()
    }

    @Test
    fun `sin mirar la bandera pide lo mismo de la cuenta`() {
        for (bandera in listOf(true, false, null)) {
            assertThat(afiliacionDelMotor(config(bandera, cuenta()), "BLUMON", true, conBandera = false)).isEqualTo(af)
            assertThat(afiliacionDelMotor(config(bandera, cuenta(activa = false)), "BLUMON", true, conBandera = false)).isNull()
            assertThat(afiliacionDelMotor(config(bandera, cuenta()), "ANGELPAY", true, conBandera = false)).isNull()
        }
        assertThat(afiliacionDelMotor(null, "BLUMON", true, conBandera = false)).isNull()
    }

    @Test
    fun `con bandera y una sola afiliacion blumon da esa afiliacion`() {
        assertThat(afiliacionDelMotor(buena, "BLUMON", true)).isEqualTo(af)
    }

    @Test
    fun `dos afiliaciones blumon no dan motor`() {
        assertThat(afiliacionDelMotor(config(true, cuenta(), cuenta(id = "cm1caja0002")), "BLUMON", true)).isNull()
    }

    @Test
    fun `una blumon y una angelpay da la blumon`() {
        val c = config(true, cuenta(), cuenta(id = "cm1caja0002", provider = "ANGELPAY"))
        assertThat(afiliacionDelMotor(c, "BLUMON", true)).isEqualTo(af)
    }

    @Test
    fun `una sin providerCode cuenta como blumon`() {
        assertThat(afiliacionDelMotor(config(true, cuenta(provider = null)), "BLUMON", true)).isEqualTo(af)
        val dos = config(true, cuenta(provider = null), cuenta(id = "cm1caja0002"))
        assertThat(afiliacionDelMotor(dos, "BLUMON", true)).isNull()
    }

    @Test
    fun `afiliacion inactiva sin serie o sin posId no da motor`() {
        assertThat(afiliacionDelMotor(config(true, cuenta(activa = false)), "BLUMON", true)).isNull()
        assertThat(afiliacionDelMotor(config(true, cuenta(serie = "")), "BLUMON", true)).isNull()
        assertThat(afiliacionDelMotor(config(true, cuenta(posId = null)), "BLUMON", true)).isNull()
    }

    @Test
    fun `fuera de la pax no hay motor`() {
        assertThat(afiliacionDelMotor(buena, "ANGELPAY", true)).isNull()
        assertThat(afiliacionDelMotor(buena, "BLUMON", false)).isNull()
    }

    @Test
    fun `identidad con la serie del aparato sin prefijo`() {
        val esperada = Identidad(null, "4321", "1234567890", "SERIE00099", "A910S", "tpv-2.22.4", Ambiente.PRODUCCION)
        assertThat(identidadDelMotor(af, "AVQD-1234567890", null, "2.22.4", produccion = true)).isEqualTo(esperada)
        assertThat(identidadDelMotor(af, "AVQD-1234567890", null, "2.22.4", produccion = false)!!.ambiente)
            .isEqualTo(Ambiente.SANDBOX)
        assertThat(identidadDelMotor(af, "AVQD-1234567890", "A920", "2.22.4", produccion = true)!!.modelo)
            .isEqualTo("A920")
    }

    @Test
    fun `serie que no es de diez digitos no da identidad`() {
        assertThat(identidadDelMotor(af, "AVQD-3F2A9C01B7E4D5A6", null, "2.22.4", true)).isNull()
        assertThat(identidadDelMotor(af.copy(posId = "12AB"), "AVQD-1234567890", null, "2.22.4", true)).isNull()
    }

    @Test
    fun `origen del servidor`() {
        assertThat(origenDelServidor("https://api.avoqado.io/api/v1/")).isEqualTo("https://api.avoqado.io/")
        assertThat(origenDelServidor("http://192.168.0.2:3005/api/v1/")).isEqualTo("http://192.168.0.2:3005/")
    }

    @Test
    fun `la afiliacion se registra en fast solo con la regla del servidor`() {
        assertThat(seRegistraEnFast(af)).isTrue()
        assertThat(seRegistraEnFast(af.copy(serieBlumon = "SERIE00099A"))).isTrue()
        assertThat(seRegistraEnFast(af.copy(serieBlumon = "SERIE0099"))).isFalse()
        assertThat(seRegistraEnFast(af.copy(serieBlumon = "SERIE00099AB"))).isFalse()
        assertThat(seRegistraEnFast(af.copy(serieBlumon = "SERIE-0099"))).isFalse()
        assertThat(seRegistraEnFast(af.copy(serieBlumon = "SERIE 0099"))).isFalse()
        assertThat(seRegistraEnFast(af.copy(merchantAccountId = "m1"))).isFalse()
        assertThat(seRegistraEnFast(af.copy(merchantAccountId = "caja 01"))).isFalse()
    }

    /**
     * Task 16 (rutas B2): las filas de `intentos` sólo las escribe la libreta del motor (`Libreta.sobre`). La app lee su DAO
     * (`buscar`, `candidatosAlRegistro`), pero ni lo usa para escribir ni le manda SQL de escritura a esa tabla.
     */
    @Test
    fun `la app no escribe intentos fuera de la libreta`() {
        val base = listOf(File("src"), File("app/src")).first { it.exists() }
        val fuentes = listOf("main", "sandbox", "production").map { File(base, it) }.filter { it.exists() }
            .flatMap { d -> d.walk().filter { it.extension == "kt" }.toList() }
        assertThat(fuentes).isNotEmpty()
        val escritura = Regex("""(?i)\b(insert(\s+or\s+\w+)?\s+into|update|delete\s+from|replace\s+into)\s+[`"']?intentos\b""")
        val delDao = Regex("""(libretaDao\(\)|daoDelMotor\(\)|\bdao\(\))\??\.(insertar|actualizar|guardarContador)\(""")
        val fuera = fuentes.flatMap { f ->
            f.readLines().filter { escritura.containsMatchIn(it) || delDao.containsMatchIn(it) }.map { "${f.name}: ${it.trim()}" }
        }
        assertThat(fuera).isEmpty()
    }
}
