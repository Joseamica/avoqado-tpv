package com.jaac.avoqado_campo.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.jaac.avoqado_campo.ayuda.AyudaScreen
import com.jaac.avoqado_campo.checada.ChecadaScreen
import com.jaac.avoqado_campo.checada.ComidaViewModel
import com.jaac.avoqado_campo.checada.puedeVender
import com.jaac.avoqado_campo.checada.tieneTurno
import com.jaac.avoqado_campo.cola.EstadoPieza
import com.jaac.avoqado_campo.cola.PiezaDao
import com.jaac.avoqado_campo.copia.RepositorioDeCopia
import com.jaac.avoqado_campo.custodia.MisSimsScreen
import com.jaac.avoqado_campo.entrada.ActivarScreen
import com.jaac.avoqado_campo.entrada.PinScreen
import com.jaac.avoqado_campo.gps.EstadoDelGps
import com.jaac.avoqado_campo.identidad.BorradoDelCelular
import com.jaac.avoqado_campo.identidad.EstadoDelCelular
import com.jaac.avoqado_campo.identidad.Identidad
import com.jaac.avoqado_campo.identidad.QuienSoy
import com.jaac.avoqado_campo.pendientes.PendientesScreen
import com.jaac.avoqado_campo.pendientes.visiblesEnPendientes
import com.jaac.avoqado_campo.red.Conectividad
import com.jaac.avoqado_campo.venta.VentaScreen
import com.jaac.avoqado_campo.version.Actualizador
import com.jaac.avoqado_campo.version.RevisorDeVersion

/** La primera pantalla, según «Quién soy» y la cola. */
sealed interface Destino {
    val raiz: String
    object Activar : Destino { override val raiz = "activar" }
    object Pin : Destino { override val raiz = "pin" }
    data class Gracia(val puedeActivarDeNuevo: Boolean) : Destino { override val raiz get() = "gracia" }
    object Desconocido : Destino { override val raiz = "desconocido" }
    data class Inicio(val necesitaPin: Boolean) : Destino { override val raiz get() = "inicio" }
}

/** [colaVacia]: nada PENDIENTE, RETENIDA, RECHAZADA ni AVISO (B6). `bloqueada` decide el PIN; `necesitaPin` sólo pone la banda (R3-2). */
fun destinoDe(identidad: Identidad, colaVacia: Boolean): Destino = when (identidad.estado) {
    EstadoDelCelular.SIN_ACTIVAR -> Destino.Activar
    EstadoDelCelular.DESVINCULADO, EstadoDelCelular.DADO_DE_BAJA -> Destino.Gracia(colaVacia)
    EstadoDelCelular.DESCONOCIDO -> Destino.Desconocido
    EstadoDelCelular.VINCULADO ->
        if (identidad.bloqueada || identidad.venueIdDeLaSesion == null) Destino.Pin else Destino.Inicio(identidad.necesitaPin)
}

/**
 * Todas las pantallas. El NavHost vive dentro de `key(raíz, estado, generación)`: al cambiar de persona, de estado o al borrar
 * el celular se vuelve a la raíz y ninguna pantalla vieja sigue abierta para encolar a nombre de otro. La banda de señal se
 * calcula aquí UNA vez y cada pantalla la pinta bajo su encabezado ([LocalBanda]). [copia] sólo se lee (el Inicio cuenta las
 * SIMs en custodia).
 */
