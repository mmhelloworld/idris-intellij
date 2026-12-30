package io.github.mmhelloworld.idrisintellij.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

class IdrisPackageFileTest {

    @get:Rule
    val temp = TemporaryFolder()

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

    @Test
    fun `jvmclasspath entries resolve against the package directory`() {
        val ipkg = parse(
            """
            package app
            main = Main
            executable = app
            jvmclasspath = "lib/commons-lang3.jar, /opt/libs/other.jar"
            """.trimIndent(),
        )
        assertEquals(
            listOf(dir.resolve("lib/commons-lang3.jar"), Path.of("/opt/libs/other.jar")),
            ipkg.jvmClasspathEntries(),
        )
        assertEquals(emptyList<Path>(), parse("package app").jvmClasspathEntries())
    }

    @Test
    fun `only the main module and the package file are runnable`() {
        val root = temp.newFolder("project").toPath().toRealPath()
        val ipkg = root.resolve("app.ipkg")
        Files.writeString(ipkg, "package app\nsourcedir = \"src\"\nmain = App.Main\nexecutable = app\n")
        val main = Files.createDirectories(root.resolve("src/App")).resolve("Main.idr")
        val other = root.resolve("src/App/Util.idr")
        Files.writeString(main, "module App.Main\n")
        Files.writeString(other, "module App.Util\n")

        assertEquals(ipkg, IdrisPackageFile.runnableFor(main)?.path)
        assertEquals(ipkg, IdrisPackageFile.runnableFor(ipkg)?.path)
        assertNull(IdrisPackageFile.runnableFor(other))
    }

    @Test
    fun `a library package offers nothing to run`() {
        val root = temp.newFolder("library").toPath().toRealPath()
        val ipkg = root.resolve("core.ipkg")
        Files.writeString(ipkg, "package core\nmodules = Main\n")
        val main = root.resolve("Main.idr")
        Files.writeString(main, "module Main\n")

        assertNull(IdrisPackageFile.runnableFor(ipkg))
        assertNull(IdrisPackageFile.runnableFor(main))
    }

    @Test
    fun `the package file naming the module wins among several in one directory`() {
        val root = temp.newFolder("multi").toPath().toRealPath()
        Files.writeString(root.resolve("a.ipkg"), "package a\nmain = Tool\nexecutable = tool\n")
        Files.writeString(root.resolve("b.ipkg"), "package b\nmain = Main\nexecutable = app\n")
        val main = root.resolve("Main.idr")
        Files.writeString(main, "module Main\n")

        assertEquals("app", IdrisPackageFile.runnableFor(main)?.executable)
    }
}
