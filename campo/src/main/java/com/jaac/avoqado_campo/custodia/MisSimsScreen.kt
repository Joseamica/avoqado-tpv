package com.jaac.avoqado_campo.custodia

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jaac.avoqado_campo.copia.SimEnCopia
import com.jaac.avoqado_campo.fotos.BloqueoGuardandoFoto
import com.jaac.avoqado_campo.fotos.BotonDeGaleria
import com.jaac.avoqado_campo.fotos.Camara
import com.jaac.avoqado_campo.ui.BotonPrincipal
import com.jaac.avoqado_campo.ui.BotonSecundario
import com.jaac.avoqado_campo.ui.PantallaCampo
import com.jaac.avoqado_campo.ui.Pastilla
import com.jaac.avoqado_campo.ui.Recuadro
import com.jaac.avoqado_campo.ui.Tarjeta
import com.jaac.avoqado_campo.ui.Tenue
import com.jaac.avoqado_campo.ui.TituloDeSeccion
import com.jaac.avoqado_campo.ui.Tono
import com.jaac.avoqado_campo.ui.enGrupos
import com.jaac.avoqado_campo.ui.horaCorta
import com.jaac.avoqado_campo.ui.tema.ColoresCampo
import com.jaac.avoqado_campo.ui.tema.TemaCampo
import com.jaac.avoqado_campo.version.ACTUALIZA_PARA_SEGUIR
import java.time.YearMonth
import java.time.ZoneId

/**
 * «Mis SIMs»: aceptar o rechazar lo que te asignaron y lo que tienes. Con [ventas], la misma lista enseña «Mis ventas» (Isaac,
 * 20-nov): por revisar (con «Corregir»), exitosas y rechazadas.
 */
@Composable
fun MisSimsScreen(vm: MisSimsViewModel, obligatoria: Boolean, onRegresar: () -> Unit, ventas: Boolean = false) {
    val estado by vm.estado.collectAsStateWithLifecycle()
    var camara by rememberSaveable { mutableStateOf(false) }
    // Los meses que la persona abrió o cerró: aquí, para que no se olviden al volver de «Corregir evidencia».
    var alternados by rememberSaveable { mutableStateOf(emptySet<String>()) }
    val c = estado.corrigiendo
    when {
        c != null && camara -> Camara(
            titulo = if (c.photoLabel == "Portabilidad") "la foto de portabilidad" else "la foto de vinculación",
            onFoto = { camara = false; vm.alTomarFotoDeCorreccion(it.absolutePath) }, onCerrar = { camara = false },
        )
        c != null -> Box {
            PantallaDeCorreccion(
                estado, c, { camara = true }, vm::alEscribirNumeroDeCorreccion, vm::enviarCorreccion, vm::cancelarCorreccion,
                onGaleria = vm::alElegirDeGaleriaDeCorreccion,
            )
            BloqueoGuardandoFoto(estado.copiandoFoto)
        }
        else -> MisSimsContenido(
            estado,
            AccionesDeMisSims(vm::aceptar, vm::rechazar, vm::aceptarTodas, vm::empezarCorreccion, vm::actualizar, onRegresar),
            obligatoria, ventas, alternados, alternar = { k -> alternados = if (k in alternados) alternados - k else alternados + k },
        )
    }
}

class AccionesDeMisSims(
    val aceptar: (String) -> Unit, val rechazar: (String) -> Unit, val aceptarTodas: () -> Unit,
    val corregir: (String, String) -> Unit, val actualizar: () -> Unit, val regresar: () -> Unit,
)

