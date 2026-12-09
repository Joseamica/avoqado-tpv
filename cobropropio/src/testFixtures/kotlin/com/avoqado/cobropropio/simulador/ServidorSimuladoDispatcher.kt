package com.avoqado.cobropropio.simulador

import com.avoqado.cobropropio.dominio.AttemptId
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import java.math.BigDecimal
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * El SERVIDOR simulado: la ruta del reverso (`…/attempts/{id}/reverso/resultado`), con lo que diga [EscenarioDelServidor]
 * para el `AttemptId` de la ruta. Registra la ruta, el folio y, de `/resultado`, sólo el valor que se
 * reportó (`descripcion` o `codigo`) si es del vocabulario fijo (`REVERSADA`, `SIN_RESPUESTA` o un código con forma de
 * catálogo); cualquier otro valor queda como su forma y su largo. Nunca el cuerpo. [alRecibirCuerpo] deja que el barrido de
 * privacidad lea cada cuerpo al llegar, sin guardarlo aquí. Sólo atiende POST: otro verbo da 405.
 *
 * Task 7 (§8.2): también `POST …/venues/{venue}/fast`, idempotente por `idempotencyKey` como el SERVIDOR: la misma llave
 * devuelve el MISMO pago. De cada `/fast` guarda sólo el venue, la llave y `referenceNumber` ([postsFast]), nunca la tarjeta.
 */
public class ServidorSimuladoDispatcher(private val alRecibirCuerpo: (String) -> Unit = {}) : Dispatcher() {

    data class Pedida(val ruta: String, val attemptId: String, val reportado: String?)

    val registro = MutableStateFlow<List<Pedida>>(emptyList())

    /** Peticiones con otro verbo que POST: se contestan 405 y se cuentan aquí. */
    val verbosIncorrectos = AtomicInteger()

    fun pedidas(ruta: String, id: AttemptId? = null) = registro.value.filter { it.ruta == ruta && (id == null || it.attemptId == id.valor) }

    data class PostFast(val venueId: String, val llave: String?, val referencia: String?)

    /** Task 7: cada `/fast` que llegó, sólo con su venue, su llave y su referencia. */
    val postsFast = CopyOnWriteArrayList<PostFast>()

    /**
     * Task 7: la base del `receiptUrl` del recibo que contesta `/fast` (arreglo r4, R4.7: cada pago trae el suyo, con su propia llave de
     * acceso; arreglo r5, R5.1: la URL lleva la llave, como la del SERVIDOR: `<base>/<pago>?k=llave-<pago>`); null = `digitalReceipt:
     * null` (el SERVIDOR lo manda así a veces).
     */
    @Volatile var reciboDelFast: String? = "https://recibos.ejemplo/r/sim"

    /** Task 16 (rutas A4): con un código, `/fast` contesta ESE código sin crear pago (p. ej., 422 de una regla de negocio). */
    @Volatile var codigoDelFast: Int? = null

    /** Arreglo r2: se llama con la llave de cada `/fast` al llegar y antes de contestar; una prueba lo detiene para dejar el POST en vuelo. */
    @Volatile var alRecibirFast: (String?) -> Unit = {}

    private val pagosPorLlave = ConcurrentHashMap<String, String>()
    private val pagosCreados = AtomicInteger()

    /** Task 7: los pagos distintos que creó `/fast` (una llave repetida no crea otro). */
    val pagosFast: Int get() = pagosCreados.get()

