package io.github.mmhelloworld.idrisintellij.ide

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener

/**
 * Restarts the compiler sessions when the project's libraries change (a Maven
 * or Gradle sync, an edited dependency), because a session's `--jvm-classpath`
 * is fixed at start. See [IdrisIdeService.restartIfClasspathChanged].
 */
class IdrisModuleRootListener(private val project: Project) : ModuleRootListener {

    override fun rootsChanged(event: ModuleRootEvent) {
        if (project.isDisposed) return
        val service = project.getServiceIfCreated(IdrisIdeService::class.java) ?: return
        ApplicationManager.getApplication().executeOnPooledThread { service.restartIfClasspathChanged() }
    }
}
