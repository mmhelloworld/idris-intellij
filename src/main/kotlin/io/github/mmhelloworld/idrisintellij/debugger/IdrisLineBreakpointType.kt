package io.github.mmhelloworld.idrisintellij.debugger

import com.intellij.debugger.ui.breakpoints.Breakpoint
import com.intellij.debugger.ui.breakpoints.JavaLineBreakpointTypeBase
import com.intellij.debugger.ui.breakpoints.LineBreakpoint
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import io.github.mmhelloworld.idrisintellij.lang.IdrisFileType
import io.github.mmhelloworld.idrisintellij.lang.IdrisLiterateFileType
import com.intellij.xdebugger.breakpoints.XBreakpoint
import org.jetbrains.java.debugger.breakpoints.properties.JavaLineBreakpointProperties

/**
 * Line breakpoints in `.idr`/`.lidr` files, handled by the Java debugger
 * engine (extending [JavaLineBreakpointTypeBase] is what routes them there;
 * [IdrisPositionManager] then resolves them to bytecode locations).
 */
class IdrisLineBreakpointType : JavaLineBreakpointTypeBase<JavaLineBreakpointProperties>(
    "idris-line",
    "Idris Line Breakpoints",
) {
    override fun createBreakpointProperties(file: VirtualFile, line: Int): JavaLineBreakpointProperties =
        JavaLineBreakpointProperties()

    // Also used when breakpoints are restored from persistence and when the
    // 2026.1 split debugger serializes them; leaving the default (null)
    // crashes the frontend XDebugger manager, after which no breakpoint in
    // the session ever binds.
    override fun createProperties(): JavaLineBreakpointProperties = JavaLineBreakpointProperties()

    override fun createJavaBreakpoint(
        project: Project,
        breakpoint: XBreakpoint<JavaLineBreakpointProperties>,
    ): Breakpoint<JavaLineBreakpointProperties> =
        // The constructor resolves the breakpoint's source position (PSI
        // access), and 2026.1's split debugger calls this from background
        // coroutines with no read lock held.
        ReadAction.compute<Breakpoint<JavaLineBreakpointProperties>, RuntimeException> {
            object : LineBreakpoint<JavaLineBreakpointProperties>(project, breakpoint) {}
        }

    override fun getPriority(): Int = 100

    override fun canPutAt(file: VirtualFile, line: Int, project: Project): Boolean {
        val literate = file.fileType == IdrisLiterateFileType
        if (!literate && file.fileType != IdrisFileType) return false
        if (file.extension == "ipkg") return false
        val document = FileDocumentManager.getInstance().getDocument(file) ?: return false
        if (line >= document.lineCount) return false
        val text = lineText(document, line)
        if (literate) return text.startsWith(">") && text.removePrefix(">").isNotBlank()
        return text.isNotBlank() && !text.startsWith("--") && !text.startsWith("|||")
    }

    private fun lineText(document: Document, line: Int): String =
        document.charsSequence
            .subSequence(document.getLineStartOffset(line), document.getLineEndOffset(line))
            .toString()
            .trim()
}
