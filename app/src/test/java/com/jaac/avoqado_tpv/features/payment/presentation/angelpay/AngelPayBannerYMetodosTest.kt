package com.jaac.avoqado_tpv.features.payment.presentation.angelpay

import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AngelPayAuthState
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.AuthErrorKind
import org.junit.Test

/**
 * T26 (Testarudo, 2026-09-11): el banner decía «AngelPay: AngelPay credentials missing from
 * both backend confi…» (inglés, truncado, sin botón) con la red caída; y mientras AngelPay
 * autenticaba en fondo, el botón de Efectivo quedaba apagado aunque el efectivo no depende
 * de AngelPay.
 */
class AngelPayBannerYMetodosTest {

    // El banner antepone "AngelPay: " y trunca a 60 caracteres.
    private fun cabe(texto: String) = assertThat(texto.length).isAtMost(60)

    @Test
    fun `sin red el banner lo dice en espanol y pide tocar Reintentar`() {
        val texto = textoDeAuthError(
            AngelPayAuthState.AuthError("AngelPay credentials missing from both backend config and BuildConfig", AuthErrorKind.SIN_RED),
        )
        assertThat(texto.lowercase()).contains("sin conexión")
        assertThat(texto).doesNotContain("credentials")
        // D5 (2-nov-2026): este banner sólo sale en «Método de pago», y ahí la recuperación sola NUNCA corre
        // (OMITIDA_COBRO_EN_CURSO, el candado de Amaena). Prometer «se reintenta sola» mentía: el cajero la
        // esperaba con la red ya de vuelta. Se dice la verdad: tocar «Reintentar» del mismo banner.
        assertThat(texto).doesNotContain("se reintenta sola")
        assertThat(texto).contains("toca Reintentar")
        cabe("AngelPay: $texto")
    }

    @Test
    fun `sin credenciales y cuenta ausente tienen textos propios en espanol`() {
        val sinCreds = textoDeAuthError(AngelPayAuthState.AuthError("x", AuthErrorKind.SIN_CREDENCIALES))
        val sinCuenta = textoDeAuthError(AngelPayAuthState.AuthError("x", AuthErrorKind.CUENTA_NO_EN_CONFIG))
        assertThat(sinCreds.lowercase()).contains("credenciales")
        assertThat(sinCuenta.lowercase()).contains("cuenta")
        assertThat(sinCreds).isNotEqualTo(sinCuenta)
        cabe(sinCreds)
        cabe(sinCuenta)
    }

    @Test
    fun `un error cualquiera conserva su mensaje truncado a 60`() {
        val largo = "x".repeat(200)
        val texto = textoDeAuthError(AngelPayAuthState.AuthError(largo))
        assertThat(texto).startsWith("xxxx")
        cabe(texto)
    }

    @Test
    fun `el banner ofrece Reintentar en los errores recuperables y sin autenticar`() {
        assertThat(ofreceReintentarAuth(AngelPayAuthState.AuthError("x", AuthErrorKind.SIN_RED))).isTrue()
        assertThat(ofreceReintentarAuth(AngelPayAuthState.AuthError("x", AuthErrorKind.SIN_CREDENCIALES))).isTrue()
        assertThat(ofreceReintentarAuth(AngelPayAuthState.AuthError("x", AuthErrorKind.CUENTA_NO_EN_CONFIG))).isTrue()
        assertThat(ofreceReintentarAuth(AngelPayAuthState.Unauthenticated)).isTrue()
    }

    @Test
    fun `el banner NO ofrece Reintentar donde no serviria`() {
        // PIN rechazado o bloqueo de config: repetir no arregla nada (el cobro re-autentica igual).
        assertThat(ofreceReintentarAuth(AngelPayAuthState.AuthError("PIN invalido"))).isFalse()
        assertThat(ofreceReintentarAuth(AngelPayAuthState.Authenticating)).isFalse()
        assertThat(ofreceReintentarAuth(AngelPayAuthState.Authenticated)).isFalse()
    }

