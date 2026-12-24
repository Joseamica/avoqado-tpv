package com.avoqado.cobropropio.arquitectura

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * Guardas de arquitectura (piezas comunes 2 y 3) sobre los fuentes de `src/main`. Una línea nueva que no está en la lista
 * truena: para agregarla hay que escribir aquí su razón.
 */
class GuardasTest {

    private val raiz = File("src/main/java/com/avoqado/cobropropio")

    /** (archivo relativo, línea con el patrón) de cada aparición, sin comentarios. */
    private fun apariciones(patron: Regex): List<Pair<String, String>> = raiz.walk().filter { it.extension == "kt" }.flatMap { f ->
        f.readLines().map { it.trim() }
            .filter { !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("/*") && !it.startsWith("import ") }
            .filter { patron.containsMatchIn(it.substringBefore(" // ")) }
            .map { f.relativeTo(raiz).path to it }
    }.toList()

    /**
     * Cada aparición casa con una entrada de la lista (la de trozo más largo, si una línea contiene a otra), y cada entrada
     * casa con al menos una aparición (sin entradas viejas).
     */
    private fun revisar(patron: Regex, lista: List<Triple<String, String, String>>) {
        val vistas = apariciones(patron)
        fun suya(archivo: String, linea: String) =
            lista.filter { (a, trozo, _) -> a == archivo && trozo in linea }.maxByOrNull { it.second.length }
        for ((archivo, linea) in vistas) assertTrue("sin razón en la lista: $archivo: $linea", suya(archivo, linea) != null)
        for (e in lista) assertTrue("entrada vieja: ${e.first} «${e.second}»", vistas.any { (a, l) -> suya(a, l) == e })
    }

    /**
     * Pieza 2 · lo que llegó nunca lo tira un reloj (R3-2). Cada `withTimeout*`, `Call.timeout()` y `callTimeout` de
     * `src/main`, con lo que hace al vencer. Los que envuelven red terminan en «lo que llegó», o la razón dice por qué lo que
     * se pierde no es evidencia.
     */
    @Test fun `ningun reloj nuevo sin su razon`() = revisar(
        Regex("""withTimeout|\.timeout\(\)|callTimeout"""),
        listOf(
            Triple("red/EnvioUnico.kt", ".callTimeout(", "el reloj del transporte: corta ANTES de tener el cuerpo completo; lo leído se entrega por alLeer y por la reanudación"),
            Triple("motor/MotorDeCobro.kt", "withTimeoutOrNull(espera) { intentar { llamada(", "conBuzon (T9): el preflight y la cancelación; lo que el transporte leyó ya está en el buzón y se clasifica aunque venza (R3-2), con el mismo plazo que la llamada"),
            Triple("motor/CaminoDelReverso.kt", "withTimeoutOrNull(limites.lecturaHasta - ahora() + MARGEN_DEL_RELOJ_DE_AFUERA)", "una vuelta del reverso (I2, Task 6): vence DESPUÉS de lecturaHasta, así que el transporte corta primero; lo que leyó (con su cuerpoVaciado) ya está en el buzón y se devuelve aunque venza (R3-2)"),
            Triple("servidor/ReversoDelServidorHttp.kt", "withTimeoutOrNull(espera) { credencial.renovar", "renovar el JWT tras un 401 de /resultado: la app guarda el nuevo; perderlo no pierde evidencia (v5 §2.5)"),
            Triple("servidor/ReversoDelServidorHttp.kt", "llamada.timeout().timeout(", "red de seguridad de OkHttp, del mismo largo que el reloj de quien pide"),
            Triple("servidor/ReversoDelServidorHttp.kt", "withTimeoutOrNull(espera) { enCurso() } ?: llegada.get()", "/resultado (R4-4): al vencer sale el código que llegó (r2 familia B)"),
        ),
    )

