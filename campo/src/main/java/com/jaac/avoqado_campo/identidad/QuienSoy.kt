package com.jaac.avoqado_campo.identidad

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

data class VerificadorPin(val algoritmo: String, val iteraciones: Int, val sal: String, val hash: String)
/** [seguimientoDeUbicacion]: si la sucursal sigue la ubicación del turno (H-A1); null = SERVIDOR viejo, como siempre. */
data class Sucursal(
    val venueId: String, val nombre: String, val verificadorPin: VerificadorPin?, val seguimientoDeUbicacion: Boolean? = null,
)
data class Sesion(val accessToken: String, val refreshToken: String, val venueId: String) {
    override fun toString() = "Sesion(venueId=$venueId, tokens=***)"
}

enum class EstadoDelCelular { SIN_ACTIVAR, VINCULADO, DESVINCULADO, DESCONOCIDO, DADO_DE_BAJA }

data class Identidad(
    val estado: EstadoDelCelular,
    val staffId: String?,
    val nombre: String?,
    val sucursales: List<Sucursal>,
    val venueIdDeLaSesion: String?,
    /** Decide si la pantalla del PIN se muestra. */
    val bloqueada: Boolean,
    /** La sesión del servidor murió: no se sube nada hasta un `entrar` con señal. */
    val necesitaPin: Boolean,
    val graciaHasta: String?,
)

// Los DTO de red (RespuestaActivar/Entrar/Latido) son de la capa de red; ésta los mapea a estos.
data class DatosDeActivacion(
    val celularId: String, val credencial: String, val staffId: String, val nombre: String,
    val sesion: Sesion, val sucursales: List<Sucursal>,
)
data class DatosDeEntrada(val sesion: Sesion, val sucursales: List<Sucursal>)
data class DatosDeLatido(val estado: String, val graciaHasta: String?, val nombre: String?, val sucursales: List<Sucursal>)

/** El cuerpo de `activar` que espera saber su resultado (B14); lo escribe `RepositorioDeEntrada`, lo borra `borrarTodo`. */
internal const val ACTIVACION_PENDIENTE = "activacion.pendiente"

/**
 * r3 · lo que un camino necesita de «Quién soy», leído JUNTO bajo su candado: nunca la credencial de una persona con la
 * generación de otra. Quien manda o escribe algo toma UNA al principio, usa sólo ésa y escribe de regreso con
 * `guardarSi(generacion)`; con [limpiando] no hace nada. Sin `data`: su `toString` no imprime la credencial.
 */
class Instantanea(
    val generacion: String, val estado: EstadoDelCelular, val credencial: String?, val sesion: Sesion?, val staffId: String?,
    val sucursales: List<Sucursal>, val necesitaPin: Boolean, val limpiando: Boolean,
)

/** Quién es este celular. Todo vive en el almacén cifrado; cada escritura publica una `Identidad` nueva. */
class QuienSoy(private val almacen: AlmacenSeguro) {
    private val gson = Gson()
    private val candado = Any()
    private fun nueva() = UUID.randomUUID().toString()
    private val tipoSucursales = object : TypeToken<List<Sucursal>>() {}.type

    private val _identidad = MutableStateFlow(leerIdentidad())
    val identidad: StateFlow<Identidad> = _identidad

