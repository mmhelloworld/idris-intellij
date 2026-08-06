package io.github.mmhelloworld.idrisintellij.debugger

import com.intellij.debugger.engine.DebugProcessImpl
import com.intellij.debugger.engine.JavaBreakpointHandler
import com.intellij.debugger.engine.JavaBreakpointHandlerFactory

/**
 * Hands Idris line breakpoints to the Java debugger engine. The XDebug
 * session only forwards breakpoints whose type matches a registered
 * handler's type class — the stock handlers cover the Java types only, so
 * without this factory Idris breakpoints are never registered with the
 * engine and silently never bind (Kotlin/Scala register the same way).
 */
class IdrisBreakpointHandlerFactory : JavaBreakpointHandlerFactory {
    override fun createHandler(process: DebugProcessImpl): JavaBreakpointHandler =
        JavaBreakpointHandler(IdrisLineBreakpointType::class.java, process)
}
