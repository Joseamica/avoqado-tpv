package com.jaac.avoqado_campo.pendientes

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jaac.avoqado_campo.checada.limiteEnElCelular
import com.jaac.avoqado_campo.checada.reglaDeSalida
import com.jaac.avoqado_campo.cola.CelularBorrandose
import com.jaac.avoqado_campo.cola.Disparador
import com.jaac.avoqado_campo.cola.Encolador
import com.jaac.avoqado_campo.cola.EstadoPieza
import com.jaac.avoqado_campo.cola.EvidenciaPendiente
import com.jaac.avoqado_campo.cola.Pieza
import com.jaac.avoqado_campo.cola.PiezaDao
import com.jaac.avoqado_campo.cola.SubidorDeGracia
import com.jaac.avoqado_campo.cola.TipoPieza
import com.jaac.avoqado_campo.cola.gsonCola
import com.jaac.avoqado_campo.cola.motivoDeLosHijos
import com.jaac.avoqado_campo.cola.porQueNoSeGuardo
import com.jaac.avoqado_campo.copia.RepositorioDeCopia
import com.jaac.avoqado_campo.identidad.EstadoDelCelular
import com.jaac.avoqado_campo.identidad.Identidad
import com.jaac.avoqado_campo.identidad.QuienSoy
import com.jaac.avoqado_campo.fotos.Galeria
import com.jaac.avoqado_campo.fotos.copiarDeGaleria
import com.jaac.avoqado_campo.red.Conectividad
import com.jaac.avoqado_campo.venta.ESPERA_LA_FOTO
import com.jaac.avoqado_campo.red.objetoJson
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

enum class Accion { CORREGIR_PRECIO, CORREGIR_EVIDENCIA, USAR_ENTRADA, VOLVER_A_DECIDIR, ENTENDIDO, QUITAR }
data class Boton(val accion: Accion, val texto: String)

/** [problema]: RECHAZADA o AVISO (se pinta distinto; nunca rojo por estar sin señal). */
data class FilaPendiente(val id: Long, val resumen: String, val texto: String, val problema: Boolean, val botones: List<Boton>)

data class CorreccionDeEvidencia(
    val id: Long, val photoLabel: String, val pideFoto: Boolean, val foto: String? = null, val numero: String = "", val pideNumero: Boolean = false,
)
/** [copiandoFoto]: la foto de la galería se está copiando; la pantalla queda bloqueada, ni «Guardar corrección» ni «atrás». */
data class EstadoPendientes(
    val ocupado: Boolean = false, val error: String? = null, val corrigiendo: CorreccionDeEvidencia? = null, val copiandoFoto: Boolean = false,
)

private val QUITAR = Boton(Accion.QUITAR, "Quitar de mi celular")
private val ENTENDIDO = Boton(Accion.ENTENDIDO, "Entendido")
private val VOLVER = Boton(Accion.VOLVER_A_DECIDIR, "Volver a decidir")
private const val RESPALDO = "No se pudo subir. Pídele a tu supervisor que lo revise."
internal const val NO_SE_SUBE = "No se puede subir: este celular ya no está registrado. Avísale a tu supervisor."
private const val RESPALDO_AVISO = "Ya llegó, pero no se guardó todo. Revísalo con tu supervisor."
private val CUSTODIA_A_MEDIAS = setOf("CUSTODIA_EN_PARTE", "CUSTODIA_SIN_CONFIRMAR")
private val DESCARTADOS = setOf("SU_VENTA_SE_DESCARTO", "SU_ENTRADA_SE_DESCARTO", "SU_COMIDA_SE_DESCARTO")

private fun dato(p: Pieza, campo: String): String? = objetoJson(p.rechazoDatosJson)?.get(campo)?.takeIf { it.isJsonPrimitive }?.asString
internal fun precioActual(p: Pieza): BigDecimal? = dato(p, "precioActual")?.toBigDecimalOrNull()?.setScale(2)
private const val COMIDA_TRAS_LA_SALIDA = "Ya habías marcado tu salida: tu comida no se guardó."
private const val COMIDA_YA_REVISADA = "Tu gerente ya revisó este turno: tu comida no se guardó."
private const val FIN_YA_REVISADO = "Tu gerente ya revisó este turno: la hora en que terminaste no se guardó."

private fun horaDe(texto: String?) = texto?.let { runCatching { Instant.parse(it) }.getOrNull() }

/**
 * `YA_TIENE_SALIDA` también lo contesta un turno que el gerente ya revisó: ahí la comida es de antes de la salida. Se compara la hora
 * del toque: `creadaAt` cambia si la pieza se rehízo con «Usar esa entrada».
 */
