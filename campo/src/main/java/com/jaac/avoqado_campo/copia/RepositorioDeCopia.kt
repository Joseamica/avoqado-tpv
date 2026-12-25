package com.jaac.avoqado_campo.copia

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.jaac.avoqado_campo.BuildConfig
import com.jaac.avoqado_campo.checada.recordarReglaDeSalida
import com.jaac.avoqado_campo.cola.PiezaDao
import com.jaac.avoqado_campo.cola.TipoPieza
import com.jaac.avoqado_campo.cola.normalizarSerie
import com.jaac.avoqado_campo.identidad.Instantanea
import com.jaac.avoqado_campo.identidad.QuienSoy
import com.jaac.avoqado_campo.red.CampoApi
import com.jaac.avoqado_campo.red.GuardiaDeSesion
import com.jaac.avoqado_campo.red.Llamada
import com.jaac.avoqado_campo.red.ResultadoConSesion
import com.jaac.avoqado_campo.red.llamarSeguro
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * La copia de «Mis SIMs» y de la configuración de la sucursal, en `filesDir/copia.json`. Todo lo que la lee y la escribe va
 * bajo UN candado propio (R8-1), que también toma el borrado del celular ([borrar]); y nadie escribe si el celular se está
 * borrando o cambió de activación mientras bajaba (R7-1, I2).
 */
/**
 * La copia más vieja que esta versión todavía lee (Codex r3 #5): la de la 0.5.0 (código 5) trae lo mismo sin los campos nuevos,
 * que son opcionales; tirarla al actualizar dejaba sin «Mis ventas» ni escáner a quien abría la 0.6.0 sin señal.
 */
private const val LEIBLE_DESDE = 5

