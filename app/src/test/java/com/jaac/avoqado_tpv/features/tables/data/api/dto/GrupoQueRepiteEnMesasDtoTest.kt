package com.jaac.avoqado_tpv.features.tables.data.api.dto

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.jaac.avoqado_tpv.core.data.local.ProductoGuardado
import com.jaac.avoqado_tpv.features.tables.data.toMenuProduct
import com.jaac.avoqado_tpv.features.tables.presentation.aMenuDeMesas
import com.jaac.avoqado_tpv.features.tables.presentation.indicacionDelGrupo
import org.junit.Test
import java.math.BigDecimal

/**
 * hz:5fad4f26:D12. El catálogo de Mesas (`GET tpv/venues/{venueId}/products`, con Gson real como `NetworkModule`) lee las reglas del
 * grupo que ya lee «Cobrar»: mínimo, máximo, `allowMultiple`/`allowRepeat` y el `maxQuantity` de cada opción. Y el menú guardado en la
 * terminal (Mesas sin red, D86) las conserva.
 */
class GrupoQueRepiteEnMesasDtoTest {

    private val gson = Gson()

    private fun catalogo(grupo: String) = """{"message":"ok","data":[{
        "id":"p1","name":"Tacos","price":50.0,"categoryId":"c1","active":true,
        "modifierGroups":[{"group":$grupo}]
    }]}"""

    private fun mesas(json: String) = gson.fromJson(json, ProductsCatalogResponse::class.java).data.map { it.toMenuProduct() }

    @Test fun `un grupo con repetir llega con su minimo, su tope y el maxQuantity de cada opcion`() {
        val grupo = mesas(
            catalogo(
                """{"id":"g1","name":"Salsas","required":true,"minSelections":2,"maxSelections":4,"allowMultiple":true,"allowRepeat":true,
                    "modifiers":[{"id":"m1","name":"Verde","price":10.0,"maxQuantity":3},{"id":"m2","name":"Roja","price":0}]}""",
            ),
        ).single().modifierGroups.single()
        assertThat(grupo.minSelections).isEqualTo(2)
        assertThat(grupo.maxSelections).isEqualTo(4)
        assertThat(grupo.allowMultiple).isTrue()
        assertThat(grupo.allowRepeat).isTrue()
        assertThat(grupo.isSingleChoice).isFalse()
        assertThat(grupo.modifiers.map { it.maxQuantity }).containsExactly(3, null).inOrder()
        assertThat(grupo.modifiers.first().price).isEqualToIgnoringScale(BigDecimal("10.00"))
        assertThat(indicacionDelGrupo(grupo)).isEqualTo("Elige de 2 a 4 (puedes repetir)")
    }

    @Test fun `allowMultiple false es radio aunque el servidor no mande type`() {
        val grupo = mesas(catalogo("""{"id":"g1","name":"Término","required":true,"allowMultiple":false,"modifiers":[{"id":"m1","name":"Medio","price":0}]}"""))
            .single().modifierGroups.single()
        assertThat(grupo.isSingleChoice).isTrue()
        assertThat(indicacionDelGrupo(grupo)).isNull()
    }

    @Test fun `un servidor viejo sin las reglas se lee como antes - casillas, sin minimo de mas ni repetir`() {
        val grupo = mesas(catalogo("""{"id":"g1","name":"Extras","required":false,"modifiers":[{"id":"m1","name":"Queso","price":5}]}"""))
            .single().modifierGroups.single()
        assertThat(grupo.type).isNull()
        assertThat(grupo.isSingleChoice).isFalse()
        assertThat(grupo.minSelections).isNull()
        assertThat(grupo.maxSelections).isNull()
        assertThat(grupo.allowRepeat).isFalse()
        assertThat(grupo.modifiers.single().maxQuantity).isNull()
    }

    @Test fun `el menu guardado en la terminal conserva las reglas del grupo para Mesas sin red`() {
        val guardado = ProductoGuardado(
            id = "p1", nombre = "Tacos", precio = BigDecimal("50.00"), categoriaId = "c1", categoriaNombre = "Comida",
            categoriaColor = null, imagenUrl = null, familia = null,
            grupos = listOf(
                ProductoGuardado.Grupo(
                    id = "g1", nombre = "Salsas", tipo = "MULTIPLE_CHOICE", obligatorio = true,
                    extras = listOf(ProductoGuardado.Extra("m1", "Verde", BigDecimal("10.00"), tope = 3)),
                    minimo = 2, maximo = null, varias = true, repetir = true,
                ),
            ),
        )
        val grupo = guardado.aMenuDeMesas().modifierGroups.single()
        assertThat(grupo.minSelections).isEqualTo(2)
        assertThat(grupo.allowMultiple).isTrue()
        assertThat(grupo.allowRepeat).isTrue()
        assertThat(grupo.modifiers.single().maxQuantity).isEqualTo(3)
    }
}
