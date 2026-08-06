package io.github.mmhelloworld.idrisintellij.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Path

class IdrisPackageFileTest {

    private val dir = Path.of("/work/project")

    private fun parse(content: String): IdrisPackageFile =
        IdrisPackageFile.parse(dir.resolve("app.ipkg"), content)

    @Test
    fun `runnable package with defaults`() {
        val ipkg = parse(
            """
            package app
            version = 0.1.0
            sourcedir = "src"
            main = Main
            executable = app
            """.trimIndent(),
        )
        assertEquals("app", ipkg.packageName)
        assertEquals("Main", ipkg.main)
        assertEquals("app", ipkg.executable)
        assertEquals("src", ipkg.sourceDir)
        assertEquals(dir.resolve("build/exec"), ipkg.outputDirectory())
        assertEquals(dir.resolve("build/exec/app_app"), ipkg.appDirectory())
    }

    @Test
    fun `builddir and outputdir overrides are honored`() {
        val ipkg = parse(
            """
            package app
            main = Main
            executable = "my-app"
            builddir = "target"
            """.trimIndent(),
        )
        assertEquals(dir.resolve("target/exec/my-app_app"), ipkg.appDirectory())

        val explicitOutput = parse(
            """
            package app
            executable = app
            outputdir = "dist"
            """.trimIndent(),
        )
        assertEquals(dir.resolve("dist/app_app"), explicitOutput.appDirectory())
    }

    @Test
    fun `library packages have no executable`() {
        val ipkg = parse(
            """
            package core
            version = 0.1.0
            sourcedir = "src"
            modules = Core
            """.trimIndent(),
        )
        assertNull(ipkg.main)
        assertNull(ipkg.executable)
        assertNull(ipkg.appDirectory())
    }
}
