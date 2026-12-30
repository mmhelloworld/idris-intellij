package io.github.mmhelloworld.idrisintellij.actions

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import io.github.mmhelloworld.idrisintellij.ide.IdrisIdeService

/**
 * Kills the project's compiler processes and re-analyses the open files, which
 * starts fresh ones. This is the way out when a session is stuck or the plugin
 * has given up starting the compiler (a wrong path, a compiler too old for the
 * package file), and it picks up a changed compiler or classpath.
 *
 * Registered in the Tools menu so it is reachable from Find Action; the Idris
 * REPL toolbar offers the same thing.
 */
class IdrisRestartAction : AnAction() {

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        IdrisIdeService.getInstance(project).restart()
        DaemonCodeAnalyzer.getInstance(project).restart()
    }

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
}