    override fun dispatch(request: RecordedRequest): MockResponse {
        if (request.method == "POST" && request.path.orEmpty().substringBefore('?').endsWith("/fast")) return fast(request)
        // api/v1/tpv/venues/{venue}/terminal-payment/attempts/{id}/reverso/resultado
        val partes = request.path.orEmpty().trim('/').split('/')
        val id = AttemptId(partes[7])
        val ruta = partes[9]
        val cuerpo = request.body.readUtf8()
        alRecibirCuerpo(cuerpo)
        if (request.method != "POST") {
            verbosIncorrectos.incrementAndGet()
            return MockResponse().setResponseCode(405)
        }
        val reportado = if (ruta == RESULTADO) {
            JsonParser.parseString(cuerpo).asJsonObject.let { it.texto("descripcion") ?: it.texto("codigo") }?.let(::delVocabulario)
        } else {
            null
        }
        registro.update { it + Pedida(ruta, id.valor, reportado) }
        val escenario = EscenarioDelServidor.de(id)
        val acuse = when {
            escenario == EscenarioDelServidor.ACUSA_CONTRADICCION -> "contradiction"
            reportado == "REVERSADA" -> "reversed"
            reportado == "SIN_RESPUESTA" -> "reversing"
            else -> "reverse_failed"
        }
        return json(200, estado(id, "evt-sim-2", acuse))
    }

    /** `api/v1/tpv/venues/{venue}/fast`: el cuerpo se lee de una copia (quien grabó la petición la puede volver a leer). */
    private fun fast(request: RecordedRequest): MockResponse {
        val cuerpo = request.body.clone().readUtf8()
        alRecibirCuerpo(cuerpo)
        val venue = request.path.orEmpty().trim('/').split('/')[4]
        val o = JsonParser.parseString(cuerpo).asJsonObject
        val llave = o.texto("idempotencyKey")
        postsFast += PostFast(venue, llave, o.texto("referenceNumber"))
        alRecibirFast(llave)
        codigoDelFast?.let { return json(it, JsonObject().apply { addProperty("message", "rechazado") }) }
        val nuevo = { "pago-sim-${pagosCreados.incrementAndGet()}" }
        val pago = if (llave != null) pagosPorLlave.computeIfAbsent(llave) { nuevo() } else nuevo()
        val data = JsonObject().apply {
            addProperty("id", pago)
            addProperty("amount", BigDecimal(o.get("amount").asLong).movePointLeft(2))
            addProperty("tipAmount", BigDecimal(o.get("tip")?.asLong ?: 0L).movePointLeft(2))
            addProperty("authorizationNumber", o.texto("authorizationNumber"))
            addProperty("referenceNumber", o.texto("referenceNumber"))
            addProperty("status", "COMPLETED")
            val url = reciboDelFast
            if (url == null) add("digitalReceipt", null) else add("digitalReceipt", JsonObject().apply {
                addProperty("id", "recibo-$pago")
                addProperty("accessKey", "llave-$pago")
                addProperty("receiptUrl", "$url/$pago?k=llave-$pago")
                addProperty("autofacturaAvailable", false)
            })
        }
        return json(200, JsonObject().apply { addProperty("success", true); add("data", data) })
    }

    private fun estado(id: AttemptId, evento: String, estado: String) = JsonObject().apply {
        addProperty("attemptId", id.valor)
        addProperty("eventLogId", evento)
        addProperty("estado", estado)
    }

    /** Sólo el vocabulario fijo pasa al registro; lo demás, como su forma y su largo. */
    private fun delVocabulario(v: String) = v.takeIf { it in FIJOS || CODIGO.matches(it) } ?: "otro(largo=${v.length})"

    private fun JsonObject.texto(campo: String) = get(campo)?.takeIf { it.isJsonPrimitive }?.asString

    private fun json(codigo: Int, o: JsonObject) =
        MockResponse().setResponseCode(codigo).setHeader("Content-Type", "application/json").setBody(o.toString())

    companion object {
        const val RESULTADO = "resultado"
        private val FIJOS = setOf("REVERSADA", "SIN_RESPUESTA")

        /** La forma de los códigos del catálogo de Blumon: `TX_007`, `RQ_006`, o un ISO de dos caracteres. */
        private val CODIGO = Regex("^(?:[A-Z]{2,4}_[0-9]{3}|[0-9A-Z]{2})$")
    }
}
