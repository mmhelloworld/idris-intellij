# Debugging Idris on the JVM

The plugin runs and debugs JVM-backend programs with IntelliJ's standard Java
debugger (requires the bundled Java plugin, i.e. IntelliJ IDEA).

## Using it

1. Give your `.ipkg` an entry point:

   ```
   main = Main
   executable = myprog
   ```

2. Run | Edit Configurations | + | Idris. Leave the package file empty if the
   project root has exactly one `.ipkg`.
3. Click Run or Debug. A "Build Idris package" before-launch task runs
   `idris2 --build <pkg>.ipkg` (remove it in the Before Launch list to skip),
   then the configuration launches
   `java -cp <outputdir>/<executable>_app:... <program>.JvmMain`; Debug
   attaches the JDWP agent automatically.
4. Set line breakpoints in `.idr`/`.lidr` files by clicking the gutter.

What works today: line breakpoints on clause lines, `let` bindings, case
alternatives and do-block statements; statement-level step over/into/out
(the compiler emits a line number at every call site); stack frames named
after Idris functions (`area:14, Shapes` instead of
`sample.Shapes.area$sp0`) with runtime plumbing frames hidden as synthetic;
the Variables view with source names (`radius`, `width` — not `e$0`) and
constructor-labelled values; hover/Quick Evaluate, watches and the Evaluate
Expression dialog on an Idris expression subset (see below); and breakpoint
**conditions** and **log expressions** ("evaluate and log") written in that
same subset.

## Debug expressions

Watches, Evaluate Expression, hover and breakpoint conditions/log
expressions evaluate Idris against the paused frame in one of two ways:
a fast built-in interpreter for a simple operator subset, and — for
everything beyond it (calling project/prelude functions, `if`/`case`,
record projections...) — **compiled fragments**: the expression is wrapped
in a synthetic module, compiled by the project's own idris-jvm compiler,
loaded into the debuggee over JDWP, and invoked with the frame's actual
values. Same semantics as the running program, no value conversion — data
values, thunks and closures are passed by reference.

### The interpreter subset (instant)

- **Literals**: integers (`42`, `0xFF`, `0b101`, `0o17`, `1_000`), doubles
  (`1.5`, `2e-3`), strings (`"hi\n"`), characters (`'x'`, `'\65'`), `True`,
  `False`.
- **Frame variables** by their source name (`radius`); the compiler's
  uniqueness-suffixed names (`radius$1`) also resolve, and an unambiguous
  suffixed variable is found from its plain name.
- **Operators** at their prelude fixities: `+ - * /`, `++` (Strings),
  `== /= < <= > >=`, `&& ||` (short-circuiting), unary `-`.
- **Functions**: `not`, `abs`, `min`, `max`, `div`, `mod` (anything else
  routes to a compiled fragment).

A typical breakpoint condition (right-click a breakpoint):
`radius > 10.0 && name /= "unit"`.

### Compiled fragments (full Idris)

An expression like `area shape > 10.0` is evaluated by compiling, roughly:

```idris
module DebugFragment
import Shapes            -- the paused frame's module
%export ...              -- static JVM entry points (boolean and Object)
debugEvalCondition dbg0 dbg1 =
  believe_me ((\radius, shape => area shape > 10.0)
      (the (Double) (believe_me dbg0)) (the (Shape) (believe_me dbg1)))
```