    val aparatoId: String
        get() = synchronized(candado) {
            almacen.leer(APARATO_ID) ?: UUID.randomUUID().toString().also { almacen.escribir(mapOf(APARATO_ID to it)) }
        }
    /** Cambia con cada activación y con `borrarTodo`: una respuesta tardía de la anterior se descarta con `guardarSi`. */
    val generacion: String
        get() = synchronized(candado) {
            almacen.leer(GENERACION) ?: nueva().also { almacen.escribir(mapOf(GENERACION to it)) }
        }
    val celularId: String? get() = almacen.leer(CELULAR_ID)
    val credencial: String? get() = almacen.leer(CREDENCIAL)
    val staffId: String? get() = almacen.leer(STAFF_ID)
    val nombre: String? get() = almacen.leer(NOMBRE)
    val sucursales: List<Sucursal> get() = leerSucursales()
    val sesion: Sesion? get() = almacen.leer(SESION)?.let { gson.fromJson(it, Sesion::class.java) }
    val estado: EstadoDelCelular get() = leerEstado()
    val graciaHasta: String? get() = almacen.leer(GRACIA)
    val bloqueada: Boolean get() = almacen.leer(BLOQUEADA) == "true"
    val necesitaPin: Boolean get() = almacen.leer(NECESITA_PIN) == "true"
    /** I2: el borrado del celular está en curso; nadie escribe datos de la persona (lo maneja `BorradoDelCelular`). */
    val limpiando: Boolean get() = synchronized(candado) { almacen.leer(LIMPIANDO) != null }
    /** El borrado ya revisó la cola con la marca puesta: si el proceso murió, al arrancar se termina (si no, sólo se quita). */
    val limpiezaConfirmada: Boolean get() = synchronized(candado) { almacen.leer(LIMPIANDO) == BORRANDO }

    fun instantanea(): Instantanea = synchronized(candado) {
        Instantanea(generacion, leerEstado(), credencial, sesion, staffId, leerSucursales(), necesitaPin, limpiando)
    }


    /** Lee [generacion] ANTES de la llamada de red y guarda con esto: si ya cambió, no escribe nada. */
    fun guardarSi(generacion: String, bloque: QuienSoy.() -> Unit): Boolean = synchronized(candado) {
        if (almacen.leer(GENERACION) != generacion) return false
        bloque()
        true
    }

    /** Renovar: escribe sólo si no hubo otra activación Y el refresh guardado sigue siendo el que se gastó. */
    fun guardarTokensSi(generacion: String, refreshUsado: String, access: String, refresh: String, venueId: String): Boolean =
        synchronized(candado) {
            if (almacen.leer(GENERACION) != generacion || sesion?.refreshToken != refreshUsado) return false
            guardarTokens(access, refresh, venueId)
            true
        }

    /** r11: también olvida el cuerpo de la activación (B14) en la MISMA escritura: si no se guarda (R-D), el cuerpo sigue para reintentar. */
    fun guardarActivacion(d: DatosDeActivacion) = escribir(
        ACTIVACION_PENDIENTE to null, GENERACION to nueva(),
        CELULAR_ID to d.celularId, CREDENCIAL to d.credencial, STAFF_ID to d.staffId, NOMBRE to d.nombre,
        SESION to gson.toJson(d.sesion), SUCURSALES to gson.toJson(d.sucursales),
        ESTADO to EstadoDelCelular.VINCULADO.name, GRACIA to null,
        BLOQUEADA to "false", NECESITA_PIN to "false",
    )

    /** Éxito de `entrar` con señal: la única forma de quitar `necesitaPin`. */
    fun guardarEntrada(d: DatosDeEntrada) = escribir(
        SESION to gson.toJson(d.sesion), SUCURSALES to gson.toJson(d.sucursales),
        ESTADO to EstadoDelCelular.VINCULADO.name, GRACIA to null,
        BLOQUEADA to "false", NECESITA_PIN to "false",
    )

    fun guardarTokens(access: String, refresh: String, venueId: String) =
        escribir(SESION to gson.toJson(Sesion(access, refresh, venueId)))

    fun guardarLatido(d: DatosDeLatido) {
        val e = runCatching { EstadoDelCelular.valueOf(d.estado) }.getOrDefault(EstadoDelCelular.DESCONOCIDO)
        val cambios = mutableListOf<Pair<String, String?>>(ESTADO to e.name, GRACIA to d.graciaHasta)
        if (d.nombre != null) cambios += NOMBRE to d.nombre
        // Desvinculado o dado de baja: el servidor manda [] y no debe borrar lo que ya teníamos.
        if (e == EstadoDelCelular.VINCULADO) cambios += SUCURSALES to gson.toJson(d.sucursales)
        escribir(*cambios.toTypedArray())
    }

