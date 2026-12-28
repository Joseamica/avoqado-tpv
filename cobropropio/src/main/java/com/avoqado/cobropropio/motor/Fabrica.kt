package com.avoqado.cobropropio.motor

import android.content.Context
import android.os.SystemClock
import com.avoqado.cobropropio.blumon.CatalogoDeRechazos
import com.avoqado.cobropropio.blumon.ClienteBlumon
import com.avoqado.cobropropio.blumon.CredencialDelCliente
import com.avoqado.cobropropio.blumon.conRespuestaPerdida
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Identidad
import com.avoqado.cobropropio.dominio.LectorDeTarjeta
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.privacidad.HuellaHmac
import com.avoqado.cobropropio.red.Endpoints
import com.avoqado.cobropropio.red.EnvioUnico
import com.avoqado.cobropropio.servidor.ColaDeResultados
import com.avoqado.cobropropio.servidor.CredencialDelServidor
import com.avoqado.cobropropio.servidor.ReversoDelServidorHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.CertificatePinner
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.security.SecureRandom
import java.time.Instant
import javax.crypto.SecretKey

/**
 * La ÚNICA forma de armar el motor fuera del módulo: un motor por libreta. Fija Blumon (ClienteBlumon + EnvioUnico con los
 * endpoints del ambiente de [identidad]), la misma identidad para el motor y para Blumon, los relojes de producción, el
 * catálogo de rechazos, la libreta, `SystemClock.elapsedRealtime` (el mismo reloj que la libreta) y un `fondo` propio
 * supervisado. La libreta: la que llega en [libreta] (v4: la de `Libreta.sobre`, en la base de la app) o, sin ella, la de
 * `Libreta.abrir` (con `applicationContext`), que se abre DESPUÉS de revisar el SERVIDOR. El SERVIDOR: `https://` obligatorio
 * en PRODUCCION; [pinDelServidor] opcional (hoy la app lo tiene apagado a propósito, `NetworkModule.provideCertificatePinner`),
 * pero si trae pines, alguno aplica al host y la URL es `https://` (OkHttp sólo revisa el pin en TLS).
 * Una segunda llamada sobre la misma libreta truena.
 * [abrirChip] (bloque 2): la venta por chip, con NIP o de una tarjeta que no lo pide, de Mastercard, Visa y Amex. La abren la app y el laboratorio.
 * [formaDelSobre], sólo del laboratorio, recibe, una vez por venta por chip con respuesta, las rutas, tipos y largos del sobre del banco
 * (nunca un valor). [perderLaRespuesta], del laboratorio y de un APK depurable de la app (`CompuertasDeQa`), nunca del de los negocios, se
 * pregunta en cada cobro y con `true` tira la respuesta que llegó a ESE cobro.
 */
public fun crearMotorDeCobro(
    context: Context,
    identidad: Identidad,
    lector: LectorDeTarjeta,
    red: Red,
    credencialBlumon: CredencialDelCliente,
    urlDelServidor: String,
    credencialDelServidor: CredencialDelServidor,
    pinDelServidor: CertificatePinner?,
    llaveDeHuellas: SecretKey,
    // Anulable y no `= Libreta.abrir(context)`: ese valor por defecto se evaluaría ANTES del cuerpo y abriría la libreta con un
    // SERVIDOR que se va a rechazar (FabricaTest, C2).
    libreta: Libreta? = null,
    abrirChip: Boolean = false,
    formaDelSobre: ((AttemptId, String) -> Unit)? = null,
    perderLaRespuesta: (() -> Boolean)? = null,
): MotorDeCobro {
    // Lo inválido del SERVIDOR truena ANTES de abrir la libreta; una identidad sin forma truena en el constructor del motor, que
    // así no toma el dueño. Una llamada fallida nunca deja la libreta tomada.
    revisarElServidor(identidad.ambiente, urlDelServidor, pinDelServidor)

    val ahora: () -> Long = SystemClock::elapsedRealtime
    val endpoints = endpointsDe(identidad.ambiente)
    val cliente = ClienteBlumon(endpoints, EnvioUnico(endpoints, ahora), credencialBlumon, identidad, SecureRandom())
    val blumon = conRespuestaPerdida(cliente, perderLaRespuesta)
    val servidor = ReversoDelServidorHttp(urlDelServidor, credencialDelServidor, pinDelServidor)
    val laLibreta = libreta ?: Libreta.abrir(context)
    return MotorDeCobro(
        identidad, lector, red, blumon, laLibreta, ColaDeResultados(laLibreta, servidor), HuellaHmac(llaveDeHuellas),
        CatalogoDeRechazos.BLUMON, Relojes(), CoroutineScope(SupervisorJob() + Dispatchers.Default), ahora, Instant::now,
        chip = abrirChip, formaDelSobre = formaDelSobre,
    )
}

/**
 * v4 (r3-lector-B #4): los reportes `PENDIENTE` de [libreta] al SERVIDOR sin armar el motor: sin Blumon, sin lector y sin la
 * afiliación (cada reporte trae su `venueId`). Las mismas reglas del SERVIDOR que [crearMotorDeCobro]: lo inválido truena antes
 * de abrir la red. Regresa cuántos reportes intentó, entregados o no: un 404, un 503 o sin red cuentan y se quedan `PENDIENTE`.
 * Sólo la llama `MotorDelProceso`, sin motor armado y bajo su `Mutex`: en el proceso nunca hay dos entregas a la vez. Con un
 * motor armado en [libreta] truena antes de la red (revisión M2).
 */
public suspend fun entregarReportesSinMotor(
    libreta: Libreta,
    ambiente: Ambiente,
    urlDelServidor: String,
    credencialDelServidor: CredencialDelServidor,
    pinDelServidor: CertificatePinner?,
): Int {
    libreta.exigirSinMotor()
    revisarElServidor(ambiente, urlDelServidor, pinDelServidor)
    val cola = ColaDeResultados(libreta, ReversoDelServidorHttp(urlDelServidor, credencialDelServidor, pinDelServidor))
    return cola.entregarPendientes().size
}

/** Las reglas del SERVIDOR de las dos de arriba: en PRODUCCION, `https://`; con pines, `https://` y un pin de su host. */
private fun revisarElServidor(ambiente: Ambiente, urlDelServidor: String, pinDelServidor: CertificatePinner?) {
    if (ambiente == Ambiente.PRODUCCION) require(urlDelServidor.startsWith("https://")) { "SERVIDOR sin https en producción" }
    if (pinDelServidor != null) {
        require(urlDelServidor.startsWith("https://")) { "pines del SERVIDOR sin https" }
        val host = urlDelServidor.toHttpUrl().host
        require(pinDelServidor.pins.any { it.matchesHostname(host) }) { "ningún pin del SERVIDOR aplica a su host" }
    }
}

internal fun endpointsDe(ambiente: Ambiente): Endpoints = when (ambiente) {
    Ambiente.PRODUCCION -> Endpoints.PRODUCCION
    Ambiente.SANDBOX -> Endpoints.SANDBOX
}
