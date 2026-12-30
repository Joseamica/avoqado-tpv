package com.jaac.avoqado_tpv.core.data.local

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** hz:2eb4740a:D13: las reglas de las tres últimas bajadas del menú, en memoria y en disco. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class ReglasDeCajaTest {

    private val contexto get() = ApplicationProvider.getApplicationContext<Application>()
    private val prefs get() = contexto.getSharedPreferences("reglas_de_caja", Context.MODE_PRIVATE)
    private val reglas by lazy { ReglasDeCaja(contexto) }
    private val marca = ReglasDeCaja.Marca("3", 1_000, 2_000)

    private fun a(hora: Int) = "2026-12-29T$hora:00:00.000Z"
    private fun lista(id: String) =
        JsonParser.parseString("""[{"id":"$id","name":"Hora feliz","value":20,"scope":"ITEM","firma":"firma-$id","nuevo":1}]""")

    private suspend fun ReglasDeCaja.bajar(hora: Int, venueId: String = "v1") = guardar(venueId, lista("r$hora"), a(hora), marca)
    private fun ReglasDeCaja.ids() = bajadas.map { b -> b.reglas.joinToString { it.id } }

    @Test fun `quedan las tres mas nuevas, la mas nueva primero, lleguen en el orden que lleguen`() = runTest {
        listOf(12, 10, 13, 11).forEach { reglas.bajar(it) }

        assertThat(reglas.ids()).containsExactly("r13", "r12", "r11").inOrder()
        assertThat(ReglasDeCaja(contexto).bajadas).isEqualTo(reglas.bajadas)
        assertThat(prefs.all.keys).containsExactly(a(13), a(12), a(11))

        reglas.bajar(9) // más vieja que las tres
        assertThat(reglas.ids()).containsExactly("r13", "r12", "r11").inOrder()
        assertThat(prefs.all.keys).containsExactly(a(13), a(12), a(11))
    }

    /** El APK de producción renombra los campos de las clases: este texto lo lee también la versión que siga. */
    @Test fun `el texto guardado tiene nombres fijos y otra instancia lee lo mismo`() = runTest {
        reglas.bajar(10)

        assertThat(prefs.getString(a(10), null)).isEqualTo(
            """{"venueId":"v1","arranque":"3","transcurridoAlBajar":1000,"relojDelAparatoAlBajar":2000,""" +
                """"automaticos":[{"id":"r10","name":"Hora feliz","value":20,"scope":"ITEM","firma":"firma-r10","nuevo":1}]}""",
        )
        val leida = ReglasDeCaja(contexto).bajadas.single()
        assertThat(leida).isEqualTo(reglas.bajadas.single())
        assertThat(leida.reglas.single().firma).isEqualTo("firma-r10")
        assertThat(listOf(leida.venueId, leida.catalogAt, leida.arranque)).containsExactly("v1", a(10), "3").inOrder()
        assertThat(listOf(leida.transcurridoAlBajar, leida.relojDelAparatoAlBajar)).containsExactly(1_000L, 2_000L).inOrder()
    }

    @Test fun `sin la llave o con la lista vacia la bajada queda sin reglas y pone al dia la hora`() = runTest {
        reglas.bajar(10)
        reglas.guardar("v1", null, a(11), marca)
        reglas.guardar("v1", JsonParser.parseString("[]"), a(12), marca)

        listOf(reglas, ReglasDeCaja(contexto)).forEach { r ->
            assertThat(r.bajadas.map { it.catalogAt }).containsExactly(a(12), a(11), a(10)).inOrder()
            assertThat(r.ids()).containsExactly("", "", "r10").inOrder()
        }
    }

    @Test fun `sin una hora del SERVIDOR que se pueda leer no se guarda nada`() = runTest {
        reglas.guardar("v1", lista("r1"), null, marca)
        reglas.guardar("v1", lista("r1"), "ayer", marca)

        assertThat(reglas.bajadas).isEmpty()
        assertThat(prefs.all).isEmpty()
    }

    @Test fun `la bajada de otro negocio tira las del anterior, tambien en disco`() = runTest {
        reglas.bajar(11)
        reglas.bajar(10, venueId = "v2")

        assertThat(reglas.ids()).containsExactly("r10")
        assertThat(ReglasDeCaja(contexto).ids()).containsExactly("r10")
    }

    @Test fun `dos bajadas a la vez no se pisan`() = runTest {
        repeat(50) {
            prefs.edit().clear().commit()
            val r = ReglasDeCaja(contexto)
            withContext(Dispatchers.Default) { listOf(10, 11, 12).forEach { hora -> launch { r.bajar(hora) } } }

            assertThat(r.ids()).containsExactly("r12", "r11", "r10").inOrder()
            assertThat(ReglasDeCaja(contexto).bajadas).isEqualTo(r.bajadas)
        }
    }

    @Test fun `lo ilegible se salta sin tronar y la siguiente bajada lo limpia`() = runTest {
        prefs.edit().putString(a(9), "{roto").putString(a(10), """{"venueId":"v1"}""").putInt(a(11), 7).commit()

        assertThat(reglas.bajadas).isEmpty()
        reglas.bajar(12)
        assertThat(ReglasDeCaja(contexto).ids()).containsExactly("r12")
        assertThat(prefs.all.keys).containsExactly(a(12))
    }

    @Test fun `si el disco falla la memoria queda bien, y nunca se escribe en el hilo que llama`() = runTest {
        var hilo: Thread? = null
        val editor = mockk<SharedPreferences.Editor> {
            every { putString(any(), any()) } returns this
            every { commit() } answers { hilo = Thread.currentThread(); false } andThenThrows IllegalStateException("disco lleno")
        }
        val rotas = mockk<SharedPreferences> {
            every { all } throws IllegalStateException("no se pudo leer") andThen emptyMap<String, Any?>()
            every { edit() } returns editor
        }
        val r = ReglasDeCaja(mockk { every { getSharedPreferences(any(), any()) } returns rotas })

        r.bajar(10)
        assertThat(r.ids()).containsExactly("r10")
        assertThat(hilo).isNotNull()
        assertThat(hilo).isNotEqualTo(Thread.currentThread())
        r.bajar(11)
        assertThat(r.ids()).containsExactly("r11", "r10").inOrder()
    }

    @Test fun `la marca trae el arranque del aparato y sus dos relojes`() {
        Settings.Global.putInt(contexto.contentResolver, Settings.Global.BOOT_COUNT, 7)
        val antes = System.currentTimeMillis()

        val m = reglas.marcaDeSalida()

        assertThat(m.arranque).isEqualTo("7")
        assertThat(m.transcurrido).isEqualTo(SystemClock.elapsedRealtime())
        assertThat(m.reloj).isAtLeast(antes)
        assertThat(m.reloj).isAtMost(System.currentTimeMillis())
    }

    /** Codex código r1 #4: con un reintento, la hora del SERVIDOR se adelantaba esos segundos y la hora feliz entraba antes. */
    @Test fun `la marca se corre a cuando de verdad salio la peticion que contesto`() {
        SystemClock.setCurrentTimeMillis(60_000)
        val m = ReglasDeCaja.Marca("3", transcurrido = SystemClock.elapsedRealtime() - 10_000, reloj = 5_000)

        assertThat(m.alSalir(8_000)).isEqualTo(m.copy(transcurrido = m.transcurrido + 3_000, reloj = 8_000))
        assertThat(m.alSalir(0)).isEqualTo(m) // no salió a la red, o el reloj del aparato se atrasó a media petición
        assertThat(m.alSalir(9_000_000)).isEqualTo(m.copy(transcurrido = m.transcurrido + 10_000, reloj = 15_000)) // o se adelantó
    }

    @Test fun `sin BOOT_COUNT el arranque es el de respaldo, igual durante todo el proceso`() {
        Settings.Global.putString(contexto.contentResolver, Settings.Global.BOOT_COUNT, null)

        val primero = reglas.marcaDeSalida().arranque
        SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + 10 * 60_000)

        assertThat(primero).matches("t\\d+")
        assertThat(reglas.marcaDeSalida().arranque).isEqualTo(primero)
    }
}
