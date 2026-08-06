package io.github.mmhelloworld.idrisintellij.debugger

/**
 * Pure logic for compiled debug fragments: given an arbitrary Idris
 * expression and the paused frame's variables, generate a module that
 * `%export`s the expression as static JVM methods the debugger can invoke
 * with the frame's actual values (design after the user's frege-interpreter:
 * fragment wrapping + typed host-value injection, transplanted across JDI).
 *
 * Verified constraints of idris-jvm 0.8.x `%export` (see docs/DEBUGGING.md):
 * the exported Idris function must be typed `Object -> ... -> Object`
 * (the generated wrapper assumes a fully boxed signature), `returnType`
 * must always be present in the JSON, and `%noinline` keeps the export
 * target from being inlined away. Typed views of the arguments are rebound
 * with `the <type> (believe_me ...)`, so the expression itself typechecks
 * against the real frame types.
 */
object IdrisFragmentSupport {

    const val CONDITION_CLASS = "DebugEval"
    const val WATCH_CLASS = "DebugEvalObj"
    const val ENTRY_METHOD_CONDITION = "debugEval"
    const val ENTRY_METHOD_WATCH = "debugEvalObj"
    const val MODULE_NAME = "DebugFragment"
    const val PACKAGE_NAME = "debugfragment"

    data class TypedVariable(val name: String, val idrisType: String) {
        /** JVM type for the export descriptor, matching the frame value's erased JDI kind. */
        val jvmType: String get() = jvmArgType(idrisType)
    }

    /**
     * Identifier tokens of [expression] (skipping string/char literal
     * contents), for intersecting with the frame's variable names. Includes
     * qualifier segments (`Shapes.area` yields both) — harmless, since
     * candidates are filtered against actual frame variables.
     */
    fun referencedNames(expression: String): Set<String> {
        val names = LinkedHashSet<String>()
        var i = 0
        while (i < expression.length) {
            val c = expression[i]
            when {
                c == '"' || c == '\'' -> i = skipQuoted(expression, i)
                c.isLetter() || c == '_' -> {
                    val start = i
                    while (i < expression.length &&
                        (expression[i].isLetterOrDigit() || expression[i] == '_' || expression[i] == '\'')
                    ) {
                        i++
                    }
                    names += expression.substring(start, i)
                }
                else -> i++
            }
        }
        return names
    }

    private fun skipQuoted(text: String, start: Int): Int {
        val quote = text[start]
        var i = start + 1
        while (i < text.length) {
            when (text[i]) {
                '\\' -> i += 2
                quote -> return i + 1
                else -> i++
            }
        }
        return i
    }

    /**
     * The erased JVM type of a frame variable with this Idris type — what
     * the export descriptor must declare so the debugger can pass the JDI
     * value it already holds.
     */
    fun jvmArgType(idrisType: String): String = when (idrisType.trim()) {
        "Double" -> "double"
        "Int", "Bool", "Char", "Int8", "Int16", "Int32", "Bits8", "Bits16", "Bits32" -> "int"
        "Int64", "Bits64" -> "long"
        "String" -> "java/lang/String"
        "Integer", "Nat" -> "java/math/BigInteger"
        else -> "java/lang/Object"
    }

    /**
     * The fragment module. Two entry points over the same expression: a
     * `boolean`-returning one for breakpoint conditions (the wrapper runs
     * `Conversion.toBoolean`) and an `Object`-returning one for watches.
     * [isBool] selects which single entry to emit — emitting the boolean
     * entry for a non-Bool expression would still compile (`believe_me`),
     * so the caller decides based on the probed result type.
     */
    fun fragmentSource(expression: String, moduleImports: List<String>, variables: List<TypedVariable>): String {
        val imports = (moduleImports + "Java.Lang").distinct().joinToString("\n") { "import $it" }
        val body = typedApplication(expression, variables)
        val conditionExport = exportBlock(ENTRY_METHOD_CONDITION, CONDITION_CLASS, "boolean", variables)
        val watchExport = exportBlock(ENTRY_METHOD_WATCH, WATCH_CLASS, "java/lang/Object", variables)
        val signature = (variables.map { "Object" } + "Object").joinToString(" -> ")
        val parameters = variables.indices.joinToString(" ") { "debugArg$it" }.ifEmpty { "debugArgUnused" }
        val fullSignature = if (variables.isEmpty()) "Object -> Object" else signature
        return """
            |module $MODULE_NAME
            |
            |$imports
            |
            |$conditionExport
            |%noinline
            |debugEvalCondition : $fullSignature
            |debugEvalCondition $parameters = believe_me ($body)
            |
            |$watchExport
            |%noinline
            |debugEvalWatch : $fullSignature
            |debugEvalWatch $parameters = believe_me ($body)
            |
            |export
            |main : IO ()
            |main = pure ()
            |
        """.trimMargin()
    }

