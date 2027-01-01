# Idris 2 (JVM) Changelog

## Unreleased

## 0.1.4

### Changed

- **Java-FFI bindings follow the package file.** With an Idris 2 JVM backend of **0.8.7 or later**, accepting a not-yet-generated Java member adds its class to the `jvmimports` field of the project's `.ipkg` (creating the field if needed) and regenerates the bindings with `idris2 --find-ipkg --check`, exactly as a build does: the modules land under `<build dir>/jvm-ffi`, nothing is written into the source tree, and a Maven or command-line build of the same package sees the same imports. Older backends keep the previous `--jvm-ffi-import` flow. The ide-mode compiler process is now started with `--find-ipkg` whenever its root holds a package file, so the package's `sourcedir`, `depends` and `jvmimports` apply to the editing session (the generated bindings are importable on `:load-file` without a restart), and with the module's dependency classpath as `--jvm-classpath` so those imports reflect the project's own libraries; the session restarts by itself when the module's dependencies change (a Maven sync), so a project opened for the first time gets its bindings as soon as the import finishes. When a class cannot be reflected the compiler warns and the session continues, so one bad import no longer blocks highlighting of the rest of the file.

### Added

- **Java classes are imported in the source file.** With an Idris 2 JVM backend of **0.8.9 or later**, accepting a not-yet-generated Java member adds `import Java.Util.ArrayList` to the file instead of listing the class in the package file's `jvmimports`. A class the package file already lists is left as it is, and older backends keep using `jvmimports`.
- **Restart Idris** is now an action in the Tools menu and in Find Action, not only a button on the Idris REPL toolbar. It restarts the project's compiler processes and re-analyses the open files.
- **Run and debug JVM-backend programs** (requires IntelliJ IDEA's Java plugin). A new *Idris* run configuration builds the `.ipkg` via a "Build Idris package" before-launch task (`idris2 --build`, removable in the Before Launch list) and launches the compiled output (`<outputdir>/<executable>_app`) on the JVM; the package must declare `main` and `executable`. A gutter icon on the `main` signature of the package's main module, and Run in the context menu of that file or of the `.ipkg`, create the configuration. The module's dependency classpath (plus the package file's `jvmclasspath`) is passed to the build as `--jvm-classpath` and put on the program's classpath, so a program that calls Java libraries through `jvmimports` builds and runs as it does under `mvn idris:run`. Debug attaches IntelliJ's Java debugger: line breakpoints in `.idr`/`.lidr` files resolve through the backend's class-naming scheme (`Data.Helper` → `M_Data.M_Helper`, single-segment modules under the program package), stack frames are relabelled with demangled Idris names (`lambda$main$1` → `main`, `$col$col` → `::`), the runtime's `MemoizedDelayed`/`unsafePerformIO`/`Fn$*` plumbing frames are hidden as synthetic, and the Variables view labels data values with their constructor name (`Circle` instead of `M_Shapes.Circle$D@813`) and laziness thunks as `Thunk (not evaluated)`/`(evaluated)` without forcing them. Breakpoints currently bind to the lines the compiler emits (function starts, `let` bindings, case alternatives); see `docs/DEBUGGING.md` for the debugging guide and the catalogue of compiler-side debug-info defects that bound today's stepping/variables experience.
- **Full-Idris debugger expressions via compiled fragments.** Expressions beyond the built-in operator subset — calling project and prelude functions (`area shape`), `if`/`case`, projections — are compiled on the fly by the project's own idris-jvm compiler into a synthetic module, injected into the debuggee over JDWP, and invoked with the paused frame's actual values: exact program semantics, no value conversion (data values, thunks and closures pass by reference, keeping their renderers). Frame-variable types and the expression's result type are resolved through the compiler session (`:type-of` at the source position, so a `Bool`-valued expression powers a real breakpoint condition). The first evaluation of a new expression pays a compile (a few seconds); fragments are cached per debuggee VM, so subsequent hits — a conditional breakpoint in a loop — are a single method call. Requires the package to have been built (the run configuration's before-launch task does this); note the expression genuinely runs in the debuggee, effects included, like Java's Evaluate Expression.
- **Debugger expression evaluation and conditional breakpoints.** Watches, Evaluate Expression, hover and breakpoint conditions/log expressions ("evaluate and log") now evaluate an Idris expression subset against the paused frame: literals, frame variables, the arithmetic/comparison/boolean operators at their prelude fixities (`+ - * / ++ == /= < <= > >= && ||`, unary `-`), and `not`/`abs`/`min`/`max`/`div`/`mod`. Because the JVM backend erases `Bool`/`Char` to ints and `Integer` to `BigInteger`, the evaluator coerces where a literal makes the intent clear — `flag == True`, `c == 'x'` and `big > 5` all work on erased locals. Evaluation never forces laziness thunks and never runs debuggee code (except the side-effect-free `BigInteger.toString`). Typical condition: `radius > 10.0 && name /= "unit"`. See `docs/DEBUGGING.md` for the exact grammar and limitations (no user-function calls, no record projection yet).
- **Maven projects work with zero configuration.** When no executable path is configured and the ipkg root sits inside a Maven build (a `pom.xml` on its ancestor path), the plugin now uses the compiler distribution the [idris-maven-plugin](https://github.com/mmhelloworld/idris-maven-plugin) cached for that project (version derived from the `idris-jvm-runtime` dependency, or the `idris.compilerVersion` property) instead of whatever `idris2` is on PATH. This is the same compiler the build uses, with the project's Idris package dependencies installed in its prefix, so nested Maven modules get semantic highlighting without pointing the settings at a launcher by hand. The distribution must have been cached by a Maven build once (`mvn compile`). Until it is, the configured path or PATH is used; once the build has cached it the sessions switch to it by themselves, even after earlier start failures. The compiler is started directly as `java -cp <idris2_app> idris2.JvmMain` on the IDE's own JRE — the same invocation the distribution's launcher script performs — so the script's execute bit (which zip extraction does not preserve) does not matter, and `IDRIS2_PREFIX` points at the distribution's `env/`, where the Maven plugin installs Idris package dependencies. For such a project the pom's compiler also takes precedence over a path configured in the settings: the build outputs, the installed dependencies and package-file fields such as `jvmimports` (0.8.7 or later) belong to that version, and a global path pinned to another release would reject them. The same compiler now serves the editing session, the before-run build, FFI binding generation and debugger fragment compilation.
- **A load failure that renders no editor diagnostics now raises a notification.** When `:load-file` fails without any diagnostics in the file — typically an unresolvable `depends` package — the editor previously just showed lexical-only highlighting with the only trace in the status bar. A one-time-per-project-root warning balloon now reports the compiler's error and hints that dependencies must be installed for the compiler in use.

### Fixed

- An open `.ipkg` file is no longer sent to the compiler as a module, which produced a "Source file ... is not in the source directory" warning and took the session away from the module being edited.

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
