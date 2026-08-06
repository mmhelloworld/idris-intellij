package io.github.mmhelloworld.idrisintellij.debugger

import com.intellij.debugger.SourcePosition
import com.intellij.debugger.engine.DebuggerUtils
import com.intellij.debugger.engine.evaluation.CodeFragmentFactory
import com.intellij.debugger.engine.evaluation.EvaluateExceptionUtil
import com.intellij.debugger.engine.evaluation.EvaluationContext
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl
import com.intellij.debugger.engine.evaluation.TextWithImports
import com.intellij.debugger.engine.evaluation.expression.EvaluatorBuilder
import com.intellij.debugger.engine.evaluation.expression.ExpressionEvaluator
import com.intellij.debugger.engine.evaluation.expression.Modifier
import com.intellij.debugger.jdi.LocalVariableProxyImpl
import com.intellij.debugger.jdi.StackFrameProxyImpl
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaCodeFragment
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiType
import com.intellij.psi.SingleRootFileViewProvider
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.LightVirtualFile
import com.sun.jdi.BooleanValue
import com.sun.jdi.ByteValue
import com.sun.jdi.CharValue
import com.sun.jdi.DoubleValue
import com.sun.jdi.FloatValue
import com.sun.jdi.IntegerValue
import com.sun.jdi.LongValue
import com.sun.jdi.ObjectReference
import com.sun.jdi.ShortValue
import com.sun.jdi.StringReference
import com.sun.jdi.Value
import io.github.mmhelloworld.idrisintellij.lang.IdrisFile
import io.github.mmhelloworld.idrisintellij.lang.IdrisFileType
import io.github.mmhelloworld.idrisintellij.lang.IdrisLanguage
import io.github.mmhelloworld.idrisintellij.lang.IdrisLiterateFileType
import java.math.BigInteger

private const val IDRIS_OBJECT_CLASS = "io.github.mmhelloworld.idrisjvm.runtime.IdrisObject"

/**
 * Routes debugger expression evaluation in Idris contexts (watches, Evaluate
 * Expression, hover, breakpoint conditions and log expressions) to
 * [IdrisEvaluatorBuilder] instead of the Java evaluator. Selected by the
 * engine whenever the evaluation's context element lives in an Idris file, or
 * the expression itself was stored with the Idris language ([getFileType]
 * must match the persisted expression's file type, which is why the literate
 * dialect registers its own factory below).
 */
open class IdrisCodeFragmentFactory : CodeFragmentFactory() {

    override fun createCodeFragment(item: TextWithImports, context: PsiElement?, project: Project): JavaCodeFragment =
        IdrisCodeFragment(project, item.text, context)

    override fun createPresentationCodeFragment(
        item: TextWithImports,
        context: PsiElement?,
        project: Project,
    ): JavaCodeFragment = IdrisCodeFragment(project, item.text, context)

    override fun isContextAccepted(context: PsiElement?): Boolean =
        context?.containingFile?.language?.isKindOf(IdrisLanguage) == true

    override fun getFileType(): LanguageFileType = IdrisFileType

    override fun getEvaluatorBuilder(): EvaluatorBuilder = IdrisEvaluatorBuilder
}

/** Same factory, matched when the context/expression file type is `.lidr`. */
class IdrisLiterateCodeFragmentFactory : IdrisCodeFragmentFactory() {
    override fun getFileType(): LanguageFileType = IdrisLiterateFileType
}

/**
 * The PSI holding an Idris debug expression. It is an [IdrisFile] so editors
 * highlight it as Idris and factory selection round-trips (a persisted
 * condition keeps the Idris language), and a [JavaCodeFragment] because that
 * is the type the Java debugger engine passes around; the Java-specific
 * members are inert.
 */
