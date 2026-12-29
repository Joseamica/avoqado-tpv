package com.jaac.avoqado_tpv.features.cuentas.data

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.MalformedJsonException
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.interceptors.RespuestaAjenaException
import com.jaac.avoqado_tpv.core.util.CurrencyFormatter
import com.jaac.avoqado_tpv.core.util.PaymentSyncScheduler
import com.jaac.avoqado_tpv.features.checkout.data.CarritoDto
import com.jaac.avoqado_tpv.features.checkout.data.CarritoEnCurso
import com.jaac.avoqado_tpv.features.checkout.data.ClienteDto
import com.jaac.avoqado_tpv.features.checkout.data.escribir
import com.jaac.avoqado_tpv.features.checkout.domain.armarPedidoParaMobile
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.domain.repository.CuentasDelAparato
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import com.jaac.avoqado_tpv.features.payment.data.api.CerrarLlaveRequest
import com.jaac.avoqado_tpv.features.payment.data.api.VentaGuardadaApi
import com.jaac.avoqado_tpv.features.payment.domain.model.OrderNumberFormatter
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.Response
import timber.log.Timber
import java.io.EOFException
import java.io.IOException
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Una cuenta de «Pagar después» que la **CAJERA** ya confirmó y el SERVIDOR todavía no. [carrito] trae su llave, su cliente y quién vendió. */
data class CuentaPorSubir(
    val venueId: String,
    val carrito: CarritoDto,
    /** Lo que vio la clienta. */
    val totalCents: Int,
    /** false = llevaba cupón, PIN o el descuento del cliente: no se vuelve a mandar sola, sólo se pregunta si existe. */
    val subeSola: Boolean,
    val estado: Estado = Estado.POR_SUBIR,
    val motivo: String? = null,
) {
    enum class Estado {
        POR_SUBIR,
        /** El SERVIDOR dijo que no; su llave sigue abierta. */
        RECHAZADA,
        /** Su llave ya no puede dar una cuenta viva: la venta puede volver a «Cobrar». */
        CERRADA,
        /** Sí se guardó, pero no como se dejó (otro importe, otra persona, juntada con otra, con un abono): se lee y ya. */
        REVISAR,
    }

    val llave: String get() = carrito.llave
    val creadaEn: Long get() = carrito.guardadoEn ?: 0L
    val nombre: String get() = carrito.cliente?.aCliente()?.displayName ?: "Cliente"
}

enum class Regreso { LISTO, HAY_VENTA_A_MEDIAS, YA_ESTABA, SIN_RED, SIN_PERMISO, NO_SE_PUDO }

/**
 * hz:ec8ddb18:D3 (DINERO). «Pagar después» sin respuesta: la cuenta se guarda en el aparato ANTES de mandarla y sube sola con la misma llave,
 * así que nunca quedan dos. No es la cola del efectivo ([com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao]): ésa suma a la caja y
 * salda la cuenta; ésta sólo la crea.
 *
 * 🔒 La venta vive en UN solo lugar: estas filas están en el MISMO archivo que el carrito a medias ([CarritoEnCurso]) y pasar de uno a otro es
 * una sola escritura ([escribir]). Muera cuando muera la app, está en el carrito o aquí, nunca en los dos (Codex plan r3 #1, #2 y #6).
 */
