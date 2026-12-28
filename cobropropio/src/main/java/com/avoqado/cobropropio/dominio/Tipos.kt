package com.avoqado.cobropropio.dominio

import com.avoqado.cobropropio.admision.VeredictoDelNip
import com.avoqado.cobropropio.admision.marcaPorAid
import com.avoqado.cobropropio.admision.metodoDelNip
import com.avoqado.cobropropio.admision.veredictoDelNip
import com.avoqado.cobropropio.cripto.hexABytes
import java.util.UUID

/**
 * El id del intento: es a la vez la `reference` de Blumon, la `idempotencyKey` y el `:attemptId` del SERVIDOR, el MISMO texto
 * en los tres. 32 hexadecimales en minúsculas (el UUID v4 sin guiones): Blumon rechaza una `reference` de 36 (`E_000`,
 * medido en el sandbox el 20-nov) y acepta hasta 32 (ruling T8). Nunca trae 12 o más dígitos seguidos (la misma racha que
 * rechaza el lector de Blumon y que tapa `Enmascarar`), así que no puede parecer un PAN ni una banda: el constructor lo exige
 * y [nuevo] vuelve a generar hasta cumplirlo (~1 de cada 30).
 */
@JvmInline
public value class AttemptId(public val valor: String) {
    init {
        require(REGEX.matches(valor) && !RACHA.containsMatchIn(valor)) { "AttemptId sin forma de 32 hexadecimales" }
    }

    public companion object {
        internal val REGEX = Regex("^[0-9a-f]{32}$")
        private val RACHA = Regex("[0-9]{12,}")

        /** UUID v4 en 32 hexadecimales; si sale con una racha de 12 dígitos, se pide otro. */
        public fun nuevo(): AttemptId {
            while (true) {
                val u = UUID.randomUUID()
                val v = "%016x%016x".format(u.mostSignificantBits, u.leastSignificantBits)
                if (!RACHA.containsMatchIn(v)) return AttemptId(v)
            }
        }
    }
}

public enum class Marca { VISA, MASTERCARD, AMEX }
public enum class Medio { PLASTICO, CELULAR }
public enum class Entrada { SIN_CONTACTO, CHIP }
public enum class Operacion { VENTA, CANCELACION }
public enum class Ambiente { SANDBOX, PRODUCCION }

/** Lo que decidió el kernel: sólo `PIDE_BANCO` puede ser una venta; los «sin banco» sólo valen en la cancelación medida. */
public enum class ResultadoKernel { PIDE_BANCO, APROBADA_SIN_BANCO, NEGADA_SIN_BANCO, OTRO }

/** La verificación que pidió el kernel. `DISPOSITIVO` = el teléfono ya verificó al dueño (Visa y Mastercard; en Amex lo dice su 9F71). */
public enum class Cvm { SIN_CVM, DISPOSITIVO, FIRMA, PIN, OTRO }

/**
 * Quién cobra (bloque 4-L · L-b). La sesión con Blumon nace sólo con el MISMO `posId` que devuelve `device/init`: se compara
 * siempre, y el motor exige su forma al armarse (`ArmadoDelMensaje`). [comercio] se compara sólo si viene: `null` = la
 * identidad no lo conoce. La contraseña del token es SHA-256 de [serieBlumon] + `PAX` + [modelo] (con `A910S`, la de
 * siempre). [serieFisica] va al 9F1E.
 */
public data class Identidad(
    val comercio: String?,
    val posId: String,
    val serieFisica: String,
    val serieBlumon: String,
    val modelo: String,
    val versionSdk: String,
    val ambiente: Ambiente,
) {
    /** Dónde vale una sesión, un contador o una venta: la misma caja con la misma serie de Blumon en el mismo ambiente. */
    public fun ambito(): String = "$posId|$serieBlumon|$ambiente"
}

/**
 * Una lectura del kernel sin contacto (o chip). Trae la banda y el criptograma: nunca se imprime (`toString` oculto) y lo
 * único que sale hacia afuera son `bin()`, `ultimos4()` y `paisEmisor()`, con su forma verificada. `tags` va al armado del
 * mensaje y a nada más.
 */