class IdrisCodeFragment(
    project: Project,
    text: CharSequence,
    private val fragmentContext: PsiElement?,
) : IdrisFile(
    SingleRootFileViewProvider(
        PsiManager.getInstance(project),
        LightVirtualFile("debug-fragment.idr", IdrisFileType, text),
        true,
    ),
),
    JavaCodeFragment {

    private var thisType: PsiType? = null
    private var superType: PsiType? = null
    private var exceptionHandler: JavaCodeFragment.ExceptionHandler? = null
    private var visibilityChecker: JavaCodeFragment.VisibilityChecker =
        JavaCodeFragment.VisibilityChecker.EVERYTHING_VISIBLE
    private var resolveScope: GlobalSearchScope? = null

    init {
        (viewProvider as SingleRootFileViewProvider).forceCachedPsi(this)
    }

    override fun getContext(): PsiElement? = fragmentContext?.takeIf { it.isValid } ?: super.getContext()

    override fun getThisType(): PsiType? = thisType

    override fun setThisType(psiType: PsiType?) {
        thisType = psiType
    }

    override fun getSuperType(): PsiType? = superType

    override fun setSuperType(superType: PsiType?) {
        this.superType = superType
    }

    override fun importsToString(): String = ""

    override fun addImportsFromString(imports: String?) {}

    override fun setVisibilityChecker(checker: JavaCodeFragment.VisibilityChecker) {
        visibilityChecker = checker
    }

    override fun getVisibilityChecker(): JavaCodeFragment.VisibilityChecker = visibilityChecker

    override fun setExceptionHandler(handler: JavaCodeFragment.ExceptionHandler?) {
        exceptionHandler = handler
    }

    override fun getExceptionHandler(): JavaCodeFragment.ExceptionHandler? = exceptionHandler

    override fun importClass(aClass: PsiClass): Boolean = false

    override fun forceResolveScope(scope: GlobalSearchScope?) {
        resolveScope = scope
    }

    override fun getForcedResolveScope(): GlobalSearchScope? = resolveScope
}

object IdrisEvaluatorBuilder : EvaluatorBuilder {

    override fun build(codeFragment: PsiElement, position: SourcePosition?): ExpressionEvaluator {
        val text = codeFragment.text.trim()
        if (text.isEmpty()) {
            throw EvaluateExceptionUtil.createEvaluateException("Empty expression")
        }
        val expression = try {
            IdrisDebugExpressionParser.parse(text)
        } catch (e: IdrisExprParseException) {
            // Beyond the interpreter's subset (function calls, projections,
            // if/case...): compile the expression with the project's own
            // compiler and run it in the debuggee.
            return IdrisFragmentEvaluator.fromContext(text, codeFragment, position)
                ?: throw EvaluateExceptionUtil.createEvaluateException(e.message)
        }
        return IdrisExpressionEvaluator(expression)
    }
}

/**
 * Interprets the parsed expression against the paused frame over JDI. Pure
 * variable references return the frame's own [Value] (so constructor values
 * keep their renderers); computed results are mirrored back as JDI primitives
 * or strings.
 */
class IdrisExpressionEvaluator(private val expression: IdrisExpr) : ExpressionEvaluator {

    override fun getModifier(): Modifier? = null

    override fun evaluate(context: EvaluationContext): Value? {
        val evaluationContext = context as EvaluationContextImpl
        val frame = evaluationContext.frameProxy
            ?: throw EvaluateExceptionUtil.createEvaluateException("No stack frame to evaluate in")
        val result = try {
            IdrisExpressionInterpreter(JdiFrameEnvironment(evaluationContext, frame)).evaluate(expression)
        } catch (e: IdrisEvaluationException) {
            throw EvaluateExceptionUtil.createEvaluateException(e.message)
        }
        return mirror(result, evaluationContext)
    }

    private fun mirror(value: IdrisDebugValue, context: EvaluationContextImpl): Value? {
        val origin = when (value) {
            is IdrisDebugValue.IntNum -> value.origin
            is IdrisDebugValue.BigNum -> value.origin
            is IdrisDebugValue.Dbl -> value.origin
            is IdrisDebugValue.Bool -> value.origin
            is IdrisDebugValue.Chr -> value.origin
            is IdrisDebugValue.Str -> value.origin
            is IdrisDebugValue.Obj -> value.origin
        }
        if (origin is Value) return origin
        val vm = context.debugProcess.virtualMachineProxy.virtualMachine
        return when (value) {
            is IdrisDebugValue.IntNum ->
                if (value.value in Int.MIN_VALUE..Int.MAX_VALUE) vm.mirrorOf(value.value.toInt())
                else vm.mirrorOf(value.value)
            is IdrisDebugValue.BigNum -> vm.mirrorOf(value.value.toString())
            is IdrisDebugValue.Dbl -> vm.mirrorOf(value.value)
            is IdrisDebugValue.Bool -> vm.mirrorOf(value.value)
            is IdrisDebugValue.Chr -> vm.mirrorOf(value.value)
            is IdrisDebugValue.Str -> vm.mirrorOf(value.value)
            is IdrisDebugValue.Obj -> null
        }
    }
}

