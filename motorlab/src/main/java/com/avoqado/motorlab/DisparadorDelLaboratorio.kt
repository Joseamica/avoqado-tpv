package com.avoqado.motorlab

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Cancela desde la computadora, para soltar la orden justo con el teclado del NIP abierto, cuando la pantalla no se puede tocar:
 * `adb shell am broadcast -a com.avoqado.motorlab.ORDEN --es orden cancelar`. Lo registra la pantalla, EXPORTADO (adb llega con otro
 * uid), así que cualquier app del aparato puede mandarlo: sólo entiende `cancelar`, lo mismo que el botón «Cancelar». Sólo vive en
 * `:motorlab`.
 */
internal class DisparadorDelLaboratorio(private val orden: (Orden) -> Unit) : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACCION && intent.getStringExtra("orden") == "cancelar") orden(Orden.Cancelar)
    }

    companion object {
        const val ACCION = "com.avoqado.motorlab.ORDEN"
    }
}