    /**
     * Task 15 (§9 y corrección #19): la venta ya no tiene turno del banco. (1) Ninguno de los nombres borrados queda en el motor,
     * ni en un comentario. (2) El `withTimeoutOrNull` de `MotorDeCobro.kt` es EXACTAMENTE uno: el de `conBuzon` (T9); la lectura de la
     * tarjeta la acota el lector (bloque 2, P3). (3) En el cuerpo de las funciones de la venta (`cobrar` y los pasos 1–13, leídas por nombre) no hay
     * `Mutex` ni candados que suspendan, ni un `withTimeout`.
     */
    @Test fun `el recorrido de la venta no tiene turno del banco`() {
        val borrados = listOf(
            "monitorDeAdmision", "admisionesEnVuelo", "lapidas", "topeDeLapidas", "turnoDelBanco", "QueHace", "queHaceElTurno",
            "cortesSinRegistro", "conTope", "esperarCortable", "tomarElTurno", "guardarRespuestaTardia", "renovarTokenConTurno",
        )
        val motor = File(raiz, "motor/MotorDeCobro.kt").readLines()
        for (archivo in listOf("motor/MotorDeCobro.kt", "motor/CaminoDelReverso.kt")) {
            val texto = File(raiz, archivo).readText()
            val quedan = borrados.filter { Regex("""\b$it\b""").containsMatchIn(texto) }
            assertTrue("$archivo sigue con $quedan", quedan.isEmpty())
        }
        val buzon = "withTimeoutOrNull(espera) { intentar { llamada("
        val relojes = motor.filter { "withTimeoutOrNull" in it && !it.startsWith("import ") && !it.trim().startsWith("*") && !it.trim().startsWith("//") }
        assertEquals("los relojes que quedan: $relojes", 1, relojes.size)
        assertTrue(relojes.toString(), buzon in relojes.single())

        val camino = File(raiz, "motor/CaminoDelReverso.kt").readLines()
        val venta = listOf(
            "cobrar", "entrar", "admitir", "conOtroDueno", "admitirConElDueno", "arrancar", "correr", "anotarLaFila",
            "trabajoFinanciero", "antesDeSalir", "sesionLista", "iniciarSesion", "renovarElToken", "sinRetorno", "despuesDeSalir",
            "noSalio", "cortar", "retirar",
        ).map { it to cuerpo(motor, it) } + listOf("caminoDelReverso", "alPlazo").map { it to cuerpo(camino, it) }
        for ((nombre, lineas) in venta) {
            assertTrue("no encontré el cuerpo de $nombre", lineas.size > 1)
            val prohibidas = lineas.filter { l ->
                Regex("""\bMutex\b|\.tryLock\(|\.lock\(|withTimeout""").containsMatchIn(l)
            }
            assertTrue("$nombre: $prohibidas", prohibidas.isEmpty())
        }
    }

    /**
     * Bloque 2 · T14: quien cierra una venta que no salió le suelta PRIMERO la tarjeta al lector. Cada escritura de ese cierre en
     * `MotorDeCobro.kt` está dentro de `sinCobro(r)` o de `guardarLeido(t0, r)`, que pasa por ahí. Dos no son salidas de una venta
     * leída: el veto propio de `cortar` (la corrida cortada sale por el de `sinRetorno`) y el cero bytes de la cancelación, que nunca
     * lee chip.
     */
    @Test fun `las salidas negativas del motor pasan por sinCobro`() {
        val motor = File(raiz, "motor/MotorDeCobro.kt").readLines()
        val cierre = Regex("""vetarPorCorte\(|cerrarHuerfana\(|estado = EstadoDelIntento\.NO_SALIO""")
        fun sangria(l: String) = l.length - l.trimStart().length
        val vistas = motor.indices.filter { i -> cierre.containsMatchIn(motor[i]) && !motor[i].trim().let { it.startsWith("*") || it.startsWith("//") } }.map { i ->
            // Lo que la envuelve: las líneas de arriba con cada vez menos sangría, hasta su función (una firma de varios renglones cierra
            // con la misma sangría con que abre).
            val envuelven = mutableListOf(motor[i])
            for (j in i - 1 downTo 0) {
                val esFuncion = Regex("""\bfun \w+\(""").containsMatchIn(motor[j])
                val limite = sangria(envuelven.last()) - if (esFuncion) 0 else 1
                if (motor[j].isBlank() || sangria(motor[j]) > limite) continue
                envuelven += motor[j]
                if (esFuncion) break
            }
            val funcion = Regex("""\bfun (\w+)\(""").find(envuelven.last())!!.groupValues[1]
            funcion to envuelven.any { "sinCobro(r)" in it || "guardarLeido(t0, r)" in it }
        }
        assertEquals(
            listOf(
                "cerrarSinFinal" to true, "cortar" to false, "correr" to true, "correr" to true, "sinRetorno" to true, "noSalio" to true,
                "despuesDeSalir" to true, "despuesDeCancelar" to false,
            ),
            vistas,
        )
    }