    @Test
    fun `P1 la recuperacion de fondo apaga Tarjeta pero NO Efectivo`() {
        val bloqueo = bloqueoDeMetodosDePago(
            selectionInProgress = false,
            inFlightSwitch = null,
            authState = AngelPayAuthState.Recuperando,
        )
        assertThat(bloqueo.tarjeta).isTrue()
        assertThat(bloqueo.efectivo).isFalse()
    }

    @Test
    fun `la auth de la pantalla (Authenticating) sigue apagando los dos, como antes`() {
        // selectMerchant → switchAccount pasa por Authenticating: su fallo escribe el estado de
        // la pantalla y taparía un cobro en efectivo ya registrado (se conserva el 2026-05-19).
        assertThat(bloqueoDeMetodosDePago(false, null, AngelPayAuthState.Authenticating))
            .isEqualTo(BloqueoMetodosDePago(tarjeta = true, efectivo = true))
    }

    @Test
    fun `el banner dice reconectando durante la recuperacion y no ofrece Reintentar`() {
        assertThat(ofreceReintentarAuth(AngelPayAuthState.Recuperando)).isFalse()
    }

    @Test
    fun `un cambio de comercio que dispara el cajero sigue apagando los dos`() {
        // selectMerchant escribe el estado de la pantalla al fallar: un cobro en efectivo encima
        // quedaría tapado por «No se pudo cambiar de merchant».
        val porSeleccion = bloqueoDeMetodosDePago(true, null, AngelPayAuthState.Authenticated)
        val porCambio = bloqueoDeMetodosDePago(false, 11, AngelPayAuthState.Authenticated)
        assertThat(porSeleccion).isEqualTo(BloqueoMetodosDePago(tarjeta = true, efectivo = true))
        assertThat(porCambio).isEqualTo(BloqueoMetodosDePago(tarjeta = true, efectivo = true))
    }

    @Test
    fun `sin nada en vuelo los dos quedan libres`() {
        assertThat(bloqueoDeMetodosDePago(false, null, AngelPayAuthState.Authenticated))
            .isEqualTo(BloqueoMetodosDePago(tarjeta = false, efectivo = false))
    }
    @Test
    fun `D4 AuthError bloquea solo tarjeta y recuperar la cuenta habilita los dos`() {
        for (kind in AuthErrorKind.entries) {
            assertThat(bloqueoDeMetodosDePago(false, null, AngelPayAuthState.AuthError("Cuenta inválida", kind)))
                .isEqualTo(BloqueoMetodosDePago(tarjeta = true, efectivo = false))
        }
        assertThat(bloqueoDeMetodosDePago(false, null, AngelPayAuthState.Authenticated))
            .isEqualTo(BloqueoMetodosDePago(tarjeta = false, efectivo = false))
    }

    // hz:f90179f7:D2: con AngelPay sin poder entrar no hay nada en curso, pero «Cambiando cuenta…» giraba para siempre
    // encima de «Efectivo» (que sí se podía tocar).
    @Test
    fun `D2 si AngelPay no pudo entrar no se pinta una espera que nunca termina`() {
        for (kind in AuthErrorKind.entries) {
            val error = AngelPayAuthState.AuthError("AngelPay no pudo entrar", kind)
            assertThat(hayEsperaDeCuenta(false, null, error, cuentaEnTrabajo = false, reintentando = false)).isFalse()
            // La tarjeta sigue apagada y el efectivo libre: sólo se quita la espera.
            assertThat(bloqueoDeMetodosDePago(false, null, error))
                .isEqualTo(BloqueoMetodosDePago(tarjeta = true, efectivo = false))
        }
    }

    @Test
    fun `D2 lo que si esta en curso sigue pintando la espera`() {
        assertThat(hayEsperaDeCuenta(false, null, AngelPayAuthState.Authenticating, cuentaEnTrabajo = false, reintentando = false)).isTrue()
        assertThat(hayEsperaDeCuenta(false, null, AngelPayAuthState.Recuperando, cuentaEnTrabajo = false, reintentando = false)).isTrue()
        assertThat(hayEsperaDeCuenta(true, null, AngelPayAuthState.Authenticated, cuentaEnTrabajo = false, reintentando = false)).isTrue()
        assertThat(hayEsperaDeCuenta(false, 11, AngelPayAuthState.Authenticated, cuentaEnTrabajo = false, reintentando = false)).isTrue()
        // «Reintentar» tras el error: mientras lee la configuración la sesión sigue diciendo «error», pero sí hay qué esperar.
        assertThat(hayEsperaDeCuenta(false, null, AngelPayAuthState.AuthError("AngelPay no pudo entrar"), cuentaEnTrabajo = true, reintentando = true)).isTrue()
    }

