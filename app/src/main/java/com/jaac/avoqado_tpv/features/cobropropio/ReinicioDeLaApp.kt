package com.jaac.avoqado_tpv.features.cobropropio

import android.content.Context
import android.content.Intent
import android.os.Process

/**
 * Bloque 2: vuelve a abrir la app en un proceso nuevo, como el comando RESTART (`CommandExecutor`). El lector colgado vive en este proceso:
 * sin matarlo, cerrar la app y abrirla no lo suelta. Si Android no da la actividad de arranque no hace nada: matar dejaría la terminal sin
 * la app.
 */
internal fun reiniciarLaApp(context: Context, matar: () -> Unit = { Process.killProcess(Process.myPid()) }) {
    val arranque = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    context.startActivity(arranque.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK))
    matar()
}
