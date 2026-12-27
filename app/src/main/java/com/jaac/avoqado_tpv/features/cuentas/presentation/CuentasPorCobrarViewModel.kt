package com.jaac.avoqado_tpv.features.cuentas.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.local.dao.PendingPaymentDao
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.util.ConnectionStateManager
import com.jaac.avoqado_tpv.core.util.VenueTimeZone
import com.jaac.avoqado_tpv.core.util.cosaQueSeReserva
import com.jaac.avoqado_tpv.features.cuentas.data.CuentaPorCobrar
import com.jaac.avoqado_tpv.features.cuentas.data.CuentasPorCobrarRepository
import com.jaac.avoqado_tpv.features.onlineorders.presentation.cuandoSale
import com.jaac.avoqado_tpv.features.payment.data.DineroSinConfirmar
import com.jaac.avoqado_tpv.features.payment.data.dineroSinConfirmar
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder
import com.jaac.avoqado_tpv.features.permissions.presentation.PermisoDeCobrar
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject

data class AvisoDeCuenta(val titulo: String, val cuerpo: String)

object TextosDeCuentas {
    const val TITULO = "Cuentas por cobrar"
    const val BUSCAR = "Nombre, teléfono o folio"
    const val LEYENDO = "Leyendo cuentas…"
    const val VACIO = "No hay cuentas por cobrar"
    /** Una reserva de mesa no abre cuenta aquí: la suya se cobra en «Mesas». */
    fun vacioAyuda(cosa: String) =
        if (cosa == "reserva") "Aquí salen las cuentas sin mesa que se dejan con «Pagar después»."
        else "Al marcar que un cliente llegó a su cita, su cuenta aparece aquí si debe algo."
    fun sinResultados(texto: String) = "No encontramos «$texto»"
    const val SIN_RESULTADOS_AYUDA = "Revisa que esté bien escrito. Si ya se pagó, está en «Pagos»."
    fun hayMas(vistas: Int, total: Int) = "Se ven $vistas de $total. Busca por nombre o folio para encontrar las demás."
    fun sinNombre(folio: String) = "Cuenta $folio"
    const val ABRIENDO = "Abriendo…"

    const val SIN_CONEXION_TITULO = "Sin conexión:"
    const val SIN_CONEXION = "estas cuentas se cobran cuando vuelva la conexión."
    const val NO_SE_PUDO_CARGAR = "No se pudo cargar."
    const val SIN_PERMISO = "Tu puesto no puede ver las cuentas. Pídeselo a un gerente."

    val YA_NO_ESTA = AvisoDeCuenta("Esta cuenta ya no está por cobrar", "Ya se cobró o se cerró en otro aparato.")
    val SIN_RED_PARA_COBRAR = AvisoDeCuenta("No se pudo revisar la cuenta", "Sin conexión: se cobra cuando vuelva la conexión.")
    val NO_SE_PUDO_REVISAR = AvisoDeCuenta("No se pudo revisar la cuenta", "Inténtalo de nuevo.")
    val SUSPENDIDA = AvisoDeCuenta("No se puede cobrar", PermisoDeCobrar.MOTIVO_SUSPENDIDA)
    val EN_CURSO = AvisoDeCuenta("Hay un cobro en curso en esta terminal", "Espera a que termine.")
    val SUBIENDOSE = AvisoDeCuenta("Hay un cobro de esta cuenta subiéndose", "Espera a que suba.")
    val SIN_REGISTRAR = AvisoDeCuenta(
        "Esta cuenta tiene un cobro sin registrar en esta terminal",
        "Pídele a un gerente que lo revise en «Caja» › «Cerrar caja» antes de volver a cobrarla.",
    )
    val TARJETA_SIN_REGISTRAR = AvisoDeCuenta(
        "La tarjeta de esta cuenta ya se aprobó", "La terminal lo está registrando. No la cobres otra vez.",
    )
}

data class CuentasUi(
    /** null = todavía no llega ninguna lista. */
    val cuentas: List<CuentaPorCobrar>? = null,
    val total: Int = 0,
    val busqueda: String = "",
    /** Por qué falló la última lectura; la lista anterior se sigue viendo. */
    val falla: String? = null,
    /** La cuenta cuyo cobro se está abriendo: mientras, ningún otro «Cobrar». */
    val abriendo: String? = null,
    val aviso: AvisoDeCuenta? = null,
)

/**
 * hz:0e9fdf20:D11: la terminal cobra las cuentas abiertas sin mesa: la de una cita que ya llegó y las de «Pagar después». La lista la decide el
 * SERVIDOR; aquí se busca y se relee la cuenta antes de abrir el cobro de siempre. Sin red no se empieza ningún cobro: no se sabe si otro
 * aparato ya la cobró.
 */
