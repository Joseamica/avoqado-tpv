package com.jaac.avoqado_tpv.features.checkout.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences

/** `commit()` cambia la memoria y contesta que el disco no aceptó, como Android con el almacenamiento lleno. */
class DiscoLleno(base: Context) : ContextWrapper(base) {
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        val real = super.getSharedPreferences(name, mode)
        return object : SharedPreferences by real {
            override fun edit(): SharedPreferences.Editor {
                val editor = real.edit()
                return object : SharedPreferences.Editor by editor {
                    override fun putString(k: String, v: String?) = apply { editor.putString(k, v) }
                    override fun remove(k: String) = apply { editor.remove(k) }
                    override fun commit(): Boolean = editor.commit().let { false }
                }
            }
        }
    }
}
