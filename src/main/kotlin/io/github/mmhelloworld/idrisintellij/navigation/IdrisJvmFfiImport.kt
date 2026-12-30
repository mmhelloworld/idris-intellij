package io.github.mmhelloworld.idrisintellij.navigation

import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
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
import io.github.mmhelloworld.idrisintellij.ide.IdrisCompilerResolver
import io.github.mmhelloworld.idrisintellij.ide.IdrisIdeService
import io.github.mmhelloworld.idrisintellij.ide.JvmBackend
import java.io.File
import java.nio.file.Paths

/**
 * Java-FFI binding generation driven from the IDE. Catalog completion offers a class's full surface;
 * when the user accepts a member that has not yet been generated, this (re)generates the binding so
 * the inserted reference resolves.
 *
 * How the class gets requested depends on the backend, newest first:
 *  - [CLASS_IMPORTS_MINIMUM] or newer: the source file imports the class (`import Java.Util.ArrayList`),
 *    which is all the compiler needs. The import line is added unless the file has it or the package
 *    file already lists the class.
 *  - [JVM_IMPORTS_MINIMUM] or newer: the class is recorded in the package file's `jvmimports`.
 *  - older: a bare `--jvm-ffi-import <class>` that writes the module next to the sources.
 * With a package file the compiler is run with `--find-ipkg`, which generates the bindings under
 * `<build dir>/jvm-ffi` — the same thing a build does, so the IDE never diverges from Maven or the
 * command line.
 *
 * Either way generation shells out to a cold `idris2` run (~3-4s — acceptable for this one-off accept
 * action, unlike the per-keystroke catalog which uses the warm ide-mode process). It is demand-driven:
 * the importer re-scans the now-saved source, so the just-inserted reference is picked up and emitted
 * alongside the previously-generated members.
 */
object IdrisJvmFfi {

    /** First backend whose package files accept `jvmimports` and whose bindings live under the build dir. */
    val JVM_IMPORTS_MINIMUM = JvmBackend.Version(0, 8, 7)

    /** First backend that generates bindings for a class a source imports by name. */
    val CLASS_IMPORTS_MINIMUM = JvmBackend.Version(0, 8, 9)

    /** The module's resolved dependency classpath (jars/dirs, no SDK), path-separator joined; "" if none. */
    fun moduleClasspath(project: Project, file: VirtualFile): String =
        moduleClasspathEntries(project, file).joinToString(File.pathSeparator)

    /** [moduleClasspath] as separate entries. Needs a read action. */
    fun moduleClasspathEntries(project: Project, file: VirtualFile): List<String> {
        val module = ModuleUtilCore.findModuleForFile(file, project) ?: return emptyList()
        return OrderEnumerator.orderEntries(module).recursively().withoutSdk().classes().pathsList.pathList
    }

    /** [moduleClasspath] of the module containing [directory]; takes its own read action. */
    fun moduleClasspath(project: Project, directory: java.nio.file.Path): String =
        moduleClasspathEntries(project, directory).joinToString(File.pathSeparator)

    /** [moduleClasspathEntries] of the module containing [directory]; takes its own read action. */
    fun moduleClasspathEntries(project: Project, directory: java.nio.file.Path): List<String> {
        val file = LocalFileSystem.getInstance().findFileByNioFile(directory) ?: return emptyList()
        return ReadAction.compute<List<String>, RuntimeException> {
            if (project.isDisposed) emptyList() else moduleClasspathEntries(project, file)
        }
    }

    fun regenerate(project: Project, file: VirtualFile, internalClass: String) {
        val service = IdrisIdeService.getInstance(project)
        val root = service.rootFor(file)
        val classpath = moduleClasspath(project, file)
        val relativePath = runCatching { root.relativize(Paths.get(file.path)).toString() }.getOrDefault(file.path)
        val packageFile = packageFileIn(root)

        ProgressManager.getInstance().run(
            object : Task.Backgroundable(project, "Generating Java FFI bindings for $internalClass", true) {
                override fun run(indicator: ProgressIndicator) {
                    // The project's own compiler (resolving it reads pom.xml files, hence in here).
                    val launch = IdrisCompilerResolver.resolve(root)
                    val version = JvmBackend.detectVersion(launch.appDir)
                    val viaPackageFile = packageFile != null && version != null && version >= JVM_IMPORTS_MINIMUM
                    val classModule = IdrisClassImports.moduleName(internalClass)
                        ?.takeIf { version != null && version >= CLASS_IMPORTS_MINIMUM }
                    val listed = packageFile != null && isListed(packageFile, internalClass)
                    if (classModule != null) {
                        // the import is the request; a class the package file lists needs nothing
                        if (!listed) addImport(project, file, classModule)
                    } else if (viaPackageFile && !recordImport(packageFile!!, internalClass)) {
                        notify(project, "Could not add $internalClass to jvmimports in ${packageFile.fileName}", NotificationType.ERROR)
                        return
                    }
                    val params = buildList {
                        add("--no-banner"); add("--no-color"); add("--console-width"); add("0")
                        if (classpath.isNotEmpty()) {
                            add("--jvm-classpath"); add(classpath)
                        }
                        if (viaPackageFile) {
                            // the class is imported or listed by now; --find-ipkg generates every
                            // requested class's bindings under <build dir>/jvm-ffi, as a build would
                            add("--find-ipkg")
                        } else if (classModule != null) {
                            // no package file: the import alone requests the class
                        } else {
                            add("--jvm-ffi-import"); add(internalClass)
                        }
                        // --check generates then typechecks and exits. A non-zero exit from unrelated
                        // in-progress errors is fine — the modules are already written.
                        add("--check"); add(relativePath)
                    }
                    val commandLine = GeneralCommandLine(launch.command + params)
                        .withWorkDirectory(root.toFile())
                        .withEnvironment(launch.environment)
                    val output = try {
                        CapturingProcessHandler(commandLine).runProcess(120_000)
                    } catch (e: Exception) {
                        notify(project, "Could not run idris2 (${launch.displayName}): ${e.message}", NotificationType.ERROR)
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

    private fun isListed(packageFile: java.nio.file.Path, internalClass: String): Boolean = try {
        internalClass in IdrisJvmImports.classes(java.nio.file.Files.readString(packageFile))
    } catch (_: Exception) {
        false
    }

    /** Adds `import [classModule]` to [file] unless it is there, and saves it for the compiler to read. */
    private fun addImport(project: Project, file: VirtualFile, classModule: String) {
        ApplicationManager.getApplication().invokeAndWait {
            if (project.isDisposed) return@invokeAndWait
            val documents = FileDocumentManager.getInstance()
            val document = documents.getDocument(file) ?: return@invokeAndWait
            val text = IdrisClassImports.importText(document.text, classModule) ?: return@invokeAndWait
            WriteCommandAction.runWriteCommandAction(project, "Import $classModule", null, {
                document.insertString(IdrisClassImports.insertionOffset(document.text), text)
            })
            documents.saveDocument(document)
        }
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
