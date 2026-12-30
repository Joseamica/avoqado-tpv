package com.jaac.avoqado_tpv.features.ordering.data.repository

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.data.local.ReglasDeCaja
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.features.ordering.data.dto.ProductResponse
import com.jaac.avoqado_tpv.features.ordering.data.dto.ProductsResponse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal

class ProductRepositoryImplTest {
    private val apiService = mockk<ApiService>()
    private val reglas = mockk<ReglasDeCaja>(relaxed = true)
    private val repository = ProductRepositoryImpl(apiService, reglas)

    @Test
    fun `quick add preserves the master catalog governance explanation`() = runTest {
        coEvery { apiService.createQuickAddProduct("venue-1", any()) } returns errorResponse(
            422,
            """{"message":"Este producto debe crearse o activarse desde el Catálogo maestro.","code":"CATALOG_GOVERNANCE_REQUIRED"}""",
        )

        val result = repository.createQuickAddProduct(
            venueId = "venue-1",
            barcode = "000123",
            name = "Agua",
            price = BigDecimal("25.00"),
            categoryId = "category-1",
            trackInventory = false,
        )

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()?.message)
            .isEqualTo("Este producto debe crearse o activarse desde el Catálogo maestro.")
    }

    // Un producto escaneado con red lleva al carrito la hora del catálogo del SERVIDOR (raíz de la respuesta, S1) y su gtin.
    @Test
    fun `barcode copies the root catalogAt and the gtin to the product`() = runTest {
        coEvery { apiService.getProductByBarcode("venue-1", "7501055300075") } returns Response.success(
            Gson().fromJson(
                """{"message":"ok","correlationId":"x","catalogAt":"2026-10-20T18:00:00.000Z","data":{
                    "id":"p-1","name":"Agua","description":null,"price":25.0,"type":"SIMPLE","sku":"AGUA-1","gtin":"7501055300075",
                    "categoryId":"cat1","active":true,"displayOrder":1,"trackInventory":false,"inventoryMethod":null,"imageUrl":null,
                    "category":{"id":"cat1","name":"Bebidas","venueId":"venue-1","displayOrder":1,"active":true},
                    "inventory":null,"modifierGroups":[],"availableQuantity":null}}""",
                ProductResponse::class.java,
            ),
        )

        val product = repository.getProductByBarcode("venue-1", "7501055300075").getOrThrow()!!

        assertThat(product.catalogAt).isEqualTo("2026-10-20T18:00:00.000Z")
        assertThat(product.gtin).isEqualTo("7501055300075")
    }

    /** hz:2eb4740a:D13: los descuentos que se ponen solos bajan en la raíz del menú, con la marca de cuando SALIÓ la petición. */
    @Test
    fun `el menu guarda sus reglas con la marca tomada antes de pedirlo`() = runTest {
        val marca = ReglasDeCaja.Marca("3", 1, 2)
        every { reglas.marcaDeSalida() } returns marca
        val menu = Gson().fromJson(
            """{"message":"ok","correlationId":"x","catalogAt":"2026-12-29T18:00:00.000Z","automaticos":[{"id":"r1"}],"data":[]}""",
            ProductsResponse::class.java,
        )
        coEvery { apiService.getProducts("venue-1", null) } returns Response.success(menu)

        assertThat(repository.getProducts("venue-1").isSuccess).isTrue()

        coVerifyOrder {
            reglas.marcaDeSalida()
            apiService.getProducts("venue-1", null)
            reglas.guardar("venue-1", match { it.toString() == """[{"id":"r1"}]""" }, "2026-12-29T18:00:00.000Z", marca)
        }
    }

    @Test
    fun `un menu que no bajo deja las reglas como estaban`() = runTest {
        coEvery { apiService.getProducts("venue-1", null) } returns
            Response.error(500, "{}".toResponseBody("application/json".toMediaType())) andThenThrows IOException("sin red")

        repeat(2) { assertThat(repository.getProducts("venue-1").isFailure).isTrue() }

        coVerify(exactly = 0) { reglas.guardar(any(), any(), any(), any()) }
    }

    private fun errorResponse(status: Int, body: String): Response<ProductResponse> =
        Response.error(status, body.toResponseBody("application/json".toMediaType()))
}