@Composable
fun MisSimsContenido(
    e: EstadoMisSims, a: AccionesDeMisSims, obligatoria: Boolean = false, ventas: Boolean = false,
    alternados: Set<String> = emptySet(), alternar: (String) -> Unit = {},
) {
    PantallaCampo(
        if (ventas) "Mis ventas" else "Mis SIMs", onRegresar = a.regresar,
        derecha = {
            TextButton(a.actualizar, Modifier.heightIn(min = 48.dp), enabled = !e.actualizando) {
                Text(if (e.actualizando) "Actualizando…" else "Actualizar", color = if (e.actualizando) ColoresCampo.Gris400 else ColoresCampo.VerdeTexto, fontWeight = FontWeight.Bold)
            }
        },
        abajo = e.error?.let { { Recuadro(it, Tono.ERROR) } }, // fijo: «Aceptar todas» está al final de la lista (D8)
    ) {
        if (e.sinCopia) Recuadro("Todavía no están tus SIMs en el celular. Conéctate a internet una vez para bajarlas.", Tono.AVISO)
        if (ventas) {
            // Codex r3 (parada): sin señal la lista puede ir atrasada; se dice de qué hora es en vez de fingir que está al día.
            e.bajadaAt?.takeIf { it > 0 }?.let { Tenue("La revisión de tu supervisor es de las ${horaCorta(it)}. Con señal, toca «Actualizar».") }
            if (e.ventasPorSubir.isNotEmpty()) {
                Seccion("Por subir", e.ventasPorSubir, vacio = "") {}
                Tenue("Todavía no llegan al servidor; las ves en «Ventas pendientes por subir».")
            }
            SeccionPorMes("Por revisar", e.porRevisar, vacio = "No tienes ventas por corregir.", alternados, alternar) { f ->
                if (f.estado == EstadoFila.REVISAR) {
                    BotonPrincipal("Corregir evidencia de vinculación", { a.corregir(f.sim.serialNumber, "Vinculacion") }, enabled = !e.ocupado)
                    if ("REVIEW_PORTABILIDAD" in f.sim.rejectionReasons) {
                        BotonSecundario("Corregir evidencia de portabilidad", { a.corregir(f.sim.serialNumber, "Portabilidad") }, enabled = !e.ocupado)
                    }
                }
            }
            SeccionPorMes("Exitosas", e.exitosas, vacio = "Aquí salen las que vendas.", alternados, alternar) {}
            SeccionPorMes("Rechazadas", e.rechazadas, vacio = "No tienes ventas rechazadas.", alternados, alternar) {}
        } else {
            ContenidoDeSims(e, a, obligatoria)
        }
    }
}

@Composable
private fun ColumnScope.ContenidoDeSims(e: EstadoMisSims, a: AccionesDeMisSims, obligatoria: Boolean) {
    Tenue("Lo que ya vendiste, y lo que te piden corregir, está en «Mis ventas».")
    // D-2: con una obligatoria pendiente no se acepta ni rechaza custodia nueva; lo demás sigue.
    val decidir = !e.ocupado && !obligatoria
    val porDecidir = e.porAceptar.count { it.estado == EstadoFila.POR_DECIDIR }
    Seccion("Por aceptar", e.porAceptar, vacio = "No tienes SIMs por aceptar.") { f ->
        if (f.estado == EstadoFila.POR_DECIDIR) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BotonPrincipal("Aceptar", { a.aceptar(f.sim.serialNumber) }, Modifier.weight(1f), enabled = decidir)
                BotonSecundario("Rechazar", { a.rechazar(f.sim.serialNumber) }, Modifier.weight(1f), enabled = decidir)
            }
        }
    }
    if (obligatoria && porDecidir > 0) Recuadro(ACTUALIZA_PARA_SEGUIR, Tono.AVISO)
    if (porDecidir > 1) BotonPrincipal("Aceptar todas", a.aceptarTodas, enabled = decidir)
    Seccion("En tu custodia", e.enCustodia, vacio = "Todavía no tienes SIMs en tu custodia.") {}
}

/** Una sección con su contador y sus SIMs en una sola tarjeta, separadas por una línea (como «Mis pendientes» del mockup). */
@Composable
private fun Seccion(titulo: String, filas: List<FilaSim>, vacio: String, acciones: @Composable (FilaSim) -> Unit) {
    TituloDeSeccion("$titulo (${filas.size})")
    if (filas.isEmpty()) {
        Tenue(vacio)
        return
    }
    Filas(filas, acciones)
}

@Composable
private fun Filas(filas: List<FilaSim>, acciones: @Composable (FilaSim) -> Unit) {
    Tarjeta(relleno = PaddingValues(horizontal = 14.dp, vertical = 4.dp)) {
        filas.forEachIndexed { i, f ->
            if (i > 0) HorizontalDivider(color = ColoresCampo.Gris100)
            Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Fila(f)
                acciones(f)
            }
        }
    }
}

/**
 * 0.6.0: un estado de «Mis ventas» por mes (del más reciente al más viejo, en la zona del celular). Va abierto el mes actual
 * (o el más reciente) y los demás cerrados: así no se pintan 1,000 filas. Un toque abre o cierra cada mes.
 */