public class Lectura(
    public val kernel: Marca?,
    public val entrada: Entrada,
    public val resultado: ResultadoKernel,
    public val codigoKernel: Int,
    public val cvm: Cvm,
    tags: Map<Int, String>,
) {
    /**
     * Ola final · 2: `internal`, trae la banda (57) con el PAN y el criptograma; el constructor sigue público. `@JvmSynthetic`
     * (ola final, 2ª parte): sin él, Java vería el accesor con sufijo. Igual en `pan()` y `huellaDeLectura()`. 4ª parte (R24-3):
     * una COPIA propia; si el lector reusa y cambia su mapa, el cuerpo y las huellas siguen saliendo de la misma tarjeta.
     */
    @get:JvmSynthetic internal val tags: Map<Int, String> = tags.toMap()

    /** El PAN de la banda 57 (lo que va antes de la `D`), o null si la banda no tiene forma. Sólo para el mensaje y la huella. */
    @JvmSynthetic internal fun pan(): String? = tags[0x57]?.substringBefore('D')?.takeIf { PAN.matches(it) }

    public fun bin(): String? = pan()?.take(6)

    public fun ultimos4(): String? = pan()?.takeLast(4)

    /** El país del emisor que dice la tarjeta (5F28), nunca el nombre del producto del portal. */
    public fun paisEmisor(): String? = tags[0x5F28]?.takeIf { PAIS.matches(it) }

    /** 9F26 + 9F36: distingue una lectura nueva de una repetida. Va a la huella, nunca afuera. */
    @JvmSynthetic internal fun huellaDeLectura(): String? {
        val criptograma = tags[0x9F26] ?: return null
        val contador = tags[0x9F36] ?: return null
        return criptograma + contador
    }

    /** Lo que dice la tarjeta del NIP, de su 9F34 y su 95; sin alguno de los dos, o mal formado, DESCONOCIDO. */
    @JvmSynthetic internal fun nipDelChip(): VeredictoDelNip = veredictoDelNip(bytesDe(0x9F34), bytesDe(0x95))

    /** El método del CVM (9F34, primer byte con `and 0x3F`), o null si el 9F34 no trae sus 3 bytes. */
    @JvmSynthetic internal fun metodoDelNip(): Int? = metodoDelNip(bytesDe(0x9F34))

    /** El resultado del CVM (9F34, tercer byte), o null si el 9F34 no trae sus 3 bytes. */
    @JvmSynthetic internal fun resultadoDelNip(): Int? = bytesDe(0x9F34)?.takeIf { it.size == 3 }?.let { it[2].toInt() and 0xFF }

    /** ¿La tarjeta comprueba a su dueño? (82, bit 0x10 del primer byte); null si el 82 no trae sus 2 bytes. */
    @JvmSynthetic internal fun comprueba(): Boolean? = bytesDe(0x82)?.takeIf { it.size == 2 }?.let { it[0].toInt() and 0x10 != 0 }

    /** La marca por el AID del 84 y sólo del 84: sin 84 es null aunque venga el 4F. */
    @JvmSynthetic internal fun marcaPorAid(): Marca? = marcaPorAid(bytesDe(0x84))

    private fun bytesDe(tag: Int): ByteArray? = tags[tag]?.takeIf { HEX.matches(it) }?.hexABytes()

    override fun toString(): String = "Lectura(oculta)"

    private companion object {
        val PAN = Regex("^[0-9]{13,19}$")
        val PAIS = Regex("^[0-9]{3,4}$")
        val HEX = Regex("^([0-9A-Fa-f]{2})*$")
    }
}

/** DP5 (Task 13): cada salida de `leer` trae cómo dejó el lector a SU folio. */
public sealed interface ResultadoDeLectura {
    public val cierre: CierreDelLector

    /** Una `Leida` por chip llega `SIN_ACREDITAR`: la ranura sigue abierta. */
    public data class Leida(val lectura: Lectura, override val cierre: CierreDelLector) : ResultadoDeLectura

