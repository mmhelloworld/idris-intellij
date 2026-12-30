package io.github.mmhelloworld.idrisintellij.run

import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.LazyRunConfigurationProducer
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.icons.AllIcons
import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import io.github.mmhelloworld.idrisintellij.lang.IdrisTokenTypes
import java.nio.file.Path

/**
 * Offers "Run"/"Debug" from the context of a program's entry point: the `.ipkg`
 * file, or the source file of its `main` module (editor, project view and the
 * gutter icon of [IdrisRunLineMarkerContributor]). Other modules are not
 * runnable on their own, so they get no configuration.
 */
class IdrisRunConfigurationProducer : LazyRunConfigurationProducer<IdrisRunConfiguration>() {

    override fun getConfigurationFactory(): ConfigurationFactory =
        ConfigurationTypeUtil.findConfigurationType(IdrisRunConfigurationType::class.java).configurationFactories.single()

    override fun setupConfigurationFromContext(
        configuration: IdrisRunConfiguration,
        context: ConfigurationContext,
        sourceElement: Ref<PsiElement>,
    ): Boolean {
        val ipkg = runnablePackage(context) ?: return false
        val base = context.project.basePath?.let(Path::of)
        // Project-relative when possible, so a shared configuration is not tied to one checkout.
        configuration.ipkgPath =
            if (base != null && ipkg.path.startsWith(base)) base.relativize(ipkg.path).toString() else ipkg.path.toString()
        configuration.name = ipkg.executable ?: ipkg.path.fileName.toString()
        return true
    }

    override fun isConfigurationFromContext(configuration: IdrisRunConfiguration, context: ConfigurationContext): Boolean {
        val ipkg = runnablePackage(context) ?: return false
        return configuration.resolveIpkg()?.toAbsolutePath()?.normalize() == ipkg.path
    }

    private fun runnablePackage(context: ConfigurationContext): IdrisPackageFile? {
        val file = context.location?.virtualFile ?: return null
        if (!file.isInLocalFileSystem || file.extension !in RUNNABLE_EXTENSIONS) return null
        return IdrisPackageFile.runnableFor(Path.of(file.path))
    }

    companion object {
        private val RUNNABLE_EXTENSIONS = setOf("idr", "lidr", "ipkg")
    }
}

/**
 * The gutter run icon on the `main : ...` signature of a runnable package's
 * main module. The actions come from [IdrisRunConfigurationProducer].
 */
class IdrisRunLineMarkerContributor : RunLineMarkerContributor() {

    override fun getInfo(element: PsiElement): Info? {
        if (element.firstChild != null || element.node?.elementType != IdrisTokenTypes.IDENTIFIER) return null
        if (element.text != "main" || !startsLine(element)) return null
        if (PsiTreeUtil.nextVisibleLeaf(element)?.text != ":") return null
        val file = element.containingFile?.virtualFile?.takeIf { it.isInLocalFileSystem } ?: return null
        IdrisPackageFile.runnableFor(Path.of(file.path)) ?: return null
        return withExecutorActions(AllIcons.RunConfigurations.TestState.Run)
    }

    /** A top-level declaration starts in column 0; an indented `main` is a local binding. */
    private fun startsLine(element: PsiElement): Boolean {
        val offset = element.textRange.startOffset
        return offset == 0 || element.containingFile.viewProvider.contents[offset - 1] == '\n'
    }
}
