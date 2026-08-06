package io.github.mmhelloworld.idrisintellij.debugger

import com.intellij.debugger.engine.evaluation.CodeFragmentKind
import com.intellij.debugger.engine.evaluation.TextWithImports
import com.intellij.debugger.engine.evaluation.TextWithImportsImpl
import com.intellij.debugger.impl.EditorTextProvider
import com.intellij.openapi.util.Pair
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import io.github.mmhelloworld.idrisintellij.lang.IdrisTokenTypes

/**
 * What "the expression under the caret" means for the debugger in an Idris
 * file: the identifier token, if any. Enables Quick Evaluate and the
 * editor's value hover during a debug pause; [IdrisEvaluatorBuilder] (via
 * [IdrisCodeFragmentFactory]) evaluates the resulting text against the
 * paused frame.
 */
class IdrisEditorTextProvider : EditorTextProvider {

    override fun getEditorText(elementAtCaret: PsiElement): TextWithImports? {
        val identifier = identifierOf(elementAtCaret) ?: return null
        return TextWithImportsImpl(CodeFragmentKind.EXPRESSION, identifier)
    }

    override fun findExpression(element: PsiElement, allowMethodCalls: Boolean): Pair<PsiElement, TextRange>? {
        identifierOf(element) ?: return null
        return Pair.create(element, element.textRange)
    }

    private fun identifierOf(element: PsiElement): String? =
        element.text.takeIf { element.node?.elementType == IdrisTokenTypes.IDENTIFIER }
}