    @Test
    fun `D2 con la cuenta ya lista, el Reintentar que sigue mandando su reporte no pinta espera`() {
        // «Lista» también es entrar con diferencias de configuración, y elegir comercio ya no es esperar a que entre.
        for (yaContesto in listOf(
            AngelPayAuthState.Authenticated,
            AngelPayAuthState.ConfigMismatchBanner(onlyInSdk = setOf(11), onlyInAvoqado = emptySet()),
            AngelPayAuthState.SelectingMerchant(emptyList(), "token"),
        )) {
            assertThat(hayEsperaDeCuenta(false, null, yaContesto, cuentaEnTrabajo = true, reintentando = true)).isFalse()
        }
        // Antes de quedar lista sí se espera, venga de «error» o de «sin entrar».
        assertThat(hayEsperaDeCuenta(false, null, AngelPayAuthState.Unauthenticated, cuentaEnTrabajo = true, reintentando = true)).isTrue()
        // Y un cambio de comercio en curso se sigue esperando aunque la sesión diga lista.
        assertThat(hayEsperaDeCuenta(true, null, AngelPayAuthState.Authenticated, cuentaEnTrabajo = true, reintentando = true)).isTrue()
    }

    @Test
    fun `D2 sin nada en curso no hay espera`() {
        assertThat(hayEsperaDeCuenta(false, null, AngelPayAuthState.Authenticated, cuentaEnTrabajo = false, reintentando = false)).isFalse()
        assertThat(hayEsperaDeCuenta(false, null, AngelPayAuthState.Unauthenticated, cuentaEnTrabajo = false, reintentando = false)).isFalse()
    }

    @Test
    fun `D2 con error se espera a quien este trabajando en la cuenta aunque la cajera no haya tocado nada`() {
        for (kind in AuthErrorKind.entries) {
            val error = AngelPayAuthState.AuthError("AngelPay no pudo entrar", kind)
            assertThat(hayEsperaDeCuenta(false, null, error, cuentaEnTrabajo = true, reintentando = false)).isTrue()
        }
    }

    // Antes la espera salía exactamente cuando la tarjeta estaba apagada. Sólo cambian estos dos casos, en ningún estado hay otro.
    @Test
    fun `D2 la espera solo cambia con error sin nadie trabajando y al tocar Reintentar sin haber entrado`() {
        val estados = listOf(
            AngelPayAuthState.Unauthenticated, AngelPayAuthState.Authenticating, AngelPayAuthState.Recuperando,
            AngelPayAuthState.SelectingMerchant(emptyList(), "token"), AngelPayAuthState.Authenticated,
            AngelPayAuthState.AuthError("AngelPay no pudo entrar"), AngelPayAuthState.AccountSuspended("SUSPENDED", null),
            AngelPayAuthState.ConfigMismatchBanner(onlyInSdk = setOf(11), onlyInAvoqado = emptySet()),
        )
        for (estado in estados) for (cambiando in listOf(false, true)) for (enVuelo in listOf(null, 11))
            for (trabaja in listOf(false, true)) for (reintentando in listOf(false, true)) {
                val antes = bloqueoDeMetodosDePago(cambiando, enVuelo, estado).tarjeta
                val cambia = !cambiando && enVuelo == null && (
                    (estado is AngelPayAuthState.AuthError && !trabaja) ||
                        (estado is AngelPayAuthState.Unauthenticated && reintentando)
                    )
                assertThat(hayEsperaDeCuenta(cambiando, enVuelo, estado, trabaja, reintentando)).isEqualTo(antes != cambia)
            }
    }
}
