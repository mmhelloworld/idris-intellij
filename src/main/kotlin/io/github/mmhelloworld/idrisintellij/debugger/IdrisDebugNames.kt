package io.github.mmhelloworld.idrisintellij.debugger

/**
 * The file/module <-> JVM class mapping the JVM backend uses (IdrisName.java +
 * Jname.idr in idris-jvm), reduced to what the debugger needs:
 *
 * - multi-segment module `Data.Helper` -> class `M_Data.M_Helper`; its data
 *   constructors nest below it (`M_Data.M_Helper.Con`)
 * - single-segment module `Foo` -> class `<program>.Foo` where `<program>` is
 *   the executable name (unknown statically), plus the synthetic entry class
 *   `M_<program>.M_Main`
 * - every class's SourceFile attribute is the module's *leaf* name + ".idr"
 *   (even for `.lidr` sources), with no directory component
 */
object IdrisDebugNames {

    private val MODULE_HEADER = Regex("""(?m)^(?:>\s*)?module\s+([A-Za-z][A-Za-z0-9_']*(?:\.[A-Za-z][A-Za-z0-9_']*)*)""")

    /**
     * Module path declared in the file, falling back to the file's base name
     * (Idris defaults an unnamed module to `Main`only for the main file, but
     * the base name is the best guess and matches the SourceFile attribute).
     */
    fun moduleSegments(fileText: CharSequence, fileBaseName: String): List<String> =
        MODULE_HEADER.find(fileText)?.groupValues?.get(1)?.split(".") ?: listOf(fileBaseName)

    /** `Data.Helper` -> `M_Data.M_Helper`; single segments have no static name. */
    fun mangledClassName(segments: List<String>): String? =
        if (segments.size > 1) segments.joinToString(".") { "M_$it" } else null

    /**
     * JDI class-prepare patterns (exact, `prefix*` or `*suffix`) covering the
     * classes that can carry this module's code.
     */
    fun classPreparePatterns(segments: List<String>): List<String> {
        val mangled = mangledClassName(segments)
        return if (mangled != null) {
            listOf(mangled, "$mangled.*")
        } else {
            val leaf = segments.single()
            listOf("*.$leaf", "*.M_$leaf")
        }
    }

    /** Does a loaded class's binary name belong to this module? */
    fun classMatchesModule(className: String, segments: List<String>): Boolean {
        val mangled = mangledClassName(segments)
        if (mangled != null) {
            return className == mangled || className.startsWith("$mangled.")
        }
        val leaf = segments.single()
        val local = className.substringAfterLast('.')
        // <program>.Foo, its nested constructors <program>.Foo.Con, and the
        // synthetic M_<program>.M_Main entry class for the main module.
        return local == leaf || local == "M_$leaf" ||
            className.contains(".$leaf.") || (leaf == "Main" && local == "M_Main")
    }

    /**
     * Where to look for the source of a JVM class: the demangled package
     * segments form the module directory path. `M_Data.M_Helper` -> ["Data"];
     * program-package classes (`prog.Foo`) yield a path that won't match any
     * source directory, so callers must fall back to by-name lookup.
     */
    fun sourceDirectoryHint(className: String): List<String> =
        className.split(".").dropLast(1).map { it.removePrefix("M_") }

    /** `M_Data.M_Helper` -> `Data.Helper` for stack-frame display. */
    fun moduleDisplayName(className: String): String =
        className.split(".").joinToString(".") { it.removePrefix("M_") }

    // Inverse of IdrisName.REPLACEMENTS in idris-jvm's assembler, longest
    // token first so $scol is not read as $s + "col".
    private val OPERATOR_ESCAPES = listOf(
        "\$caret" to "^", "\$grave" to "`", "\$tilde" to "~", "\$ques" to "?",
        "\$lpar" to "(", "\$rpar" to ")", "\$lsqr" to "[", "\$rsqr" to "]",
        "\$hash" to "#", "\$scol" to ";", "\$add" to "+", "\$com" to ",",
        "\$hyp" to "-", "\$dot" to ".", "\$div" to "/", "\$bsl" to "\\",
        "\$col" to ":", "\$mod" to "%", "\$and" to "&", "\$mul" to "*",
        "\$not" to "!", "\$lbr" to "{", "\$rbr" to "}", "\$lt" to "<",
        "\$eq" to "=", "\$gt" to ">", "\$at" to "@", "\$or" to "|",
        "\$s" to " ", "\$d" to "\"", "\$q" to "'",
    )

    private val LAMBDA_OR_EXTRACTED = Regex("""^(?:lambda|extr)\$(.+?)\$\d+$""")
    private val SPECIALIZED = Regex("""^(.+)\${'$'}sp\d+$""")
    // Requires the numeric suffix so operator names like `$col$col` (::) are
    // not mistaken for case blocks.
    private val CASE_OR_WITH_BLOCK = Regex("""^\$[cw](.+?)(?:\$\d+)+$""")

    /**
     * The Idris-facing constructor name of a generated data-constructor
     * class: `M_Shapes.Circle$D` -> `Circle` (the `$D`/`$I`... suffixes mark
     * type-specialised variants), `M_Prelude.M_Types.$col$col` -> `::`.
     */
    fun constructorDisplayName(className: String): String {
        val local = className.substringAfterLast('.')
        val base = if (local.startsWith("$")) local else local.substringBefore('$').ifEmpty { local }
        var name = base
        for ((token, char) in OPERATOR_ESCAPES) name = name.replace(token, char)
        return name
    }

    /**
     * The Idris-facing name of a JVM method: peels the codegen wrappers
     * (`lambda$main$1`, `extr$main$2`, `foo$sp0`, case/with blocks) down to
     * the defining function and undoes the operator-character escaping.
     */
    fun functionDisplayName(jvmMethodName: String): String {
        var name = jvmMethodName
        while (true) {
            val peeled = LAMBDA_OR_EXTRACTED.find(name)?.groupValues?.get(1)
                ?: SPECIALIZED.find(name)?.groupValues?.get(1)
                ?: CASE_OR_WITH_BLOCK.find(name)?.groupValues?.get(1)
                ?: break
            if (peeled == name) break
            name = peeled
        }
        for ((token, char) in OPERATOR_ESCAPES) name = name.replace(token, char)
        return name
    }
}