private fun yaHabiaSalido(p: Pieza): Boolean {
    val salida = horaDe(dato(p, "clockOutTime")) ?: return false
    val toque = horaDe(objetoJson(p.cuerpoJson)?.get("ocurrioAt")?.takeIf { it.isJsonPrimitive }?.asString) ?: Instant.ofEpochMilli(p.creadaAt)
    return toque >= salida
}
private fun String?.siHay() = this?.takeIf { it.isNotBlank() }

/**
 * Cómo se ve una pieza no terminal en «Mis pendientes». «Quitar» sólo y siempre para RECHAZADA (R7-3). [llavesVivas] = llaves
 * no terminales (su venta o su entrada aún no sube). [notaDelSupervisor]: la nota de un `resuelto: DESCARTADO` del padre.
 */
fun filaDe(p: Pieza, yo: Identidad, hayRed: Boolean, llavesVivas: Set<String>, notaDelSupervisor: String? = null): FilaPendiente {
    fun nombre(venueId: String?) = yo.sucursales.firstOrNull { it.venueId == venueId }?.nombre ?: "otra tienda"
    val code = p.rechazoCode
    val (texto, botones) = when (p.estado) {
        EstadoPieza.RETENIDA -> SubidorDeGracia.EN_REVISION to emptyList()
        EstadoPieza.APARTADA -> "Buscando tu ubicación…" to emptyList() // r5: la checada que espera el GPS
        EstadoPieza.AVISO -> (p.rechazoMensaje.siHay() ?: RESPALDO_AVISO) to (if (code in CUSTODIA_A_MEDIAS) listOf(VOLVER, ENTENDIDO) else listOf(ENTENDIDO))
        EstadoPieza.RECHAZADA -> {
            // D3: la entrada abierta del SERVIDOR sólo se ofrece si es del MISMO día que esta entrada; la de otro día es una
            // «salida olvidada» y usarla cerraba el turno con cientos de horas (Isaac, 267 h).
            val abiertaDesde = dato(p, "clockInTime")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
            val deOtroDia = abiertaDesde != null &&
                p.creadaAt >= limiteEnElCelular(abiertaDesde, regla = reglaDeSalida(dato(p, "venueId")))
            val entradaDeAqui =
                code == "YA_TIENE_ENTRADA" && dato(p, "venueId") == p.venueId && dato(p, "timeEntryId") != null && !deOtroDia
            val texto = when {
                code == "SALE_REJECTED" -> "Tu supervisor rechazó esta venta"
                code == "ENTRADA_SE_ENCIMA" || code == "SALIDA_SE_ENCIMA" -> "Se encima con otro turno. Tu supervisor lo revisa"
                code == "ASIGNACION_CAMBIO" -> "Te volvieron a asignar esta SIM: vuelve a decidir"
                code == "YA_TIENE_ENTRADA" && deOtroDia -> "Tu entrada de otro día sigue abierta: pídele a tu supervisor que la cierre"
                code == "YA_TIENE_ENTRADA" && !entradaDeAqui -> "Tu entrada abierta es de ${nombre(dato(p, "venueId"))}: marca la salida ahí"
                // El fin sólo se rechaza así si el gerente ya revisó el turno: la comida sí quedó, con sus 45 minutos.
                code == "YA_TIENE_SALIDA" && p.tipo == TipoPieza.COMIDA_FIN -> FIN_YA_REVISADO
                code == "YA_TIENE_SALIDA" && p.tipo == TipoPieza.COMIDA_INICIO -> if (yaHabiaSalido(p)) COMIDA_TRAS_LA_SALIDA else COMIDA_YA_REVISADA
                code in DESCARTADOS && notaDelSupervisor != null -> "Tu supervisor no la aceptó: $notaDelSupervisor"
                // Codex r2: una fila guardada por la 0.4.0 trae el texto viejo («Mis SIMs»); se lee el de hoy.
                code == SubidorDeGracia.CORRECCION_SIN_SESION -> SubidorDeGracia.TEXTO_CORRECCION_SIN_SESION
                else -> p.rechazoMensaje.siHay() ?: RESPALDO
            }
            val propia = when {
                p.tipo == TipoPieza.VENTA && code == "PRECIO_CAMBIO" ->
                    precioActual(p)?.let { listOf(Boton(Accion.CORREGIR_PRECIO, "Corregir a \$${it.toPlainString()}")) }.orEmpty()
                p.tipo == TipoPieza.EVIDENCIA && (code == "INVALID_LINKING_NUMBER" || code == "FOTO_NO_SUBIO") -> listOf(Boton(Accion.CORREGIR_EVIDENCIA, "Corregir"))
                p.tipo == TipoPieza.ENTRADA && entradaDeAqui -> listOf(Boton(Accion.USAR_ENTRADA, "Usar esa entrada"))
                p.tipo.startsWith("CUSTODIA_") && code == "ASIGNACION_CAMBIO" -> listOf(VOLVER)
                else -> emptyList()
            }
            texto to (propia + QUITAR)
        }
        else -> when { // PENDIENTE
            // Ni la ruta normal ni la gracia suben nada sin la credencial (v6 §3): nunca prometer una subida.
            yo.estado == EstadoDelCelular.DESCONOCIDO -> NO_SE_SUBE
            !hayRed -> "Espera señal"
            yo.estado == EstadoDelCelular.VINCULADO && p.venueId != yo.venueIdDeLaSesion && yo.sucursales.any { it.venueId == p.venueId } ->
                "Se sube cuando entres a ${nombre(p.venueId)}"
            p.dependeDe != null && p.dependeDe in llavesVivas -> when (p.tipo) {
                TipoPieza.SALIDA, TipoPieza.COMIDA_INICIO -> "Espera a su entrada"
                TipoPieza.COMIDA_FIN -> "Espera a su inicio de comida"
                else -> "Espera a su venta"
            }
            yo.estado == EstadoDelCelular.VINCULADO && yo.necesitaPin -> "Escribe tu PIN con señal para subirlo"
            yo.estado != EstadoDelCelular.VINCULADO -> "Se sube para que tu supervisor lo revise"
            else -> "Subiendo…"
        } to emptyList()
    }
    // La evidencia guarda el resumen de su venta: sin distinguirla, cada SIM se veía dos veces, como si se hubiera vendido dos veces.
    val titulo = if (p.tipo == TipoPieza.EVIDENCIA) "Foto y número · ${p.resumen}" else p.resumen
    return FilaPendiente(p.id, titulo, texto, p.estado == EstadoPieza.RECHAZADA || p.estado == EstadoPieza.AVISO, botones)
}

