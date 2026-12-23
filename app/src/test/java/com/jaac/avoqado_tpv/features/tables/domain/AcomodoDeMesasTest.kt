package com.jaac.avoqado_tpv.features.tables.domain

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import org.junit.Test
import kotlin.random.Random

/** hz:9a3fa1e1:D4: en el plano de la terminal ninguna mesa tapa a otra. */
class AcomodoDeMesasTest {

    private fun mesa(id: String, x: Float, y: Float, forma: String = "SQUARE", giro: Int = 0) =
        DiningTable(id = id, number = id, positionX = x, positionY = y, shape = forma, rotation = giro)

    private fun Acomodo.revisar(ancho: Float, cuantas: Int, caso: String = "") {
        val lista = lugares.entries.toList()
        assertWithMessage(caso).that(lista).hasSize(cuantas)
        lista.forEachIndexed { i, (id, a) ->
            assertWithMessage("$caso: $id se sale de lo ancho").that(a.x >= 0f && a.x + a.ancho <= ancho + 0.02f).isTrue()
            assertWithMessage("$caso: $id se sale de lo alto").that(a.y >= 0f && a.y + a.alto <= alto + 0.02f).isTrue()
            lista.drop(i + 1).forEach { (otra, b) ->
                val encimadas = a.x < b.x + b.ancho && b.x < a.x + a.ancho && a.y < b.y + b.alto && b.y < a.y + a.alto
                assertWithMessage("$caso: $id tapa a $otra").that(encimadas).isFalse()
            }
        }
    }

    @Test
    fun `cada mesa va en su lugar y solo la encimada se corre, lo minimo`() {
        val acomodo = acomodarMesas(
            listOf(
                mesa("M1", 0.10f, 0.20f),
                mesa("M3", 0.50f, 0.20f),
                mesa("M4", 0.70f, 0.20f, forma = "ROUND"),
                mesa("M9", 0.40f, 0.80f, forma = "RECTANGLE", giro = 90),
                mesa("M13", 0.85f, 0.30f, forma = "RECTANGLE"),
            ),
            ancho = 360f,
            alto = 540f,
        )

        fun lugar(id: String) = acomodo.lugares.getValue(id).let { listOf(it.x, it.y, it.ancho, it.alto).map { n -> Math.round(n) } }
        assertThat(lugar("M1")).containsExactly(4, 76, 64, 64).inOrder()
        assertThat(lugar("M3")).containsExactly(148, 76, 64, 64).inOrder()
        assertThat(lugar("M4")).containsExactly(216, 72, 72, 72).inOrder()
        // La larga girada va parada.
        assertThat(lugar("M9")).containsExactly(112, 384, 64, 96).inOrder()
        // M4 la taparía: baja 18 dp y queda justo debajo.
        assertThat(lugar("M13")).containsExactly(258, 148, 96, 64).inOrder()
        assertThat(acomodo.alto).isEqualTo(540f)
        acomodo.revisar(ancho = 360f, cuantas = 5)
    }

    @Test
    fun `cinco mesas seguidas caben en su renglon sin moverse`() {
        val fila = (0 until 5).map { mesa("M$it", x = (4 + 8 * it) / 40f, y = 0.5f) } // cada 8 cuadros del editor
        val acomodo = acomodarMesas(fila, ancho = 344f, alto = 516f)

        assertThat(acomodo.lugares.values.map { it.y }.distinct()).containsExactly(226f)
        assertThat(acomodo.lugares.values.map { it.x }).isInStrictOrder()
        acomodo.revisar(ancho = 344f, cuantas = 5)
    }

    @Test
    fun `una fila apretada queda en zigzag y cada una sigue sobre su columna`() {
        val fila = (0 until 7).map { mesa("M$it", x = (3 + 5.5f * it) / 40f, y = 0.5f) }
        val acomodo = acomodarMesas(fila, ancho = 344f, alto = 516f)

        acomodo.revisar(ancho = 344f, cuantas = 7)
        fila.forEach { mesa ->
            val centro = acomodo.lugares.getValue(mesa.id).let { it.x + it.ancho / 2 }
            assertWithMessage(mesa.id).that(kotlin.math.abs(centro - mesa.positionX!! * 344f)).isLessThan(33f)
        }
    }

    @Test
    fun `la larga se dibuja parada o acostada como la dejo el DUENO`() {
        fun lados(m: DiningTable) = acomodarMesas(listOf(m), 344f, 516f).lugares.getValue(m.id).let { it.ancho to it.alto }
        val larga = mesa("L", 0.5f, 0.5f, forma = "RECTANGLE")

        assertThat(lados(larga)).isEqualTo(96f to 64f)
        assertThat(lados(larga.copy(rotation = 90))).isEqualTo(64f to 96f)
        assertThat(lados(larga.copy(rotation = 270))).isEqualTo(64f to 96f)
        assertThat(lados(larga.copy(rotation = 180))).isEqualTo(96f to 64f)
        // La estiró hacia abajo en el editor: 4 cuadros de ancho por 8 de alto en un área de 40 × 25.
        val estirada = larga.copy(width = 4 / 40f, height = 8 / 25f)
        assertThat(lados(estirada)).isEqualTo(64f to 96f)
        assertThat(lados(estirada.copy(rotation = 90))).isEqualTo(96f to 64f)
        // 0.2 de lo ancho son 8 cuadros y 0.3 de lo alto, 7.5: sigue siendo más ancha que alta.
        assertThat(lados(larga.copy(width = 0.2f, height = 0.3f))).isEqualTo(96f to 64f)
        assertThat(lados(larga.copy(width = 0.2f, height = 0.3f, areaFloorShape = "TALL"))).isEqualTo(64f to 96f)
    }

    @Test
    fun `si no caben en lo visible siguen hacia abajo`() {
        val todasJuntas = (1..40).map { mesa("M$it", 0.5f, 0.5f) }
        val acomodo = acomodarMesas(todasJuntas, ancho = 344f, alto = 516f)

        assertThat(acomodo.alto).isGreaterThan(516f)
        acomodo.revisar(ancho = 344f, cuantas = 40, caso = "todas en el mismo punto")
    }

    @Test
    fun `nunca se enciman ni se salen, con cualquier plano`() {
        repeat(200) { semilla ->
            val azar = Random(semilla)
            val mesas = (1..azar.nextInt(1, 45)).map {
                mesa(
                    id = "M$it",
                    x = azar.nextFloat() * 1.2f - 0.1f, // también guardadas fuera del área
                    y = azar.nextFloat() * 1.2f - 0.1f,
                    forma = listOf("SQUARE", "ROUND", "RECTANGLE").random(azar),
                    giro = listOf(0, 45, 90, 180, 270, -90).random(azar),
                )
            }
            acomodarMesas(mesas, ancho = 344f, alto = 200f + azar.nextInt(400)).revisar(344f, mesas.size, caso = "semilla $semilla")
        }
    }

    @Test
    fun `una mesa sin posicion no ocupa lugar y un area vacia mide lo visible`() {
        assertThat(acomodarMesas(listOf(DiningTable(id = "s", number = "S")), 344f, 516f)).isEqualTo(Acomodo(emptyMap(), 516f))
    }
}
