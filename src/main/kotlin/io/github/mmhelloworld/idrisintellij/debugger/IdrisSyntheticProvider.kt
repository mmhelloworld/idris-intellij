package io.github.mmhelloworld.idrisintellij.debugger

import com.intellij.debugger.engine.SyntheticTypeComponentProvider
import com.sun.jdi.TypeComponent

/**
 * Marks idris-jvm plumbing frames as synthetic so the debugger's default
 * "hide synthetic frames" setting collapses them: the runtime library, the
 * generated entry point, and the per-program PrimIO/Fn scaffolding that wraps
 * every `main` (MemoizedDelayed.evaluate -> unsafePerformIO -> ...).
 */
class IdrisSyntheticProvider : SyntheticTypeComponentProvider {

    override fun isSynthetic(typeComponent: TypeComponent?): Boolean {
        val className = typeComponent?.declaringType()?.name() ?: return false
        if (className.startsWith("io.github.mmhelloworld.idrisjvm.runtime.")) return true
        val local = className.substringAfterLast('.')
        return local == "JvmMain" || local == "PrimIO" || local.startsWith("Fn$")
    }
}