/**
 * Lo que se ve en «Ventas pendientes por subir» y cuenta el Inicio: una línea por venta (Isaac, 20-nov). La foto y el número
 * que esperan a su venta viajan con ella; si la venta ya subió, o la foto necesita algo de la persona, la foto sí sale. No cambia
 * la cola: lo que «queda por subir» para borrar o desvincular se sigue contando con todas las piezas.
 */
fun visiblesEnPendientes(lista: List<Pieza>): List<Pieza> {
    val ventasVivas = lista.filter { it.tipo == TipoPieza.VENTA }.map { it.llave }.toSet()
    return lista.filterNot { it.tipo == TipoPieza.EVIDENCIA && it.estado == EstadoPieza.PENDIENTE && it.dependeDe in ventasVivas }
}

@HiltViewModel
class PendientesViewModel @Inject constructor(
    private val dao: PiezaDao,
    private val encolador: Encolador,
    private val quienSoy: QuienSoy,
    private val copia: RepositorioDeCopia,
    conectividad: Conectividad,
    @ApplicationContext private val context: Context,
    private val galeria: Galeria = Galeria(context),
) : ViewModel() {
    val filas: StateFlow<List<FilaPendiente>> = combine(dao.pendientesDeVer(), quienSoy.identidad, conectividad.cambios) { lista, yo, red ->
        val vivas = lista.map { it.llave }.toSet()
        visiblesEnPendientes(lista).map { p ->
            val nota = if (p.rechazoCode in DESCARTADOS && p.dependeDe != null) {
                dao.porLlave(p.dependeDe)?.takeIf { it.estado == EstadoPieza.DESCARTADA && it.rechazoCode == null }?.rechazoMensaje.siHay()
            } else null
            filaDe(p, yo, red, vivas, nota)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _estado = MutableStateFlow(EstadoPendientes())
    val estado: StateFlow<EstadoPendientes> = _estado

    /** Con confirmación en la pantalla. Sólo una RECHAZADA (R7-3); sus hijos vivos quedan rechazados (R2-2). */
    fun quitar(id: Long) = descartar(id, EstadoPieza.RECHAZADA)

    /** El AVISO ya lo vio: pasa a DESCARTADA. */
    fun entendido(id: Long) = descartar(id, EstadoPieza.AVISO)

    private fun descartar(id: Long, debeEstar: String) = correr {
        val p = dao.porId(id)?.takeIf { it.estado == debeEstar } ?: return@correr
        dao.descartarConHijos(id, motivoDeLosHijos(p.tipo))
    }

    fun corregirPrecio(id: Long) = correr { generacion ->
        val precio = dao.porId(id)?.let(::precioActual) ?: return@correr
        encolador.corregirVenta(generacion, id, precio)
        despertar()
    }

    fun usarEntrada(id: Long) = correr { generacion ->
        val p = dao.porId(id) ?: return@correr
        encolador.usarEntrada(generacion, id, dato(p, "timeEntryId") ?: return@correr, dato(p, "venueId") ?: return@correr)
        despertar()
    }

    /** Refresca la copia (sin hacer esperar); la pantalla abre «Mis SIMs». */
    fun volverADecidir() {
        val v = quienSoy.sesion?.venueId ?: return
        viewModelScope.launch { runCatching { copia.actualizar(v) }.onFailure { if (it is CancellationException) throw it } }
    }

    fun empezarCorreccion(id: Long) = correr {
        val p = dao.porId(id)?.takeIf { it.estado == EstadoPieza.RECHAZADA } ?: return@correr
        val e = gsonCola.fromJson(p.evidenciaJson, EvidenciaPendiente::class.java)
        _estado.update {
            it.copy(corrigiendo = CorreccionDeEvidencia(
                    id, e.photoLabel, p.rechazoCode == "FOTO_NO_SUBIO", numero = e.linkingNumber ?: e.portedNumber.orEmpty(),
                    pideNumero = p.rechazoCode == "INVALID_LINKING_NUMBER",
                ),)
        }
    }

    /** H5: la reemplazada se borra; sin corrección abierta, o con una enviándose (su foto ya es del `Encolador`), la nueva sobra. */
    fun alTomarFoto(archivo: String) {
        val e = _estado.value
        val c = e.corrigiendo
        if (c == null || e.ocupado) { File(archivo).delete(); return }
        c.foto?.takeIf { it != archivo }?.let { File(it).delete() }
        _estado.update { it.copy(corrigiendo = c.copy(foto = archivo)) }
    }
    /** La foto de la galería se copia aquí, con la pantalla bloqueada (~1 s). Bien: reemplaza. Mal: queda la anterior y lo dice. */
    fun alElegirDeGaleria(uri: Uri) {
        val e = _estado.value
        if (e.corrigiendo == null || e.ocupado || e.copiandoFoto) return
        _estado.update { it.copy(copiandoFoto = true, error = null) }
        viewModelScope.launch {
            val error = copiarDeGaleria(galeria, uri, ::alTomarFoto)
            _estado.update { it.copy(copiandoFoto = false, error = error) }
        }
    }
    fun alEscribirNumero(n: String) = _estado.update { it.copy(corrigiendo = it.corrigiendo?.copy(numero = n.filter(Char::isDigit).take(10))) }
    fun cancelarCorreccion() {
        if (_estado.value.copiandoFoto) return
        _estado.value.corrigiendo?.foto?.let { runCatching { File(it).delete() } }
        _estado.update { it.copy(corrigiendo = null, error = null) }
    }

    /** H5: salir con Atrás deja la foto de la corrección sin enviar; enviándose (`ocupado`), es del `Encolador` y no se toca. */
    override fun onCleared() {
        val e = _estado.value
        if (!e.ocupado) e.corrigiendo?.foto?.let { File(it).delete() }
    }

    fun enviarCorreccion() {
        val c = _estado.value.corrigiendo ?: return
        val falta = when {
            _estado.value.copiandoFoto -> ESPERA_LA_FOTO
            c.pideFoto && c.foto == null -> "Toma la foto otra vez."
            (c.pideNumero || c.numero.isNotEmpty()) && c.numero.length !in 9..10 -> "El número lleva 9 o 10 dígitos."
            else -> null
        }
        if (falta != null) return _estado.update { it.copy(error = falta) }
        correr { generacion ->
            encolador.corregirEvidencia(generacion, c.id, c.numero.ifEmpty { null }, c.foto)
            _estado.update { it.copy(corrigiendo = null) }
            despertar()
        }
    }

    private fun despertar() = runCatching { Disparador.ahora(context) }.onFailure { Log.w("Pendientes", "despertar al Subidor", it) }

    /** [bloque] recibe la `generacion` leída al tocar: el `Encolador` no escribe si el celular cambió de persona desde entonces. */
    private fun correr(bloque: suspend (generacion: String) -> Unit) {
        if (_estado.value.ocupado) return
        val yo = quienSoy.instantanea() // r3: la marca y la generación, juntas
        if (yo.limpiando) return _estado.update { it.copy(error = "Espera un momento") }
        val generacion = yo.generacion
        _estado.update { it.copy(ocupado = true, error = null) }
        viewModelScope.launch {
            val error = try {
                // Salir de la pantalla a media escritura no la corta (como Venta, Checada y Mis SIMs): se guarda o se deshace entera.
                withContext(NonCancellable) { bloque(generacion) }; null
            } catch (e: CancellationException) {
                throw e
            } catch (e: CelularBorrandose) {
                "Espera un momento"
            } catch (e: IllegalArgumentException) {
                "Esto ya cambió. Revisa la lista."
            } catch (e: IllegalStateException) {
                "Esto ya cambió. Revisa la lista."
            } catch (e: Exception) { // la base o la foto sin espacio: se dice, no se cierra la app
                "No se guardó. ${porQueNoSeGuardo(e)}".trim()
            }
            _estado.update { it.copy(ocupado = false, error = error) }
        }
    }
}
