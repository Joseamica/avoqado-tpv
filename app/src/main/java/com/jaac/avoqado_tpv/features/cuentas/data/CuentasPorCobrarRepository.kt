package com.jaac.avoqado_tpv.features.cuentas.data

import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.network.parseBackendErrorCode
import com.jaac.avoqado_tpv.core.data.network.parseBackendErrorMessage
import kotlinx.coroutines.CancellationException
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import java.math.BigDecimal
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** hz:0e9fdf20:D11: las cuentas abiertas sin mesa (la cita que ya llegó, «Pagar después»). SÓLO `tpv/…`. */
interface CuentasPorCobrarApi {
    /** [orderId] = sólo ésa, o ninguna si ya se cobró o se cerró. */
    @GET("tpv/venues/{venueId}/cuentas-por-cobrar")
    suspend fun cuentas(
        @Path("venueId") venueId: String,
        @Query("q") q: String? = null,
        @Query("orderId") orderId: String? = null,
    ): Response<CuentasEnvelope>
}

data class CuentasEnvelope(val data: CuentasDto?)
data class CuentasDto(val cuentas: List<CuentaDto>?, val total: Int?)
data class CuentaDto(
    val id: String?,
    val orderNumber: String?,
    val nombre: String?,
    val citaAt: String?,
    val productos: List<String>?,
    val totalDeProductos: Int?,
    val saldoCents: Long?,
    val createdAt: String?,
)

data class CuentaPorCobrar(
    val id: String,
    val orderNumber: String,
    val nombre: String?,
    /** La hora de la cita que la abrió; null en «Pagar después». */
    val citaAt: Instant?,
    /** Los primeros; [totalDeProductos] dice cuántos son. */
    val productos: List<String>,
    val totalDeProductos: Int,
    val falta: BigDecimal,
    val abiertaEn: Instant,
)

/** [total] = cuántas hay; la lista trae las 50 más nuevas y las demás salen buscando. */
data class PaginaDeCuentas(val cuentas: List<CuentaPorCobrar>, val total: Int)

@Singleton
class CuentasPorCobrarRepository @Inject constructor(private val api: CuentasPorCobrarApi) {

    suspend fun listar(venueId: String, busqueda: String): Result<PaginaDeCuentas> =
        leer { api.cuentas(venueId, q = busqueda.trim().take(MAX_BUSQUEDA).ifEmpty { null }) }

    /** Una sola, tal como está AHORA en el SERVIDOR. `success(null)` = ya no está por cobrar. */
    suspend fun releer(venueId: String, orderId: String): Result<CuentaPorCobrar?> =
        leer { api.cuentas(venueId, orderId = orderId) }.map { pagina -> pagina.cuentas.firstOrNull { it.id == orderId } }

    private suspend fun leer(peticion: suspend () -> Response<CuentasEnvelope>): Result<PaginaDeCuentas> = try {
        val r = peticion()
        if (r.isSuccessful) {
            // Un 200 que no se entiende es una falla, no «no hay cuentas» (sería decir «ya se cobró» de una que se debe).
            val datos = checkNotNull(r.body()?.data) { "respuesta sin datos" }
            val cuentas = checkNotNull(datos.cuentas) { "respuesta sin cuentas" }.map { it.aCuenta() }
            Result.success(PaginaDeCuentas(cuentas, datos.total ?: cuentas.size))
        } else {
            val cuerpo = r.errorBody()?.string()
            Result.failure(
                BackendHttpException(
                    statusCode = r.code(), message = parseBackendErrorMessage(cuerpo, r.message()), errorCode = parseBackendErrorCode(cuerpo),
                ),
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private companion object {
        const val MAX_BUSQUEDA = 60
    }
}

private fun CuentaDto.aCuenta() = CuentaPorCobrar(
    id = checkNotNull(id),
    orderNumber = orderNumber.orEmpty(),
    nombre = nombre?.trim()?.ifEmpty { null },
    citaAt = citaAt?.let(Instant::parse),
    productos = productos.orEmpty(),
    totalDeProductos = totalDeProductos ?: productos.orEmpty().size,
    falta = BigDecimal.valueOf(checkNotNull(saldoCents), 2),
    abiertaEn = Instant.parse(checkNotNull(createdAt)),
)
