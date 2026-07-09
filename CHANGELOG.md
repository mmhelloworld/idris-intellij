# Idris 2 (JVM) Changelog

## Unreleased

### Added

- **Maven projects work with zero configuration.** When no executable path is configured and the ipkg root sits inside a Maven build (a `pom.xml` on its ancestor path), the plugin now uses the compiler distribution the [idris-maven-plugin](https://github.com/mmhelloworld/idris-maven-plugin) cached for that project (version derived from the `idris-jvm-runtime` dependency, or the `idris.compilerVersion` property) instead of whatever `idris2` is on PATH. This is the same compiler the build uses, with the project's Idris package dependencies installed in its prefix, so nested Maven modules get semantic highlighting without pointing the settings at a launcher by hand. The distribution must have been cached by a Maven build once (`mvn compile`). The compiler is started directly as `java -cp <idris2_app> idris2.JvmMain` on the IDE's own JRE — the same invocation the distribution's launcher script performs — so the script's execute bit (which zip extraction does not preserve) does not matter, and `IDRIS2_PREFIX` points at the distribution's `env/`, where the Maven plugin installs Idris package dependencies. An explicitly configured path still always wins.
- **A load failure that renders no editor diagnostics now raises a notification.** When `:load-file` fails without any diagnostics in the file — typically an unresolvable `depends` package — the editor previously just showed lexical-only highlighting with the only trace in the status bar. A one-time-per-project-root warning balloon now reports the compiler's error and hints that dependencies must be installed for the compiler in use.

## 0.1.3

### Added

- **Java-FFI member completion and auto-import.** When the receiver resolves to a generated Java marker, completion now offers the class's full callable surface from the `:jvm-ffi-list` catalog — including members not yet emitted into the binding module — with the rendered signature shown inline. Accepting a member that has not yet been generated automatically (re)generates its binding via `idris2 --jvm-ffi-import` in the background, so the inserted reference resolves. The catalog is cached per resolved module classpath, so a dependency change yields a fresh key. Requires an Idris 2 JVM backend build of **0.8.4 or later** (the `--jvm-ffi-list`/`--jvm-ffi-import` flags this depends on are not present in earlier builds).

## 0.1.2

### Added

- File **structure view** (outline) of modules, `data`/`record`/`interface` declarations and their members, and top-level functions.
- **Code folding** for declarations and their indented bodies.
- **Breadcrumbs** showing the enclosing declaration at the caret.
- **Highlight usages** of the identifier under the caret.
- **Reload Idris Project** action (Tools menu, Idris REPL toolbar, and Find Action) — drops the cached compiler results and re-analyses open files so changes built outside the IDE are picked up, without restarting the IDE or the compiler processes. Use this when a dependency was rebuilt/installed from the command line into a location outside the project's content roots.

### Fixed

- A project no longer keeps showing stale diagnostics/highlights after a dependency it imports is rebuilt outside the IDE. The cached `:load-file` result was only invalidated by the edited file's own modification stamp, so a rebuilt dependency was ignored until the file was edited or the IDE restarted. Build outputs (`.ttc`/`.ttm`) under the project's content roots are now watched and invalidate the caches automatically. For dependencies rebuilt entirely outside the project's content roots (where there is no in-project artifact to watch), use the new **Reload Idris Project** action to pick up the change without restarting the IDE.

### Changed

- **Quick documentation** (hover) now shows the full doc comment together with the type signature, totality and visibility, resolved to the exact symbol under the caret instead of listing every same-named definition from other modules. The popup separates the type, documentation, totality and visibility into distinct sections.
- The structure view omits `import` lines to keep the outline focused.
- Improved code completion.

## 0.1.1

- Initial Marketplace release.