    /** [causa]: por qué se cortó, cuando la CAJERA puede hacer algo distinto; `null` en las demás. */
    public data class Cortada(val codigoKernel: Int, override val cierre: CierreDelLector, val causa: CausaDelChip? = null) :
        ResultadoDeLectura
    public data class Cancelada(override val cierre: CierreDelLector) : ResultadoDeLectura
    public data class Vencida(override val cierre: CierreDelLector) : ResultadoDeLectura

    /** Bloque 2: el lector se quedó colgado en una llamada nativa; la espera de `leer` de ESE folio termina aquí. */
    public data class Colgada(override val cierre: CierreDelLector) : ResultadoDeLectura
}

/**
 * DP5: cómo dejó el lector a UN folio. Se guarda por nombre en `intentos.lectorCierre` (sólo se agregan valores). `NO_SE_ABRIO`:
 * ese folio nunca abrió la antena; `SIN_ACREDITAR`: el lector retiene al siguiente con su `cerrarPendiente`.
 */
public enum class CierreDelLector { NO_SE_ABRIO, ACREDITADO, SIN_ACREDITAR }

public interface LectorDeTarjeta {
    /**
     * T7/H7: la reserva FÍSICA del lector para [folio], que el motor pide ya con el turno del banco tomado y antes de [leer]. Suspende
     * hasta que quien maneja el lector la confirma; `false` = no se puede (está ocupado o ese folio ya se cortó o se soltó). Si el motor
     * cancela esta espera (un corte), la reserva no queda tomada: una confirmación tardía de un folio cortado se suelta sola.
     */
    public suspend fun reservar(folio: AttemptId): Boolean = true

    /** `espera` en milisegundos desde esta llamada; al vencer regresa `Vencida`. El lector es el único reloj de la lectura. */
    public suspend fun leer(operacion: Operacion, importeCentavos: Long, espera: Long): ResultadoDeLectura

    /**
     * Suelta la reserva de [folio] que no llegó a leer (después de leer, el lector se suelta solo). Idempotente. DP5: contesta el
     * cierre de ESE folio; el motor lo usa cuando `leer` no regresó (lo cortaron o lanzó).
     */
    public fun soltar(folio: AttemptId): CierreDelLector

    // Bloque 2 (chip con NIP). Todos con cuerpo por omisión: un lector sin chip no cambia.

    /**
     * La reserva sabiendo qué se va a cobrar y si el chip puede entrar; `chip = false` = sólo sin contacto. Con [soloChip] (a meses) esta venta
     * no puede entrar por la antena: sin ranura armada, `false`.
     */
    public suspend fun reservar(
        folio: AttemptId, operacion: Operacion, importeCentavos: Long, chip: Boolean, soloChip: Boolean = false,
    ): Boolean = !soloChip && reservar(folio)

    /** Sin esperar: ese folio ya no lee ni entrega su lectura. A otro folio no le hace nada. */
    public fun detener(folio: AttemptId) {}

    /** El buzón: lo que contestó el banco para la segunda generación del chip de [folio]. */
    public fun dejar(folio: AttemptId, respuesta: RespuestaDelBanco) {}

    /**
     * El chip ganó el sondeo de [folio]. Sólo regresa a `false` si ese chip no contestó y la venta sigue sin él; cuando `leer` ya regresó, o
     * después de [detener], ya no cambia.
     */
    public fun sesionDeChip(folio: AttemptId): Boolean = false

    /** El lector se quedó colgado en una llamada nativa. */
    public fun colgado(): Boolean = false

    /** La evidencia del chip de [folio], esperándola hasta [esperaMs]; no la borra. */
    public suspend fun evidencia(folio: AttemptId, esperaMs: Long): EvidenciaCapturada? = null

    /** Las evidencias que nadie ha guardado todavía; no las borra. */
    public fun evidenciasSinTomar(): List<EvidenciaCapturada> = emptyList()

