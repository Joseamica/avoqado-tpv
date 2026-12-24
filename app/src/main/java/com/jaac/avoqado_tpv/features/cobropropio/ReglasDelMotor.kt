package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.Identidad
import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.core.data.network.dto.TerminalConfigData
import java.net.URI

/** La caja de Blumon por la que cobraria el motor propio. */
data class AfiliacionDelMotor(val merchantAccountId: String, val serieBlumon: String, val posId: String)

/**
 * La afiliacion del motor, o `null` (todo como hoy): hace falta la bandera del SERVIDOR, la PAX con Blumon y EXACTAMENTE una
 * cuenta Blumon (sin `providerCode` cuenta como Blumon), activa y con serie y `posId`. [conBandera] = `false` no mira la bandera: es para un
 * proceso cuyo lector YA es del motor, que cobra y reembolsa con el hasta reiniciar aunque lo apaguen.
 */
fun afiliacionDelMotor(
    config: TerminalConfigData?,
    procesador: String = BuildConfig.SUPPORTED_PROCESSOR,
    conPax: Boolean = BuildConfig.ENABLE_PAX_SDK,
    conBandera: Boolean = true,
): AfiliacionDelMotor? {
    if (config == null || procesador != "BLUMON" || !conPax || (conBandera && config.inHouseSdkEnabled != true)) return null
    val cuenta = config.merchantAccounts
        .filter { (it.providerCode ?: "BLUMON").equals("BLUMON", ignoreCase = true) }
        .singleOrNull() ?: return null
    val serie = cuenta.serialNumber
    val posId = cuenta.posId
    if (!cuenta.isActive || serie.isNullOrEmpty() || posId.isNullOrEmpty()) return null
    return AfiliacionDelMotor(cuenta.id, serie, posId)
}

private val SERIE_FISICA = Regex("^[0-9]{10}$")
private val POS_ID = Regex("^[0-9]{1,9}$")

/** Quien cobra: la serie fisica es la del aparato sin `AVQD-` (el respaldo `ANDROID_ID` no sirve: `null`). */
fun identidadDelMotor(
    af: AfiliacionDelMotor,
    serieDelAparato: String,
    modelo: String?,
    versionApp: String,
    produccion: Boolean,
): Identidad? {
    val serie = serieDelAparato.removePrefix("AVQD-")
    if (!SERIE_FISICA.matches(serie) || !POS_ID.matches(af.posId)) return null
    return Identidad(
        comercio = null,
        posId = af.posId,
        serieFisica = serie,
        serieBlumon = af.serieBlumon,
        modelo = modelo ?: "A910S",
        versionSdk = "tpv-$versionApp",
        ambiente = if (produccion) Ambiente.PRODUCCION else Ambiente.SANDBOX,
    )
}

/** `scheme://autoridad/` de la URL base de la API: la ÚNICA regla del origen del servidor. */
fun origenDelServidor(urlBase: String): String {
    val uri = URI(urlBase)
    return "${uri.scheme}://${uri.authority}/"
}

// avoqado-server/src/schemas/tpv.schema.ts, recordPaymentBodySchema.blumonSerialNumber: /^[A-Za-z0-9]{10,11}$/
private val SERIE_BLUMON_FAST = Regex("^[A-Za-z0-9]{10,11}$")

// avoqado-server/src/schemas/tpv.schema.ts: recordPaymentBodySchema.merchantAccountId y recordPaymentParamsSchema.orderId son z.string().cuid()
// (empieza con «c», sin espacios ni guiones, 9+)
internal val CUID_FAST = Regex("^c[^\\s-]{8,}$", RegexOption.IGNORE_CASE)

/** La MISMA regla con la que `POST /fast` valida esos dos campos: si no pasa, el motor no se arma (un 400 permanente). */
fun seRegistraEnFast(af: AfiliacionDelMotor): Boolean =
    SERIE_BLUMON_FAST.matches(af.serieBlumon) && CUID_FAST.matches(af.merchantAccountId)
