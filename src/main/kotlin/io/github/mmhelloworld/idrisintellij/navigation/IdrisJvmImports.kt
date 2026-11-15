package io.github.mmhelloworld.idrisintellij.navigation

/**
 * The `jvmimports` field of an `.ipkg` file: the JVM classes (internal names such as
 * `java/util/ArrayList`, comma-separated) the compiler generates FFI bindings for at build time.
 * Pure text transformations over the package file's content, so they are unit-testable and leave
 * the rest of the file byte-for-byte untouched.
 */
object IdrisJvmImports {

    private val FIELD = Regex("""(?m)^(\s*jvmimports\s*=\s*")([^"]*)(")""")

    /** Classes listed in the field, in order; empty when the field is absent. */
    fun classes(content: String): List<String> =
        FIELD.find(content)?.groupValues?.get(2)
            ?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)
            ?: emptyList()

    /**
     * [content] with [internalClass] listed in `jvmimports`: appended to an existing field, or the
     * field added at the end of the file when missing. Unchanged when already listed.
     */
    fun withClass(content: String, internalClass: String): String {
        if (internalClass in classes(content)) return content
        val match = FIELD.find(content)
        if (match != null) {
            val existing = match.groupValues[2].trim()
            val joined = if (existing.isEmpty()) internalClass else "$existing, $internalClass"
            return content.replaceRange(match.range, "${match.groupValues[1]}$joined${match.groupValues[3]}")
        }
        val separator = if (content.isEmpty() || content.endsWith("\n")) "" else "\n"
        return "$content$separator\n-- JVM classes to generate FFI bindings for (internal names, comma-separated)\n" +
            "jvmimports = \"$internalClass\"\n"
    }
}
