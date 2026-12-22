package com.avoqado.motorlab

import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.AttemptId
import com.avoqado.cobropropio.dominio.CausaDelChip
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.EventoDeCobro
import com.avoqado.cobropropio.dominio.Identidad
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.Medio
import com.avoqado.cobropropio.dominio.MotivoNoSalio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.dominio.Red
import com.avoqado.cobropropio.dominio.ResultadoDeLectura
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.IntentoEntity
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Bloque 4-L · L-d1: los textos, sin traducir y sin datos de la tarjeta ni de la identidad. */
class PantallaTest {
    private val folio = AttemptId.nuevo()
    private val base = IntentoEntity(folio.valor, Operacion.VENTA, VENUE, 2_537, false, "1", "S1", Ambiente.SANDBOX, "x", Origen.LOCAL_SIN_SOLICITUD)

    /** Centinelas en todo lo que NO debe salir: bin, últimos 4, país, id del pago, huellas, KSN, series, posId y comercio. */
    @Test fun `ni la pantalla ni el historial llevan datos de la tarjeta ni de la identidad`() {
        val secretos = listOf("987654", "4321", "0999", "PAGO-SECRETO", "HUELLA-T", "HUELLA-L", "FFFF9876543210E00000", "SERIEX77", "FISICAX77", "770077", "COMERCIO-X")
        val identidad = Identidad("COMERCIO-X", "770077", "FISICAX77", "SERIEX77", "A910S", "x", Ambiente.SANDBOX)
        val fila = base.copy(
            posId = "770077", serieBlumon = "SERIEX77", estado = EstadoDelIntento.APROBADO, operationNumber = 1, autorizacion = "A1",
            paymentId = "PAGO-SECRETO", marca = Marca.VISA, medio = Medio.CELULAR, bin = "987654", ultimos4 = "4321",
            paisEmisor = "0999", huellaTarjeta = "HUELLA-T", huellaLectura = "HUELLA-L", ksnBase = "FFFF9876543210E00000", enviadoEnMs = 1,
        )
        val textos = listOf(
            textoDelEvento(EventoDeCobro.Iniciado(folio, identidad, Operacion.VENTA, 100)),
            textoDelEvento(EventoDeCobro.Aprobado(1, "A1", "PAGO-SECRETO", Marca.VISA, Medio.CELULAR, "987654", "4321", "0999")),
            textoDeLaFila(LecturaDeFila.Fila(fila)),
            IdentidadTecleada("SERIEX77", "770077", "FISICAX77").toString(),
        )
        for (t in textos) for (s in secretos) assertFalse("«$s» en «$t»", s in t)
    }

