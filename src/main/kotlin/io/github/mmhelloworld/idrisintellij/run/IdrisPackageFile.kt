package io.github.mmhelloworld.idrisintellij.run

import java.nio.file.Path

/**
 * The `.ipkg` fields that matter for running a program: `main` and
 * `executable` say what to launch, `builddir`/`outputdir` say where the JVM
 * backend wrote the classes ([appDirectory] = `<outputdir>/<executable>_app`,
 * mirroring the compiler's launcher script layout).
 */
data class IdrisPackageFile(
    val path: Path,
    val packageName: String?,
    val main: String?,
    val executable: String?,
    val sourceDir: String?,
    val buildDir: String?,
    val outputDir: String?,
) {
    val directory: Path get() = path.parent ?: path.toAbsolutePath().parent

    /** `build/exec` unless overridden; relative paths are ipkg-relative. */
    fun outputDirectory(): Path {
        val build = buildDir ?: "build"
        val output = outputDir ?: "$build/exec"
        return directory.resolve(output).normalize()
    }

    fun appDirectory(): Path? = executable?.let { outputDirectory().resolve("${it}_app") }

    companion object {
        // `field = value`; values are bare words, quoted strings, or dotted names.
        private val FIELD = Regex("""(?m)^\s*([a-zA-Z]+)\s*=\s*("([^"]*)"|\S+)\s*$""")

        fun parse(path: Path, content: String): IdrisPackageFile {
            val fields = FIELD.findAll(content).associate { match ->
                val (name, raw, quoted) = match.destructured
                name.lowercase() to quoted.ifEmpty { raw }
            }
            val packageName = Regex("""(?m)^\s*package\s+(\S+)""").find(content)?.groupValues?.get(1)
            return IdrisPackageFile(
                path = path,
                packageName = packageName,
                main = fields["main"],
                executable = fields["executable"],
                sourceDir = fields["sourcedir"],
                buildDir = fields["builddir"],
                outputDir = fields["outputdir"],
            )
        }
    }
}
