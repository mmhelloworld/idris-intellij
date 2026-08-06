package io.github.mmhelloworld.idrisintellij.debugger

import io.github.mmhelloworld.idrisintellij.debugger.IdrisFragmentSupport.TypedVariable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * Pins the generated fragment against the real JVM-backend compiler: the
 * exact recipe the debugger relies on (IDRIS2_PATH imports, %export shape,
 * emitted class set) — see docs/DEBUGGING.md. Skipped when `idris2` is not
 * on the PATH or the sample project has not been built.
 */
class IdrisFragmentCompileIntegrationTest {

    @Test
    fun `generated fragment compiles against the sample project`() {
        val idris2 = System.getenv("IDRIS2_TEST_EXECUTABLE")
            ?: findOnPath("idris2")
            ?: run { assumeTrue("idris2 not available", false); return }
        val sampleTtc = Path.of("sample", "build", "ttc").toAbsolutePath()
        assumeTrue("sample project not built", Files.isDirectory(sampleTtc))

        val scratch = Files.createTempDirectory("idris-fragment-test")
        try {
            val variables = listOf(TypedVariable("radius", "Double"), TypedVariable("shape", "Shape"))
            Files.writeString(
                scratch.resolve("DebugFragment.idr"),
                IdrisFragmentSupport.fragmentSource("area shape > radius * radius", listOf("Shapes"), variables),
            )
            Files.writeString(scratch.resolve("debugfragment.ipkg"), IdrisFragmentSupport.ipkgSource(emptyList()))

            val process = ProcessBuilder(idris2, "--build", "debugfragment.ipkg")
                .directory(scratch.toFile())
                .redirectErrorStream(true)
                .also { it.environment()["IDRIS2_PATH"] = sampleTtc.toString() }
                .start()
            val finished = process.waitFor(3, TimeUnit.MINUTES)
            val output = process.inputStream.bufferedReader().readText()
            assertTrue("compile timed out", finished)
            assertEquals("compile failed:\n$output", 0, process.exitValue())

            val appDir = scratch.resolve("build/exec/debugfragment_app")
            val emitted = Files.walk(appDir).use { paths ->
                paths.filter { it.toString().endsWith(".class") }
                    .map { appDir.relativize(it).toString().removeSuffix(".class").replace(File.separatorChar, '.') }
                    .toList()
            }
            val injected = emitted.filter {
                IdrisFragmentSupport.injectionPolicy(it) != IdrisFragmentSupport.InjectionPolicy.SKIP
            }
            assertTrue("boolean entry missing in $emitted", IdrisFragmentSupport.CONDITION_CLASS in injected)
            assertTrue("watch entry missing in $emitted", IdrisFragmentSupport.WATCH_CLASS in injected)
            assertTrue("module class missing in $emitted", "debugfragment.DebugFragment" in injected)
            assertTrue("runtime classes must not be injected", injected.none { it.startsWith("io.") })
        } finally {
            scratch.toFile().deleteRecursively()
        }
    }

    private fun findOnPath(name: String): String? =
        System.getenv("PATH").orEmpty().split(File.pathSeparator)
            .map { Path.of(it, name) }
            .firstOrNull { Files.isExecutable(it) }
            ?.toString()
}