    /** Sin libreta, sin fila e ilegible se dicen distinto; ninguno dice «no se cobró». `enviadoEnMs` es la marca de la libreta (C11). */
    @Test fun `sin fila guardada ilegible y fila con estado se dicen distinto`() {
        assertEquals("la libreta se lee cuando el motor esté armado", textoDeLaFila(LecturaDeFila.SinLibreta))
        assertEquals("sin fila guardada por el motor", textoDeLaFila(LecturaDeFila.SinFila))
        assertEquals("fila ILEGIBLE (FilaIlegible): por confirmar", textoDeLaFila(LecturaDeFila.Ilegible("FilaIlegible")))
        assertEquals("fila ANOTADO · reverso NINGUNO · reporte NO_APLICA · sin envío anotado", textoDeLaFila(LecturaDeFila.Fila(base)))
        assertEquals(
            "fila NO_SALIO (INTERRUMPIDO) · reverso NINGUNO · reporte NO_APLICA · envío anotado en la libreta",
            textoDeLaFila(LecturaDeFila.Fila(base.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.INTERRUMPIDO, enviadoEnMs = 5))),
        )
    }

    @Test fun `s7 la fila ensena entrada, cierreDelChip y lectorCierre sin valores`() {
        val fila = base.copy(
            estado = EstadoDelIntento.APROBADO, enviadoEnMs = 5, entrada = Entrada.CHIP, cierreDelChip = "COMPLETA|OK:TC",
            lectorCierre = Cierre.ACREDITADO, bin = "987654", ultimos4 = "4321",
        )
        assertEquals(
            "fila APROBADO · reverso NINGUNO · reporte NO_APLICA · entrada CHIP · cierre del chip COMPLETA|OK:TC · " +
                "cierre del lector ACREDITADO · envío anotado en la libreta",
            textoDeLaFila(LecturaDeFila.Fila(fila)),
        )
    }

    /** De contado, el texto entero ya lo fijan `s7` y el de «sin fila guardada…». */
    @Test fun `msi21 la fila dice a cuantos meses fue y de contado no dice nada`() {
        fun texto(meses: Int?) = textoDeLaFila(
            LecturaDeFila.Fila(base.copy(estado = EstadoDelIntento.NO_SALIO, motivoNoSalio = MotivoNoSalio.INTERRUMPIDO, enviadoEnMs = 5, meses = meses)),
        )
        assertEquals(
            "fila NO_SALIO (INTERRUMPIDO) · a 3 meses · reverso NINGUNO · reporte NO_APLICA · envío anotado en la libreta",
            texto(3),
        )
        assertFalse(texto(null), "meses" in texto(null))
    }

    @Test fun `el importe se lee en pesos y solo hasta cien`() {
        assertEquals(2_537L, centavosDe(" 25.37 "))
        assertEquals(10_000L, centavosDe("100.00"))
        assertEquals(1L, centavosDe("0.01"))
        for (malo in listOf("", "0", "100.01", "25,37", "-5", "25.375", "abc")) assertNull(malo, centavosDe(malo))
        assertEquals("\$25.30", pesos(2_530))
    }

    /** Un solo decimal son decenas de centavos: «10.5» es $10.50, nunca $10.05. */
    @Test fun `un decimal es de decenas de centavos`() {
        assertEquals(1_050L, centavosDe("10.5"))
        assertEquals(50L, centavosDe("0.5"))
    }

    /** Cada cierre se dice TAL CUAL y distinto (Ruling 8): el reposo de las tandas exige «lector cerrado», y sólo ACREDITADO lo dice. */
    @Test fun `el informe dice su cierre tal cual`() {
        fun texto(causa: Causa, cierre: Cierre, fallas: List<String> = emptyList(), error: String? = null) =
            textoDelInforme(Informe(folio, causa, null, null, null, null, null, null, emptySet(), cierre, fallas, error))
        assertEquals("lector: LEIDA · este intento no abrió el lector", texto(Causa.LEIDA, Cierre.NO_SE_ABRIO))
        assertEquals("lector: LEIDA · lector cerrado", texto(Causa.LEIDA, Cierre.ACREDITADO))
        assertEquals(
            "lector: LEIDA · cierre del lector sin acreditar: PICC, KERNEL",
            texto(Causa.LEIDA, Cierre.SIN_ACREDITAR, listOf("PICC", "KERNEL")),
        )
        assertEquals(
            "lector: ERROR · este intento no abrió el lector · error IllegalStateException",
            texto(Causa.ERROR, Cierre.NO_SE_ABRIO, error = "IllegalStateException"),
        )
    }

    /** La entrada va después de la marca; sin entrada (no se leyó tarjeta) no se menciona. */
    @Test fun `el informe ensena la entrada`() {
        fun texto(entrada: Entrada?) = textoDelInforme(
            Informe(folio, Causa.LEIDA, 0, Marca.VISA, entrada, null, null, null, emptySet(), Cierre.ACREDITADO, emptyList(), null),
        )
        assertTrue(" · entrada SIN_CONTACTO" in texto(Entrada.SIN_CONTACTO))
        assertFalse("entrada" in texto(null))
    }

    /** La lectura seca, igual: sin entrada (nadie acercó la tarjeta y venció el sondeo) no dice «Entrada: —». */
    @Test fun `la lectura seca ensena la entrada solo si la hay`() {
        fun texto(entrada: Entrada?) = describir(
            ResultadoDeLectura.Vencida(Cierre.ACREDITADO),
            Informe(folio, Causa.LEIDA, 0, Marca.VISA, entrada, null, null, null, emptySet(), Cierre.ACREDITADO, emptyList(), null),
        )
        assertTrue(texto(Entrada.SIN_CONTACTO), "Marca: VISA · Entrada: SIN_CONTACTO · kernel:" in texto(Entrada.SIN_CONTACTO))
        assertTrue(texto(null), "Marca: VISA · kernel:" in texto(null))
        assertFalse(texto(null), "Entrada" in texto(null))
    }

    /** La causa sólo la trae una lectura por chip. */
    @Test fun `la lectura seca dice por que se corto el chip`() {
        fun texto(causa: CausaDelChip?) = describir(ResultadoDeLectura.Cortada(-2, Cierre.ACREDITADO, causa), null).lines()[1]
        assertEquals("Resultado: Cortada (código -2 · TARJETA_RETIRADA)", texto(CausaDelChip.TARJETA_RETIRADA))
        assertEquals("Resultado: Cortada (código -2)", texto(null))
    }

    /** El informe lo arma el lector de verdad con una tarjeta de mentira; los tiempos, a mano, para el texto exacto. */
    @Test fun `s3 el informe de chip ensena tiempos, tags presentes y evidencia sin valores`() {
        val pax = PaxDeMentira().apply {
            codigoDeContacto = 0
            ambos = { ranura = { true }; Gano.CHIP }
        }
        val lector = LectorPax(pax, object : Red { override fun hayRed() = true })
        val texto = runBlocking { leerEnSecoConChip(lector, folio, ModoDeCierre.APROBADO_DE_MENTIRA, 0) }
        val valores = pax.tagsDelChip.values.filter { it.size >= 3 }.map { v -> v.joinToString("") { "%02X".format(it) } } +
            "5555555555554444" + ARPC_DE_MENTIRA + AUTORIZACION_DE_MENTIRA
        assertEquals(texto, emptyList<String>(), valores.filter { texto.contains(it, ignoreCase = true) })
        assertFalse("sin el folio", folio.valor in texto)
        val tags = texto.lines().single { it.startsWith("Tags que vinieron: ") }.substringAfter(": ").split(" ")
        assertEquals(pax.tagsDelChip.keys.map { "%X".format(it) }.toSet(), tags.toSet())
        assertTrue(texto, "\nEvidencia: COMPLETA|OK:TC\nTiempos: reserva " in texto)
        val nota = textoDelInforme(lector.informes.value!!)
        assertTrue(nota, " · lector cerrado · evidencia COMPLETA|OK:TC · Tiempos: reserva " in nota)
        assertEquals(nota, emptyList<String>(), valores.filter { nota.contains(it, ignoreCase = true) })

        assertEquals(
            "Tiempos: reserva 344 ms (arranque 300 ms · consulta 4 ms · preparación 40 ms) · desde la lectura: 12 consultas · " +
                "hueco máximo 110 ms · cargas 5 ms · hasta la segunda generación 9 ms",
            textoDeLosTiempos(TiemposDelChip(344, 4, 40, 12, 110, 5, 9, 300)),
        )
        assertEquals(
            "Tiempos: reserva 4 ms (arranque — · consulta 4 ms · preparación —) · desde la lectura: 0 consultas · hueco máximo — · " +
                "cargas — · hasta la segunda generación —",
            textoDeLosTiempos(TiemposDelChip(4, 4)),
        )
    }

    /** Sin folios: sólo el nombre del aviso. El vigía corto se dice sólo si está puesto. */
    @Test fun `s3b la cabecera dice el aviso, si va solo por antena y si el lector esta colgado`() {
        val avisos = listOf(
            AvisoDelLector.Nada to "Nada",
            AvisoDelLector.PideNip(folio, 2) to "PideNip 2",
            AvisoDelLector.NoRetiresLaTarjeta(folio) to "NoRetiresLaTarjeta",
            AvisoDelLector.MeteOtraVez(folio) to "No se leyó el chip. Saca la tarjeta y métela otra vez.",
            AvisoDelLector.RetiraLaTarjeta(folio) to "RetiraLaTarjeta",
            AvisoDelLector.RetiraLaAnterior(folio) to "RetiraLaAnterior",
        )
        for ((aviso, texto) in avisos) {
            assertEquals("Lector · aviso: $texto · sólo antena: no · colgado: no", textoDelLector(aviso, soloAntena = false, colgado = false, vigiaCorto = false))
        }
        for ((colgado, dice) in listOf(false to "no", true to "sí")) {
            assertEquals(
                "Lector · aviso: Nada · sólo antena: ${if (colgado) "no" else "sí"} · colgado: $dice · vigía corto",
                textoDelLector(AvisoDelLector.Nada, soloAntena = !colgado, colgado = colgado, vigiaCorto = true),
            )
        }
    }

    /** El hallazgo de T5 (L-d2): en reposo, la cabeza (y su «red: sí/no») se repinta en cada latido, aunque el carril no publique. */
    @Test fun `cada latido repinta aunque el carril no publique`() = runBlocking {
        val veces = momentosDePintar(flowOf(Situacion()), flowOf("Libreta: sin leer"), flowOf(Unit, Unit)).toList()
        assertEquals(3, veces.size) // una por el carril y una por cada latido
    }

    /** La cabeza se pinta en el hilo de la pantalla: si Android dejara de contestar por la red, no se vería el lector colgado. */
    @Test fun `la cabeza no le pregunta la red a Android`() {
        val fuente = File("src/main/java/com/avoqado/motorlab/AppDelLaboratorio.kt").readText()
        val cuerpo = fuente.substringAfter("fun cabecera()").substringBefore("\n}")
        assertTrue(cuerpo, "textoDelLector(" in cuerpo) // se recortó el cuerpo de verdad
        assertFalse(cuerpo, "hayRed()" in cuerpo)
        // Y alguien sí la pregunta: sin el bucle de `onCreate`, la cabeza diría «sin leer» para siempre.
        val arranque = fuente.substringAfter("override fun onCreate()").substringBefore("\n    }")
        assertTrue(arranque, "preguntar()" in arranque)
    }
}
