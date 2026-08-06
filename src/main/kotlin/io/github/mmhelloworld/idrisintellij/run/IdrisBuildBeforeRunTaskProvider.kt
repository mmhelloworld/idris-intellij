package io.github.mmhelloworld.idrisintellij.run

import com.intellij.execution.BeforeRunTask
import com.intellij.execution.BeforeRunTaskProvider
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.progress.ProgressIndicatorProvider
import com.intellij.openapi.util.Key
import io.github.mmhelloworld.idrisintellij.ide.CompilerLaunch
import io.github.mmhelloworld.idrisintellij.ide.MavenCompilerResolver
import io.github.mmhelloworld.idrisintellij.lang.IdrisIcons
import io.github.mmhelloworld.idrisintellij.settings.IdrisSettings
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import javax.swing.Icon

/**
 * Builds the run configuration's `.ipkg` (`idris2 --build`) before launch.
 * A before-run task rather than part of the run state because the Java
 * runners compute [com.intellij.execution.configurations.JavaCommandLineState]
 * parameters under a read action, where a long synchronous compile must not
 * run; before-run tasks execute earlier, on a pooled thread, cancellable.
 */
class IdrisBuildBeforeRunTaskProvider : BeforeRunTaskProvider<IdrisBuildBeforeRunTaskProvider.Task>() {

    class Task : BeforeRunTask<Task>(ID) {
        init {
            isEnabled = true
        }
    }

    override fun getId(): Key<Task> = ID

    override fun getName(): String = "Build Idris package"

    override fun getIcon(): Icon = IdrisIcons.FILE

    override fun createTask(configuration: RunConfiguration): Task? =
        if (configuration is IdrisRunConfiguration) Task() else null

    override fun executeTask(
        context: DataContext,
        configuration: RunConfiguration,
        environment: ExecutionEnvironment,
        task: Task,
    ): Boolean {
        val runConfiguration = configuration as? IdrisRunConfiguration ?: return true
        val ipkg = runConfiguration.parsedIpkg() ?: run {
            notifyFailure(environment, "Cannot read the .ipkg file for '${runConfiguration.name}'")
            return false
        }
        val launch = resolveCompiler(ipkg.directory)
        val command = GeneralCommandLine(launch.command + listOf("--build", ipkg.path.fileName.toString()))
            .withWorkDirectory(ipkg.directory.toFile())
            .withCharset(StandardCharsets.UTF_8)
            .withEnvironment(launch.environment)
        ProgressIndicatorProvider.getGlobalProgressIndicator()?.text = "Building ${ipkg.path.fileName}..."
        val output = try {
            val handler = CapturingProcessHandler(command)
            ProgressIndicatorProvider.getGlobalProgressIndicator()
                ?.let { handler.runProcessWithProgressIndicator(it) }
                ?: handler.runProcess()
        } catch (e: Exception) {
            notifyFailure(environment, "Could not start idris2 (${launch.displayName}): ${e.message}")
            return false
        }
        if (output.isCancelled) return false
        if (output.exitCode != 0) {
            val detail = (output.stdout + "\n" + output.stderr).trim()
            notifyFailure(environment, "idris2 --build ${ipkg.path.fileName} failed (exit ${output.exitCode}):\n$detail")
            return false
        }
        return true
    }

    /** Same resolution order as the ide-mode launcher: settings, Maven cache, PATH. */
    private fun resolveCompiler(root: Path): CompilerLaunch {
        val settings = IdrisSettings.getInstance()
        settings.idris2Path.takeIf { it.isNotBlank() }?.let { return CompilerLaunch.forExecutable(it) }
        MavenCompilerResolver.resolveFor(root)?.let { return it }
        return CompilerLaunch.forExecutable(settings.resolveExecutable())
    }

    private fun notifyFailure(environment: ExecutionEnvironment, message: String) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup("Idris")
            .createNotification("Idris build failed", message, NotificationType.ERROR)
            .notify(environment.project)
    }

    companion object {
        val ID: Key<Task> = Key.create("IdrisBuildBeforeRun")
    }
}
