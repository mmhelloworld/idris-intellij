package io.github.mmhelloworld.idrisintellij.debugger

import com.intellij.debugger.engine.JavaStackFrame
import com.intellij.debugger.ui.impl.watch.StackFrameDescriptorImpl
import com.intellij.icons.AllIcons
import com.intellij.ui.ColoredTextContainer
import com.intellij.ui.SimpleTextAttributes

/**
 * A Java stack frame labelled with the Idris function it executes:
 * `main.Main.lambda$main$1 (Main.idr:21)` renders as `main:21, Main`.
 * Variables/evaluator behavior is inherited unchanged from [JavaStackFrame].
 */
class IdrisStackFrame(descriptor: StackFrameDescriptorImpl) : JavaStackFrame(descriptor, true) {

    override fun customizePresentation(component: ColoredTextContainer) {
        val location = descriptor.location
        if (location == null) {
            super.customizePresentation(component)
            return
        }
        val function = IdrisDebugNames.functionDisplayName(location.method().name())
        val module = IdrisDebugNames.moduleDisplayName(location.declaringType().name())
        val line = location.lineNumber()
        val position = if (line > 0) ":$line" else ""
        component.setIcon(AllIcons.Debugger.Frame)
        component.append("$function$position, $module", SimpleTextAttributes.REGULAR_ATTRIBUTES)
        val sourceName = runCatching { location.sourceName() }.getOrNull()
        if (sourceName != null) {
            component.append(" ($sourceName)", SimpleTextAttributes.GRAYED_ATTRIBUTES)
        }
    }
}