    /** Borra la evidencia de [folio]: el motor la llama cuando ya la guardó (después del commit). */
    public fun evidenciaGuardada(folio: AttemptId) {}
}

public interface Red {
    public fun hayRed(): Boolean
}

/**
 * `LOCAL_SIN_SOLICITUD` sólo cuando no hay solicitud del POS (la app lo acredita en la fase 3). En la duda, el llamador
 * manda `VINCULADO_AL_POS`, que es lo seguro.
 */
public enum class Origen { VINCULADO_AL_POS, LOCAL_SIN_SOLICITUD }

/** Lo que entra al motor. Cada folio es de un solo uso (regla N): para reintentar, la app pide uno nuevo. */
public sealed interface Solicitud {
    public val id: AttemptId
    public val venueId: String
}

/** El importe más grande que admite una venta (12 dígitos, el ancho del 9F02): `SolicitudDeVenta` y la admisión lo comparten. */
internal const val IMPORTE_MAXIMO_CENTAVOS = 999_999_999_999L

/**
 * `importeCentavos` es el TOTAL de la tarjeta, con propina, de 1 a [IMPORTE_MAXIMO_CENTAVOS] centavos (D11).
 *
 * @throws IllegalArgumentException si `importeCentavos` está fuera de `1..IMPORTE_MAXIMO_CENTAVOS` o `meses` no es uno de
 * [PLAZOS][SolicitudDeVenta.PLAZOS]: la venta no se construye.
 */
public data class SolicitudDeVenta(
    override val id: AttemptId,
    override val venueId: String,
    val importeCentavos: Long,
    val origen: Origen,
    /** El toque de «Cobrar» (`elapsedRealtime`, el [Toque.t] del folio): de aquí cuenta el plazo de preparación. */
    val tocadoEn: Long,
    /** DP3: la Caja del folio, congelada en su fila al anotar; `null` sin turno de caja (el laboratorio). */
    val caja: CajaDelFolio? = null,
    /** Bloque 3: a cuántos meses sin intereses, uno de [PLAZOS]; `null` = de contado. Sólo por chip. */
    val meses: Int? = null,
) : Solicitud {
    init {
        require(importeCentavos in 1..IMPORTE_MAXIMO_CENTAVOS) { "importe fuera de rango" }
        require(meses == null || meses in PLAZOS) { "meses fuera de la lista" }
    }

    public companion object {
        /**
         * Los plazos que hay, y la única lista: la leen esta solicitud, la libreta y quien los enseña. Sólo crece: si se quita uno, la
         * libreta ya no puede leer las ventas que lo traen.
         */
        public val PLAZOS: List<Int> = listOf(3, 6, 9, 12, 18, 24)
    }
}

/**
 * DP3: la Caja de un folio, tal como la app la ve al tocar «Cobrar» o «Reembolsar». `shiftMembership` es `MANAGED` o `NO_SHIFT_SYSTEM`, y
 * en una devolución sin caja abierta, `UNKNOWN`; `contextoJson`, lo que necesita su registro, sin datos de la tarjeta.
 */
public data class CajaDelFolio(
    val shiftMembership: String,
    val localShiftSessionId: String?,
    val cashDrawerSessionId: String?,
    val serverShiftId: String?,
    val contextoJson: String,
)

/**
 * La cancelación con la tarjeta de una venta aprobada: `id` es un folio NUEVO; `original`, el de la venta. [caja] es la de la DEVOLUCIÓN, no la
 * de la venta: con ella la app escribe su registro al quedar `CANCELADA` (`Libreta.sobre`, `alCancelar`). [operacionEnAvoqado] es el número de
 * operación de la venta según Avoqado: sólo cuenta si la terminal no lo oyó del banco y el SERVIDOR registró la venta por el aviso de Blumon.
 */
public data class SolicitudDeCancelacion(
    override val id: AttemptId, override val venueId: String, val original: AttemptId, val caja: CajaDelFolio? = null,
    val operacionEnAvoqado: Long? = null,
) : Solicitud
