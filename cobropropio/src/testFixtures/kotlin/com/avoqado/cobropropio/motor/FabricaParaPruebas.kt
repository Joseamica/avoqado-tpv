package com.avoqado.cobropropio.motor

import androidx.room.RoomDatabase
import com.avoqado.cobropropio.blumon.CatalogoDeRechazos
import com.avoqado.cobropropio.blumon.ClienteBlumon
import com.avoqado.cobropropio.blumon.CredencialDelCliente
import com.avoqado.cobropropio.blumon.conRespuestaPerdida
import com.avoqado.cobropropio.cripto.hexABytes
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.Identidad
import com.avoqado.cobropropio.dominio.LectorDeTarjeta
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.fixtures.Local
import com.avoqado.cobropropio.libreta.Compuerta
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.avoqado.cobropropio.libreta.Libreta
import com.avoqado.cobropropio.libreta.LibretaDao
import com.avoqado.cobropropio.privacidad.HuellaHmac
import com.avoqado.cobropropio.red.Endpoints
import com.avoqado.cobropropio.red.EnvioObservado
import com.avoqado.cobropropio.red.EnvioUnico
import com.avoqado.cobropropio.servidor.ColaDeResultados
import com.avoqado.cobropropio.servidor.CredencialDelServidor
import com.avoqado.cobropropio.servidor.ResultadoDelReverso
import com.avoqado.cobropropio.servidor.ReversoDelServidor
import com.avoqado.cobropropio.servidor.ReversoDelServidorHttp
import com.avoqado.cobropropio.simulador.BlumonSimuladoDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.io.Closeable
import java.net.InetAddress
import java.net.UnknownHostException
import java.security.SecureRandom
import java.time.Instant
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Duration

/*
 * Task 0 (DP10, ruling del 4-dic): la costura del banco de pruebas de la app. Vive en testFixtures y no en main, así que
 * producción no gana API pública y GuardasTest no cambia. Los testFixtures ven los `internal` de main. La identidad, las
 * credenciales, la llave de huellas y el TLS de prueba se quedan aquí: quien arma el banco sólo ve una firma corta.
 */

/**
 * El MISMO motor que arma `crearMotorDeCobro`, con la pila real: `ClienteBlumon` + `EnvioUnico` con TLS de prueba contra
 * [urlDeBlumon], y `ReversoDelServidorHttp` + `ColaDeResultados` contra [urlDelServidor]. El reloj ([ahora], [relojDePared]),
 * el ejecutor ([fondo], cuyo `delay` debe ser el reloj de [ahora]: ahí corren los vigías del transporte) y la libreta los pone
 * la prueba. Los relojes son los de producción.
 *
 * El DNS de Blumon sólo conoce `localhost` (127.0.0.1); cualquier otro nombre truena. [alResolver] ve cada nombre que se
 * pidió, para comprobar que nada sale a otro host. [alTerminarReverso] (Task 3, C5) ve lo que el emisor midió de cada vuelta
 * del reverso, también la de cero bytes que el simulador no llega a recibir. Va ANTES de [alResolver], que sigue siendo la lambda final.
 * [antesDeEscribir] y [alVaciar] (Task 6) son los ganchos del emisor de `EnvioUnico` (`ganchoAntesDeEscribir`, con los bytes ya
 * escritos, y `ganchoDelVaciado`): corren en el hilo de OkHttp para TODA petición, así que la prueba los arma sólo cuando los usa.
 * [bitacora] (Task 14, C7) ve `SESION`, `CAS_PASO` y `MARCAR_ENVIADO` en el orden en que el motor los hace.
 * [abrirChip], [formaDelSobre] y [perderLaRespuesta] (bloque 2) son los de `crearMotorDeCobro`.
 */