@Singleton
class CuentasPorSubir @Inject constructor(
    @ApplicationContext context: Context,
    private val api: VentaGuardadaApi,
    private val secureStorage: SecureStorage,
) : CuentasDelAparato {
    private val prefs = disco(context)
    private val candado = CarritoEnCurso.candado
    private val subiendo = Mutex()

    /** Las que alguien está mandando AHORA (la pantalla de Cobrar o la subida). Sólo en memoria: si la app muere, la llave hace seguro repetir. */
    private val enCurso: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val _cuentas = MutableStateFlow(leerTodas(prefs))
    override val cuentasPorSubir: StateFlow<List<CuentaPorSubir>> = _cuentas.asStateFlow()

    /** Las que se enseñan: sólo las de la sucursal de la sesión. */
    val deEstaSucursal: Flow<List<CuentaPorSubir>> =
        _cuentas.map { todas -> secureStorage.getVenueId().let { venueId -> todas.filter { it.venueId == venueId } } }

    override fun reservarCuenta(llave: String): Boolean = enCurso.add(llave)

    override fun soltarCuenta(llave: String) {
        enCurso.remove(llave)
    }

    override suspend fun guardarCuenta(
        venueId: String,
        llave: String,
        cart: CartState,
        cliente: Customer,
        subeSola: Boolean,
    ): Boolean = escribiendo {
        val dto = CarritoDto.desde(llave, cart).copy(
            guardadoEn = leer(llave)?.creadaEn ?: System.currentTimeMillis(),
            // Se queda días en el aparato: sin datos de contacto ni el PIN del gerente, que ya se usó.
            cliente = ClienteDto.desde(cliente).sinContacto(),
            autorizacionDelDescuento = null,
        )
        prefs.escribir(
            fila(llave) to gson.toJson(CuentaPorSubir(venueId, dto, cart.totalCents, subeSola)),
            CarritoEnCurso.clave(venueId) to null,
        )
    }

    override suspend fun confirmarCuenta(llave: String, total: BigDecimal): String? {
        val cuenta = candado.withLock { leer(llave) } ?: return null
        val motivo = otroImporte(cuenta, total.movePointRight(2))
        if (motivo == null) terminarCuenta(llave) else cambiar(cuenta, CuentaPorSubir.Estado.REVISAR, motivo)
        return motivo
    }

    override suspend fun terminarCuenta(llave: String): Boolean = escribiendo { prefs.escribir(fila(llave) to null) }

    override suspend fun cuentaAlCarrito(llave: String, corregida: CartState?): Boolean = alCarrito(llave, nueva = llave, corregida)

    /** Con [nueva] cuando la llave de la cuenta ya se cerró en el SERVIDOR. Nunca encima de otra venta a medias. */
    private suspend fun alCarrito(llave: String, nueva: String, corregida: CartState? = null): Boolean = escribiendo {
        val cuenta = leer(llave) ?: return@escribiendo false
        if (prefs.contains(CarritoEnCurso.clave(cuenta.venueId))) return@escribiendo false
        val carrito = corregida?.let { CarritoDto.desde(llave, it).copy(cliente = cuenta.carrito.cliente) } ?: cuenta.carrito
        prefs.escribir(
            fila(llave) to null,
            CarritoEnCurso.clave(cuenta.venueId) to
                gson.toJson(carrito.copy(llave = nueva, guardadoEn = System.currentTimeMillis(), vieneDeCuenta = true)),
        )
    }

    /**
     * Manda las de la sucursal de la sesión, una por una. Sin conexión se corta. Si por una contestó algo del camino y no el SERVIDOR (un 504)
     * o un cuerpo que no se entiende, sigue con las demás: la más vieja no puede atorar a todas (Codex código r1 #8 y r2 #5). En los dos
     * casos, el siguiente latido con respuesta pide otra pasada ([PaymentSyncScheduler.anotarSiSeCorto]).
     */
    suspend fun subir() {
        val corte: Exception? = subiendo.withLock {
            var ajena: Exception? = null
            val venueId = secureStorage.getVenueId()?.takeIf { it.isNotBlank() } ?: return
            for (llave in cuentasPorSubir.value.filter { it.venueId == venueId && it.estado == CuentaPorSubir.Estado.POR_SUBIR }.map { it.llave }) {
                if (secureStorage.getVenueId() != venueId || secureStorage.getToken() == null) return
                if (!reservarCuenta(llave)) continue
                try {
                    // Como está AHORA: Cobrar pudo terminarla mientras se mandaba la anterior.
                    val cuenta = candado.withLock { leer(llave) } ?: continue
                    anotar(cuenta, if (cuenta.subeSola) api.crearOrden(venueId, cuerpo(cuenta)) else cerrarLlave(cuenta))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    // Gson dice con un IOException que el JSON llegó roto o a medias: contestaron, no es falta de conexión.
                    if (e !is RespuestaAjenaException && e !is MalformedJsonException && e !is EOFException) return@withLock e
                    ajena = e
                } catch (e: SesionVencidaException) {
                    return@withLock e
                } catch (e: Exception) {
                    Timber.e(e, "🧾 [Cuentas por subir] No se pudo leer la respuesta; se vuelve a mandar")
                } finally {
                    soltarCuenta(llave)
                }
            }
            ajena
        }
        PaymentSyncScheduler.anotarSiSeCorto(corte)
    }

    /**
     * «Regresar a Cobrar»: sólo si su cuenta NO existe y ya no va a existir. Con [Regreso.LISTO] la venta quedó como carrito a medias con otra
     * llave, y Cobrar la restaura al abrir.
     */
    suspend fun regresarACobrar(llave: String): Regreso {
        if (!reservarCuenta(llave)) return Regreso.NO_SE_PUDO
        try {
            var cuenta = candado.withLock { leer(llave) } ?: return Regreso.YA_ESTABA
            if (prefs.contains(CarritoEnCurso.clave(cuenta.venueId))) return Regreso.HAY_VENTA_A_MEDIAS
            if (cuenta.estado != CuentaPorSubir.Estado.CERRADA) {
                try {
                    val r = cerrarLlave(cuenta)
                    if (r.code() == 403) return Regreso.SIN_PERMISO
                    anotar(cuenta, r)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    return Regreso.SIN_RED
                } catch (e: Exception) {
                    Timber.e(e, "🧾 [Cuentas por subir] No se pudo cerrar la llave")
                    return Regreso.NO_SE_PUDO
                }
                cuenta = candado.withLock { leer(llave) } ?: return Regreso.YA_ESTABA
            }
            return when (cuenta.estado) {
                CuentaPorSubir.Estado.CERRADA -> if (alCarrito(llave, nueva = UUID.randomUUID().toString())) Regreso.LISTO else Regreso.NO_SE_PUDO
                CuentaPorSubir.Estado.REVISAR -> Regreso.YA_ESTABA
                else -> Regreso.NO_SE_PUDO
            }
        } finally {
            soltarCuenta(llave)
        }
    }

    // ── Lo que contesta el SERVIDOR ─────────────────────────────────────────────────────────────────────────────────────────────

    private suspend fun cerrarLlave(cuenta: CuentaPorSubir) =
        api.cerrarLlave(cuenta.venueId, cuenta.llave, CerrarLlaveRequest(cuenta.carrito.cliente?.id))

    /** El mismo pedido de una venta sin red (precios que vio la clienta, `isOfflineReplay`), como «Pagar después». */
    private fun cuerpo(cuenta: CuentaPorSubir) = armarPedidoParaMobile(
        cart = cuenta.carrito.aCarrito(),
        llave = cuenta.llave,
        staffId = cuenta.carrito.selectedStaffId,
        shiftId = null, // un fiado no toca la caja: su caja es la del cobro
        createdAtLocal = cuenta.creadaEn,
        productos = emptyMap(),
        customerId = cuenta.carrito.cliente?.id,
        pagarDespues = true,
    ).toRequestBody("application/json; charset=utf-8".toMediaType())

    /** Lo mismo al subirla que al preguntar por su llave. Ante la duda, sigue POR_SUBIR: repetir es seguro. */
    private suspend fun anotar(cuenta: CuentaPorSubir, r: Response<JsonObject>) {
        if (r.isSuccessful) {
            val cuerpo = r.body()
            val orden = cuerpo?.objeto("order")
            return when {
                cuerpo?.texto("released") == "true" -> cambiar(cuenta, CuentaPorSubir.Estado.CERRADA, NO_SE_ALCANZO)
                orden?.texto("id").isNullOrBlank() -> Timber.w("🧾 [Cuentas por subir] Respuesta sin cuenta; se vuelve a mandar")
                else -> revisar(cuenta, orden!!)
            }
        }
        val error = runCatching { JsonParser.parseString(r.errorBody()?.string().orEmpty()).asJsonObject }.getOrNull()
        when (r.code()) {
            401 -> throw SesionVencidaException()
            403 -> if (cuenta.estado == CuentaPorSubir.Estado.POR_SUBIR) cambiar(cuenta, cuenta.estado, SIN_PERMISO)
            // 426 pide actualizar la terminal: no dice nada de esta cuenta.
            408, 426, 429 -> Unit
            // Los demás 409 son un choque pasajero, igual que para el SERVIDOR (`avisoDeVentaSinRed.ts`, `LLAVE_OCUPADA`).
            409 -> when (error?.texto("code")) {
                "ORDER_KEY_RELEASED" -> cambiar(cuenta, CuentaPorSubir.Estado.CERRADA, NO_SE_ALCANZO)
                "IDEMPOTENCY_KEY_REUSED" -> cambiar(cuenta, CuentaPorSubir.Estado.RECHAZADA, motivoDelRechazo(null))
            }
            in 400..499 -> cambiar(cuenta, CuentaPorSubir.Estado.RECHAZADA, motivoDelRechazo(error))
            // Contestó el borde, no el SERVIDOR (p. ej. mientras se publica).
            in 502..504, in 520..527 -> throw RespuestaAjenaException(r.code())
        }
    }

    /**
     * La cuenta existe, pero ¿es la que se fió? Alguien pudo cancelarla, juntarla, cobrarla o cambiarle el cliente o el importe (Codex plan r3 #4 y
     * #10, código r1 #1, #5 y #7). Sólo la cancelada de verdad puede volver a «Cobrar»: en las demás la deuda ya está en el SERVIDOR.
     */
    private suspend fun revisar(cuenta: CuentaPorSubir, orden: JsonObject) {
        // `total` trae la propina que otra caja ya cobró; `saleTotal`, no (un SERVIDOR de antes no lo manda).
        val total = (orden.texto("saleTotal") ?: orden.texto("total"))?.toBigDecimalOrNull()?.movePointRight(2) ?: return
        val otra = orden.objeto("otherCustomer")
        val junta = orden.objeto("juntadaCon")
        when {
            junta != null -> cambiar(
                cuenta, CuentaPorSubir.Estado.REVISAR,
                "Se juntó con la cuenta ${OrderNumberFormatter.display(junta.texto("orderNumber")).orEmpty()}: su importe ya va ahí.",
            )
            orden.texto("status") in setOf("CANCELLED", "DELETED") -> cambiar(cuenta, CuentaPorSubir.Estado.CERRADA, CANCELADA)
            orden.texto("payLater") == "false" && orden.texto("paymentStatus") !in setOf("PAID", "REFUNDED") ->
                cambiar(cuenta, CuentaPorSubir.Estado.REVISAR, CON_UN_ABONO)
            otra != null -> cambiar(
                cuenta, CuentaPorSubir.Estado.REVISAR,
                "Se guardó, pero en el panel está a nombre de ${otra.texto("name") ?: "otra persona"}. Revísala ahí.",
            )
            else -> when (val motivo = otroImporte(cuenta, total)) {
                null -> terminarCuenta(cuenta.llave)
                else -> cambiar(cuenta, CuentaPorSubir.Estado.REVISAR, motivo)
            }
        }
    }

    private fun otroImporte(cuenta: CuentaPorSubir, centavos: BigDecimal): String? {
        val visto = cuenta.totalCents.toBigDecimal()
        if ((centavos - visto).abs() <= BigDecimal.ONE) return null
        return "Se guardó por ${pesos(centavos)}, no por ${pesos(visto)}. Revísala en el panel."
    }

    private fun motivoDelRechazo(error: JsonObject?): String = when (error?.texto("code")) {
        "PRODUCT_NOT_FOUND" -> "Un producto de esta venta ya no existe."
        else -> when (val mensaje = error?.texto("message")) {
            null -> "El sistema no la aceptó."
            "Customer not found" -> "El cliente ya no está en el sistema."
            else -> mensaje
        }
    }

    // ── El disco ────────────────────────────────────────────────────────────────────────────────────────────────────────────────

    private fun fila(llave: String) = "$PREFIJO$llave"

    private fun leer(llave: String): CuentaPorSubir? = prefs.getString(fila(llave), null)?.let(::leerFila)

    private suspend fun cambiar(cuenta: CuentaPorSubir, estado: CuentaPorSubir.Estado, motivo: String?) = escribiendo {
        // Lo que ya salió no revive.
        leer(cuenta.llave)?.let { prefs.escribir(fila(cuenta.llave) to gson.toJson(it.copy(estado = estado, motivo = motivo))) }
        Unit
    }

    private suspend fun <T> escribiendo(bloque: () -> T): T = candado.withLock {
        withContext(Dispatchers.IO) { bloque().also { _cuentas.value = leerTodas(prefs) } }
    }

    private class SesionVencidaException : Exception("La sesión venció")

    companion object {
        private const val PREFIJO = "cuenta_"
        internal const val NO_SE_ALCANZO = "No se alcanzó a guardar."
        internal const val CANCELADA = "Aparece cancelada en el panel. Si todavía te la deben, regrésala a «Cobrar»."
        internal const val CON_UN_ABONO = "Ya tiene un cobro en otro aparato y no quedó en esta lista. Revísala en el panel."
        internal const val SIN_PERMISO = "El puesto de quien usa la terminal no puede guardarla. Se sube sola cuando entre alguien con permiso."

        private val gson = Gson()

        /**
         * Cuántas ventas viven SÓLO en este aparato, de cualquier sucursal (las de REVISAR ya están en el SERVIDOR). La preguntan quienes
         * borran la terminal o la pasan a otra sucursal, que no dependen de la red. También la que volvió a «Cobrar» y nadie ha cobrado ni
         * vaciado: sigue sin estar en ningún otro lado (Codex código r2 #6).
         */
        fun sinRegistrar(context: Context): Int = disco(context).let { prefs ->
            crudas(prefs).count { leerFila(it)?.estado != CuentaPorSubir.Estado.REVISAR } + sucursalesConUnaEnCobrar(prefs).size
        }

        /**
         * Las que sólo viven aquí y son de una sucursal que no es [venueId]: activada en ella, nadie las vería ni las subiría (Codex código r1 #4).
         * Una fila ilegible no cuenta: no se sabe de quién es y dejaría la terminal cerrada en su propia sucursal.
         */
        fun deOtraSucursal(context: Context, venueId: String): Int = disco(context).let { prefs ->
            leerTodas(prefs).count { it.venueId != venueId && it.estado != CuentaPorSubir.Estado.REVISAR } +
                sucursalesConUnaEnCobrar(prefs).count { it != venueId }
        }

        /** Las de [venueId] que todavía suben solas: la terminal retirada las espera antes de borrar su sesión. */
        fun porSubir(context: Context, venueId: String): Int =
            leerTodas(disco(context)).count { it.venueId == venueId && it.estado == CuentaPorSubir.Estado.POR_SUBIR }

        private fun disco(context: Context) = context.getSharedPreferences(CarritoEnCurso.PREFS_NAME, Context.MODE_PRIVATE)

        private fun crudas(prefs: SharedPreferences): List<String> =
            prefs.all.filterKeys { it.startsWith(PREFIJO) }.values.filterIsInstance<String>()

        private fun sucursalesConUnaEnCobrar(prefs: SharedPreferences): List<String> = prefs.all.filter { (clave, crudo) ->
            clave.startsWith(CarritoEnCurso.clave("")) &&
                runCatching { gson.fromJson(crudo as String, CarritoDto::class.java).vieneDeCuenta }.getOrDefault(false)
        }.keys.map { it.removePrefix(CarritoEnCurso.clave("")) }

        private fun leerTodas(prefs: SharedPreferences): List<CuentaPorSubir> =
            crudas(prefs).mapNotNull(::leerFila).sortedBy { it.creadaEn }

        /** Una fila ilegible se conserva en el disco; no tumba a las demás. */
        private fun leerFila(crudo: String): CuentaPorSubir? = runCatching { gson.fromJson(crudo, CuentaPorSubir::class.java) }
            .onFailure { Timber.e(it, "🧾 [Cuentas por subir] Cuenta guardada ilegible; se conserva") }.getOrNull()

        private fun pesos(centavos: BigDecimal) = CurrencyFormatter.format(centavos.movePointLeft(2))

        private fun JsonObject.texto(clave: String): String? = get(clave)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
        private fun JsonObject.objeto(clave: String): JsonObject? = get(clave)?.takeIf { it.isJsonObject }?.asJsonObject
    }
}