    /**
     * `(\radius, shape => believe_me (<expr>)) (the Double (believe_me
     * debugArg0)) ...` — lambda parameter types come from the `the`-typed
     * arguments, so the expression sees its variables at their source types
     * without layout-sensitive `let` blocks.
     */
    private fun typedApplication(expression: String, variables: List<TypedVariable>): String {
        if (variables.isEmpty()) return expression
        val parameters = variables.joinToString(", ") { it.name }
        val arguments = variables.mapIndexed { index, variable ->
            "(the (${variable.idrisType}) (believe_me debugArg$index))"
        }.joinToString(" ")
        return "(\\$parameters => $expression) $arguments"
    }

    private fun exportBlock(
        methodName: String,
        enclosingClass: String,
        returnType: String,
        variables: List<TypedVariable>,
    ): String {
        val arguments = variables.joinToString(", ") { """{ "type": "${it.jvmType}" }""" }
            .ifEmpty { """{ "type": "java/lang/Object" }""" }
        // returnType must always be explicit: omitting it corrupts the
        // enclosing class (idris-jvm 0.8.x).
        return """
            |%export ""${'"'}
            |    jvm:public static $methodName
            |    {
            |        "enclosingType": "$enclosingClass",
            |        "arguments": [ $arguments ],
            |        "returnType": "$returnType"
            |    }
            |    ""${'"'}
        """.trimMargin()
    }

    fun ipkgSource(depends: List<String>): String {
        val dependsLine = if (depends.isEmpty()) "" else "depends = ${depends.joinToString(", ")}\n"
        return "package $PACKAGE_NAME\nmodules = $MODULE_NAME\n${dependsLine}main = $MODULE_NAME\nexecutable = $PACKAGE_NAME\n"
    }

    /** `depends = a, b >= 0.5` lines of an ipkg (package names only). */
    fun parseDepends(ipkgText: String): List<String> =
        Regex("""(?m)^\s*depends\s*=\s*(.+)$""").find(ipkgText)
            ?.groupValues?.get(1)
            ?.split(",")
            ?.map { it.trim().substringBefore(" ") }
            ?.filter { it.isNotEmpty() }
            .orEmpty()

    /**
     * The `:t` probe for the expression's result type: a lambda whose
     * parameters carry the frame types, so the reply's final arrow segment
     * is the expression's type.
     */
    fun resultTypeProbe(expression: String, variables: List<TypedVariable>): String {
        if (variables.isEmpty()) return ":t ($expression)"
        val binders = variables.joinToString(", ") { "${it.name} : ${it.idrisType}" }
        return ":t (\\$binders => ($expression))"
    }

    /**
     * Whether the probe reply says the expression is a Bool. The reply looks
     * like `<echoed expr> : T1 -> T2 -> Bool`; take the type after the last
     * top-level ` : `, split top-level arrows, inspect the final segment.
     */
    fun isBoolResult(probeReply: String, arity: Int): Boolean {
        val type = probeReply.substringAfterLast(" : ").trim()
        val segments = splitTopLevelArrows(type)
        if (segments.size < arity + 1) return false
        return segments.last().trim().substringAfterLast('.') == "Bool"
    }

