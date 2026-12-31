package com.jaac.avoqado_tpv.core.data.network.interceptors

import com.google.common.truth.Truth.assertThat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test

/**
 * Task 7 · fix 2 (P1-1): el `@PaymentClient` hereda el `LoggingInterceptor` (Level.BODY en DEBUG → Timber), así que el cuerpo
 * de `resolveNoInstrument` —con el `supervisorPin`— quedaba en logcat de un build DEBUG (el instalado en la N86 de QA). El PIN
 * nunca se persiste ni se loguea: se censura en la RAÍZ, por línea, antes de Timber. JUnit puro sobre la función pura.
 */
class LoggingInterceptorTest {

    @Test fun `censura el valor de supervisorPin y deja el resto del cuerpo intacto`() {
        val linea = """{"requestId":"r","resolutionId":"x","supervisorPin":"1234","statement":"NO_INSTRUMENT_PRESENTED","statementVersion":1}"""
        assertThat(LoggingInterceptor.censurarCuerpoSensible(linea))
            .isEqualTo("""{"requestId":"r","resolutionId":"x","supervisorPin":"***","statement":"NO_INSTRUMENT_PRESENTED","statementVersion":1}""")
    }

    @Test fun `censura pin, password, newPin y currentPin — como cadena o como numero, con o sin espacios`() {
        assertThat(LoggingInterceptor.censurarCuerpoSensible("""{"pin": 5678}""")).isEqualTo("""{"pin":"***"}""")
        assertThat(LoggingInterceptor.censurarCuerpoSensible("""{"password" : "s3cr3t", "user":"ana"}""")).isEqualTo("""{"password":"***", "user":"ana"}""")
        assertThat(LoggingInterceptor.censurarCuerpoSensible("""{"currentPin":"1111","newPin":"2222"}""")).isEqualTo("""{"currentPin":"***","newPin":"***"}""")
        assertThat(LoggingInterceptor.censurarCuerpoSensible("""{"supervisorPin":"12\"34"}""")).isEqualTo("""{"supervisorPin":"***"}""")   // comillas escapadas dentro del valor
    }

    @Test fun `una clave que solo CONTIENE pin o una linea que no es JSON no se tocan`() {
        val pinned = """{"pinned":true,"shippingAddress":"Av. Pino 1","spinCount":3}"""
        assertThat(LoggingInterceptor.censurarCuerpoSensible(pinned)).isEqualTo(pinned)
        val cabecera = "--> POST https://api.avoqado.io/api/v1/tpv/venues/v1/terminal-payment/attempts/a1/no-instrument-resolution"
        assertThat(LoggingInterceptor.censurarCuerpoSensible(cabecera)).isEqualTo(cabecera)
        assertThat(LoggingInterceptor.censurarCuerpoSensible("")).isEqualTo("")
    }
    @Test fun `Codex r1 2 el codigo y la liga de una tarjeta de regalo no salen en el log, el codigo de error si`() {
        val pago = """{"idempotencyKey":"k1","proof":{"kind":"CODE","code":"K7Q29DXM4R8HHB7TR"},"amount":50.00,"tip":0}"""
        assertThat(LoggingInterceptor.censurarCuerpoSensible(pago))
            .isEqualTo("""{"idempotencyKey":"k1","proof":{"kind":"CODE","code":"***"},"amount":50.00,"tip":0}""")
        assertThat(LoggingInterceptor.censurarCuerpoSensible("""{"code":"K7Q2-9DXM-4R8H-HB7T-R"}""")).isEqualTo("""{"code":"***"}""")
        assertThat(LoggingInterceptor.censurarCuerpoSensible("""{"pageToken":"AbCdEfGhIjKlMnOpQrStUvWxYz012345"}""")).isEqualTo("""{"pageToken":"***"}""")
        val error = """{"success":false,"message":"No encontramos esa tarjeta","code":"GIFT_CARD_NOT_FOUND"}"""
        assertThat(LoggingInterceptor.censurarCuerpoSensible(error)).isEqualTo(error)
    }

    @Test fun `hz14c40593 D7 la firma de autor no sale en el log`() {
        assertThat(LoggingInterceptor.censurarCuerpoSensible("""{"id":"i1","firmaDeAutor":"eyJh.eyJz.abc-_1","seq":7}"""))
            .isEqualTo("""{"id":"i1","firmaDeAutor":"***","seq":7}""")
    }