@Composable
private fun SeccionPorMes(
    titulo: String, filas: List<FilaSim>, vacio: String, alternados: Set<String>, alternar: (String) -> Unit,
    acciones: @Composable (FilaSim) -> Unit,
) {
    TituloDeSeccion("$titulo (${filas.size})")
    if (filas.isEmpty()) {
        Tenue(vacio)
        return
    }
    val zona = remember { ZoneId.systemDefault() }
    val grupos = remember(filas) { porMes(filas, zona) }
    val deFabrica = abiertoDeFabrica(grupos, YearMonth.now(zona))?.let { "$titulo|$it" }
    grupos.forEach { g ->
        val clave = "$titulo|${g.clave}"
        val abierto = estaAbierto(clave, deFabrica, alternados)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { alternar(clave) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(g.titulo, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Text(if (abierto) "▾" else "▸", color = ColoresCampo.Gris700, fontWeight = FontWeight.Bold)
        }
        if (abierto) Filas(g.filas, acciones)
    }
}

/** La serie en grupos de 4, su categoría y, a la derecha, en qué va. */
@Composable
private fun Fila(f: FilaSim) {
    val (pastilla, tono) = when (f.estado) {
        EstadoFila.POR_SUBIR -> "Por subir" to Tono.SIN_RED
        EstadoFila.VENDIDA -> "Vendida" to Tono.OK
        EstadoFila.EN_REVISION -> "En revisión" to Tono.INFO
        EstadoFila.REVISAR -> "Revisar" to Tono.ERROR
        EstadoFila.RECHAZADA -> "Rechazada" to Tono.ERROR
        EstadoFila.VENTA_POR_SUBIR -> "Por subir" to Tono.SIN_RED
        EstadoFila.CORRECCION_POR_SUBIR -> "Corrección por subir" to Tono.SIN_RED
        EstadoFila.POR_DECIDIR, EstadoFila.EN_CUSTODIA, EstadoFila.ACTUALIZANDO -> null to Tono.NEUTRO
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(enGrupos(f.sim.serialNumber), fontWeight = FontWeight.Bold)
            if (f.sim.categoria.isNotBlank()) Tenue(f.sim.categoria)
        }
        pastilla?.let { Pastilla(it, tono) }
    }
    // La nota que no es la misma que la pastilla: los motivos de «Revisar» o «Te volvieron a asignar…».
    f.nota?.takeIf { it != pastilla }?.let {
        Text(it, color = if (f.estado == EstadoFila.REVISAR || f.estado == EstadoFila.RECHAZADA) ColoresCampo.RojoTinta else ColoresCampo.AmbarTinta, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun PantallaDeCorreccion(
    e: EstadoMisSims, c: Correccion, foto: () -> Unit, numero: (String) -> Unit, enviar: () -> Unit, cancelar: () -> Unit,
    onGaleria: (Uri) -> Unit = {},
) {
    PantallaCampo(
        "Corregir evidencia", onRegresar = cancelar, regresarHabilitado = !e.ocupado,
        abajo = {
            e.error?.let { Recuadro(it, Tono.ERROR) } // junto al botón: arriba quedaba fuera de la vista en un celular chico
            BotonPrincipal(if (e.ocupado) "Guardando…" else "Enviar corrección", enviar, enabled = !e.ocupado && c.foto != null, cargando = e.ocupado)
            BotonSecundario("Cancelar", cancelar, enabled = !e.ocupado)
        },
    ) {
        Tarjeta {
            Text(enGrupos(c.serie), fontWeight = FontWeight.Bold)
            e.vendidas.firstOrNull { it.sim.serialNumber == c.serie }?.nota?.let { Text(it, color = ColoresCampo.RojoTinta) }
        }
        if (c.foto != null) Text("📷 Foto ✓", color = ColoresCampo.VerdeTexto, fontWeight = FontWeight.SemiBold)
        BotonSecundario(if (c.foto != null) "Tomar otra foto" else "📷 Tomar la foto", foto, enabled = !e.ocupado)
        BotonDeGaleria(enabled = !e.ocupado, onElegida = onGaleria)
        OutlinedTextField(
            c.numero, numero, Modifier.fillMaxWidth(), singleLine = true, enabled = !e.ocupado, shape = MaterialTheme.shapes.small,
            label = { Text(if (c.photoLabel == "Portabilidad") "Número portado (si cambia)" else "Número de vinculación (si cambia)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
    }
}

private fun simDe(serie: String, estado: String, verificacion: String? = null) =
    SimEnCopia(serie, estado, 1, "Prepago $150", "150.00", null, verificacion, "v", "p", listOf("REVIEW_ILLEGIBLE_IMAGES"), null)

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun MisSimsPreview() = TemaCampo {
    MisSimsContenido(
        EstadoMisSims(
            porAceptar = listOf(
                FilaSim(simDe("8952020012345678901F", "PROMOTER_PENDING"), EstadoFila.POR_DECIDIR),
                FilaSim(simDe("8952020012345678902F", "PROMOTER_PENDING"), EstadoFila.POR_SUBIR, "Por subir"),
            ),
            enCustodia = listOf(FilaSim(simDe("8952020012345678903F", "PROMOTER_HELD"), EstadoFila.EN_CUSTODIA)),
            vendidas = listOf(FilaSim(simDe("8952020012345678904F", "SOLD", "FAILED"), EstadoFila.REVISAR, "Imágenes ilegibles")),
            sinCopia = false,
        ),
        AccionesDeMisSims({}, {}, {}, { _, _ -> }, {}, {}),
    )
}

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun CorreccionPreview() = TemaCampo {
    PantallaDeCorreccion(EstadoMisSims(sinCopia = false), Correccion("8952020012345678904F", "Vinculacion"), {}, {}, {}, {})
}
