package com.jaac.avoqado_campo.checada

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_campo.cola.CelularBorrandose
import com.jaac.avoqado_campo.cola.ChecadaNueva
import com.jaac.avoqado_campo.cola.Disparador
import com.jaac.avoqado_campo.cola.Encolador
import com.jaac.avoqado_campo.cola.PiezaDao
import com.jaac.avoqado_campo.cola.TipoPieza
import com.jaac.avoqado_campo.cola.porQueNoSeGuardo
import com.jaac.avoqado_campo.copia.RepositorioDeCopia
import com.jaac.avoqado_campo.identidad.QuienSoy
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/** La comida del turno en el Inicio. [comida] null = no se enseña nada (el ajuste apagado, o sin turno abierto aquí). */
data class EstadoComida(
    val comida: Comida? = null, val ahoraMs: Long = 0, val ocupado: Boolean = false, val aviso: String? = null, val error: String? = null,
)

@HiltViewModel
class ComidaViewModel @Inject constructor(
    private val encolador: Encolador,
    private val ubicacion: Ubicacion,
    private val copia: RepositorioDeCopia,
    dao: PiezaDao,
    private val quienSoy: QuienSoy,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val toque = MutableStateFlow(EstadoComida())

    /** La comida y la hora con que se decidió. Sólo mientras corre se vuelve a mirar cada segundo, y sólo con la pantalla a la vista. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val comida: Flow<Pair<Comida?, Long>> = combine(dao.turno(), quienSoy.identidad, copia.copia) { t, yo, c ->
        val aqui = yo.venueIdDeLaSesion
        t?.takeIf { it.venueId == aqui && it.staffId == yo.staffId } to (c?.venueId == aqui && c?.config?.registrarComida == true)
    }.transformLatest { (t, prendido) ->
        while (true) {
            val ahora = encolador.ahoraMs()
            val c = t?.takeIf { turnoVigente(it, ahora) }?.let { comidaDe(it, ahora) }
            // Apagar el ajuste a media comida no quita «Terminar comida»: sólo deja de ofrecer otra.
            emit(c.takeIf { it != Comida.Pendiente || prendido } to ahora)
            // Con el reloj atrasado (se acaba de anclar al del servidor) también se espera: la hora alcanzará al inicio.
            if (c !is Comida.EnCurso && !(c is Comida.Registrada && ahora < c.inicioAt)) break
            delay(1_000)
        }
    }

    val estado: StateFlow<EstadoComida> = combine(comida, toque) { (c, ahora), e -> e.copy(comida = c, ahoraMs = ahora) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), EstadoComida())

    init {
        // El ajuste viaja en la copia, que sólo baja al entrar, al vender y en «Mis SIMs»: sin esto, recién prendido no saldría el botón.
        viewModelScope.launch {
            val v = quienSoy.sesion?.venueId ?: return@launch
            val bajada = copia.copia.value?.bajadaAt ?: return@launch // sin copia la baja quien entra
            if (System.currentTimeMillis() - bajada !in 0..UNA_HORA) despues { copia.actualizar(v) }
        }
    }

    fun iniciar() = registrar(TipoPieza.COMIDA_INICIO)

    fun terminar() = registrar(TipoPieza.COMIDA_FIN)

    /** Doble toque → una pieza: `ocupado` se pone antes de lanzar nada. Salir de la pantalla mientras busca el GPS no la tira. */
    private fun registrar(tipo: String) {
        val yo = quienSoy.instantanea()
        val venueId = yo.sesion?.venueId
        if (toque.value.ocupado || venueId == null) return
        toque.value = EstadoComida(ocupado = true)
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) { toque.value = registrarYa(tipo, venueId, yo.generacion) }
        }
    }

    private suspend fun registrarYa(tipo: String, venueId: String, generacion: String): EstadoComida {
        // Primero se guarda (y desde aquí no se vende, o se vuelve a vender); la ubicación se le pone después, si llega.
        val id = try { encolador.apartarComida(generacion, tipo, venueId) } catch (c: CancellationException) { throw c } catch (x: Exception) {
            return EstadoComida(error = porque(x, tipo))
        }
        val l = try { ubicacion.leer() } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
        val fallo = completarAunqueHayaUnBorrado(
            encolador, quienSoy, generacion, id, ChecadaNueva(venueId, l?.lat, l?.lon, l?.precision?.toDouble(), l?.falsa, null, ""),
        )
        if (fallo != null) {
            // Como las checadas: con un borrado en curso se queda APARTADA (la termina el arranque); lo demás, en «Mis pendientes».
            val error = porque(fallo, tipo)
            val enPendientes = fallo is CelularBorrandose || despues { encolador.rechazarApartada(id, error) } != null
            return EstadoComida(error = if (enPendientes) error else YA_QUEDO)
        }
        despues { Disparador.ahora(context) }
        return EstadoComida(aviso = if (l == null) "Se guardó sin ubicación" else null)
    }

    private fun porque(x: Exception, tipo: String) = when (x) {
        is CelularBorrandose -> "Espera un momento."
        is IllegalStateException -> if (tipo == TipoPieza.COMIDA_INICIO) "Ya no puedes iniciar la comida en este turno." else "Tu comida ya había terminado."
        is IllegalArgumentException -> "Tu entrada es de otra sucursal."
        else -> "No se guardó tu comida. ${porQueNoSeGuardo(x)}".trim()
    }

    private suspend fun <T> despues(f: suspend () -> T): T? =
        try { f() } catch (c: CancellationException) { throw c } catch (x: Exception) { Log.w("Comida", "falló lo de después", x); null }

    private companion object { const val UNA_HORA = 3_600_000L }
}
