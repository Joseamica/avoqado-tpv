package com.jaac.avoqado_tpv.features.remote_command.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** Fail closed: navigation and activity lifecycle both have to report a safe idle screen. */
object CommandExecutionWindow {
    private var foreground = false
    private var route: String? = null
    private val revision = MutableStateFlow(0L)
    val events = revision.asStateFlow()
    private var activeActions = 0
    private val running = MutableStateFlow(false)
    val executing = running.asStateFlow()
    @Synchronized fun setForeground(value: Boolean) { foreground = value; revision.value++ }
    @Synchronized fun setRoute(value: String?) {
        if (route != value) { route = value; revision.value++ }
    }
    /** hz:44e1b3e6:D1: hay una pantalla donde alguien trabaja; no es el arranque ni «Activar Terminal». */
    @Synchronized fun enPantallaDeTrabajo() = route != null && route !in setOf("splash", "activation")
    @Synchronized fun isSafe() = foreground && activeActions == 0 && route in setOf("home", "activation")
    /** [requireSafe] = false sólo para el candado (D665, ver CommandExecutor.execute): nunca dos comandos a la vez. */
    @Synchronized fun tryBeginCommand(requireSafe: Boolean = true): Boolean {
        if ((requireSafe && !isSafe()) || running.value) return false
        running.value = true
        return true
    }
    @Synchronized fun setExecuting(value: Boolean) { running.value = value }
    @Synchronized fun reserveAction() { activeActions++; revision.value++ }
    // Reserve before SDK preparation suspends. Payments have priority over new commands.
    suspend fun beginAction() {
        reserveAction()
        try { executing.first { !it } } catch (e: Throwable) { endAction(); throw e }
    }
    @Synchronized fun endAction() { activeActions--; revision.value++ }
    suspend fun awaitSafe() { events.first { isSafe() } }
}
