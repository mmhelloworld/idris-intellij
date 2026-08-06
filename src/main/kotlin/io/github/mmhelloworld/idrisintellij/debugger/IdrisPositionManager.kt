package io.github.mmhelloworld.idrisintellij.debugger

import com.intellij.debugger.MultiRequestPositionManager
import com.intellij.debugger.NoDataException
import com.intellij.debugger.PositionManagerFactory
import com.intellij.debugger.SourcePosition
import com.intellij.debugger.engine.DebugProcess
import com.intellij.debugger.engine.PositionManagerEx
import com.intellij.debugger.engine.evaluation.EvaluationContext
import com.intellij.debugger.jdi.StackFrameProxyImpl
import com.intellij.debugger.requests.ClassPrepareRequestor
import com.intellij.debugger.ui.impl.watch.StackFrameDescriptorImpl
import com.intellij.util.ThreeState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.sun.jdi.AbsentInformationException
import com.sun.jdi.Location
import com.sun.jdi.ReferenceType
import com.sun.jdi.request.ClassPrepareRequest
import com.intellij.xdebugger.frame.XStackFrame
import io.github.mmhelloworld.idrisintellij.lang.IdrisFileType
import io.github.mmhelloworld.idrisintellij.lang.IdrisLiterateFileType

/**
 * Maps `.idr`/`.lidr` source positions to the classes the JVM backend emits
 * and back (see [IdrisDebugNames] for the naming scheme). This is what makes
 * Idris line breakpoints resolve and stack frames navigate to Idris sources.
 *
 * Follows the PositionManager contract: throw [NoDataException] for anything
 * that is not ours so the default (Java) managers take over.
 */
class IdrisPositionManager(private val debugProcess: DebugProcess) : PositionManagerEx(), MultiRequestPositionManager {

    override fun getAcceptedFileTypes(): Set<FileType> = setOf(IdrisFileType, IdrisLiterateFileType)

    override fun evaluateCondition(
        context: EvaluationContext,
        frame: StackFrameProxyImpl,
        location: Location,
        expression: String,
    ): ThreeState = ThreeState.UNSURE

    /** Frames executing Idris-sourced code get Idris-named labels. */
    override fun createStackFrame(descriptor: StackFrameDescriptorImpl): XStackFrame? {
        val location = descriptor.location ?: return null
        val sourceName = try {
            location.sourceName()
        } catch (_: AbsentInformationException) {
            return null
        }
        if (!sourceName.endsWith(".idr")) return null
        if (location.declaringType().name().startsWith("io.github.mmhelloworld.idrisjvm.")) return null
        return IdrisStackFrame(descriptor)
    }

    override fun getSourcePosition(location: Location?): SourcePosition? {
        if (location == null) throw NoDataException.INSTANCE
        val sourceName = try {
            location.sourceName()
        } catch (_: AbsentInformationException) {
            throw NoDataException.INSTANCE
        }
        if (!sourceName.endsWith(".idr")) throw NoDataException.INSTANCE
        // Generated glue with no line info would otherwise land on line 1.
        if (location.lineNumber() <= 0) throw NoDataException.INSTANCE
        val className = location.declaringType().name()
        return ReadAction.compute<SourcePosition, NoDataException> {
            val psiFile = findSourceFile(sourceName, className) ?: throw NoDataException.INSTANCE
            // The compiler misattributes lines of cross-module inlined code to
            // this file; clamp so navigation stays inside the file.
            val line = (location.lineNumber() - 1).coerceIn(0, maxLine(psiFile))
            SourcePosition.createFromLine(psiFile, line)
        }
    }

    /**
     * A class's SourceFile attribute is whatever definition first created the
     * class writer, so it can name a *different* module's file (observed:
     * `sample.Shapes` compiled-from `Main.idr`). The class name is therefore
     * authoritative; SourceFile only breaks ties.
     */
    private fun findSourceFile(sourceName: String, className: String): PsiFile? {
        val classLeaf = className.substringAfterLast('.').removePrefix("M_")
        val baseNames = linkedSetOf(classLeaf, sourceName.removeSuffix(".idr"))
        val project = debugProcess.project
        val scope = GlobalSearchScope.allScope(project)
        for (baseName in baseNames) {
            val candidates = FilenameIndex.getVirtualFilesByName("$baseName.idr", scope) +
                FilenameIndex.getVirtualFilesByName("$baseName.lidr", scope)
            if (candidates.isEmpty()) continue
            val best = candidates.firstOrNull { matchesModulePath(it, className, baseName) }
                ?: candidates.minByOrNull { it.path.length }
                ?: continue
            return PsiManager.getInstance(project).findFile(best)
        }
        return null
    }

