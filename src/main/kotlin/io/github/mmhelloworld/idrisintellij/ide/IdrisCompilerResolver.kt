package io.github.mmhelloworld.idrisintellij.ide

import io.github.mmhelloworld.idrisintellij.settings.IdrisSettings
import java.nio.file.Path

/**
 * The one place that decides which compiler serves a package root, shared by
 * the ide-mode sessions, the before-run build, FFI binding generation and
 * debugger fragment compilation so they can never disagree.
 *
 * Order: the compiler a Maven build declares for [root] (see
 * [MavenCompilerResolver]), then the executable configured in the settings,
 * then `idris2` on PATH. The project's own declaration outranks the
 * application-wide setting because the build outputs, the installed package
 * dependencies and the package-file fields the project relies on (`jvmimports`
 * needs 0.8.7) all belong to that exact version — a global path pinned to some
 * other release would reject the package file or its TTCs.
 */
object IdrisCompilerResolver {

    fun resolve(root: Path): CompilerLaunch {
        MavenCompilerResolver.resolveFor(root)?.let { return it }
        return CompilerLaunch.forExecutable(IdrisSettings.getInstance().resolveExecutable())
    }
}