public fun crearMotorDeCobroParaPruebas(
    lector: LectorDeTarjeta,
    red: Red,
    libreta: Libreta,
    urlDeBlumon: String,
    urlDelServidor: String,
    ahora: () -> Long,
    relojDePared: () -> Instant,
    fondo: CoroutineScope,
    alTerminarReverso: (EnvioObservado) -> Unit = {},
    antesDeEscribir: (bytesEscritos: Long) -> Unit = {},
    alVaciar: (cuerpoTerminado: Boolean, regreso: Boolean) -> Unit = { _, _ -> },
    bitacora: (String) -> Unit = {},
    abrirChip: Boolean = false,
    formaDelSobre: ((AttemptId, String) -> Unit)? = null,
    perderLaRespuesta: (() -> Boolean)? = null,
    alResolver: (String) -> Unit = {},
): MotorDeCobro {
    val endpoints = Endpoints(urlDeBlumon + "oauth/token", urlDeBlumon)
    val dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            alResolver(hostname)
            if (hostname != "localhost") throw UnknownHostException("el banco de pruebas sólo resuelve localhost")
            return listOf(Local.IPV4)
        }
    }
    // Task 15: los vigías de los plazos del transporte corren en el reloj de [fondo], que es el de [ahora]: un silencio vence
    // cuando la prueba avanza el reloj, no a los 15 s de pared.
    val vigias: (Long, () -> Unit) -> () -> Unit = { enMs, accion ->
        val j = fondo.launch { delay(enMs); accion() }
        ({ j.cancel() })
    }
    val envio = EnvioUnico(endpoints, ahora, PilaDePrueba.DEL_CLIENTE.trustManager, dns, vigias).apply {
        ganchoAntesDeEscribir = antesDeEscribir
        ganchoDelVaciado = alVaciar
    }
    val cliente = ClienteBlumon(
        endpoints, envio, PilaDePrueba.CREDENCIAL,
        PilaDePrueba.IDENTIDAD, SecureRandom(), alTerminarReverso,
    )
    val blumon = conRespuestaPerdida(cliente, perderLaRespuesta)
    // El reporte al SERVIDOR corre en un hilo de verdad con su plazo de pared (10 s), como en producción (`Dispatchers.Default`).
    // En el ejecutor de la prueba, su plazo sería virtual: un `advanceUntilIdle()` lo saltaba con el POST en vuelo y lo cancelaba.
    // ponytail: ese plazo no se vence con el reloj virtual; si una prueba lo necesita, quitar este `withContext`.
    val http = ReversoDelServidorHttp(urlDelServidor, PilaDePrueba.JWT)
    val servidor = object : ReversoDelServidor {
        override suspend fun reportarResultado(venueId: String, id: AttemptId, r: ResultadoDelReverso) =
            withContext(Dispatchers.Default) { http.reportarResultado(venueId, id, r) }
    }
    return MotorDeCobro(
        PilaDePrueba.IDENTIDAD, lector, red, blumon, libreta, ColaDeResultados(libreta, servidor), PilaDePrueba.HUELLA,
        CatalogoDeRechazos.BLUMON, Relojes(), fondo, ahora, relojDePared,
        chip = abrirChip, formaDelSobre = formaDelSobre,
    ).also { it.bitacora = bitacora }
}

/**
 * `Libreta.sobre` con lo que la prueba inyecta: el reloj monotónico y el de pared, el proceso, [compuerta] (Task 4), que corre
 * FUERA de cada transacción de escritura, antes de abrirla y después del commit, y [antesDelCommit], que corre DENTRO de cada
 * transacción de escritura, antes del commit; los dos con el nombre de la operación (`anotar`, `marcarEnviado`…).
 */
public fun Libreta.Companion.sobreParaPruebas(
    db: RoomDatabase,
    dao: LibretaDao,
    ahora: () -> Long,
    relojDePared: () -> Instant,
    procesoId: String,
    compuerta: (Compuerta, String) -> Unit,
    antesDelCommit: (operacion: String) -> Unit,
    /** Task 16 (DP3): el gancho de `anotar` (la caja sigue abierta); sin él, siempre anota. */
    alAnotar: (IntentoEntity) -> Boolean = { true },
    /** Hito 3 (D-8): el gancho de una cancelación hecha (en la app, su registro). */
    alCancelar: (IntentoEntity) -> Unit = {},
): Libreta = Libreta(
    db = db, dao = dao, ahora = ahora, antesDelCommit = antesDelCommit, procesoId = procesoId,
    relojDePared = relojDePared, compuerta = compuerta, alAnotar = alAnotar, alCancelar = alCancelar,
)

/** El Blumon simulado por HTTPS (certificado de prueba) en 127.0.0.1, para ESTA identidad: el que entiende [crearMotorDeCobroParaPruebas]. */
public class BlumonDePrueba : Closeable {
    public val simulador: BlumonSimuladoDispatcher = BlumonSimuladoDispatcher(PilaDePrueba.IDENTIDAD, PilaDePrueba.TOKEN, PilaDePrueba.IPEK)
    private val http = MockWebServer().apply {
        useHttps(PilaDePrueba.DEL_SERVIDOR.sslSocketFactory(), false)
        dispatcher = simulador
        start(Local.IPV4, 0)
    }

    /** La base de Blumon, con barra final, por el nombre que el certificado acepta. */
    public val url: String get() = "https://localhost:${http.port}/"

    override fun close() {
        simulador.soltarTodo()
        http.shutdown()
    }
}

/** Lo de prueba que nadie más necesita ver: los mismos valores que `PuntaAPuntaTest`. */
private object PilaDePrueba {
    const val TOKEN = "tok-simulado-de-prueba"
    val IPEK = "6AC292FAA1315B4D858AB3A3D7D5933A".hexABytes() // vector público ANSI X9.24
    val CREDENCIAL = CredencialDelCliente("usuario-simulado-de-prueba", "clave-simulada-de-prueba")
    val JWT = object : CredencialDelServidor {
        override fun vigente() = "jwt-simulado-de-prueba"
        override suspend fun renovar(rechazado: String, espera: Duration): String? = null
    }
    val IDENTIDAD = Identidad("COMERCIO DE PRUEBA", "12345", "0000000001", "00000000011", "A910S", "1", Ambiente.PRODUCCION)
    val HUELLA = HuellaHmac(SecretKeySpec(ByteArray(32) { 3 }, "HmacSHA256"))
    private val CERTIFICADO = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    val DEL_SERVIDOR: HandshakeCertificates = HandshakeCertificates.Builder().heldCertificate(CERTIFICADO).build()
    val DEL_CLIENTE: HandshakeCertificates = HandshakeCertificates.Builder().addTrustedCertificate(CERTIFICADO.certificate).build()
}