@HiltViewModel
class CuentasPorCobrarViewModel @Inject constructor(
    private val cuentas: CuentasPorCobrarRepository,
    private val storage: SecureStorage,
    private val cola: PendingPaymentDao,
    private val cobroEnCurso: PaymentStateHolder,
    private val libreta: PaymentAttemptLedger,
    private val conexion: ConnectionStateManager,
) : ViewModel() {

    private val _ui = MutableStateFlow(CuentasUi())
    val ui: StateFlow<CuentasUi> = _ui.asStateFlow()
    val zona: ZoneId get() = VenueTimeZone.get(storage)
    val cosa: String get() = cosaQueSeReserva(storage.getVenueType())
    private var lectura: Job? = null

    /**
     * Mientras se ve: la lee al entrar, luego cada 30 s (una cita que acaba de llegar aparece sola) y cada 5 s sin conexión, para que
     * «Cobrar» regrese con ella sin salir de la pantalla. Si la conexión se va o vuelve, la lee en ese momento: en la PAX la barra
     * «Sin internet» ya se veía y «Cobrar» seguía encendido hasta 30 s. Lo que se dice lo sigue decidiendo la lectura.
     */
    suspend fun mantenerAlDia() {
        while (true) {
            val conectada = conexion.connectionState.value.isFullyConnected
            cargar()
            lectura?.join()
            withTimeoutOrNull(if (_ui.value.falla == TextosDeCuentas.SIN_CONEXION) SIN_CONEXION_MS else SE_LEE_CADA_MS) {
                conexion.connectionState.first { it.isFullyConnected != conectada }
            }
        }
    }

    /** Una lectura a la vez: la nueva cancela a la anterior, que ya no puede pisar la lista. */
    fun cargar(espera: Long = 0) {
        lectura?.cancel()
        lectura = viewModelScope.launch {
            delay(espera)
            val venueId = storage.getVenueId()?.takeIf { it.isNotBlank() } ?: return@launch _ui.update { it.copy(falla = TextosDeCuentas.NO_SE_PUDO_CARGAR) }
            cuentas.listar(venueId, _ui.value.busqueda)
                .onSuccess { p -> _ui.update { it.copy(cuentas = p.cuentas, total = p.total, falla = null) } }
                .onFailure { e -> _ui.update { it.copy(falla = porQueFallo(e)) } }
        }
    }

    fun buscar(texto: String) {
        _ui.update { it.copy(busqueda = texto) }
        cargar(espera = ESPERA_AL_TECLEAR_MS)
    }

    /**
     * «Cobrar»: 1) esta terminal no tiene dinero de la cuenta sin confirmar; 2) se relee en el SERVIDOR y [abrir] recibe lo que falta AHORA.
     * El botón sigue ocupado hasta que [abrir] termina (el lector listo).
     */
    suspend fun cobrar(cuenta: CuentaPorCobrar, abrir: suspend (CuentaPorCobrar) -> Unit) {
        val venueId = storage.getVenueId()?.takeIf { it.isNotBlank() } ?: return
        if (_ui.value.abriendo != null) return
        _ui.update { it.copy(abriendo = cuenta.id) }
        try {
            if (storage.sucursalSuspendida()) return avisar(TextosDeCuentas.SUSPENDIDA)
            when (dineroSinConfirmar(cobroEnCurso, cola, libreta, venueId, cuenta.id)) {
                null -> Unit
                DineroSinConfirmar.EN_CURSO -> return avisar(TextosDeCuentas.EN_CURSO)
                DineroSinConfirmar.SIN_REGISTRAR -> return avisar(TextosDeCuentas.SIN_REGISTRAR)
                DineroSinConfirmar.SUBIENDOSE -> return avisar(TextosDeCuentas.SUBIENDOSE)
                DineroSinConfirmar.TARJETA_SIN_REGISTRAR -> return avisar(TextosDeCuentas.TARJETA_SIN_REGISTRAR)
                DineroSinConfirmar.NO_SE_PUDO_LEER -> return avisar(TextosDeCuentas.NO_SE_PUDO_REVISAR)
            }
            val ahora = cuentas.releer(venueId, cuenta.id)
                .getOrElse { e -> return avisar(if (e is IOException) TextosDeCuentas.SIN_RED_PARA_COBRAR else TextosDeCuentas.NO_SE_PUDO_REVISAR) }
            if (ahora == null || ahora.falta.signum() <= 0) {
                avisar(TextosDeCuentas.YA_NO_ESTA)
                return cargar()
            }
            abrir(ahora)
        } finally {
            _ui.update { it.copy(abriendo = null) }
        }
    }

    fun cerrarAviso() = _ui.update { it.copy(aviso = null) }

    private fun avisar(aviso: AvisoDeCuenta) = _ui.update { it.copy(aviso = aviso) }

    private fun porQueFallo(e: Throwable): String = when {
        e is IOException -> TextosDeCuentas.SIN_CONEXION
        e is BackendHttpException && e.statusCode == 403 -> TextosDeCuentas.SIN_PERMISO
        else -> TextosDeCuentas.NO_SE_PUDO_CARGAR
    }

    private companion object {
        const val ESPERA_AL_TECLEAR_MS = 400L
        const val SE_LEE_CADA_MS = 30_000L
        const val SIN_CONEXION_MS = 5_000L
    }
}

/** «Cita (o «Reserva», según [cosa]) a las 16:30 · Corte y 1 más» o «Abierta el 24 dic a las 12:10 · Café, Pan», en la hora del negocio. */
internal fun detalleDeCuenta(c: CuentaPorCobrar, ahora: Instant, zona: ZoneId, cosa: String = "cita"): String {
    val cuando = c.citaAt?.let { "${cosa.replaceFirstChar(Char::uppercase)} ${cuandoSale(it, ahora, zona)}" } ?: "Abierta ${cuandoSale(c.abiertaEn, ahora, zona)}"
    if (c.productos.isEmpty()) return cuando
    val faltan = c.totalDeProductos - c.productos.size
    return "$cuando · ${c.productos.joinToString(", ")}" + if (faltan > 0) " y $faltan más" else ""
}
