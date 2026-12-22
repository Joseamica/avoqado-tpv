package com.avoqado.cobropropio.libreta

import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.EntregaAlChip
import com.avoqado.cobropropio.dominio.EvidenciaDelChip
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.RegresoDelChip
import com.avoqado.cobropropio.dominio.TipoDeCriptograma
import com.avoqado.cobropropio.motor.MotorDeCobro
import com.avoqado.cobropropio.servidor.ColaDeResultados
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * r2 familia A: el motor es el ÚNICO dueño de su libreta. Por fuera del módulo sólo se lee; nada cambia una fila sin pasar
 * por el motor. Una función `internal` de Kotlin sale con el nombre del módulo pegado (`anotar$cobropropio_debug`), así que
 * aquí sólo quedan las públicas. `AttemptId` es una clase de valor: su función sale con un sufijo (`buscar-AbCd`), que se
 * quita. El constructor `internal` sale público en el bytecode: ése lo cuida el compilador.
 */
class SuperficieTest {

    private fun publicas(c: Class<*>) =
        c.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && '$' !in it.name }.map { it.name.substringBefore('-') }.toSet()

    /**
     * v4: además, `recuperarSinMotor` (sólo `MotorDelProceso` la llama, sin motor armado). Task 7 (§8.2): y las tres del registro
     * `/fast` de un aprobado, que escribe el registrador de la app y sólo tocan las columnas del registro.
     */
    @Test fun `la libreta y la cola solo dejan leer por fuera del motor`() {
        assertEquals(
            setOf(
                "buscar", "pendientesDeReporte", "salud", "recuperarSinMotor", "tomarRegistro", "marcarRegistrado", "soltarRegistro",
                "guardarEvidenciaDelServidor", // Task 16 (C15): la evidencia del SERVIDOR de un folio del motor
            ),
            publicas(Libreta::class.java),
        )
        assertEquals(emptySet<String>(), publicas(ColaDeResultados::class.java))
    }

    /**
     * Fase 3, bloque 1 (ronda 1 de la tarea 7): del motor, la app sólo cobra, cancela, corta, recupera y escucha lo tardío. 9e #2:
     * además `calentar` (sólo `MotorDelProceso` la llama): pide la sesión y nada más; no escribe filas ni sale al banco.
     */
    @Test fun `el motor solo deja cobrar cancelar cortar recuperar y escuchar`() {
        assertEquals(
            setOf("getResolucionesTardias", "cobrar", "cancelar", "recuperar", "cortar", "calentar", "getOcupacion", "trabajaEn", "limiteDelFolio"), // Task 5: `ocupacion`; Task 16: `trabajaEn`; bloque 2: `limiteDelFolio`
            publicas(MotorDeCobro::class.java),
        )
    }

    /**
     * R3-5: la base de Room de la libreta no sale del módulo (con ella se escribe una fila sin el motor). Un `internal` de
     * Kotlin sale público en el bytecode y el módulo no trae kotlin-reflect: se lee la declaración en el fuente. v4: el DAO
     * sí es público, porque la app lo pone en SU base (`Libreta.sobre`).
     */
    @Test fun `la base de la libreta no sale del modulo y el dao es publico`() {
        val libreta = File("src/main/java/com/avoqado/cobropropio/libreta")
        assertTrue(File(libreta, "LibretaDatabase.kt").readLines().any { it.startsWith("internal abstract class LibretaDatabase") })
        assertTrue(File(libreta, "LibretaDao.kt").readLines().any { it.startsWith("public interface LibretaDao") })
    }

    /** R2-1: la recuperación exige la lista de vivos; sin valor por defecto nadie la llama «vacía» por descuido. */
    @Test fun `recuperar al arrancar no tiene lista de vivos por defecto`() {
        assertTrue(Libreta::class.java.declaredMethods.none { it.name.startsWith("recuperarAlArrancar") && it.name.endsWith("\$default") })
    }

    /**
     * Revisión final, recomendación 5: los enums que guarda la libreta se AGREGAN, nunca se renombran ni se quitan (las filas
     * viejas traen el nombre viejo). Una constante nueva se agrega aquí, y desde ese momento también queda congelada.
     * m7: si la constante nueva de `EstadoDelIntento`, `EstadoDelReverso` o `EstadoDelReporte` es terminal, va también en la
     * lista `CERRADA` de `LibretaDao.kt`; si no, sus filas cuentan como trabajo abierto en los barridos y en `salud()`.
     */
    @Test fun `los enums que guarda la libreta solo se agregan`() {
        val congelados = mapOf(
            "Operacion" to listOf("VENTA", "CANCELACION"),
            "Ambiente" to listOf("SANDBOX", "PRODUCCION"),
            "Origen" to listOf("VINCULADO_AL_POS", "LOCAL_SIN_SOLICITUD"),
            "EstadoDelIntento" to listOf("ANOTADO", "ENVIADO", "APROBADO", "RECHAZADO", "NO_SALIO", "NO_SE", "NO_SE_COBRO", "CANCELADA"),
            "MotivoNoSalio" to listOf(
                "SIN_RED", "LECTURA_CORTADA", "LECTURA_VENCIDA", "CANCELADA_EN_LECTOR", "NO_ADMITIDA", "TERMINAL_OCUPADA", "SIN_LLAVES",
                "CONTADOR_AGOTADO", "INTERRUMPIDO", "CANCELACION_YA_EXISTE", "SIN_VENTA_APROBADA", "OTRA_TARJETA", "OTRO_AMBITO",
                "LECTURA_REPETIDA", "CANCELACION_NO_PERMITIDA", "PLAZO",
                // Bloque 2 (chip con NIP).
                "NIP_NO_TECLEADO", "NIP_INCORRECTO", "TARJETA_RETIRADA", "CHIP_NO_ADMITIDO", "LECTOR_COLGADO",
            ),
            "EstadoDelReverso" to listOf("NINGUNO", "COMPROMETIDO", "RECLAMADO", "CONFIRMADO", "RECHAZADO", "NO_CONCLUYENTE", "PENDIENTE"),
            "EstadoDelReporte" to listOf("NO_APLICA", "PENDIENTE", "ENTREGADO", "CONCILIAR", "FINAL_SIN_ENTREGAR"),
            "ResultadoParaReportar" to listOf("CONFIRMADO", "RECHAZADO", "PUDO_ENTRAR"),
            "EstadoDelReversoEnServidor" to listOf("REVERSING", "REVERSED", "REVERSE_FAILED", "REVERSE_UNCONFIRMED", "CONTRADICTION"),
            "OrigenDeLaAprobacion" to listOf("BANCO", "SERVIDOR"),
            "Marca" to listOf("VISA", "MASTERCARD", "AMEX"),
            "Medio" to listOf("PLASTICO", "CELULAR"),
            // Task 1 (DP1, DP5): las columnas del folio.
            "EstadoDelRegistro" to listOf("PENDIENTE", "REGISTRADO"),
            "EvidenciaDelServidor" to listOf("APROBADO"),
            "CierreDelLector" to listOf("NO_SE_ABRIO", "ACREDITADO", "SIN_ACREDITAR"),
            // Bloque 2 (chip con NIP).
            "Entrada" to listOf("SIN_CONTACTO", "CHIP"),
        )
        val tipos = (IntentoEntity::class.java.declaredFields + ContadorEntity::class.java.declaredFields)
            .map { it.type }.filter { it.isEnum }.distinct()
        assertEquals("cada enum de una columna está aquí", congelados.keys, tipos.map { it.simpleName }.toSet())
        for (t in tipos) {
            val hoy = t.enumConstants!!.map { (it as Enum<*>).name }
            val antes = congelados.getValue(t.simpleName)
            for (n in antes - hoy.toSet()) fail("${t.simpleName}.$n se renombró o se quitó: las filas viejas la traen (se agrega, nunca se renombra)")
            for (n in hoy - antes.toSet()) fail("${t.simpleName}.$n es nueva: agrégala a esta lista")
        }
    }

    /**
     * Bloque 2: `cierreDelChip` guarda TEXTO (`<ENTREGA>|<REGRESO>`), así que la prueba de arriba no lo ve. Igual: una palabra nueva se
     * agrega aquí; ninguna se renombra ni se quita, porque una fila vieja ya no cabría en la `FORMA` y no se podría volver a guardar.
     */
    @Test fun `el vocabulario de cierreDelChip solo se agrega`() {
        assertEquals(
            listOf("COMPLETA", "SIN_ARPC", "DATO_INVALIDO", "CARGA_RECHAZADA", "SIN_RESPUESTA"),
            EntregaAlChip.entries.map { it.name },
        )
        assertEquals(listOf("TC", "AAC"), TipoDeCriptograma.entries.map { it.name })
        val regresos = mapOf(
            RegresoDelChip.Ok(TipoDeCriptograma.TC) to "OK:TC",
            RegresoDelChip.Codigo(-11) to "CODIGO:-11",
            RegresoDelChip.Retirada to "RETIRADA",
            RegresoDelChip.SinAcreditar to "SIN_ACREDITAR",
            RegresoDelChip.OmitidoPorPlazo to "OMITIDO_POR_PLAZO",
            RegresoDelChip.NoSeLlamo to "NO_SE_LLAMO",
        )
        assertEquals("cada regreso está aquí", RegresoDelChip::class.java.declaredClasses.toSet(), regresos.keys.map { it.javaClass }.toSet())
        for ((regreso, texto) in regresos) for (entrega in EntregaAlChip.entries) {
            assertEquals("${entrega.name}|$texto", EvidenciaDelChip(entrega, regreso).aTexto())
            assertTrue("${entrega.name}|$texto", EvidenciaDelChip.FORMA.matches("${entrega.name}|$texto"))
        }
    }

    /** Arreglo r4: el recibo del registro lleva la llave de acceso; el `toString` de la fila (logs, asserts) nunca lo muestra. */
    @Test fun `el toString de la fila tapa el recibo`() {
        val f = IntentoEntity(
            attemptId = "a", operacion = Operacion.VENTA, venueId = "v", importeCentavos = 100, vinculado = true, posId = "p",
            serieBlumon = "s", ambiente = Ambiente.SANDBOX, versionSdk = "1", origen = Origen.VINCULADO_AL_POS,
            estado = EstadoDelIntento.APROBADO, reverso = EstadoDelReverso.NINGUNO, registro = EstadoDelRegistro.REGISTRADO,
            registroRecibo = """{"receiptUrl":"https://r/x","accessKey":"llave-secreta"}""",
        )
        val texto = f.toString()
        assertTrue(texto, "registroRecibo=***" in texto)
        assertTrue(texto, "llave-secreta" !in texto && "https://r/x" !in texto)
        assertTrue("el resto sigue", "registro=REGISTRADO" in texto && "attemptId=a" in texto)
        assertTrue("sin recibo, null", "registroRecibo=null" in f.copy(registroRecibo = null).toString())
    }

    /** Arreglo r5 (cambio D): el `toString` de la fila tampoco muestra lo que sale de la tarjeta (valores sintéticos, no de una tarjeta). */
    @Test fun `el toString de la fila tapa lo que sale de la tarjeta`() {
        val tapados = mapOf(
            "bin" to "BIN-SINTETICO", "ultimos4" to "U4-SINTETICO", "ksnBase" to "KSN-SINTETICO",
            "huellaTarjeta" to "HUELLA-T-SINTETICA", "huellaLectura" to "HUELLA-L-SINTETICA", "paisEmisor" to "PAIS-SINTETICO",
        )
        val f = IntentoEntity(
            attemptId = "a", operacion = Operacion.VENTA, venueId = "v", importeCentavos = 100, vinculado = true, posId = "p",
            serieBlumon = "s", ambiente = Ambiente.SANDBOX, versionSdk = "1", origen = Origen.VINCULADO_AL_POS,
            estado = EstadoDelIntento.APROBADO, reverso = EstadoDelReverso.NINGUNO, bin = tapados.getValue("bin"),
            ultimos4 = tapados.getValue("ultimos4"), ksnBase = tapados.getValue("ksnBase"), huellaTarjeta = tapados.getValue("huellaTarjeta"),
            huellaLectura = tapados.getValue("huellaLectura"), paisEmisor = tapados.getValue("paisEmisor"),
        )
        val texto = f.toString()
        for ((campo, valor) in tapados) {
            assertTrue(texto, "$campo=***" in texto)
            assertTrue("$campo no se ve", valor !in texto)
        }
        val vacia = f.copy(bin = null, ultimos4 = null, ksnBase = null, huellaTarjeta = null, huellaLectura = null, paisEmisor = null).toString()
        for (campo in tapados.keys) assertTrue("sin valor, null: $campo", "$campo=null" in vacia)
    }
}
