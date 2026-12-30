package io.github.mmhelloworld.idrisintellij.run

import java.io.File
import java.nio.file.Files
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
    val jvmClasspath: String? = null,
) {
    val directory: Path get() = path.parent ?: path.toAbsolutePath().parent

    /** `build/exec` unless overridden; relative paths are ipkg-relative. */
    fun outputDirectory(): Path {
        val build = buildDir ?: "build"
        val output = outputDir ?: "$build/exec"
        return directory.resolve(output).normalize()
    }

    fun appDirectory(): Path? = executable?.let { outputDirectory().resolve("${it}_app") }

    /** Both `main` and `executable` are declared, so the package builds something to launch. */
    val isRunnable: Boolean get() = main != null && executable != null

    /** Where the `main` module's source may live: `<sourcedir>/<Main/Module>.idr` or `.lidr`. */
    fun mainSourceFiles(): List<Path> {
        val module = main ?: return emptyList()
        val base = directory.resolve(sourceDir ?: ".").resolve(module.replace('.', '/')).normalize()
        return listOf("idr", "lidr").map { base.resolveSibling("${base.fileName}.$it") }
    }

    /**
     * The `jvmclasspath` entries (what a build without Maven reflects `jvmimports` off), resolved
     * against the package directory. The program needs the same entries at run time.
     */
    fun jvmClasspathEntries(): List<Path> =
        jvmClasspath.orEmpty().split(File.pathSeparatorChar, ',')
            .map(String::trim).filter(String::isNotEmpty)
            .map { directory.resolve(it).normalize() }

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
                jvmClasspath = fields["jvmclasspath"],
            )
        }

        /**
         * The runnable package [file] launches: [file] itself when it is a runnable `.ipkg`, or the
         * package in the nearest ancestor directory holding package files whose `main` module is
         * [file]. Null for any other source file, so only a program's entry module is offered to run.
         */
        fun runnableFor(file: Path): IdrisPackageFile? {
            val absolute = file.toAbsolutePath().normalize()
            if (absolute.fileName.toString().endsWith(".ipkg")) return read(absolute)?.takeIf { it.isRunnable }
            val packages = generateSequence(absolute.parent) { it.parent }
                .map(::packageFilesIn)
                .firstOrNull { it.isNotEmpty() }
                ?: return null
            return packages.mapNotNull(::read).firstOrNull { it.isRunnable && absolute in it.mainSourceFiles() }
        }

        private fun read(path: Path): IdrisPackageFile? =
            runCatching { parse(path, Files.readString(path)) }.getOrNull()

        private fun packageFilesIn(directory: Path): List<Path> = runCatching {
            Files.list(directory).use { entries ->
                entries.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".ipkg") }.sorted().toList()
            }
        }.getOrDefault(emptyList())
    }
}