    /** Las líneas de la función [nombre] (su declaración y su cuerpo entre llaves), leída del fuente. */
    private fun cuerpo(fuente: List<String>, nombre: String): List<String> {
        val inicio = fuente.indexOfFirst { Regex("""\bfun (\w+\.)?$nombre\(""").containsMatchIn(it) }
        if (inicio < 0) return emptyList()
        var nivel = 0
        var abrio = false
        for (i in inicio until fuente.size) {
            for (c in fuente[i]) {
                if (c == '{') { nivel++; abrio = true }
                if (c == '}') nivel--
            }
            if (abrio && nivel == 0) return fuente.subList(inicio, i + 1)
        }
        return fuente.subList(inicio, fuente.size)
    }

    /**
     * Pieza 3 · fuera del lector nada parsea cuerpos de Blumon. `ReversoDelServidorHttp` lee cuerpos del SERVIDOR (no de
     * Blumon) con su propio árbol; `ArmadoDelMensaje` y `ClienteBlumon` sólo ARMAN JSON.
     */
    @Test fun `solo el lector parsea cuerpos de Blumon`() = revisar(
        Regex("""JsonReader|JsonParser|fromJson|getAdapter\(|asJsonObject|Gson\("""),
        listOf(
            Triple("red/LectorJson.kt", "JsonReader(", "el único lector de cuerpos de Blumon"),
            Triple("servidor/ReversoDelServidorHttp.kt", "JsonParser.parseString", "cuerpos del SERVIDOR, no de Blumon"),
        ),
    )

    /**
     * Fase 3, bloque 1 (Codex r3 #3, vara 2): toda fila de la libreta se lee por UN punto validado; ninguna lectura cruda más.
     * Codex b1 r1 (C3): también por `db.dao()`, y el DAO no tiene otra forma de entregar la entidad que esas tres.
     */
    @Test fun `la libreta lee filas por un solo punto validado`() {
        // `apariciones` ya salta comentarios: cuenta líneas de código, una por lectura cruda (por `dao.` o por `dao().`).
        for (lectura in listOf("buscar", "cancelacionesDe", "porRowid")) {
            val cruda = Regex("""\bdao(?:\(\))?\.$lectura\(""")
            assertEquals("lecturas crudas «$lectura»", listOf("libreta/Libreta.kt"), apariciones(cruda).map { it.first })
        }
        // C3 (b): los métodos del DAO que devuelven la entidad (sola, anulable o en lista) son EXACTAMENTE esos tres. Revisión final
        // A3: `candidatosAlRegistro` ya sólo da folios; el registrador de la app relee cada uno validado con `Libreta.buscar`.
        val dao = Class.forName("com.avoqado.cobropropio.libreta.LibretaDao")
        assertEquals(
            setOf("buscar", "cancelacionesDe", "porRowid"),
            dao.declaredMethods.filter { "libreta.IntentoEntity" in it.genericReturnType.typeName }.map { it.name }.toSet(),
        )
        assertTrue("dao::buscar volvió", apariciones(Regex("""dao::buscar""")).isEmpty())
        val fuera = apariciones(Regex("""\bdao\b""")).filterNot { it.first.startsWith("libreta/") }
        assertTrue("el dao fuera de la libreta: $fuera", fuera.isEmpty())
    }

    /**
     * Task 16 (rutas B2): la tabla `intentos` sólo se escribe por estas cuatro líneas de la libreta: las tres altas
     * (insertar-si-no-existe) y `guardar`, que pasa por `validar` y la guarda de NO_SE_COBRO. El DAO no tiene SQL de
     * escritura propio (sólo `@Insert`/`@Update`), y nadie fuera de la libreta lo toca (`la libreta lee filas por un solo punto`).
     */
    @Test fun `intentos se escribe por cuatro lineas de la libreta`() {
        revisar(
            Regex("""\bdao\.(insertar|actualizar)\("""),
            listOf(
                Triple("libreta/Libreta.kt", "check(dao.insertar(cerrada.also(::validar)) != -1L)", "el alta de una cancelación ya cerrada"),
                Triple("libreta/Libreta.kt", "dao.insertar(n) != -1L", "el veto de un corte sin fila"),
                Triple("libreta/Libreta.kt", "return dao.insertar(n) != -1L", "`anotarDentro`: el alta de la venta y la cancelación"),
                Triple("libreta/Libreta.kt", "check(dao.actualizar(n) == 1) { \"la fila no existe\" }", "`guardar`: todo cambio de una fila que existe"),
            ),
        )
        val sql = File(raiz, "libreta/LibretaDao.kt").readText()
        assertTrue("SQL de escritura en el DAO", !Regex("""(?i)(update|insert\s+into|delete\s+from|replace\s+into)\s+intentos""").containsMatchIn(sql))
    }

