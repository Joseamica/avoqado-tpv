package com.jaac.avoqado_tpv.features.cobropropio

import android.content.Context
import android.content.Intent
import android.os.Process

/**
 * Bloque 2: vuelve a abrir la app en un proceso nuevo, como el comando RESTART (`CommandExecutor`). El lector colgado vive en este proceso:
 * sin matarlo, cerrar la app y abrirla no lo suelta.
 */
internal fun reiniciarLaApp(context: Context, matar: () -> Unit = { Process.killProcess(Process.myPid()) }) {
    context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
        context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    matar()
}
