package com.jaac.avoqado_tpv.features.checkout.domain.repository

import com.jaac.avoqado_tpv.features.checkout.domain.CarritoAMedias
import com.jaac.avoqado_tpv.features.checkout.domain.model.CartState
import com.jaac.avoqado_tpv.features.checkout.domain.model.VentaLocal
import com.jaac.avoqado_tpv.features.cuentas.data.CuentaPorSubir
import com.jaac.avoqado_tpv.features.ordering.domain.Customer
import kotlinx.coroutines.flow.StateFlow
import java.math.BigDecimal

/**
 * hz:ec8ddb18:D3 · «Pagar después» en el aparato. La venta está en el carrito a medias O en una cuenta por subir, nunca en los dos: cada paso
 * es una sola escritura, y `false` = el disco no la aceptó y nada cambió.
 */
interface CuentasDelAparato {
    /** Las que faltan por subir o por revisar, de todas las sucursales. */
    val cuentasPorSubir: StateFlow<List<CuentaPorSubir>>

    /** Mientras quien confirmó la está mandando, la subida de fondo no la toca. */
    fun reservarCuenta(llave: String): Boolean
    fun soltarCuenta(llave: String)

    /** El carrito a medias pasa a ser una cuenta. Va ANTES de cada envío: con `false` no se manda nada. */
    suspend fun guardarCuenta(venueId: String, llave: String, cart: CartState, cliente: Customer, subeSola: Boolean): Boolean

    /**
     * El SERVIDOR contestó que la tiene, por [total] pesos: sale del aparato. Si no es el importe que se confirmó, se queda en la lista para
     * revisarse y devuelve lo que la cajera tiene que leer.
     */
    suspend fun confirmarCuenta(llave: String, total: BigDecimal): String?

    /** La persona ya leyó su aviso, o ya está bien guardada: sale del aparato. */
    suspend fun terminarCuenta(llave: String): Boolean

    /** El SERVIDOR contestó que no: vuelve a ser el carrito a medias, con su misma llave. [corregida]: como quedó si cambió un precio. */
    suspend fun cuentaAlCarrito(llave: String, corregida: CartState? = null): Boolean
}

/**
 * 💵 «Cobrar» sin red: lo que Cobrar guarda EN EL APARATO para no perder una venta si se cae la red o el sistema mata el proceso.
 */
interface VentaSinRedRepository : CuentasDelAparato {
    /**
     * El carrito, su llave y el cliente seleccionado, ANTES del primer POST en línea y antes de navegar con una venta local.
     * `false` = no quedó escrito: quien llama no sale a la red. [anterior]: la llave con que esta misma venta ya estaba guardada.
     */
    suspend fun guardarCarrito(venueId: String, llave: String, cart: CartState, cliente: Customer?, anterior: String? = null): Boolean

    /** La venta [llave] terminó (en línea, cobro rápido, $0 guardada) o el cajero la vació. Si lo guardado es OTRA venta, no lo toca. */
    suspend fun borrarCarrito(venueId: String, llave: String?)

    /**
     * Al abrir Cobrar: el carrito a medias que hay que devolver (con SU llave), o null. Lo que no se debe restaurar (con fila de pago,
     * de 24 h o más, sin hora, vacío) lo borra; la que ya se había dejado en «Pagar después» no caduca. Una lectura fallida se propaga y
     * conserva el contenido.
     */
    suspend fun carritoParaRestaurar(venueId: String): CarritoAMedias?

    /** Último turno abierto confirmado, o null (sin turnos o sin guardar). Un fallo de lectura se propaga: no es ausencia. */
    suspend fun turnoDeLaVenta(venueId: String): String?

    /**
     * La venta de $0 como UNA fila de efectivo de `pending_payments` (PENDING, con su pedido), con el procesador y los seriales del
     * efectivo de este aparato. Al quedar, el carrito a medias se borra. La misma llave dos veces falla (no duplica ni pisa).
     */
    suspend fun guardarVentaEnCero(venta: VentaLocal): Result<Unit>

    /** El cajero vio que la venta guardada terminó (`exito_mostrado = 1`): al reabrir no se le vuelve a avisar. */
    suspend fun marcarVentaVista(llave: String)

    /** La siguiente confirmación del venue desde Room y ticket_json. null sólo significa ausencia; un ticket ilegible falla. */
    suspend fun ultimaVentaSinMostrar(venueId: String): com.jaac.avoqado_tpv.features.checkout.domain.model.VentaGuardadaVista?
}