    /**
     * Bloque S (D-2): el reverso sale sin pedirle permiso al SERVIDOR. (1) Lo del permiso ya no está en `src/main`, ni en un
     * comentario; (2) ningún archivo del motor llama al SERVIDOR (`servidor.` como receptor; el paquete de un `import` no
     * cuenta, porque lo precede un punto).
     */
    @Test fun `el motor no le pregunta nada al SERVIDOR antes de reversar`() {
        val retirados = listOf("pedirPermiso", "PermisoDeReverso", "esperaPermiso", "guardarPermisoConcedido", "CERCA_DEL_PERMISO", "\"intencion\"")
        val quedan = raiz.walk().filter { it.extension == "kt" }
            .flatMap { f -> retirados.filter { it in f.readText() }.map { f.relativeTo(raiz).path to it } }.toList()
        assertTrue("lo del permiso sigue en src/main: $quedan", quedan.isEmpty())
        val llamadas = apariciones(Regex("""(?<![.\w])servidor\.""")).filter { it.first.startsWith("motor/") }
        assertTrue("el motor le habla al SERVIDOR: $llamadas", llamadas.isEmpty())
    }

    /**
     * Task 9 (M7 de la revisión de la Task 6): §3 pinta `NO_SE_COBRO` «No se cobró» sin pedir `reversoSalio`, porque el acuse
     * `REVERSADA` es la prueba (invariante 5). Por eso sólo lo escribe UN lugar: la vuelta `Confirmado`, con `salio` del propio
     * envío. Las demás apariciones sólo lo leen.
     */
    @Test fun `NO_SE_COBRO se escribe en un solo lugar`() = revisar(
        Regex("""EstadoDelIntento\.NO_SE_COBRO"""),
        listOf(
            Triple("motor/CaminoDelReverso.kt", "ResultadoParaReportar.CONFIRMADO, EstadoDelIntento.NO_SE_COBRO, salio)", "el único escritor: un `Confirmado` sale de un Http `REVERSADA`, que OkHttp lee después del flush final del cuerpo; `salio` es su `cuerpoVaciado`"),
            Triple("libreta/LoQueVeLaCajera.kt", "EstadoDelIntento.NO_SALIO, EstadoDelIntento.NO_SE_COBRO ->", "lectura: la tabla §3"),
            Triple("libreta/Libreta.kt", "check(n.estado != EstadoDelIntento.NO_SE_COBRO || previa.estado == EstadoDelIntento.NO_SE_COBRO || n.reversoSalio)", "la guarda de `guardar` (Task 10, m1): ningún escritor, ni un atajo, deja NO_SE_COBRO sin el reverso salido"),
            Triple("motor/MotorDeCobro.kt", "EstadoDelIntento.NO_SE_COBRO -> EventoDeCobro.NoSeCobro", "lectura: `desdeLaFila`"),
        ),
    )

    /** Bloque S (D-3): un reverso confirmado es «No se cobró» en el acto; nadie espera el acuse del SERVIDOR (ni en un comentario). */
    @Test fun `el camino del reverso no espera al SERVIDOR`() {
        val camino = File(raiz, "motor/CaminoDelReverso.kt").readText()
        val quedan = listOf("entrega.await()", "esperarAcuse").filter { it in camino }
        assertTrue("CaminoDelReverso.kt espera el acuse: $quedan", quedan.isEmpty())
    }

    @Test fun `motor y libreta no tocan Gson`() {
        for (carpeta in listOf("motor", "libreta")) {
            val conGson = File(raiz, carpeta).walk().filter { it.extension == "kt" && "com.google.gson" in it.readText() }.toList()
            assertEquals(carpeta, emptyList<File>(), conGson)
        }
    }