    fun marcarDesvinculado(graciaHasta: String?) =
        escribir(ESTADO to EstadoDelCelular.DESVINCULADO.name, GRACIA to graciaHasta)

    fun marcarDesconocido() = escribir(ESTADO to EstadoDelCelular.DESCONOCIDO.name)

    /** 403 `PERSONA_DADA_DE_BAJA` en una ruta de la sucursal; las sucursales guardadas se conservan (R2-1). */
    fun marcarDadoDeBaja() = escribir(ESTADO to EstadoDelCelular.DADO_DE_BAJA.name)

    /** `USA_TU_SESION` de la gracia (R8-2): sólo `DADO_DE_BAJA` vuelve a `VINCULADO` (I1 lo garantiza también en `escribir`). */
    fun volverDeLaBaja(): Boolean = synchronized(candado) {
        if (leerEstado() != EstadoDelCelular.DADO_DE_BAJA) return false
        escribir(ESTADO to EstadoDelCelular.VINCULADO.name, GRACIA to null)
        true
    }

    fun marcarNecesitaPin(v: Boolean) = escribir(NECESITA_PIN to v.toString())

    fun marcarBloqueada(v: Boolean) = escribir(BLOQUEADA to v.toString())

    /** No la toca `borrarTodo`: el borrado la pone al empezar y la quita al terminar. */
    fun marcarLimpiando(v: Boolean) = escribir(LIMPIANDO to if (v) REVISANDO else null)

    /**
     * Primer paso del borrado (R8-1): la marca y una `generacion` nueva en UNA escritura, así toda respuesta en vuelo se
     * descarta. r3: sólo si sigue siendo la persona de [generacion] y no hay otro borrado; false = no se escribió nada.
     *
     * r6 · INVARIANTE: **un borrado que se niega deja TODO como estaba, incluida la generación.** La anterior ([generacion])
     * se guarda con la marca, en la misma escritura, y [cancelarLimpieza] la devuelve (también al arrancar, si el proceso
     * murió con la marca «revisando»). La generación sólo cambia de verdad cuando el borrado sigue hasta el final
     * (`borrarTodo`, después de vaciar Room) o al activar desde un celular vacío. Por eso una checada APARTADA con la
     * generación del toque siempre se puede completar, salvo que un borrado que sí siguió la haya borrado.
     */
    fun empezarLimpiezaSi(generacion: String, marca: String = nueva()): Boolean = synchronized(candado) {
        if (almacen.leer(GENERACION) != generacion || almacen.leer(LIMPIANDO) != null) return false
        escribir(LIMPIANDO to REVISANDO, GENERACION to marca, ANTERIOR to generacion)
        true
    }

    /**
     * El borrado se negó (o murió antes de contar): quita la marca y devuelve la generación de antes, en UNA escritura y bajo
     * el candado. Nadie pudo cambiarla en medio: activar pide SIN_ACTIVAR y otro borrado pide que no haya marca.
     * r9: con [marca] (la generación que puso `empezarLimpiezaSi`) sólo deshace ESA marca: si su escritura falló antes de
     * guardarse, o es de otro borrado, no toca nada. Sin [marca] (al arrancar), la que haya.
     */
    fun cancelarLimpieza(marca: String? = null) = synchronized(candado) {
        if (marca != null && almacen.leer(GENERACION) != marca) return
        val anterior = almacen.leer(ANTERIOR)
        escribir(*(listOf(LIMPIANDO to null, ANTERIOR to null) + listOfNotNull(anterior?.let { GENERACION to it })).toTypedArray())
    }

    fun confirmarLimpieza() = escribir(LIMPIANDO to BORRANDO)

    /** La sesión del servidor murió: `necesitaPin` y `bloqueada` en UNA escritura (R3-2). */
    fun marcarSesionMuerta() = escribir(NECESITA_PIN to "true", BLOQUEADA to "true")

