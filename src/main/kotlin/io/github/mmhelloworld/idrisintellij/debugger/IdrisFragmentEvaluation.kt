package io.github.mmhelloworld.idrisintellij.debugger

import com.intellij.debugger.SourcePosition
import com.intellij.debugger.engine.DebugProcessImpl
import com.intellij.debugger.engine.DebuggerUtils
import com.intellij.debugger.engine.evaluation.EvaluateException
import com.intellij.debugger.engine.evaluation.EvaluateExceptionUtil
import com.intellij.debugger.engine.evaluation.EvaluationContext
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl
import com.intellij.debugger.engine.evaluation.expression.ExpressionEvaluator
import com.intellij.debugger.engine.evaluation.expression.Modifier
import com.intellij.debugger.impl.ClassLoadingUtils
import com.intellij.debugger.jdi.LocalVariableProxyImpl
import com.intellij.debugger.jdi.StackFrameProxyImpl
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.sun.jdi.ClassType
import com.sun.jdi.Method
import com.sun.jdi.Value
import io.github.mmhelloworld.idrisintellij.debugger.IdrisFragmentSupport.TypedVariable
import io.github.mmhelloworld.idrisintellij.ide.CompilerLaunch
import io.github.mmhelloworld.idrisintellij.ide.IdrisIdeService
import io.github.mmhelloworld.idrisintellij.ide.MavenCompilerResolver
import io.github.mmhelloworld.idrisintellij.protocol.IdeCommands
import io.github.mmhelloworld.idrisintellij.run.IdrisPackageFile
import io.github.mmhelloworld.idrisintellij.settings.IdrisSettings
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.streams.asSequence

private const val ORACLE_TIMEOUT_MS = 20_000L
private const val COMPILE_TIMEOUT_MS = 120_000
private const val MAX_ORACLE_CANDIDATES = 6

/**
 * Evaluates expressions the interpreter can't (function calls, projections,
 * `if`/`case`...) by compiling them with the project's own idris-jvm
 * compiler and invoking the result inside the debuggee — same semantics as
 * the running program, no value reification (frame values are passed by
 * reference as JDI arguments). See [IdrisFragmentSupport] for the fragment
 * shape and docs/DEBUGGING.md for the verified compiler constraints.
 *
 * Costs and caveats: the first evaluation of a new expression shells out to
 * `idris2 --build` (seconds); compiled fragments are cached per debuggee VM,
 * so later hits are a single method invocation. Unlike the interpreter path,
 * this RUNS code in the debuggee — including any effects the expression
 * performs.
 */