    /** D8: ningún gancho de prueba mutable vive en el código de cifrado de producción. */
    @Test fun `cripto no guarda ganchos de prueba`() {
        val dukpt = File(raiz, "cripto/Dukpt.kt").readText()
        assertTrue("antesDeBorrar volvió", "antesDeBorrar" !in dukpt)
        // Sólo miembros del objeto (4 espacios): las `var` locales de las funciones (8 espacios) no cuentan. m5: con cualquier
        // visibilidad, y también `lateinit`.
        val mutable = Regex("""^ {4}(?:@\S+ )*(?:(?:internal|private|public|protected|lateinit) )*var """, RegexOption.MULTILINE)
        assertTrue("una variable mutable en Dukpt", mutable.find(dukpt) == null)
    }

    /**
     * Fase 3, bloque 1 (revisión de una tarea anterior): ningún llamador de producción le pasa a `Dukpt` un borrador que no
     * borre. El parámetro `borrador` sólo se nombra dentro de `cripto/Dukpt.kt`; las pruebas inyectan el suyo.
     */
    @Test fun `borrador no aparece en src main fuera de Dukpt`() {
        val fuera = apariciones(Regex("""\bborrador\b""")).filterNot { it.first == "cripto/Dukpt.kt" }
        assertTrue("borrador fuera de cripto/Dukpt.kt: $fuera", fuera.isEmpty())
        // Ronda 1 de la revisión de la tarea 7: el borrador es el último parámetro y de tipo función, así que una lambda final
        // (`Dukpt.llaveDeTransaccion(ipek, ksn) { }`) lo cambia sin nombrarlo. Cada llamada a las cuatro funciones que lo reciben
        // (o una referencia `Dukpt::`) es EXACTAMENTE uno de estos renglones: una lambda final, un argumento de más o una llamada
        // partida en líneas cambian el renglón y lo ponen rojo.
        val llamadas = apariciones(Regex("""Dukpt\.(?:llaveDeTransaccion|cifrarTrack2|llaveDeDatos|tdes)\b|Dukpt::"""))
            .filterNot { it.first == "cripto/Dukpt.kt" }
        assertEquals(
            listOf(
                "blumon/ArmadoDelMensaje.kt" to "val llave = Dukpt.llaveDeTransaccion(dukpt.ipek, ksn)",
                "blumon/ArmadoDelMensaje.kt" to "try { cifrada = Dukpt.cifrarTrack2(llave, banda) } finally { llave.fill(0) }",
                "blumon/ClienteBlumon.kt" to "val material = MaterialDeSesion(Dukpt.tdes(tk, llave.hexABytes(), cifrar = false), base.hexABytes())",
            ).sortedBy { it.toString() },
            llamadas.sortedBy { it.toString() },
        )
        // C5 (Codex b1 r1): y quien no lo nombra recibe el que borra: las cuatro lo declaran con `CEROS` por defecto.
        val dukpt = File(raiz, "cripto/Dukpt.kt").readLines()
        for (f in listOf("llaveDeTransaccion", "cifrarTrack2", "llaveDeDatos", "tdes")) {
            val firma = dukpt.single { "fun $f(" in it }
            assertTrue("$f: el borrador por defecto no es CEROS: $firma", "borrador: (ByteArray) -> Unit = CEROS)" in firma)
        }
    }

