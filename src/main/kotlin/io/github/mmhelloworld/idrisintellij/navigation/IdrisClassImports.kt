package io.github.mmhelloworld.idrisintellij.navigation

/**
 * Class imports: with an Idris 2 JVM backend of 0.8.9 or later, `import Java.Util.ArrayList` asks
 * the compiler to generate the bindings of `java/util/ArrayList`, so a source file names the
 * classes it uses and the package file does not have to. Pure text functions over a class name
 * and a source file's content.
 */
object IdrisClassImports {

    // The compiler appends an underscore to a class name that cannot be an Idris identifier.
    // Idris keywords are lower-case, so for a class name that leaves `Type`.
    private val RESERVED = setOf("Type")

    private val IMPORT_LINE = Regex("""^import\s+(?:public\s+)?([A-Za-z_][\w.']*)""")

    /**
     * The module [internalClass] is imported as (`java/util/Map$Entry` -> `Java.Util.Map_Entry`),
     * or null when the compiler could not map the module name back to the class: no package, or a
     * package segment that does not start with a lower-case letter.
     */
    fun moduleName(internalClass: String): String? {
        val segments = internalClass.split('/')
        if (segments.size < 2 || segments.any(String::isEmpty)) return null
        val packageSegments = segments.dropLast(1)
        if (packageSegments.any { !it[0].isLowerCase() }) return null
        val simple = segments.last().replace('$', '_')
        if (!simple[0].isUpperCase()) return null
        val className = if (simple in RESERVED) simple + "_" else simple
        return (packageSegments.map { it.replaceFirstChar(Char::uppercaseChar) } + className).joinToString(".")
    }

    /** The module names [source] imports, in order. */
    fun imports(source: String): List<String> =
        source.lineSequence().mapNotNull { IMPORT_LINE.find(it)?.groupValues?.get(1) }.toList()

    /**
     * Where an `import` line for a new module goes in [source]: the start of the line after the
     * last import, else after the `module` line, else the top of the file.
     */
    fun insertionOffset(source: String): Int {
        var offset = 0
        var afterImports = -1
        var afterModule = -1
        for (line in source.splitToSequence('\n')) {
            val next = (offset + line.length + 1).coerceAtMost(source.length)
            if (IMPORT_LINE.containsMatchIn(line)) afterImports = next
            else if (afterModule < 0 && line.startsWith("module ")) afterModule = next
            offset += line.length + 1
        }
        return when {
            afterImports >= 0 -> afterImports
            afterModule >= 0 -> afterModule
            else -> 0
        }
    }

    /**
     * The text to insert at [insertionOffset] to import [module]; null when [source] imports it
     * already. Separates the first import from a `module` line, and from code when the file has
     * neither.
     */
    fun importText(source: String, module: String): String? {
        val existing = imports(source)
        if (module in existing) return null
        val offset = insertionOffset(source)
        val needsLeadingBreak = offset > 0 && source[offset - 1] != '\n'
        val firstImport = existing.isEmpty()
        return buildString {
            if (needsLeadingBreak) append('\n')
            if (firstImport && offset > 0) append('\n')
            append("import ").append(module).append('\n')
            if (firstImport && offset == 0 && source.isNotEmpty()) append('\n')
        }
    }
}