class IdrisFragmentEvaluator private constructor(
    private val expressionText: String,
    private val project: Project,
    private val sourceFile: VirtualFile,
    private val moduleName: String,
    private val positionLine1: Int,
) : ExpressionEvaluator {

    companion object {
        private val FRAGMENT_CACHE =
            Key.create<ConcurrentHashMap<String, InjectedFragment>>("idris.debug.fragment.cache")

        // ClassLoadingUtils.defineClass changed its signature between the
        // platform this plugin compiles against and newer IDEs: 2024.2 takes
        // (String, byte[], EvaluationContext, DebugProcess, ClassLoaderReference),
        // 2026.1 drops the DebugProcess parameter. Resolve whichever overload
        // exists once and dispatch reflectively.
        private val DEFINE_CLASS: java.lang.reflect.Method =
            ClassLoadingUtils::class.java.methods.single { it.name == "defineClass" }

        private fun defineClassCompat(
            name: String,
            bytes: ByteArray,
            context: EvaluationContextImpl,
            process: DebugProcessImpl,
            loader: com.sun.jdi.ClassLoaderReference,
        ) {
            val arguments = when (DEFINE_CLASS.parameterCount) {
                5 -> arrayOf(name, bytes, context, process, loader)
                4 -> arrayOf(name, bytes, context, loader)
                else -> throw EvaluateExceptionUtil.createEvaluateException(
                    "Unsupported IDE version: unexpected ClassLoadingUtils.defineClass signature",
                )
            }
            try {
                DEFINE_CLASS.invoke(null, *arguments)
            } catch (e: java.lang.reflect.InvocationTargetException) {
                when (val cause = e.targetException) {
                    is EvaluateException -> throw cause
                    is RuntimeException -> throw cause
                    is Error -> throw cause
                    else -> throw EvaluateExceptionUtil.createEvaluateException(cause.message)
                }
            }
        }

        /** Null when there is no Idris source position to anchor imports/types to. */
        fun fromContext(text: String, codeFragment: PsiElement, position: SourcePosition?): IdrisFragmentEvaluator? {
            val file = position?.file?.virtualFile ?: return null
            val fileText = position.file.text
            val moduleName = IdrisDebugNames
                .moduleSegments(fileText, file.nameWithoutExtension)
                .joinToString(".")
            return IdrisFragmentEvaluator(text, codeFragment.project, file, moduleName, position.line + 1)
        }
    }

    private data class InjectedFragment(val classType: ClassType, val method: Method)

    override fun getModifier(): Modifier? = null

    override fun evaluate(context: EvaluationContext): Value? {
        val evaluationContext = context as EvaluationContextImpl
        val process = evaluationContext.debugProcess
        val frame = evaluationContext.frameProxy
            ?: throw EvaluateExceptionUtil.createEvaluateException("No stack frame to evaluate in")

        val frameVariables = resolveFrameVariables(frame)
        val typedVariables = frameVariables.map { (name, _) -> TypedVariable(name, oracleType(name)) }
        val (finalExpression, isBool) = resolveExpression(typedVariables)

        val cacheKey = buildString {
            append(if (isBool) "B" else "O").append('|').append(moduleName).append('|').append(finalExpression)
            typedVariables.forEach { append('|').append(it.name).append(':').append(it.idrisType) }
        }
        val cache = process.getUserData(FRAGMENT_CACHE)
            ?: ConcurrentHashMap<String, InjectedFragment>().also { process.putUserData(FRAGMENT_CACHE, it) }
        val injected = cache[cacheKey]
            ?: compileAndInject(evaluationContext, process, finalExpression, typedVariables, isBool)
                .also { cache[cacheKey] = it }

        val arguments: List<Value?> =
            if (frameVariables.isEmpty()) listOf(null)
            else frameVariables.map { (_, variable) -> frame.getValue(variable) }
        return process.invokeMethod(evaluationContext, injected.classType, injected.method, arguments)
    }

    /**
     * Frame variables the expression references, name-sorted (the fragment's
     * parameter order and the cache key must agree). LVT names may carry the
     * compiler's `$N` uniqueness suffix; the source name is what the
     * expression uses and what the oracle resolves.
     */
    private fun resolveFrameVariables(frame: StackFrameProxyImpl): List<Pair<String, LocalVariableProxyImpl>> {
        val referenced = IdrisFragmentSupport.referencedNames(expressionText)
        val bySourceName = frame.visibleVariables().groupBy { it.name().substringBefore('$') }
        return referenced.mapNotNull { name ->
            val candidates = bySourceName[name] ?: return@mapNotNull null
            val variable = candidates.find { it.name() == name }
                ?: candidates.singleOrNull()
                ?: throw EvaluateExceptionUtil.createEvaluateException(
                    "'$name' is ambiguous here: " + candidates.joinToString(", ") { it.name() },
                )
            name to variable
        }.sortedBy { it.first }
    }

    private fun oracleType(name: String): String {
        val service = IdrisIdeService.getInstance(project)
        val fileText = ReadAction.compute<String, RuntimeException> {
            String(sourceFile.contentsToByteArray(), sourceFile.charset)
        }
        val candidates = IdrisFragmentSupport
            .occurrenceCandidates(fileText, name, positionLine1)
            .take(MAX_ORACLE_CANDIDATES)
        for ((line1, col0) in candidates) {
            val reply = try {
                service.request(sourceFile, IdeCommands.typeOfAt(name, line1, col0), ORACLE_TIMEOUT_MS)
                    .get(ORACLE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (e: Exception) {
                continue
            }
            if (!reply.ok) continue
            val text = reply.text.orEmpty()
            if (" : " in text) return text.substringAfter(" : ").trim()
        }
        throw EvaluateExceptionUtil.createEvaluateException(
            "Cannot determine the Idris type of '$name' (needed to pass it to the compiled expression)",
        )
    }

    /**
     * The expression to compile plus whether it is Bool-valued (selects the
     * `boolean` entry that powers breakpoint conditions). Effectful
     * expressions get wrapped in `unsafePerformIO`: an unconstrained
     * `HasIO io` fails the plain probe (nothing to solve to in a pure
     * context), and a concrete `IO` result is a value the user almost
     * certainly wants run, matching Java's evaluate-runs-effects semantics.
     * When both probes fail the plain expression proceeds so the compiler's
     * real error surfaces.
     */
    private fun resolveExpression(variables: List<TypedVariable>): Pair<String, Boolean> {
        val plainReply = probe(expressionText, variables)
        if (plainReply != null && !IdrisFragmentSupport.isIoResult(plainReply, variables.size)) {
            return expressionText to IdrisFragmentSupport.isBoolResult(plainReply, variables.size)
        }
        val wrapped = IdrisFragmentSupport.ioWrapped(expressionText)
        val wrappedReply = probe(wrapped, variables)
        if (wrappedReply != null) {
            return wrapped to IdrisFragmentSupport.isBoolResult(wrappedReply, variables.size)
        }
        return expressionText to false
    }

    /** The `:t` reply text, or null when the probe errors or the session is unavailable. */
    private fun probe(expression: String, variables: List<TypedVariable>): String? {
        val service = IdrisIdeService.getInstance(project)
        val probe = IdrisFragmentSupport.resultTypeProbe(expression, variables)
        val reply = try {
            service.request(sourceFile, IdeCommands.interpret(probe), ORACLE_TIMEOUT_MS)
                .get(ORACLE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            return null
        }
        return reply.text.takeIf { reply.ok }
    }

    private fun compileAndInject(
        context: EvaluationContextImpl,
        process: DebugProcessImpl,
        expression: String,
        variables: List<TypedVariable>,
        isBool: Boolean,
    ): InjectedFragment {
        val classes = compileFragment(expression, variables)
        val loader = ClassLoadingUtils.getClassLoader(context, process)

        val toDefine = LinkedHashMap(classes.inject)
        // Constructor classes keep the debuggee's identity when it has them;
        // variants the running program never instantiated (Rectangle$D$D in
        // a program that only builds Circles) are absent from its classpath
        // and must be defined with the fragment.
        for ((name, bytes) in classes.injectIfMissing) {
            if (!existsInDebuggee(context, process, name, loader)) toDefine[name] = bytes
        }

        // Eager definition needs supers first; a fixpoint retry loop avoids
        // computing the dependency order.
        val remaining = toDefine
        var lastError: Exception? = null
        while (remaining.isNotEmpty()) {
            var progress = false
            val iterator = remaining.entries.iterator()
            while (iterator.hasNext()) {
                val (name, bytes) = iterator.next()
                try {
                    defineClassCompat(name, bytes, context, process, loader)
                    iterator.remove()
                    progress = true
                } catch (e: EvaluateException) {
                    lastError = e
                }
            }
            if (!progress) {
                throw EvaluateExceptionUtil.createEvaluateException(
                    "Could not load the compiled expression into the debuggee " +
                        "(${remaining.keys.joinToString(", ")}): ${lastError?.message}",
                )
            }
        }

        val entryClass = if (isBool) IdrisFragmentSupport.CONDITION_CLASS else IdrisFragmentSupport.WATCH_CLASS
        val entryMethod =
            if (isBool) IdrisFragmentSupport.ENTRY_METHOD_CONDITION else IdrisFragmentSupport.ENTRY_METHOD_WATCH
        val classType = process.findClass(context, entryClass, loader) as? ClassType
            ?: throw EvaluateExceptionUtil.createEvaluateException("Compiled expression class '$entryClass' not found")
        val method = DebuggerUtils.findMethod(classType, entryMethod, null)
            ?: throw EvaluateExceptionUtil.createEvaluateException("Compiled expression entry point not found")
        return InjectedFragment(classType, method)
    }

    private fun existsInDebuggee(
        context: EvaluationContextImpl,
        process: DebugProcessImpl,
        name: String,
        loader: com.sun.jdi.ClassLoaderReference,
    ): Boolean = try {
        // Nothing is defined in the fragment loader yet, so this resolves
        // through the parent chain only — loading from the debuggee's
        // classpath if present.
        process.findClass(context, name, loader) != null
    } catch (e: EvaluateException) {
        false
    }

    private data class FragmentClasses(
        val inject: Map<String, ByteArray>,
        val injectIfMissing: Map<String, ByteArray>,
    )

    private fun compileFragment(expression: String, variables: List<TypedVariable>): FragmentClasses {
        val root = IdrisIdeService.getInstance(project).rootFor(sourceFile)
        val projectIpkg = findProjectIpkg(root)
        val depends = projectIpkg?.let { IdrisFragmentSupport.parseDepends(Files.readString(it.path)) }.orEmpty()
        val projectTtc = (projectIpkg?.directory ?: root)
            .resolve(projectIpkg?.buildDir ?: "build").resolve("ttc")
        val launch = resolveCompiler(root)

        val scratch = Files.createTempDirectory("idris-debug-fragment")
        try {
            Files.writeString(
                scratch.resolve("${IdrisFragmentSupport.MODULE_NAME}.idr"),
                IdrisFragmentSupport.fragmentSource(expression, listOf(moduleName), variables),
            )
            Files.writeString(
                scratch.resolve("${IdrisFragmentSupport.PACKAGE_NAME}.ipkg"),
                IdrisFragmentSupport.ipkgSource(depends),
            )
            val idrisPath = listOfNotNull(
                projectTtc.takeIf(Files::isDirectory)?.toString(),
                launch.environment["IDRIS2_PATH"] ?: System.getenv("IDRIS2_PATH"),
            ).joinToString(File.pathSeparator)
            val command = GeneralCommandLine(
                launch.command + listOf("--build", "${IdrisFragmentSupport.PACKAGE_NAME}.ipkg"),
            )
                .withWorkDirectory(scratch.toFile())
                .withCharset(StandardCharsets.UTF_8)
                .withEnvironment(launch.environment + ("IDRIS2_PATH" to idrisPath))
            val output = CapturingProcessHandler(command).runProcess(COMPILE_TIMEOUT_MS)
            if (output.isTimeout) {
                throw EvaluateExceptionUtil.createEvaluateException("Compiling the expression timed out")
            }
            if (output.exitCode != 0) {
                val detail = (output.stdout + "\n" + output.stderr).trim().lines().takeLast(15).joinToString("\n")
                throw EvaluateExceptionUtil.createEvaluateException("The expression does not compile:\n$detail")
            }
            return collectClasses(
                scratch.resolve("build").resolve("exec").resolve("${IdrisFragmentSupport.PACKAGE_NAME}_app"),
            )
        } finally {
            scratch.toFile().deleteRecursively()
        }
    }

    private fun collectClasses(appDirectory: Path): FragmentClasses {
        if (!Files.isDirectory(appDirectory)) {
            throw EvaluateExceptionUtil.createEvaluateException("The compiled expression produced no classes")
        }
        val inject = LinkedHashMap<String, ByteArray>()
        val injectIfMissing = LinkedHashMap<String, ByteArray>()
        Files.walk(appDirectory).use { paths ->
            paths.asSequence()
                .filter { it.isRegularFile() && it.name.endsWith(".class") }
                .forEach { path ->
                    val binaryName = appDirectory.relativize(path).joinToString(".") { it.name }
                        .removeSuffix(".class")
                    when (IdrisFragmentSupport.injectionPolicy(binaryName)) {
                        IdrisFragmentSupport.InjectionPolicy.INJECT -> inject[binaryName] = Files.readAllBytes(path)
                        IdrisFragmentSupport.InjectionPolicy.IF_MISSING ->
                            injectIfMissing[binaryName] = Files.readAllBytes(path)
                        IdrisFragmentSupport.InjectionPolicy.SKIP -> {}
                    }
                }
        }
        return FragmentClasses(inject, injectIfMissing)
    }

    private fun findProjectIpkg(root: Path): IdrisPackageFile? {
        val path = Files.list(root).use { children ->
            children.asSequence().filter { it.name.endsWith(".ipkg") }.sortedBy { it.name }.firstOrNull()
        } ?: return null
        return runCatching { IdrisPackageFile.parse(path, Files.readString(path)) }.getOrNull()
    }

    /** Same resolution order as the ide-mode launcher and the before-run build. */
    private fun resolveCompiler(root: Path): CompilerLaunch {
        val settings = IdrisSettings.getInstance()
        settings.idris2Path.takeIf { it.isNotBlank() }?.let { return CompilerLaunch.forExecutable(it) }
        MavenCompilerResolver.resolveFor(root)?.let { return it }
        return CompilerLaunch.forExecutable(settings.resolveExecutable())
    }
}