    /**
     * Fase 3, bloque 1: lo que la app puede tocar es ESTA lista (los puertos de Blumon, del transporte y del SERVIDOR ya no).
     * Con `explicitApi()`, cada declaración pública lleva `public` escrito: aquí se leen las de primer nivel. `FilaIlegible`
     * entra porque `Libreta.buscar` la lanza y la app la tiene que poder atrapar; `FallaPasajera` (Task 9), por lo mismo.
     */
    @Test fun `la superficie publica es la lista cerrada`() {
        // Un renglón de código, no un comentario: sin `//` antes de la llamada.
        val explicito = Regex("""^[^/\n]*\bexplicitApi\(\)""", RegexOption.MULTILINE)
        assertTrue("explicitApi() en el módulo", explicito.containsMatchIn(File("build.gradle.kts").readText()))
        // Ronda 1: toda línea de primer nivel que empieza con `public` (con anotaciones antes, o no) se tiene que leer aquí; la
        // que no se lee truena, para que una forma que nadie pensó no se cuele.
        val publico = Regex("""^(?:@.*?\s+)?public\b""")
        val declaracion = Regex(
            // v4: `fun interface` antes que `fun`; si no, el nombre leído sería «interface».
            """^(?:@.*?\s+)?public\b[^(=:{]*?\b(?:fun\s+interface|class|interface|object|fun|val|var|typealias)\s+(?:<[^>]*>\s*)?(?:\w+\.)?(\w+)""",
        )
        // C3 (Codex b1 r1): «de primer nivel» es por profundidad, no por columna: una declaración con sangría fuera de toda llave
        // y paréntesis también cuenta.
        val lineas = raiz.walk().filter { it.extension == "kt" }.flatMap { f -> primerNivel(f).map { f.relativeTo(raiz).path to it } }
            .filter { publico.containsMatchIn(it.second) }.toList()
        val sinLeer = lineas.filter { declaracion.find(it.second) == null }
        assertTrue("líneas públicas que la guardia no sabe leer: $sinLeer", sinLeer.isEmpty())
        val publicas = lineas.map { declaracion.find(it.second)!!.groupValues[1] }.toSet()
        assertEquals(
            setOf(
                "AttemptId", "Marca", "Medio", "Entrada", "Operacion", "Ambiente", "ResultadoKernel", "Cvm", "Identidad", "Lectura",
                "ResultadoDeLectura", "LectorDeTarjeta", "Red", "Origen", "Solicitud", "SolicitudDeVenta", "SolicitudDeCancelacion",
                "EventoDeCobro", "MotivoNoSalio", "MotivoNoAdmitida", "ResultadoDelCorte", "MotorDeCobro", "crearMotorDeCobro",
                "Libreta", "SaludDeLaLibreta", "FilaIlegible", "FallaPasajera", "IntentoEntity", "EstadoDelIntento", "EstadoDelReverso",
                "EstadoDelReporte", "ResultadoParaReportar", "OrigenDeLaAprobacion", "EstadoDelReversoEnServidor",
                "CredencialDelCliente", "CredencialDelServidor",
                // v4 (Task 3): la libreta del motor sobre la base de la app y los reportes sin motor.
                "LibretaDao", "ContadorEntity", "entregarReportesSinMotor",
                // Task 1: los enums de las columnas del folio (DP1, DP5).
                "EstadoDelRegistro", "EvidenciaDelServidor", "CierreDelLector",
                // Task 2: lo que ve la cajera y lo que obliga al cierre (tabla §3).
                "TextoDeLaCajera", "LoQueVe", "textoDeLaCajera", "obligaAlCierre",
                // Task 3 (C5): lo que el emisor midió de una llamada (`@VisibleForTesting`); su gancho entra por los testFixtures.
                "EnvioObservado",
                // Task 4 (§8, #12): las compuertas de la libreta (`@VisibleForTesting`); la abre con ellas `sobreParaPruebas`.
                "Compuerta",
                // Task 5 (§4): el toque de «Cobrar», la caja del folio y lo que hace el motor.
                "Toque", "CajaDelFolio", "Ocupacion",
                // Bloque 2 · T14: hasta cuándo espera la pantalla a un folio que puede leer chip.
                "LimiteDelFolio",
                // Task 11 (§8.5): el gemelo en SQL de `obligaAlCierre`, que la Caja de la app lee en su rama `MOTOR`.
                "SQL_MOTOR_OBLIGA",
                // Hito 3 (D-2): la venta del motor que aparta su cuenta, para las consultas de Mesas y «Pedidos por pagar».
                "SQL_MOTOR_CERCA_LA_CUENTA",
                // Bloque 2 · T1: el chip en el dominio (el sobre del banco, lo que se le entrega a la tarjeta y su evidencia).
                "CampoDelBanco", "RespuestaDelBanco", "entrega", "EntregaAlChip", "TipoDeCriptograma", "RegresoDelChip",
                "EvidenciaDelChip", "EvidenciaCapturada", "CausaDelChip",
                // Bloque 2 · T2: lo que dice la tarjeta del NIP y su marca por AID, que `:motorlab` usa (veredicto movido de allá).
                "VeredictoDelNip", "veredictoDelNip", "metodoDelNip", "marcaPorAid",
            ),
            publicas,
        )
    }

    /** v4 (k): `Libreta.sobre` y `Libreta.recuperarSinMotor` son miembros (la lista de arriba sólo lee el primer nivel). */
    @Test fun `la guardia ve sobre y recuperarSinMotor como miembros`() {
        assertTrue("Libreta.sobre", "sobre" in publicos(Class.forName("com.avoqado.cobropropio.libreta.Libreta\$Companion")))
        assertTrue("Libreta.recuperarSinMotor", "recuperarSinMotor" in publicos(Class.forName("com.avoqado.cobropropio.libreta.Libreta")))
    }

