package com.jaac.avoqado_tpv.features.tables.presentation

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailItem
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.math.BigDecimal

/** hz:97eaf58b:D2: en «Por producto», lo regalado sale con «Cortesía» y $0.00, y no hay qué tocar; lo demás sale a su precio. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class PorProductoConCortesiaTest {

    private fun nodos(item: OrderDetailItem, precio: BigDecimal = item.total): List<SemanticsNode> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { MaterialTheme { SelectableItemRow(item = item, precio = precio, selected = false, onToggle = {}) } }
        shadowOf(Looper.getMainLooper()).idle()
        fun aplanar(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::aplanar)
        return aplanar((vistaDeCompose(activity.window.decorView) as RootForTest).semanticsOwner.rootSemanticsNode)
    }

    private fun vistaDeCompose(view: View): View? = when {
        view is ViewRootForTest -> view
        view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { vistaDeCompose(view.getChildAt(it)) }
        else -> null
    }

    private fun List<SemanticsNode>.textos() = flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
    private fun List<SemanticsNode>.seTocan() = count { it.config.getOrNull(SemanticsActions.OnClick) != null }

    private val pan = OrderDetailItem(id = "pan", productName = "Pan", total = BigDecimal("10.00"))

    @Test
    fun lo_regalado_sale_en_cero_con_su_etiqueta_y_no_se_puede_elegir() {
        val fila = nodos(pan.copy(isCortesia = true))
        assertThat(fila.textos()).containsExactly("1× Pan", "Cortesía", "$0.00")
        assertThat(fila.seTocan()).isEqualTo(0)
    }

    @Test
    fun lo_que_si_se_cobra_sale_a_su_precio_y_se_elige() {
        val fila = nodos(pan)
        assertThat(fila.textos()).containsExactly("1× Pan", "$10.00")
        assertThat(fila.seTocan()).isEqualTo(1)
    }

    /** hz:2c97a6ba:D1: con 10 % en la cuenta, el renglón dice lo que se va a cobrar por él. */
    @Test
    fun con_descuento_sale_lo_que_paga_y_no_su_precio_de_lista() {
        assertThat(nodos(pan, precio = BigDecimal("9.00")).textos()).containsExactly("1× Pan", "$9.00")
    }
}