/**
 * Frame-variable resolution and JDI-value unwrapping. `Integer` values
 * (BigInteger) are read via a `toString()` invocation in the debuggee — safe
 * and side-effect free; nothing else is ever invoked, so thunks are never
 * forced.
 */
private class JdiFrameEnvironment(
    private val context: EvaluationContextImpl,
    private val frame: StackFrameProxyImpl,
) : IdrisFrameEnvironment {

    override fun lookup(name: String): IdrisDebugValue? {
        val variable = findVariable(name) ?: return null
        return unwrap(frame.getValue(variable))
    }

    private fun findVariable(name: String): LocalVariableProxyImpl? {
        frame.visibleVariableByName(name)?.let { return it }
        // The compiler appends a uniqueness counter when a source name binds
        // more than once in a method and the LVT kept the raw name
        // ('radius$1'); accept the suffixed variable when it's unambiguous.
        val candidates = frame.visibleVariables().filter {
            val varName = it.name()
            varName.length > name.length + 1 &&
                varName.startsWith(name) &&
                varName[name.length] == '$' &&
                varName.substring(name.length + 1).all(Char::isDigit)
        }
        return when (candidates.size) {
            0 -> null
            1 -> candidates.single()
            else -> throw IdrisEvaluationException(
                "'$name' is ambiguous here: " + candidates.joinToString(", ") { it.name() },
            )
        }
    }

    private fun unwrap(value: Value?): IdrisDebugValue = when (value) {
        null -> IdrisDebugValue.Obj(null, "erased value")
        is IntegerValue -> IdrisDebugValue.IntNum(value.value().toLong(), value)
        is LongValue -> IdrisDebugValue.IntNum(value.value(), value)
        is ShortValue -> IdrisDebugValue.IntNum(value.value().toLong(), value)
        is ByteValue -> IdrisDebugValue.IntNum(value.value().toLong(), value)
        is DoubleValue -> IdrisDebugValue.Dbl(value.value(), value)
        is FloatValue -> IdrisDebugValue.Dbl(value.value().toDouble(), value)
        is BooleanValue -> IdrisDebugValue.Bool(value.value(), value)
        is CharValue -> IdrisDebugValue.Chr(value.value(), value)
        is StringReference -> IdrisDebugValue.Str(value.value(), value)
        is ObjectReference -> unwrapObject(value)
        else -> IdrisDebugValue.Obj(value, value.type().name())
    }

    private fun unwrapObject(ref: ObjectReference): IdrisDebugValue {
        val typeName = ref.referenceType().name()
        return when (typeName) {
            "java.math.BigInteger" -> IdrisDebugValue.BigNum(BigInteger(invokeToString(ref)), ref)
            "java.lang.Integer", "java.lang.Long", "java.lang.Short", "java.lang.Byte",
            "java.lang.Double", "java.lang.Float", "java.lang.Character", "java.lang.Boolean",
            -> {
                val valueField = ref.referenceType().fieldByName("value")
                val unboxed = valueField?.let(ref::getValue)
                if (unboxed != null) unwrap(unboxed) else IdrisDebugValue.Obj(ref, typeName)
            }
            else ->
                if (DebuggerUtils.instanceOf(ref.referenceType(), IDRIS_OBJECT_CLASS)) {
                    IdrisDebugValue.Obj(ref, IdrisDebugNames.constructorDisplayName(typeName))
                } else {
                    IdrisDebugValue.Obj(ref, typeName.substringAfterLast('.'))
                }
        }
    }

    private fun invokeToString(ref: ObjectReference): String {
        val method = DebuggerUtils.findMethod(ref.referenceType(), "toString", "()Ljava/lang/String;")
            ?: throw IdrisEvaluationException("Cannot read Integer value")
        val result = context.debugProcess.invokeMethod(context, ref, method, emptyList())
        return (result as? StringReference)?.value()
            ?: throw IdrisEvaluationException("Cannot read Integer value")
    }
}