class RepositorioDeCopia(
    context: Context,
    private val api: CampoApi,
    private val guardia: GuardiaDeSesion,
    private val dao: PiezaDao,
    private val quienSoy: QuienSoy,
    private val ahora: () -> Long = System::currentTimeMillis,
) {
    private val archivo = File(context.filesDir, "copia.json")
    private val gson = Gson()
    private val candado = Mutex()

    private val _copia = MutableStateFlow(leerArchivo()?.takeIf { vigente(it) }.also(::recordarRegla))
    val copia: StateFlow<Copia?> = _copia

    /** La copia vigente; la de una versión que no se lee, otra activación u otra sucursal se borra y da null. */
    suspend fun leer(): Copia? = candado.withLock {
        val c = leerArchivo()
        if (c == null || !vigente(c)) {
            archivo.delete()
            fijar(null)
            return@withLock null
        }
        fijar(c)
        c
    }

    /**
     * Baja `mis-sims` (con la sesión) y `tpv/modules` (sin token, B2). Las marcas locales salen de lo que sigue por subir en
     * la cola. false = no se escribió nada (sin red, sin sesión de esa sucursal, o el celular cambió mientras bajaba).
     */
    suspend fun actualizar(venueId: String): Boolean {
        val yo = quienSoy.instantanea() // r3: la sesión que baja y la generación que se escribe son de la misma persona
        if (yo.limpiando) return false
        val generacion = yo.generacion
        // D1: lo que ya llegó al SERVIDOR ANTES de pedir la lista viene en ella; lo que llegue mientras baja quizá no: no cuenta.
        val yaLlegadas = dao.conSimsAhora().filter(::llegoAlServidor).map { it.id }
        val misSims = (guardia.conSesion(venueId, yo) { api.misSims(it, venueId) } as? ResultadoConSesion.Respuesta)
            ?.r?.takeIf { it.isSuccessful }?.body() ?: return false
        val modulos = (llamarSeguro { api.modulos(venueId) } as? Llamada.Contesto)
            ?.r?.takeIf { it.isSuccessful }?.body() ?: return false

        return candado.withLock {
            // Las marcas se leen bajo el candado: un `marcar` de una venta recién encolada espera y cae sobre esta copia.
            val marcas = marcasDeLaCola()
            if (!puedeEscribir(generacion, venueId)) return@withLock false
            val sims = misSims.items.orEmpty().filterNotNull().map { it.aSim(marcas[normalizarSerie(it.serialNumber!!)]) }
            publicar(Copia(BuildConfig.VERSION_CODE, venueId, generacion, sims, configDe(modulos), ahora(), yaLlegadas))
            true
        }
    }

    /**
     * La pantalla, justo después de encolar la venta o la custodia de [seriales] (un lote es UNA escritura), con la [generacion]
     * con la que encoló: la copia de otra persona (un borrado y otra activación en medio) no se toca. Sin copia vigente no hace nada.
     */
    suspend fun marcar(generacion: String, seriales: List<String>, marca: String) = candado.withLock {
        val yo = quienSoy.instantanea()
        val c = _copia.value?.takeIf { !yo.limpiando && it.generacion == generacion && vigente(it, yo) } ?: return@withLock
        val s = seriales.mapTo(HashSet(), ::normalizarSerie)
        publicar(c.copy(sims = c.sims.map { if (normalizarSerie(it.serialNumber) in s) it.copy(localmente = marca) else it }))
    }

    /** Lo llama el borrado del celular (R8-1, R9-1): archivo y `StateFlow`, bajo el mismo candado que las escrituras. */
    suspend fun borrar() = candado.withLock {
        archivo.delete()
        fijar(null)
    }

    /** I2 + R7-1, y que la sesión siga en esa sucursal (un `entrar` a otra a media descarga no se queda con la de antes). */
    private fun puedeEscribir(generacion: String, venueId: String) =
        quienSoy.instantanea().let { !it.limpiando && it.generacion == generacion && it.sesion?.venueId == venueId }

    /**
     * Al disco antes de tomar el lugar de la anterior: si no, un apagado de golpe la puede dejar vacía en un celular f2fs, y sin señal no se
     * vende hasta bajarla otra vez (hz:f04f51bf:D7). Por esa espera va fuera del hilo de la pantalla, y entera aunque quien llama se vaya.
     */
    private suspend fun publicar(c: Copia) = withContext(NonCancellable + Dispatchers.IO) {
        val tmp = File(archivo.parentFile, "copia.json.tmp")
        FileOutputStream(tmp).use { it.write(gson.toJson(c).toByteArray()); it.fd.sync() }
        if (!tmp.renameTo(archivo)) throw IOException("No se pudo guardar la lista") // la anterior no se toca
        fijar(c)
    }

    /** La copia y la regla de la salida olvidada de su sucursal van juntas: sin red se usa la última que bajó (0.6.0). */
    private fun fijar(c: Copia?) {
        recordarRegla(c)
        _copia.value = c
    }

    private fun recordarRegla(c: Copia?) = recordarReglaDeSalida(c?.venueId, c?.config?.reglaDeSalida())

    private fun leerArchivo(): Copia? =
        if (!archivo.exists()) null else runCatching { gson.fromJson(archivo.readText(), Copia::class.java) }.getOrNull()

    // Gson no respeta los no-nulos de Kotlin: un archivo a medias trae null donde el tipo dice que no.
    @Suppress("SENSELESS_COMPARISON")
    private fun vigente(c: Copia, yo: Instantanea = quienSoy.instantanea()) = c.sims != null && c.config != null &&
        c.versionApp in LEIBLE_DESDE..BuildConfig.VERSION_CODE && c.generacion == yo.generacion && c.venueId == yo.sesion?.venueId

    /** Serie normalizada → marca, de las ventas y custodias que siguen por subir (las HECHA ya están en `mis-sims`). */
    private suspend fun marcasDeLaCola(): Map<String, String> {
        val m = mutableMapOf<String, String>()
        // La venta gana: una SIM aceptada y luego vendida sin señal ya es «vendida».
        for (p in dao.conSimsPorSubir().sortedBy { if (it.tipo == TipoPieza.VENTA) 1 else 0 }) {
            val cuerpo = runCatching { JsonParser.parseString(p.cuerpoJson).asJsonObject }.getOrNull() ?: continue
            when (p.tipo) {
                TipoPieza.VENTA -> cuerpo.serie()?.let { m[it] = MarcaLocal.VENDIDA_EN_EL_CELULAR }
                TipoPieza.CUSTODIA_RECHAZAR -> cuerpo.serie()?.let { m[it] = MarcaLocal.RECHAZADA_EN_EL_CELULAR }
                TipoPieza.CUSTODIA_ACEPTAR -> cuerpo["sims"]?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { e ->
                    e.serie()?.let { m[it] = MarcaLocal.ACEPTADA_EN_EL_CELULAR }
                }
            }
        }
        return m
    }

    private fun JsonElement.serie(): String? = runCatching {
        asJsonObject["serialNumber"]?.asString?.let(::normalizarSerie)
    }.getOrNull()
}