    /**
     * Wraps an effectful expression so it runs when the fragment is invoked
     * — the debugger's evaluation semantics are Java's: effects happen in
     * the debuggee. Used when the plain `:t` probe fails (an unconstrained
     * `HasIO io` has nothing to solve to in a pure context) or reports a
     * concrete `IO` type.
     */
    fun ioWrapped(expression: String): String = "unsafePerformIO ($expression)"

    /** Does the probed type name a concrete IO action (`IO ()` after the parameter arrows)? */
    fun isIoResult(probeReply: String, arity: Int): Boolean {
        val type = probeReply.substringAfterLast(" : ").trim()
        val segments = splitTopLevelArrows(type)
        if (segments.size < arity + 1) return false
        var result = segments.drop(arity).joinToString("->").trim()
        // strip top-level constraints (`HasIO io => io ()`)
        while (true) {
            val arrowAt = topLevelIndexOf(result, "=>") ?: break
            if ("HasIO" in result.substring(0, arrowAt)) return true
            result = result.substring(arrowAt + 2).trim()
        }
        return result == "IO" || result.startsWith("IO ")
    }

    private fun topLevelIndexOf(type: String, token: String): Int? {
        var depth = 0
        var i = 0
        while (i < type.length) {
            when {
                type[i] == '(' || type[i] == '[' || type[i] == '{' -> depth++
                type[i] == ')' || type[i] == ']' || type[i] == '}' -> depth--
                depth == 0 && type.startsWith(token, i) -> return i
            }
            i++
        }
        return null
    }

    private fun splitTopLevelArrows(type: String): List<String> {
        val segments = mutableListOf<String>()
        var depth = 0
        var start = 0
        var i = 0
        while (i < type.length) {
            when {
                type[i] == '(' || type[i] == '[' || type[i] == '{' -> depth++
                type[i] == ')' || type[i] == ']' || type[i] == '}' -> depth--
                depth == 0 && type.startsWith("->", i) -> {
                    segments += type.substring(start, i)
                    i += 2
                    start = i
                    continue
                }
            }
            i++
        }
        segments += type.substring(start)
        return segments
    }

    /**
     * Occurrences of [name] as a whole word in [fileText], as 1-based line /
     * 0-based column pairs sorted by distance from [nearLine1] — candidate
     * positions for the `:type-of` oracle (a local's type resolves only at
     * an occurrence position).
     */
    fun occurrenceCandidates(fileText: String, name: String, nearLine1: Int): List<Pair<Int, Int>> {
        val pattern = Regex("(?<![A-Za-z0-9_'])${Regex.escape(name)}(?![A-Za-z0-9_'])")
        val results = mutableListOf<Pair<Int, Int>>()
        fileText.lineSequence().forEachIndexed { index, line ->
            pattern.findAll(line).forEach { match ->
                results += (index + 1) to match.range.first
            }
        }
        return results.sortedBy { (line, _) -> kotlin.math.abs(line - nearLine1) }
    }

    enum class InjectionPolicy {
        /** Fragment-private code: module classes, program package, exports. */
        INJECT,

        /**
         * Constructor/type classes: identity must come from the debuggee
         * when it has the class, but a specialised variant the running
         * program never instantiated is absent from its classpath and must
         * be defined fresh (nothing in the debuggee references it; its
         * supertypes still resolve from the parent loader).
         */
        IF_MISSING,

        /** The runtime: IdrisObject/Delayed identity must be the debuggee's. */
        SKIP,
    }

    /**
     * How to bring an emitted class into the debuggee. Constructor classes
     * are the ones under an `M_` package whose simple name lacks the
     * `M_`/`Fn$` prefixes (`M_Shapes.Circle$D`).
     */
    fun injectionPolicy(binaryName: String): InjectionPolicy {
        if (binaryName.startsWith("io.github.mmhelloworld.idrisjvm.")) return InjectionPolicy.SKIP
        val simple = binaryName.substringAfterLast('.')
        val packagePath = binaryName.substringBeforeLast('.', "")
        val inMangledModule = packagePath.split('.').any { it.startsWith("M_") }
        val constructorClass = inMangledModule && !simple.startsWith("M_") && !simple.startsWith("Fn$")
        return if (constructorClass) InjectionPolicy.IF_MISSING else InjectionPolicy.INJECT
    }
}
