package io.github.mmhelloworld.idrisintellij.run

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.JavaCommandLineState
import com.intellij.execution.configurations.JavaParameters
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.openapi.projectRoots.JavaSdkType
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SimpleJavaSdkType
import com.intellij.openapi.roots.ProjectRootManager
import io.github.mmhelloworld.idrisintellij.navigation.IdrisJvmFfi
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.streams.asSequence

/**
 * The `java` command line for the compiled output. Building the package
 * happens earlier in [IdrisBuildBeforeRunTaskProvider] — this method runs
 * under a read action (see JavaCommandLineState.getJavaParameters), so it
 * must only assemble parameters, never run the compiler.
 */
class IdrisRunProfileState(
    environment: ExecutionEnvironment,
    private val configuration: IdrisRunConfiguration,
) : JavaCommandLineState(environment) {

    override fun createJavaParameters(): JavaParameters {
        val ipkg = configuration.parsedIpkg()
            ?: throw ExecutionException("Cannot read the .ipkg file for '${configuration.name}'")
        val appDir = ipkg.appDirectory()?.takeIf { it.isDirectory() }
            ?: throw ExecutionException(
                "Build output not found at ${ipkg.appDirectory()}. " +
                    "Does ${ipkg.path.fileName} declare 'executable' and 'main', and is the " +
                    "'Build Idris package' before-launch task enabled?",
            )
        val parameters = JavaParameters()
        parameters.jdk = resolveJdk()
        parameters.classPath.add(appDir.toString())
        Files.list(appDir).use { entries ->
            entries.asSequence()
                .filter { it.name.endsWith(".jar") }
                .forEach { parameters.classPath.add(it.toString()) }
        }
        // The Java libraries the program calls through the FFI: the module's dependencies (what
        // `mvn idris:run` puts on the classpath) and the package file's own `jvmclasspath`. They
        // follow the build output so the freshly built classes win over a stale module output.
        IdrisJvmFfi.moduleClasspathEntries(configuration.project, ipkg.directory)
            .forEach { parameters.classPath.add(it) }
        ipkg.jvmClasspathEntries().forEach { parameters.classPath.add(it.toString()) }
        parameters.mainClass = findMainClass(appDir, ipkg)
        parameters.vmParametersList.addParametersString(configuration.vmOptions)
        parameters.programParametersList.addParametersString(configuration.programArguments)
        parameters.workingDirectory = ipkg.directory.toString()
        parameters.setUseDynamicClasspath(false)
        return parameters
    }

    /**
     * The entry point is `<program>/JvmMain.class` where `<program>` is the
     * mangled executable name; scanning for it avoids reimplementing the
     * compiler's name mangling.
     */
    private fun findMainClass(appDir: Path, ipkg: IdrisPackageFile): String {
        Files.walk(appDir, 2).use { paths ->
            val jvmMain = paths.asSequence()
                .filter { it.name == "JvmMain.class" }
                .sortedBy { it.toString() }
                .firstOrNull()
            if (jvmMain != null) {
                return appDir.relativize(jvmMain).toString()
                    .removeSuffix(".class")
                    .replace(java.io.File.separatorChar, '.')
            }
        }
        // Fall back to the executable name as the package (true for names
        // that need no mangling).
        return "${ipkg.executable}.JvmMain"
    }

    private fun resolveJdk(): Sdk {
        val projectSdk = ProjectRootManager.getInstance(configuration.project).projectSdk
        if (projectSdk != null && projectSdk.sdkType is JavaSdkType) return projectSdk
        val home = System.getenv("JAVA_HOME")?.takeIf { Files.isDirectory(Path.of(it)) }
            ?: System.getProperty("java.home")
            ?: throw ExecutionException("No JDK found: set a project SDK or JAVA_HOME")
        return SimpleJavaSdkType.getInstance().createJdk("Idris JVM", home)
    }
}
