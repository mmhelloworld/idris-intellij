package io.github.mmhelloworld.idrisintellij.debugger

import com.intellij.debugger.engine.DebuggerUtils
import com.intellij.debugger.engine.evaluation.EvaluationContext
import com.intellij.debugger.ui.tree.ValueDescriptor
import com.intellij.debugger.ui.tree.render.CompoundRendererProvider
import com.intellij.debugger.ui.tree.render.DescriptorLabelListener
import com.intellij.debugger.ui.tree.render.LabelRenderer
import com.intellij.debugger.ui.tree.render.ValueLabelRenderer
import com.sun.jdi.BooleanValue
import com.sun.jdi.ObjectReference
import com.sun.jdi.Type
import java.util.concurrent.CompletableFuture
import java.util.function.Function

private const val RUNTIME_PACKAGE = "io.github.mmhelloworld.idrisjvm.runtime."
private const val IDRIS_OBJECT = RUNTIME_PACKAGE + "IdrisObject"
private const val DELAYED = RUNTIME_PACKAGE + "Delayed"
private const val MEMOIZED_DELAYED = RUNTIME_PACKAGE + "MemoizedDelayed"

/**
 * Labels Idris data values with their constructor name (`Circle` instead of
 * `M_Shapes.Circle$D@813`). Runtime-library classes (IdrisList & co.) keep
 * their default/collection renderers, so only compiler-generated constructor
 * classes match. Children stay on the default field renderer, which shows the
 * constructor's `property<N>`/typed fields.
 */
class IdrisConstructorRendererProvider : CompoundRendererProvider() {

    override fun getName(): String = "Idris constructor"

    override fun isEnabled(): Boolean = true

    override fun getIsApplicableChecker(): Function<Type, CompletableFuture<Boolean>> = Function { type ->
        CompletableFuture.completedFuture(
            !type.name().startsWith(RUNTIME_PACKAGE) && DebuggerUtils.instanceOf(type, IDRIS_OBJECT),
        )
    }

    override fun getValueLabelRenderer(): ValueLabelRenderer = IdrisLabelRenderer("idris-constructor") { descriptor ->
        descriptor.value?.type()?.name()?.let(IdrisDebugNames::constructorDisplayName) ?: ""
    }
}

/**
 * Labels laziness thunks without forcing them: evaluating a `Delayed` in the
 * variables view could run arbitrary effects, so only the memoization flag is
 * read (a plain field read over JDI, never a method invocation).
 */
class IdrisThunkRendererProvider : CompoundRendererProvider() {

    override fun getName(): String = "Idris thunk"

    override fun isEnabled(): Boolean = true

    override fun getIsApplicableChecker(): Function<Type, CompletableFuture<Boolean>> = Function { type ->
        CompletableFuture.completedFuture(DebuggerUtils.instanceOf(type, DELAYED))
    }

    override fun getValueLabelRenderer(): ValueLabelRenderer = IdrisLabelRenderer("idris-thunk") { descriptor ->
        val value = descriptor.value as? ObjectReference ?: return@IdrisLabelRenderer "Thunk"
        if (value.referenceType().name() != MEMOIZED_DELAYED) return@IdrisLabelRenderer "Thunk (not evaluated)"
        val initializedField = value.referenceType().fieldByName("initialized")
        val initialized = (initializedField?.let(value::getValue) as? BooleanValue)?.value() ?: false
        if (initialized) "Thunk (evaluated)" else "Thunk (not evaluated)"
    }
}

/**
 * Extends [LabelRenderer] (a ReferenceRenderer) rather than implementing
 * [ValueLabelRenderer] directly: CompoundReferenceRenderer asserts its label
 * renderer is a ReferenceRenderer/ClassRenderer. The label is computed
 * locally, never through the inherited expression evaluation.
 */
private class IdrisLabelRenderer(
    private val id: String,
    private val label: (ValueDescriptor) -> String,
) : LabelRenderer() {

    override fun getUniqueId(): String = id

    override fun calcLabel(
        descriptor: ValueDescriptor,
        context: EvaluationContext?,
        listener: DescriptorLabelListener?,
    ): String = label(descriptor)

    override fun clone(): LabelRenderer = IdrisLabelRenderer(id, label)
}