    @Test fun `hz47a60776 D2 la firma del checador no sale en el log, ni al recibirla ni al mandarla`() {
        assertThat(LoggingInterceptor.censurarCuerpoSensible("""{"staffId":"s1","firmaChecador":"eyJh.eyJz.abc-_1"}"""))
            .isEqualTo("""{"staffId":"s1","firmaChecador":"***"}""")
        assertThat(LoggingInterceptor.censurarCuerpoSensible("""{"tipo":"ENTRADA","firma":"eyJh.eyJz.abc-_1","llave":"k1"}"""))
            .isEqualTo("""{"tipo":"ENTRADA","firma":"***","llave":"k1"}""")
    }

    @Test fun `la autorizacion del descuento del cliente no sale en el log, el resto del cuerpo si`() {
        val cuerpo = """{"orderDiscountId":"d-10","discount":10.0,"total":90.0,"autorizacionDelDescuento":"tok-d","externalId":"llave-1"}"""
        assertThat(LoggingInterceptor.censurarCuerpoSensible(cuerpo))
            .isEqualTo("""{"orderDiscountId":"d-10","discount":10.0,"total":90.0,"autorizacionDelDescuento":"***","externalId":"llave-1"}""")
    }

    @Test fun `la autorizacion del gerente de un pedido en linea no sale en el log (4d-2, Codex r2 8)`() {
        val cuerpo = """{"totalAceptado":"90.00","autorizacion":"6f1c2a8e-1234-4abc-9def-0123456789ab"}"""
        assertThat(LoggingInterceptor.censurarCuerpoSensible(cuerpo)).isEqualTo("""{"totalAceptado":"90.00","autorizacion":"***"}""")
    }

    @Test fun `device command credentials are redacted from activation responses`() {
        val body = """{"commandToken":"never-log-this","venueId":"v1"}"""
        assertThat(LoggingInterceptor.censurarCuerpoSensible(body)).isEqualTo("""{"commandToken":"***","venueId":"v1"}""")
    }

    @Test fun `X-Permission-Override sale censurado en el log`() {
        val lineas = mutableListOf<String>()
        val arbol = object : timber.log.Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) { lineas.add(message) }
        }
        timber.log.Timber.plant(arbol)
        try {
            val cliente = okhttp3.OkHttpClient.Builder()
                .addInterceptor(LoggingInterceptor.create())
                .addInterceptor { chain ->
                    okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                        .body("{}".toResponseBody(null)).build()
                }.build()
            cliente.newCall(okhttp3.Request.Builder().url("https://api.avoqado.io/x").header("X-Permission-Override", "tok-secreto").build()).execute().close()
        } finally { timber.log.Timber.uproot(arbol) }
        val todo = lineas.joinToString("\n")
        assertThat(todo).doesNotContain("tok-secreto")
        assertThat(todo).contains("X-Permission-Override: ██")
    }

    /** Task 16 (rutas A3): el cuerpo del `/fast` de un folio del motor lleva `maskedPan` (BIN y últimos 4): no sale del proceso. */
    @Test fun `el maskedPan del fast no sale en el log`() {
        val lectura = com.avoqado.cobropropio.fixtures.LecturasDePrueba.visaPlasticoVenta()
        val tarjeta = com.jaac.avoqado_tpv.features.cobropropio.tarjetaDelAprobado(null, lectura.bin(), lectura.ultimos4())
        val lineas = mutableListOf<String>()
        val arbol = object : timber.log.Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) { lineas.add(message) }
        }
        timber.log.Timber.plant(arbol)
        try {
            val cliente = okhttp3.OkHttpClient.Builder()
                .addInterceptor(LoggingInterceptor.create())
                .addInterceptor { chain ->
                    okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                        .body("{}".toResponseBody(null)).build()
                }.build()
            val cuerpo = """{"amount":100,"maskedPan":"${tarjeta.maskedPan}","method":"CARD"}"""
            cliente.newCall(okhttp3.Request.Builder().url("https://api.avoqado.io/api/v1/tpv/venues/v/fast")
                .post(cuerpo.toRequestBody("application/json".toMediaType())).build()).execute().close()
        } finally { timber.log.Timber.uproot(arbol) }
        val todo = lineas.joinToString("\n")
        assertThat(todo).contains("\"method\":\"CARD\"") // el cuerpo sí se loguea
        assertThat(todo).doesNotContain(tarjeta.maskedPan)
        assertThat(todo).doesNotContain(lectura.bin() + "******")
    }
}
