package com.jaac.avoqado_tpv.features.cobropropio

import com.jaac.avoqado_tpv.BuildConfig
import org.junit.Assume.assumeTrue

/**
 * Salta la prueba donde el motor propio no se ofrece: la misma condicion que lee `afiliacionDelMotor` (la PAX con Blumon).
 * En Nexgo (AngelPay) la app, a proposito, no lo ofrece y estas pruebas, que arman el cobro con el motor, no tienen nada que probar.
 */
internal fun assumeElMotorSeOfrece() =
    assumeTrue("Caso PAX/Blumon: el motor propio no se ofrece en esta variante", BuildConfig.SUPPORTED_PROCESSOR == "BLUMON" && BuildConfig.ENABLE_PAX_SDK)
