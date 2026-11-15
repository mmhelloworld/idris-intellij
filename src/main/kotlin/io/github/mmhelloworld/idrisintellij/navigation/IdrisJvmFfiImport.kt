package io.github.mmhelloworld.idrisintellij.navigation

import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.OrderEnumerator
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import io.github.mmhelloworld.idrisintellij.ide.IdrisIdeService
import io.github.mmhelloworld.idrisintellij.ide.JvmBackend
import io.github.mmhelloworld.idrisintellij.settings.IdrisSettings
import java.io.File
import java.nio.file.Paths

/**
 * Java-FFI binding generation driven from the IDE. Catalog completion offers a class's full surface;
 * when the user accepts a member that has not yet been generated, this (re)generates the binding so
 * the inserted reference resolves.
 *
 * With a backend of [JVM_IMPORTS_MINIMUM] or newer the package file is the source of truth: the class
 * is recorded in its `jvmimports` field and the compiler is run with `--find-ipkg`, which generates the
 * bindings for every listed class under `<build dir>/jvm-ffi` — the same thing a build does, so the
 * IDE never diverges from Maven or the command line. Older backends keep the previous flow, a bare
 * `--jvm-ffi-import <class>` that writes the module next to the sources.
 *
 * Either way generation shells out to a cold `idris2` run (~3-4s — acceptable for this one-off accept
 * action, unlike the per-keystroke catalog which uses the warm ide-mode process). It is demand-driven:
 * the importer re-scans the now-saved source, so the just-inserted reference is picked up and emitted
 * alongside the previously-generated members.
 */
object IdrisJvmFfi {

    /** First backend whose package files accept `jvmimports` and whose bindings live under the build dir. */
    val JVM_IMPORTS_MINIMUM = JvmBackend.Version(0, 8, 7)

    /** The module's resolved dependency classpath (jars/dirs, no SDK), path-separator joined; "" if none. */
    fun moduleClasspath(project: Project, file: VirtualFile): String {
        val module = ModuleUtilCore.findModuleForFile(file, project) ?: return ""
        return OrderEnumerator.orderEntries(module).recursively().withoutSdk().classes()
            .pathsList.pathList.joinToString(File.pathSeparator)
    }

    fun regenerate(project: Project, file: VirtualFile, internalClass: String) {
        val service = IdrisIdeService.getInstance(project)
        val root = service.rootFor(file)
        val classpath = moduleClasspath(project, file)
        val executable = IdrisSettings.getInstance().resolveExecutable()
        val relativePath = runCatching { root.relativize(Paths.get(file.path)).toString() }.getOrDefault(file.path)
        val packageFile = packageFileIn(root)
        val version = JvmBackend.detectVersion(executable)
        val viaPackageFile = packageFile != null && version != null && version >= JVM_IMPORTS_MINIMUM

        ProgressManager.getInstance().run(
            object : Task.Backgroundable(project, "Generating Java FFI bindings for $internalClass", true) {
                override fun run(indicator: ProgressIndicator) {
                    if (viaPackageFile && !recordImport(packageFile!!, internalClass)) {
                        notify(project, "Could not add $internalClass to jvmimports in ${packageFile.fileName}", NotificationType.ERROR)
                        return
                    }
                    val params = buildList {
                        add("--no-banner"); add("--no-color"); add("--console-width"); add("0")
                        if (classpath.isNotEmpty()) {
                            add("--jvm-classpath"); add(classpath)
                        }
                        if (viaPackageFile) {
                            // the package file now lists the class; --find-ipkg generates every listed
                            // class's bindings under <build dir>/jvm-ffi, as a build would
                            add("--find-ipkg")
                        } else {
                            add("--jvm-ffi-import"); add(internalClass)
                        }
                        // --check generates then typechecks and exits. A non-zero exit from unrelated
                        // in-progress errors is fine — the modules are already written.
                        add("--check"); add(relativePath)
                    }
                    val commandLine = GeneralCommandLine(executable).withParameters(params).withWorkDirectory(root.toFile())
                    val output = try {
                        CapturingProcessHandler(commandLine).runProcess(120_000)
                    } catch (e: Exception) {
                        notify(project, "Could not run idris2: ${e.message}", NotificationType.ERROR)
                        return
                    }
                    // Generation failing (e.g. the class is not on the classpath) is the one case the
                    // module is NOT updated; the driver prints a clear marker for it.
                    if ((output.stdout + output.stderr).contains("JVM FFI import failed")) {
                        notify(
                            project,
                            "Could not generate FFI bindings for $internalClass — is it on the project classpath?",
                            NotificationType.WARNING,
                        )
                        return
                    }
                    // Surface the (re)generated modules in the VFS, then reload so the new member resolves
                    // (the ide-mode process reads the freshly-written .idr from disk on :load-file).
                    LocalFileSystem.getInstance().findFileByNioFile(root)
                        ?.let { VfsUtil.markDirtyAndRefresh(false, true, true, it) }
                    service.invalidateBuildCaches()
                    service.ensureLoaded(file)
                }
            },
        )
    }

    /** The single `.ipkg` directly in [root], or null (no package file, or an ambiguous several). */
    private fun packageFileIn(root: java.nio.file.Path): java.nio.file.Path? = try {
        java.nio.file.Files.list(root).use { entries ->
            val ipkgs = entries.filter { java.nio.file.Files.isRegularFile(it) && it.fileName.toString().endsWith(".ipkg") }.toList()
            ipkgs.singleOrNull()
        }
    } catch (_: Exception) {
        null
    }

    /** Lists [internalClass] in the package file's `jvmimports`; true when it is (or already was) listed. */
    private fun recordImport(packageFile: java.nio.file.Path, internalClass: String): Boolean = try {
        val content = java.nio.file.Files.readString(packageFile)
        val updated = IdrisJvmImports.withClass(content, internalClass)
        if (updated != content) {
            java.nio.file.Files.writeString(packageFile, updated)
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(packageFile)?.refresh(false, false)
        }
        true
    } catch (_: Exception) {
        false
    }

    private fun notify(project: Project, message: String, type: NotificationType) {
        ApplicationManager.getApplication().invokeLater {
            if (project.isDisposed) return@invokeLater
            NotificationGroupManager.getInstance().getNotificationGroup("Idris")
                .createNotification("Idris FFI", message, type)
                .notify(project)
        }
    }
}

/** On accepting a not-yet-generated Java-FFI member, persist the edit and (re)generate its binding. */
class JvmFfiImportInsertHandler(private val internalClass: String) : InsertHandler<LookupElement> {
    override fun handleInsert(context: InsertionContext, item: LookupElement) {
        val project = context.project
        val virtualFile = context.file.virtualFile ?: return
        val document = context.document
        // Defer past the insertion's own write action, then persist so the demand-driven scanner
        // (which reads source from disk) sees the just-inserted reference.
        ApplicationManager.getApplication().invokeLater {
            FileDocumentManager.getInstance().saveDocument(document)
            IdrisJvmFfi.regenerate(project, virtualFile, internalClass)
        }
    }
}