@Composable
fun Navegacion(
    quienSoy: QuienSoy, dao: PiezaDao, conectividad: Conectividad, borrado: BorradoDelCelular, estadoDelGps: EstadoDelGps,
    revisor: RevisorDeVersion, actualizador: Actualizador, copia: RepositorioDeCopia,
) {
    val identidadS = quienSoy.identidad.collectAsStateWithLifecycle()
    val piezasS = remember { dao.pendientesDeVer() }.collectAsStateWithLifecycle(emptyList())
    val conRedS = remember { conectividad.cambios }.collectAsStateWithLifecycle(conectividad.hayRed())
    val turnoS = remember { dao.turno() }.collectAsStateWithLifecycle(null)
    val gpsS = estadoDelGps.estado.collectAsStateWithLifecycle()
    val versionS = revisor.nueva.collectAsStateWithLifecycle()
    val obligatoriaS = revisor.obligatoria.collectAsStateWithLifecycle()
    val pasoS = actualizador.paso.collectAsStateWithLifecycle()
    val copiaS = copia.copia.collectAsStateWithLifecycle()
    val conSimsS = remember { dao.conSims() }.collectAsStateWithLifecycle(emptyList())
    val identidad by identidadS
    val piezas by piezasS
    val destino = destinoDe(identidad, piezas.isEmpty())
    val generacion = remember(identidad) { quienSoy.generacion }
    fun porSubir() = piezasS.value.count { it.estado != EstadoPieza.AVISO }

    val banda = textoDeBanda(!conRedS.value, identidad.estado, identidad.necesitaPin, cuantasPuedenSubir(piezas, identidad))
    CompositionLocalProvider(LocalBanda provides banda) {
        key(destino.raiz, identidad.estado, generacion) {
            val nav = rememberNavController()
            val regresar: () -> Unit = { nav.popBackStack() }
            NavHost(nav, startDestination = destino.raiz, modifier = Modifier.fillMaxSize()) {
                composable("activar") { ActivarScreen(hiltViewModel()) {} }
                composable("pin") {
                    PinScreen(hiltViewModel(), sinSenal = !conRedS.value) { if (nav.previousBackStackEntry != null) nav.popBackStack() }
                }
                composable("gracia") {
                    PantallaDeGracia(
                        pendientes = visiblesEnPendientes(piezasS.value).size,
                        puedeActivarDeNuevo = piezasS.value.isEmpty(),
                        onPendientes = { nav.navigate("pendientes") },
                        onActivarDeNuevo = { borrado.activarDeNuevo() },
                    )
                }
                composable("desconocido") {
                    PantallaDesconocido(
                        porSubir = porSubir(),
                        onPendientes = { nav.navigate("pendientes") },
                        onBorrar = { vistas -> borrado.activarDeNuevo(confirmadas = vistas) },
                    )
                }
                composable("inicio") {
                    val comida: ComidaViewModel = hiltViewModel()
                    val comidaS by comida.estado.collectAsStateWithLifecycle()
                    val yo = identidadS.value
                    val t = turnoS.value
                    val c = copiaS.value
                    val ahora = System.currentTimeMillis()
                    // Codex r3 #1: la entrada sin red que el SERVIDOR rechazó (sigue en la cola) no deja vender. H-1: el Inicio
                    // lo dice con su motivo y no la cuenta como «Turno abierto».
                    val suEntrada = t?.llaveEntrada?.takeIf { t.timeEntryId == null }
                        ?.let { l -> piezasS.value.firstOrNull { it.llave == l } }
                    val rechazada = suEntrada?.takeIf {
                        it.estado == EstadoPieza.RECHAZADA && t?.staffId == yo.staffId && t?.venueId == yo.venueIdDeLaSesion
                    }
                    val esperan = piezasS.value.filter { it.estado == EstadoPieza.PENDIENTE && it.venueId != yo.venueIdDeLaSesion }
                        .mapNotNull { p -> yo.sucursales.firstOrNull { it.venueId == p.venueId }?.nombre }.distinct()
                    InicioScreen(
                        DatosDeInicio(
                            nombre = yo.nombre, pendientes = visiblesEnPendientes(piezasS.value).size, necesitaPin = yo.necesitaPin, esperanSucursal = esperan,
                            // D3: un turno de un día ya terminado ya no es «turno abierto» (el Inicio ofrece «Checar entrada»).
                            // Codex r5 #1: el turno de otra sucursal no es «Turno abierto» aquí (Checar ofrece la entrada de ésta).
                            turnoAbierto = tieneTurno(t, yo.staffId, ahora) && t?.venueId == yo.venueIdDeLaSesion && rechazada == null,
                            gps = gpsS.value,
                            version = versionS.value, obligatoria = obligatoriaS.value, paso = pasoS.value,
                            sucursal = yo.sucursales.firstOrNull { it.venueId == yo.venueIdDeLaSesion }?.nombre,
                            entradaAt = horaDeEntrada(t, yo.staffId),
                            enCustodia = cuantasEnCustodia(c, yo.venueIdDeLaSesion, conSimsS.value), articulo = c?.config?.etiquetaArticulo ?: "SIM",
                            porRevisar = cuantasPorRevisar(c, yo.venueIdDeLaSesion),
                            puedeVender = puedeVender(t, yo.staffId, yo.venueIdDeLaSesion, ahora, suEntrada?.estado),
                            entradaRechazada = rechazada?.let { motivoDeEntradaRechazada(it.rechazoCode, it.rechazoMensaje) },
                            comida = comidaS,
                        ),
                        AccionesDeInicio(
                            vender = { nav.navigate("venta") }, sims = { nav.navigate("sims") }, checar = { nav.navigate("checada") },
                            pendientes = { nav.navigate("pendientes") }, ayuda = { nav.navigate("ayuda") }, entrar = { nav.navigate("pin") },
                            actualizar = actualizador::empezar, ventas = { nav.navigate("ventas") },
                            iniciarComida = comida::iniciar, terminarComida = comida::terminar,
                        ),
                    )
                }
                composable("venta") {
                    VentaScreen(
                        hiltViewModel(), obligatoria = obligatoriaS.value, onRegresar = regresar,
                        onPendientes = { nav.navigate("pendientes") { popUpTo("inicio") } },
                    )
                }
                composable("sims") { MisSimsScreen(hiltViewModel(), obligatoria = obligatoriaS.value, onRegresar = regresar) }
                composable("ventas") { MisSimsScreen(hiltViewModel(), obligatoria = obligatoriaS.value, onRegresar = regresar, ventas = true) }
                composable("checada") { ChecadaScreen(hiltViewModel(), obligatoria = obligatoriaS.value, onRegresar = regresar) }
                composable("pendientes") {
                    PendientesScreen(hiltViewModel(), onRegresar = regresar, onMisSims = {
                        if (identidadS.value.estado == EstadoDelCelular.VINCULADO) nav.navigate("sims")
                    })
                }
                composable("ayuda") { AyudaScreen(hiltViewModel(), onRegresar = regresar) }
            }
        }
    }
}

/**
 * El motivo de la banda «Tu entrada no se aceptó: …». Con YA_TIENE_ENTRADA el texto del SERVIDOR («Primero marca la salida»)
 * pide algo que Pendientes no ofrece: ahí se resuelve con «Usar esa entrada» o «Quitar» (full-testing r2, W-1).
 */
internal fun motivoDeEntradaRechazada(code: String?, mensaje: String?): String = when {
    code == "YA_TIENE_ENTRADA" -> "ya tienes otra entrada abierta; resuélvelo en «Ventas pendientes por subir»"
    !mensaje.isNullOrBlank() -> mensaje
    else -> "revísala en «Ventas pendientes por subir»"
}