The types of the referenced frame variables come from the compiler session
(`:type-of` at the variable's source position), the expression's result
type from a `:t` probe (Bool selects the `boolean` entry, so conditions
work), and the emitted classes are defined into the debuggee with a fresh
class loader — module classes as fragment-private copies, constructor and
runtime classes resolved from the running program so values keep their
identity.

What this requires and costs:

- the project must have been built (`idris2 --build`, which the run
  configuration's before-launch task does) — fragment imports resolve
  against the project's `build/ttc`;
- the first evaluation of a new expression runs the compiler (a few
  seconds); compiled fragments are cached per debuggee VM, so subsequent
  hits — e.g. a conditional breakpoint in a loop — are a single JVM method
  call;
- **the expression really runs in the debuggee**: any effects it performs
  (printing, mutation) happen in the running program, exactly like Java's
  "Evaluate Expression". Effectful expressions (`printLn ...`, anything
  `HasIO`/`IO`-typed) are wrapped in `unsafePerformIO` automatically, so
  evaluating them executes the action — the output appears on the
  debuggee's console and the watch shows the action's result;
- variables whose Idris type the compiler session cannot resolve at a
  source position (compiler-generated temporaries) cannot be passed to a
  fragment;
- compile errors in the expression surface verbatim in the evaluation
  result, as the Idris compiler reports them.

The JVM backend erases `Bool`, `Char` and enum-like types to JVM ints and
`Integer` to `BigInteger`, so the evaluator coerces where the intent is
clear from a literal: `flag == True`, `c == 'x'` and `n == 2` all work on
int-erased locals. Write conditions as comparisons (`flag == True`, not
bare `flag`) — a bare int-erased Bool is reported by the engine as a
non-boolean condition. Evaluation never forces a laziness thunk and never
invokes debuggee code except `BigInteger.toString()` (side-effect free);
constructor values can be watched (they keep their renderers) but not
compared. Record/field projection is not supported yet — the field names
are not in the bytecode.

## How it maps sources to bytecode

The JVM backend compiles module `Data.Helper` to class `M_Data.M_Helper`
(every segment prefixed `M_`; data constructors nest below it), and a
single-segment module `Foo` to `<program>.Foo` where `<program>` is the
executable name. The entry points are `<program>.JvmMain` (the `main` method)
and the synthetic `M_<program>.M_Main` holding `jvm$idrisMain`.

- `IdrisPositionManager` translates breakpoint positions to JDI class-prepare
  patterns / loaded classes using that scheme, and JDI locations back to
  project files. The class name is authoritative for file lookup because the
  `SourceFile` attribute is unreliable (see defect 4).
- `IdrisLineBreakpointType` (a `JavaLineBreakpointTypeBase`) is what lets the
  gutter accept breakpoints in Idris files and routes them into the Java
  debugger engine.
- `IdrisPositionManager.createStackFrame` + `IdrisStackFrame` relabel frames
  with demangled names (`lambda$main$1` -> `main`, `$col$col` -> `::`).
- `IdrisSyntheticProvider` marks `io.github.mmhelloworld.idrisjvm.runtime.*`,
  `*.JvmMain`, `*.PrimIO` and `Fn$*` as synthetic so the debugger's "hide
  synthetic frames" collapses the `MemoizedDelayed`/`unsafePerformIO` plumbing
  around every program.
- `IdrisConstructorRendererProvider` / `IdrisThunkRendererProvider` label
  values in the Variables view: data values show their constructor name
  (`Circle` instead of `M_Shapes.Circle$D@813`) with the constructor's fields
  as children, and laziness thunks show `Thunk (not evaluated)` /
  `Thunk (evaluated)` without ever forcing them (only the memoization flag is
  read; evaluating could run arbitrary effects). `IdrisList` is a real
  `java.util.List`, so IntelliJ's built-in collection renderer already shows
  its elements.

## Compiler-side defects (idris-jvm)

Observed with idris-jvm 0.8.x by inspecting compiled output (`javap -l`) and
JDWP sessions. Items 1, 2, 4 and 6 are **fixed in idris-jvm master**
(unreleased as of 2026-07-09); with a compiler containing those fixes,
breakpoints bind on let/case lines, the Variables view works at function
entry, and classes are attributed to their real source files.

1. **[Fixed] Duplicate LineNumberTable entries at the same bytecode offset
   killed breakpoints.** Function and `let` scopes both emitted their line at
   the method start offset, and JDI keeps only the last entry per offset — so
   a breakpoint on the shadowed line reported "no executable code". The
   assembler now emits at most one line-number entry per bytecode offset
   (first wins; `Assembler.lineNumber` tracks offsets per method).

2. **[Fixed] Locals fetch failed with JDWP error 35 (INVALID_SLOT).** The
   LocalVariableTable declared every variable live for its whole scope, so a
   `let`-bound variable was visible from offset 0 — before its store. JVMTI
   validates liveness and rejects reading an unwritten slot, which failed the
   *whole* frame's variables fetch. Codegen now records a label just after
   each binding store (`markVariableLive` in `Codegen.idr`, let bindings,
   case-alternative bindings and switch temporaries) and the LVT starts each
   variable there, javac-style.

3. **[Fixed, with a remaining gap] Cross-module inlined code carried foreign
   line numbers.** Code inlined from `Prelude` into `Main`'s methods kept
   Prelude line numbers (e.g. `Main.idr:235` in a 23-line file), so stepping
   jumped to nonsense positions. The compiler now drops scope lines that
   don't belong to the function's own source file (`getScopeLines`,
   `Optimizer.idr`), so stepping stays in-file; inlined code shows no line
   instead of a wrong one. The remaining gap: *stepping through* inlined
   stdlib code would need a JSR-45 SMAP (`SourceDebugExtension`) mapping
   those regions to their real files — every `visitSource` call still passes
   `null` for the SMAP argument.

4. **[Fixed] The SourceFile attribute named the wrong file.** A class's
   writer was created lazily by whichever definition first touched it, so
   e.g. `sample.Shapes` was stamped `Compiled from "Main.idr"`. The assembler
   now derives SourceFile from the class's own name (`M_Data/M_Helper` →
   `Helper.idr`, constructor classes from their module package), which is why
   the plugin's position manager can still trust class names either way.

5. **[Fixed] Clause lines were missing entirely; stepping granularity was
   coarse.** A breakpoint on a clause like `area (Circle r) = pi * r * r`
   had no bytecode line to bind to: the frontend discarded application
   locations when rebuilding spines for arity (interface-method heads carry
   no location), so operator-application clause bodies compiled without
   lines. Fixed in the compiler frontend (`CompileExpr` restores the
   application's own location, `CaseBuilder` attributes each clause's RHS to
   its pattern, `Inline` attributes inlined bodies to call sites), and the
   backend now also emits a line number at every call site — clause lines,
   `let` lines and do-block statements are breakpoint targets and step-over
   advances statement by statement.

8. **[Fixed] Pattern-bound variables showed as `e$0`/`e$1`.** `Core.Env.close`
   renamed every clause binder to an anonymous machine name before pattern
   compilation; it now keeps the user name as the machine name's root, the
   case builder propagates it, and the backend strips the uniqueness counter
   in the LocalVariableTable when unambiguous — the debugger shows `radius`,
   `width`, `height`.

6. **[Fixed] `EmptyFC` fallbacks produced `Main.idr:1`.** Compiler-generated
   definitions (specializations, case trees, eta expansions) claimed line 1
   of `Main.idr`. Such code now emits no line entry at all (line 0 sentinel,
   skipped by `addLineNumber`). Genuine cross-module line-1 attributions
   (defect 3) can still appear.

7. **[Open] `.lidr` sources are recorded as `.idr`.** `getFileName` appends
   `.idr` to the module leaf unconditionally, so literate files never match
   by name; the plugin searches both extensions.

Worth mirroring from Kotlin once the basics are solid: mark generated
lambda/extraction methods `ACC_SYNTHETIC` (but *not* the ones holding user
code), emit a `MethodParameters` attribute, and render Idris values
(constructors, `IdrisList`, `Delayed` thunks) with custom debugger renderers
instead of raw JVM object trees.