    /** Task 10 (C4): `abrir` público es el de producción y el del laboratorio, con su compuerta; el del reloj sigue `internal`. */
    @Test fun `Libreta abrir publico es el de produccion y el del laboratorio`() {
        val firmas = Class.forName("com.avoqado.cobropropio.libreta.Libreta\$Companion").declaredMethods
            .filter { it.name == "abrir" && Modifier.isPublic(it.modifiers) && !it.isSynthetic }
            .map { m -> m.parameterTypes.map { it.simpleName } }.toSet()
        assertEquals(setOf(listOf("Context"), listOf("Context", "String", "Function2")), firmas)
    }

    /**
     * Las líneas de [f] que empiezan fuera de toda llave y paréntesis, sin su sangría. Las líneas de comentario y lo que va
     * después de ` // ` no cuentan para la profundidad. Si la cuenta se pierde (baja de cero, o el archivo no cierra en cero:
     * p. ej. una llave suelta en una cadena), truena: la guardia no sabe leer ese archivo.
     */
    private fun primerNivel(f: File): List<String> {
        var nivel = 0
        val fuera = mutableListOf<String>()
        for (linea in f.readLines()) {
            val t = linea.trim()
            if (nivel == 0) fuera += t
            if (t.startsWith("*") || t.startsWith("/*") || t.startsWith("//")) continue
            val codigo = linea.substringBefore(" // ")
            nivel += codigo.count { it == '{' || it == '(' } - codigo.count { it == '}' || it == ')' }
            assertTrue("${f.name}: la cuenta de llaves bajó de cero", nivel >= 0)
        }
        assertEquals("${f.name}: la cuenta de llaves no cierra", 0, nivel)
        return fuera
    }

    /**
     * Lo que Java ve PÚBLICO de [c]: métodos y campos públicos y no sintéticos. Ola final, 2ª parte (Codex r22): un `internal`
     * deja en la JVM un accesor público con sufijo (`getTags$cobropropio_debug`) que Java sí llama, así que ya NO se ignoran los
     * nombres con `$`: se cuentan con el nombre sin el sufijo. Sólo `@JvmSynthetic` los saca de aquí.
     */
    private fun publicos(c: Class<*>) = (c.declaredMethods.map { it.name to it.modifiers to it.isSynthetic } +
        c.declaredFields.map { it.name to it.modifiers to it.isSynthetic })
        .filter { (nm, sintetico) -> Modifier.isPublic(nm.second) && !sintetico }.map { it.first.first.substringBefore('$') }.toSet()