    override fun getAllClasses(classPosition: SourcePosition): List<ReferenceType> {
        val segments = moduleSegmentsOf(classPosition) ?: throw NoDataException.INSTANCE
        return debugProcess.virtualMachineProxy.allClasses().filter { type ->
            IdrisDebugNames.classMatchesModule(type.name(), segments) && looksLikeIdrisClass(type)
        }
    }

    override fun locationsOfLine(type: ReferenceType, position: SourcePosition): List<Location> {
        moduleSegmentsOf(position) ?: throw NoDataException.INSTANCE
        return try {
            type.locationsOfLine(DebugProcess.JAVA_STRATUM, null, position.line + 1)
        } catch (_: AbsentInformationException) {
            emptyList()
        }
    }

    override fun createPrepareRequest(requestor: ClassPrepareRequestor, position: SourcePosition): ClassPrepareRequest? =
        createPrepareRequests(requestor, position).firstOrNull()

    override fun createPrepareRequests(
        requestor: ClassPrepareRequestor,
        position: SourcePosition,
    ): List<ClassPrepareRequest> {
        val segments = moduleSegmentsOf(position) ?: throw NoDataException.INSTANCE
        // Patterns are broad for single-segment modules (`*.Foo` can match a
        // non-Idris class), so re-check the class on prepare.
        val filteringRequestor = ClassPrepareRequestor { process, referenceType ->
            if (looksLikeIdrisClass(referenceType) &&
                IdrisDebugNames.classMatchesModule(referenceType.name(), segments)
            ) {
                requestor.processClassPrepare(process, referenceType)
            }
        }
        return IdrisDebugNames.classPreparePatterns(segments).mapNotNull { pattern ->
            debugProcess.requestsManager.createClassPrepareRequest(filteringRequestor, pattern)
        }
    }

    private fun moduleSegmentsOf(position: SourcePosition): List<String>? {
        val file = position.file
        val virtualFile = file.virtualFile ?: return null
        if (virtualFile.fileType != IdrisFileType && virtualFile.fileType != IdrisLiterateFileType) return null
        if (virtualFile.extension == "ipkg") return null
        return ReadAction.compute<List<String>, RuntimeException> {
            IdrisDebugNames.moduleSegments(file.text, virtualFile.nameWithoutExtension)
        }
    }

    /**
     * The SourceFile attribute can name the wrong module's file (see
     * [findSourceFile]) but it always ends in `.idr` for compiler-emitted
     * classes — enough to tell them from arbitrary JVM classes that happen to
     * match a broad single-segment pattern.
     */
    private fun looksLikeIdrisClass(type: ReferenceType): Boolean = try {
        type.sourceName().endsWith(".idr")
    } catch (_: AbsentInformationException) {
        false
    }

    /** Prefer the file whose directory tail matches the demangled module path. */
    private fun matchesModulePath(file: VirtualFile, className: String, baseName: String): Boolean {
        val hint = IdrisDebugNames.sourceDirectoryHint(className)
        val moduleDirs = hint.takeWhile { it != baseName }.ifEmpty { return true }
        var dir = file.parent
        for (segment in moduleDirs.asReversed()) {
            if (dir == null || dir.name != segment) return false
            dir = dir.parent
        }
        return true
    }

    private fun maxLine(psiFile: PsiFile): Int {
        val document = psiFile.viewProvider.document ?: return 0
        return (document.lineCount - 1).coerceAtLeast(0)
    }
}

class IdrisPositionManagerFactory : PositionManagerFactory() {
    override fun createPositionManager(debugProcess: DebugProcess): IdrisPositionManager =
        IdrisPositionManager(debugProcess)
}
