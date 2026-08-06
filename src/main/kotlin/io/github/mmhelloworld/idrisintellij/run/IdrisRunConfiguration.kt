package io.github.mmhelloworld.idrisintellij.run

import com.intellij.execution.Executor
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.LocatableConfigurationBase
import com.intellij.execution.configurations.ModuleRunProfile
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.configurations.RuntimeConfigurationWarning
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.openapi.module.Module
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.JDOMExternalizerUtil
import org.jdom.Element
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText

/**
 * Runs the executable of an `.ipkg` package: `idris2 --build` first, then
 * `java -cp <outputdir>/<executable>_app:... <program>.JvmMain`.
 *
 * Implements [ModuleRunProfile] so the Java plugin's stock runners pick it up:
 * DefaultJavaProgramRunner for Run and GenericDebuggerRunner for Debug (which
 * is what makes breakpoints/JDWP work with zero debugger plumbing here).
 */
class IdrisRunConfiguration(
    project: Project,
    factory: ConfigurationFactory,
    name: String,
) : LocatableConfigurationBase<RunProfileState>(project, factory, name), ModuleRunProfile {

    var ipkgPath: String = ""
    var programArguments: String = ""
    var vmOptions: String = DEFAULT_VM_OPTIONS

    override fun getModules(): Array<Module> = Module.EMPTY_ARRAY

    override fun getConfigurationEditor(): SettingsEditor<out RunConfiguration> =
        IdrisRunSettingsEditor(project)

    override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState =
        IdrisRunProfileState(environment, this)

    /** Explicit path, else the only `.ipkg` directly under the project root. */
    fun resolveIpkg(): Path? {
        if (ipkgPath.isNotBlank()) {
            val path = Path.of(ipkgPath).let { if (it.isAbsolute) it else basePath()?.resolve(it) ?: it }
            return path.takeIf { it.isRegularFile() }
        }
        val base = basePath() ?: return null
        return runCatching { base.listDirectoryEntries("*.ipkg").singleOrNull() }.getOrNull()
    }

    fun parsedIpkg(): IdrisPackageFile? = resolveIpkg()?.let { path ->
        runCatching { IdrisPackageFile.parse(path, path.readText()) }.getOrNull()
    }

    private fun basePath(): Path? = project.basePath?.let(Path::of)

    override fun checkConfiguration() {
        val ipkg = resolveIpkg()
            ?: throw RuntimeConfigurationError(
                if (ipkgPath.isBlank()) "No .ipkg file found in the project root; set one explicitly"
                else "No .ipkg file at '$ipkgPath'",
            )
        val parsed = IdrisPackageFile.parse(ipkg, ipkg.readText())
        if (parsed.executable == null || parsed.main == null) {
            throw RuntimeConfigurationError(
                "${ipkg.fileName} must declare both 'main = <module>' and 'executable = <name>' to be runnable",
            )
        }
        val hasBuildTask = beforeRunTasks.any { it.providerId == IdrisBuildBeforeRunTaskProvider.ID && it.isEnabled }
        if (!hasBuildTask && parsed.appDirectory()?.let(Files::isDirectory) != true) {
            throw RuntimeConfigurationWarning(
                "Build output ${parsed.appDirectory()} does not exist yet; enable the " +
                    "'Build Idris package' before-launch task or build the package first",
            )
        }
    }

    override fun writeExternal(element: Element) {
        super.writeExternal(element)
        JDOMExternalizerUtil.writeField(element, "ipkg", ipkgPath)
        JDOMExternalizerUtil.writeField(element, "programArguments", programArguments)
        JDOMExternalizerUtil.writeField(element, "vmOptions", vmOptions)
    }

    override fun readExternal(element: Element) {
        super.readExternal(element)
        ipkgPath = JDOMExternalizerUtil.readField(element, "ipkg", "")
        programArguments = JDOMExternalizerUtil.readField(element, "programArguments", "")
        vmOptions = JDOMExternalizerUtil.readField(element, "vmOptions", DEFAULT_VM_OPTIONS)
    }

    companion object {
        // The compiler's own launcher script uses -Xss8m; deep recursion is
        // normal for Idris programs, so keep that default.
        const val DEFAULT_VM_OPTIONS = "-Xss8m"
    }
}
