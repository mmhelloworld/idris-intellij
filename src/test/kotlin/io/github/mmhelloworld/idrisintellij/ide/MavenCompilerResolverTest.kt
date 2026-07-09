package io.github.mmhelloworld.idrisintellij.ide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

class MavenCompilerResolverTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun writePom(dir: Path, content: String): Path {
        Files.createDirectories(dir)
        return Files.writeString(dir.resolve("pom.xml"), content)
    }

    /**
     * A fake unpacked distribution: <home>/<version>/idris2-<version>/exec/idris2_app.
     * Deliberately no launcher script — the resolver must not need one.
     */
    private fun cacheDistribution(home: Path, version: String): Path {
        val distribution = home.resolve(version).resolve("idris2-$version")
        Files.createDirectories(distribution.resolve("exec").resolve("idris2_app"))
        return distribution
    }

    private fun assertLaunches(distribution: Path, launch: CompilerLaunch?) {
        val appDir = distribution.resolve("exec").resolve("idris2_app")
        checkNotNull(launch)
        assertEquals("idris2.JvmMain", launch.command.last())
        assertTrue(launch.command.first().contains("java"))
        val classpath = launch.command[launch.command.indexOf("-cp") + 1]
        assertEquals("$appDir${File.pathSeparator}$appDir${File.separator}*", classpath)
        assertEquals(distribution.resolve("env").toString(), launch.environment["IDRIS2_PREFIX"])
        assertEquals(appDir, launch.appDir)
    }

    @Test
    fun `resolves version from runtime dependency with property from parent pom`() {
        val repo = temp.newFolder("repo").toPath()
        val home = temp.newFolder("home").toPath()
        writePom(repo, """
            <project>
                <properties><idris.version>0.8.4</idris.version></properties>
            </project>
        """.trimIndent())
        // examples/ itself has no pom, as in a typical reactor with nested module paths.
        val module = repo.resolve("examples").resolve("hello")
        writePom(module, """
            <project>
                <dependencies>
                    <dependency>
                        <groupId>io.github.mmhelloworld</groupId>
                        <artifactId>idris-jvm-runtime</artifactId>
                        <version>${'$'}{idris.version}</version>
                    </dependency>
                </dependencies>
            </project>
        """.trimIndent())
        val distribution = cacheDistribution(home, "0.8.4")

        assertLaunches(distribution, MavenCompilerResolver.resolveFor(module, home))
    }

    @Test
    fun `no launcher script is required`() {
        val repo = temp.newFolder("repo").toPath()
        val home = temp.newFolder("home").toPath()
        writePom(repo, """
            <project>
                <dependencies>
                    <dependency><artifactId>idris-jvm-runtime</artifactId><version>0.8.4</version></dependency>
                </dependencies>
            </project>
        """.trimIndent())
        val distribution = cacheDistribution(home, "0.8.4")

        assertLaunches(distribution, MavenCompilerResolver.resolveFor(repo, home))
    }

    @Test
    fun `compilerVersion property overrides the dependency version`() {
        val repo = temp.newFolder("repo").toPath()
        val home = temp.newFolder("home").toPath()
        writePom(repo, """
            <project>
                <properties><idris.compilerVersion>0.9.0</idris.compilerVersion></properties>
                <dependencies>
                    <dependency><artifactId>idris-jvm-runtime</artifactId><version>0.8.4</version></dependency>
                </dependencies>
            </project>
        """.trimIndent())
        cacheDistribution(home, "0.8.4")
        val overridden = cacheDistribution(home, "0.9.0")

        assertLaunches(overridden, MavenCompilerResolver.resolveFor(repo, home))
    }

    @Test
    fun `null without any pom`() {
        val home = temp.newFolder("home").toPath()
        cacheDistribution(home, "0.8.4")
        assertNull(MavenCompilerResolver.resolveFor(temp.newFolder("plain").toPath(), home))
    }

    @Test
    fun `null when the distribution is not cached`() {
        val repo = temp.newFolder("repo").toPath()
        writePom(repo, """
            <project>
                <dependencies>
                    <dependency><artifactId>idris-jvm-runtime</artifactId><version>0.8.4</version></dependency>
                </dependencies>
            </project>
        """.trimIndent())
        assertNull(MavenCompilerResolver.resolveFor(repo, temp.newFolder("empty-home").toPath()))
    }

    @Test
    fun `null when a property reference cannot be resolved`() {
        val repo = temp.newFolder("repo").toPath()
        val home = temp.newFolder("home").toPath()
        writePom(repo, """
            <project>
                <dependencies>
                    <dependency><artifactId>idris-jvm-runtime</artifactId><version>${'$'}{missing.property}</version></dependency>
                </dependencies>
            </project>
        """.trimIndent())
        cacheDistribution(home, "0.8.4")
        assertNull(MavenCompilerResolver.resolveFor(repo, home))
    }
}
