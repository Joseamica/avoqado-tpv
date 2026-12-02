package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.cobropropio.servidor.CredencialDelServidor
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import javax.inject.Inject
import kotlin.time.Duration

/**
 * La sesión de la terminal para los reportes del motor propio al SERVIDOR. Nunca refresca por su cuenta: el refresco tiene un
 * solo dueño (`TokenAuthenticator`, con su candado), y el latido de cada 30 s pasa por él. Si el SERVIDOR rechazó el token que
 * sigue guardado, no hay otro: el reporte queda para la siguiente vuelta.
 */
class TokenDeLaTerminal @Inject constructor(private val secureStorage: SecureStorage) : CredencialDelServidor {
    override fun vigente(): String? = secureStorage.getToken()

    override suspend fun renovar(rechazado: String, espera: Duration): String? = secureStorage.getToken()?.takeIf { it != rechazado }
}
