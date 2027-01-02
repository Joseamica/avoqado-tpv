package com.jaac.avoqado_tpv.features.tables.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.jaac.avoqado_tpv.core.data.network.textoDePermiso
import com.jaac.avoqado_tpv.features.permissions.di.PermissionsEntryPoint
import dagger.hilt.android.EntryPointAccessors

/**
 * hz:3f9045b4:D3: por qué quien tiene la sesión no puede poner un cupón: los dos permisos que pide la ruta del SERVIDOR.
 * `null` = puede o no se sabe (como [com.jaac.avoqado_tpv.features.permissions.presentation.PermisoDeCobrar]): el SERVIDOR igual lo exige.
 */
internal fun motivoSinCupon(permisos: Set<String>?): String? {
    if (permisos == null) return null
    val falta = listOf("coupons:redeem", "discounts:apply").firstOrNull { it !in permisos } ?: return null
    return textoDePermiso(falta, "")
}

/** [motivoSinCupon] con la lista guardada, y al día al leerla. */
@Composable
internal fun rememberMotivoSinCupon(): String? {
    val context = LocalContext.current
    val repo = remember {
        EntryPointAccessors.fromApplication(context.applicationContext, PermissionsEntryPoint::class.java).permissionsRepository()
    }
    var motivo by remember { mutableStateOf(motivoSinCupon(repo.ultimaListaGuardada())) }
    LaunchedEffect(Unit) { motivo = motivoSinCupon(repo.getPermissions(forceRefresh = false).getOrNull()) }
    return motivo
}