    /**
     * Ola final · 2 (Codex r21): ningún miembro PÚBLICO entrega la banda (tag 57), el PAN completo, el criptograma ni material
     * de llaves. Por nombre, para que nadie los vuelva a abrir sin darse cuenta; y la lista exacta de lo público de cada clase
     * que los guarda, para que un miembro nuevo también pase por aquí. El constructor de `Lectura` sigue público: es el borde
     * contra el que la fase 3 escribe el lector de la PAX desde `:app`.
     */
    @Test fun `nada publico entrega la tarjeta ni las llaves`() {
        val lectura = Class.forName("com.avoqado.cobropropio.dominio.Lectura")
        val material = Class.forName("com.avoqado.cobropropio.blumon.MaterialDukpt")
        val cuerpo = Class.forName("com.avoqado.cobropropio.blumon.CuerpoDeBlumon")
        for ((clase, cerrados) in listOf(
            lectura to listOf("getTags", "pan", "huellaDeLectura"),
            material to listOf("getIpek"),
            cuerpo to listOf("comoRequestBody"),
        )) for (m in cerrados) assertTrue("${clase.simpleName}.$m es público", m !in publicos(clase))

        assertEquals(setOf("getKernel", "getEntrada", "getResultado", "getCodigoKernel", "getCvm", "bin", "ultimos4", "paisEmisor", "toString"),
            publicos(lectura))
        assertEquals(setOf("getKsnBase", "getContador", "toString"), publicos(material))
        assertEquals(setOf("conMotivoDeReverso", "toString"), publicos(cuerpo) - "Companion") // el campo del `internal companion`
        assertTrue("el constructor de Lectura dejó de ser público", lectura.constructors.any { Modifier.isPublic(it.modifiers) })

        // 2ª parte: las otras clases que guardan el token, la credencial Basic, la IPEK, la llave derivada o la banda cifrada.
        for ((nombre, cerrados) in listOf(
            "com.avoqado.cobropropio.cripto.Dukpt" to listOf("llaveDeTransaccion", "cifrarTrack2", "llaveDeDatos", "tdes", "getCEROS", "CEROS"),
            // 3ª parte (Codex r23): los `internal` que Java todavía veía.
            "com.avoqado.cobropropio.motor.MotorDeCobro" to listOf("renovarElToken", "tokenVencido"),
            "com.avoqado.cobropropio.red.EnvioUnico" to listOf("getBase"),
            "com.avoqado.cobropropio.red.Respuesta\$Http" to listOf("apariciones"),
            "com.avoqado.cobropropio.blumon.TokenDeBlumon" to listOf("getValor", "valor"),
            // 4ª parte (R24-4): la huella recibe el PAN y el criptograma; sólo el motor la llama.
            "com.avoqado.cobropropio.privacidad.HuellaHmac" to listOf("de"),
            // 4ª parte · 6: el cliente HTTP del SERVIDOR lleva el JWT de las llamadas en curso.
            "com.avoqado.cobropropio.servidor.ReversoDelServidorHttp" to listOf("getCliente", "cliente"),
            "com.avoqado.cobropropio.blumon.CredencialDelCliente" to listOf("getUsuario", "getContrasena", "usuario", "contrasena"),
            "com.avoqado.cobropropio.blumon.MaterialDeSesion" to listOf("usar", "ipek", "ksn"),
            "com.avoqado.cobropropio.blumon.SesionBlumon" to listOf("getToken", "token"),
            "com.avoqado.cobropropio.blumon.CuerpoCongelado" to listOf("getToken", "getCuerpo", "token", "cuerpo"),
            "com.avoqado.cobropropio.blumon.CuerpoDeBlumon" to listOf("json"),
            "com.avoqado.cobropropio.dominio.Lectura" to listOf("tags"),
            "com.avoqado.cobropropio.blumon.MaterialDukpt" to listOf("ipek"),
            // Fase 3, bloque 1 (A3): con la base, cualquiera escribe una fila sin pasar por el motor.
            "com.avoqado.cobropropio.libreta.Libreta" to listOf("getDb", "db"),
            "com.avoqado.cobropropio.libreta.LibretaDatabase\$Companion" to listOf("constructor"),
        )) {
            val clase = Class.forName(nombre)
            for (m in cerrados) assertTrue("${clase.simpleName}.$m lo ve Java", m !in publicos(clase))
        }

        // 3ª parte: `renovarToken` sigue en la interfaz pública, pero entrega el token opaco (en la JVM un `suspend` regresa `Object`,
        // así que se lee su declaración en el fuente).
        val renovar = File(raiz, "blumon/PuertoBlumon.kt").readLines().single { "fun renovarToken(" in it }
        assertTrue(renovar, renovar.trim() == "suspend fun renovarToken(espera: Duration): TokenDeBlumon?")

        // 4ª parte (R24-4): el puerto de huellas se cerró. `HuellaHmac` es final y el motor la pide a ella, no a una interfaz que
        // cualquiera implemente (y que recibiría el PAN y el criptograma, y escribiría lo que quisiera en la libreta).
        val hmac = Class.forName("com.avoqado.cobropropio.privacidad.HuellaHmac")
        assertTrue("HuellaHmac dejó de ser final", Modifier.isFinal(hmac.modifiers))
        val motor = Class.forName("com.avoqado.cobropropio.motor.MotorDeCobro")
        assertTrue("el motor no recibe HuellaHmac", motor.constructors.filter { Modifier.isPublic(it.modifiers) }.all { hmac in it.parameterTypes })
        assertTrue("sobra el puerto HuellaDeTarjeta", runCatching { Class.forName("com.avoqado.cobropropio.privacidad.HuellaDeTarjeta") }.isFailure)

        // `ArmadoDelMensaje` (arma la banda y cifra con la IPEK) es `internal`: en la JVM sigue siendo pública, así que se lee
        // su declaración en el fuente.
        val declaracion = File(raiz, "blumon/ArmadoDelMensaje.kt").readLines().single { "class ArmadoDelMensaje(" in it }
        assertTrue(declaracion, declaracion.startsWith("internal class ArmadoDelMensaje("))
    }
}
