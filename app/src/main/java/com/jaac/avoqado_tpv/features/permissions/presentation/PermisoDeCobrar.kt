package com.jaac.avoqado_tpv.features.permissions.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.jaac.avoqado_tpv.features.permissions.di.PermissionsEntryPoint
import dagger.hilt.android.EntryPointAccessors

/**
 * D8 (hz:1d10e3f9:D8, founder «A», 4-dic): sin «Cobrar» (`payments:create`) el cobro sale apagado ANTES de pedir la tarjeta,
 * con la razón a la vista. Antes la terminal pedía la tarjeta, el banco aprobaba y el SERVIDOR rechazaba el registro.
 *
 * Decide con la lista de permisos EFECTIVOS que calculó el SERVIDOR (`PermissionsRepository`, guardada y válida sin red), nunca
 * con el puesto. Sin lista conocida no se apaga nada: el SERVIDOR registra igual una tarjeta ya aprobada y avisa al dueño.
 */
object PermisoDeCobrar {
    const val PERMISO = "payments:create"
    const val MOTIVO = "Tu puesto no puede cobrar. Pide a alguien con el permiso «Cobrar» que cobre."
    const val INSIGNIA = "Sin permiso «Cobrar»"

    /** `null` = puede cobrar o no se sabe; el [MOTIVO] si la lista dice que no. */
    fun motivo(permisos: Set<String>?): String? = if (permisos != null && PERMISO !in permisos) MOTIVO else null
}

/** El [PermisoDeCobrar.motivo] de quien tiene la sesión: arranca con la lista guardada (Codex r2 #5) y se pone al día al leerla. */
@Composable
fun rememberMotivoSinPermisoDeCobrar(): String? {
    val context = LocalContext.current
    val repo = remember {
        EntryPointAccessors.fromApplication(context.applicationContext, PermissionsEntryPoint::class.java).permissionsRepository()
    }
    var motivo by remember { mutableStateOf(PermisoDeCobrar.motivo(repo.ultimaListaGuardada())) }
    LaunchedEffect(Unit) { motivo = PermisoDeCobrar.motivo(repo.getPermissions(forceRefresh = false).getOrNull()) }
    return motivo
}