    /** Borra todo, también `aparatoId` (el siguiente que se lea es otro) y la activación pendiente. */
    fun borrarTodo() = escribir(*(TODAS.map { it to null } + (GENERACION to nueva())).toTypedArray())

    private fun escribir(vararg cambios: Pair<String, String?>) {
        synchronized(candado) {
            val m = cambios.toMap()
            if (!permitida(m)) return
            // Lo que ya está guardado no se vuelve a escribir: con el celular lleno, cada latido sin cambios cerraba la app (R-D · hz:f04f51bf:D8).
            if (m.any { (k, v) -> almacen.leer(k) != v }) almacen.escribir(m)
            _identidad.value = leerIdentidad()
        }
    }

    /**
     * I1 · el estado no regresa: desde `DESVINCULADO` o `DESCONOCIDO` sólo se sale con `borrarTodo` (deja `SIN_ACTIVAR`), y
     * activar sólo se puede desde `SIN_ACTIVAR`. Una escritura que traiga otro estado (o `DESCONOCIDO` → `DESVINCULADO`) o una
     * sesión se descarta ENTERA: así un `entrar`, un latido, un `renovar` o una activación tardíos no reviven nada.
     */
    private fun permitida(m: Map<String, String?>): Boolean {
        val actual = leerEstado()
        val nuevo = m[ESTADO]
        // Las dos escrituras que estrenan generación: `borrarTodo` (estado → null) siempre; la activación sólo sin activar.
        if (GENERACION in m) return nuevo == null || actual == EstadoDelCelular.SIN_ACTIVAR
        if (actual != EstadoDelCelular.DESVINCULADO && actual != EstadoDelCelular.DESCONOCIDO) return true
        if (SESION in m) return false
        if (nuevo == null) return true
        return nuevo == EstadoDelCelular.DESCONOCIDO.name || nuevo == actual.name
    }

    private fun leerSucursales(): List<Sucursal> =
        almacen.leer(SUCURSALES)?.let { gson.fromJson<List<Sucursal>>(it, tipoSucursales) } ?: emptyList()

    private fun leerEstado(): EstadoDelCelular =
        almacen.leer(ESTADO)?.let { runCatching { EstadoDelCelular.valueOf(it) }.getOrNull() } ?: EstadoDelCelular.SIN_ACTIVAR

    private fun leerIdentidad() = Identidad(
        estado = leerEstado(), staffId = staffId, nombre = nombre, sucursales = leerSucursales(),
        venueIdDeLaSesion = sesion?.venueId, bloqueada = bloqueada, necesitaPin = necesitaPin, graciaHasta = graciaHasta,
    )

    private companion object {
        const val APARATO_ID = "aparatoId"; const val CELULAR_ID = "celularId"; const val CREDENCIAL = "credencial"
        const val STAFF_ID = "staffId"; const val NOMBRE = "nombre"; const val SUCURSALES = "sucursales"
        const val SESION = "sesion"; const val ESTADO = "estado"; const val GRACIA = "graciaHasta"
        const val GENERACION = "generacion"
        const val BLOQUEADA = "bloqueada"; const val NECESITA_PIN = "necesitaPin"
        const val LIMPIANDO = "limpiando"
        const val REVISANDO = "true"; const val BORRANDO = "borrando" // los valores de LIMPIANDO
        const val ANTERIOR = "generacion.anterior" // r6: la de antes de la marca, para devolverla si el borrado se niega
        val TODAS = CLAVES_DEL_PIN + listOf(ANTERIOR, ACTIVACION_PENDIENTE, APARATO_ID, CELULAR_ID, CREDENCIAL, STAFF_ID, NOMBRE, SUCURSALES, SESION, ESTADO, GRACIA, BLOQUEADA, NECESITA_PIN)  // sin GENERACION: borrarTodo la renueva
    }
}
