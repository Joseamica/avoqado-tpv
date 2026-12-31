package com.jaac.avoqado_tpv.features.checkout

import com.google.gson.Gson
import com.jaac.avoqado_tpv.features.checkout.data.CarritoDto
import com.jaac.avoqado_tpv.features.checkout.data.ClienteDto
import com.jaac.avoqado_tpv.features.checkout.data.VentaLocalYaGuardadaException
import com.jaac.avoqado_tpv.features.checkout.domain.CarritoAMedias
import com.jaac.avoqado_tpv.features.checkout.domain.QueHacerConElCarritoAMedias
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.domain.model.VentaLocal
import com.jaac.avoqado_tpv.features.checkout.domain.queHacerConElCarritoAMedias
import com.jaac.avoqado_tpv.features.checkout.domain.repository.VentaSinRedRepository
import com.jaac.avoqado_tpv.features.cuentas.data.CuentaPorSubir
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import kotlinx.coroutines.flow.MutableStateFlow
import java.math.BigDecimal

/**
 * El aparato de las pruebas de ViewModel de Cobrar: el carrito en curso y las filas de venta guardada en memoria. Un ViewModel NUEVO
 * con el MISMO objeto es «el proceso que murió y se reabrió». La implementación real (SharedPreferences + Room) se prueba aparte en
 * `VentaSinRedRepositoryImplTest`; la regla de qué restaurar es la misma función pura en las dos.
 */
class VentaSinRedEnMemoria(var ahora: () -> Long = { System.currentTimeMillis() }) : VentaSinRedRepository {

    data class Guardado(val llave: String, val cart: CartState, val cliente: Customer?, val guardadoEn: Long)

    val carritos = mutableMapOf<String, Guardado>()
    /** Ventas en $0 guardadas como fila. */
    val filas = mutableListOf<VentaLocal>()
    /** Llaves con fila de pago (las de [filas] y las que la pantalla de cobro insertaría). */
    val llavesConFila = mutableSetOf<String>()
    val vistas = mutableListOf<String>()
    var guardarCarritoFalla = false
    /** Con qué llave dijo que ya estaba guardada cada vez, y qué pasa entre que el disco la aceptó y quien llamó se entera. */
    val anteriores = mutableListOf<String?>()
    var alQuedarElCarrito: (suspend () -> Unit)? = null
    var turno: String? = "shift-1"
    var antesDeLeerCarrito: (suspend () -> Unit)? = null
    var antesDeLeerConfirmacion: (suspend (String) -> Unit)? = null
    var antesDeMarcarVista: (suspend (String) -> Unit)? = null

    override suspend fun guardarCarrito(venueId: String, llave: String, cart: CartState, cliente: Customer?, anterior: String?): Boolean {
        anteriores += anterior
        if (guardarCarritoFalla) return false
        carritos[venueId] = Guardado(llave, cart, cliente, ahora())
        alQuedarElCarrito?.invoke()
        return true
    }

    /** Lo que de verdad queda en el disco cuando muere la app: el JSON de `CarritoEnCurso`. */
    fun pasarPorElDisco() = carritos.replaceAll { _, g ->
        val disco = Gson().toJson(CarritoDto.desde(g.llave, g.cart).copy(cliente = g.cliente?.let(ClienteDto::desde)))
        val vuelto = Gson().fromJson(disco, CarritoDto::class.java)
        g.copy(cart = vuelto.aCarrito(), cliente = vuelto.cliente?.aCliente())
    }

    override suspend fun borrarCarrito(venueId: String, llave: String?) {
        if (carritos[venueId]?.llave == llave) carritos.remove(venueId)
    }

    override suspend fun carritoParaRestaurar(venueId: String): CarritoAMedias? {
        antesDeLeerCarrito?.invoke()
        val g = carritos[venueId] ?: return null
        return when (queHacerConElCarritoAMedias(g.guardadoEn, ahora(), g.llave in llavesConFila)) {
            QueHacerConElCarritoAMedias.RESTAURAR -> CarritoAMedias(g.llave, g.cart, g.cliente)
            QueHacerConElCarritoAMedias.BORRAR -> { carritos.remove(venueId); null }
        }
    }

    // hz:ec8ddb18:D3 · «Pagar después»: la misma regla que `CuentasPorSubir` (la venta está en el carrito o en la cuenta, nunca en los dos).
    override val cuentasPorSubir = MutableStateFlow<List<CuentaPorSubir>>(emptyList())
    val reservadas = mutableSetOf<String>()
    var guardarCuentaFalla = false
    var volverAlCarritoFalla = false

    override fun reservarCuenta(llave: String) = reservadas.add(llave)

    override fun soltarCuenta(llave: String) {
        reservadas.remove(llave)
    }

    override suspend fun guardarCuenta(venueId: String, llave: String, cart: CartState, cliente: Customer, subeSola: Boolean): Boolean {
        if (guardarCuentaFalla) return false
        val dto = CarritoDto.desde(llave, cart).copy(guardadoEn = ahora(), cliente = ClienteDto.desde(cliente))
        cuentasPorSubir.value = cuentasPorSubir.value.filter { it.llave != llave } + CuentaPorSubir(venueId, dto, cart.totalCents, subeSola)
        carritos.remove(venueId)
        return true
    }

    /** Lo que diría la cuenta si quedó por otro importe; compararlo de verdad se prueba en `CuentasPorSubirTest`. */
    var otroImporte: String? = null
    val confirmadas = mutableListOf<Pair<String, BigDecimal>>()

    override suspend fun confirmarCuenta(llave: String, total: BigDecimal): String? {
        confirmadas += llave to total
        terminarCuenta(llave)
        return otroImporte
    }

    override suspend fun terminarCuenta(llave: String): Boolean {
        cuentasPorSubir.value = cuentasPorSubir.value.filter { it.llave != llave }
        return true
    }

    override suspend fun cuentaAlCarrito(llave: String, corregida: CartState?): Boolean {
        val cuenta = cuentasPorSubir.value.firstOrNull { it.llave == llave } ?: return false
        if (volverAlCarritoFalla || cuenta.venueId in carritos) return false
        terminarCuenta(llave)
        carritos[cuenta.venueId] = Guardado(llave, corregida ?: cuenta.carrito.aCarrito(), cuenta.carrito.cliente?.aCliente(), ahora())
        return true
    }

    override suspend fun turnoDeLaVenta(venueId: String): String? = turno

    override suspend fun guardarVentaEnCero(venta: VentaLocal): Result<Unit> {
        if (venta.llave in llavesConFila) return Result.failure(VentaLocalYaGuardadaException(venta.llave))
        filas += venta
        llavesConFila += venta.llave
        carritos.remove(venta.venueId)
        return Result.success(Unit)
    }

    override suspend fun ultimaVentaSinMostrar(venueId: String): com.jaac.avoqado_tpv.features.checkout.domain.model.VentaGuardadaVista? {
        antesDeLeerConfirmacion?.invoke(venueId)
        return filas.lastOrNull { it.venueId == venueId && it.llave !in vistas }?.let {
            com.jaac.avoqado_tpv.features.checkout.domain.model.VentaGuardadaVista(it)
        }
    }

    override suspend fun marcarVentaVista(llave: String) {
        antesDeMarcarVista?.invoke(llave)
        vistas += llave
    }
}
