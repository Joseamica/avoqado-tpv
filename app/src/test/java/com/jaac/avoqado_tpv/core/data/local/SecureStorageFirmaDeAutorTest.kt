package com.jaac.avoqado_tpv.core.data.local

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** hz:14c40593:D7 y hz:47a60776:D2: la firma de autor y la del checador sólo se usan si son de quien está adentro. El almacén es el real, sin su cifrado (no existe en la JVM). */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class SecureStorageFirmaDeAutorTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs: SharedPreferences = context.getSharedPreferences("firma-de-autor", Context.MODE_PRIVATE)
    private val storage = SecureStorage(context).also {
        SecureStorage::class.java.getDeclaredField("encryptedPrefs\$delegate").apply { isAccessible = true }.set(it, lazyOf(prefs))
    }

    private fun entra(staffId: String, firma: String?) {
        storage.saveSessionTokens("token-$staffId", "refresh-$staffId", firma?.let { staffId to it }, firma?.let { staffId to "checador.$it" })
        storage.saveStaffId(staffId)
    }

    @Test
    fun `cada persona usa la suya y al salir no queda ninguna`() {
        entra("ana", "firma.de.ana")
        assertThat(storage.getFirmaDeAutor()).isEqualTo("firma.de.ana")
        assertThat(storage.getFirmaChecador()).isEqualTo("checador.firma.de.ana")
        entra("luis", "firma.de.luis")
        assertThat(storage.getFirmaDeAutor()).isEqualTo("firma.de.luis")
        assertThat(storage.getFirmaChecador()).isEqualTo("checador.firma.de.luis")
        storage.clearSession()
        assertThat(storage.getFirmaDeAutor()).isNull()
        assertThat(storage.getFirmaChecador()).isNull()
    }

    @Test
    fun `un SERVIDOR anterior no la manda y la de la sesion pasada se borra`() {
        entra("ana", "firma.de.ana")
        entra("ana", null)
        assertThat(storage.getFirmaDeAutor()).isNull()
        assertThat(storage.getFirmaChecador()).isNull()
    }

    /** Se regresa la app a una versión que no conoce la firma: ahí sale Ana y entra Luis sin tocarla, y luego se vuelve a actualizar. */
    @Test
    fun `la firma de Ana no se le pone a Luis si entro con una app anterior`() {
        entra("ana", "firma.de.ana")
        prefs.edit().putString("session_token", "token-luis").putString("refresh_token", "refresh-luis").putString("staff_id", "luis").commit()
        assertThat(storage.getStaffId()).isEqualTo("luis")
        assertThat(storage.getFirmaDeAutor()).isNull()
        assertThat(storage.getFirmaChecador()).isNull()
    }
}
