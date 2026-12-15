# CJC native and shader modules

Use `compile.clj` for standalone CJC modules, `generate.clj` for the
shared projection files and `check.clj` to test both from the repository root.

For one output, include its file extension in both the source filename and
the namespace. For example, `camera.cpp.cjc` starts with
`(ns flex.camera.cpp {:outputs [:cpp]})` and produces `camera.cpp`.
Use the literal extension even when the keyword differs, as in
`camera.h.cjc` with `(ns flex.camera.h {:outputs [:c-header]})`.

For multiple outputs, omit the target extension from both names. The
compiler checks both conventions against `:outputs`. Save this example as
`camera.cjc` and run `bb tools/cjc/compile.clj camera.cjc build`.

```clojure
(ns flex.camera
  {:outputs [:c-header :glsl]})

(defn ^double half-angle [^double angle]
  (* angle 0.5))
```

This writes `build/camera.h` and `build/camera.glsl`. The input filename
supplies the stem. The namespace does not prefix function names.
`half-angle` becomes `half_angle` in both files.

| Output | Extension | Contents |
| --- | --- | --- |
| `:c-header` | `.h` | Static inline functions with a header guard via `#pragma once` |
| `:c` | `.c` | C functions with external linkage |
| `:cpp` | `.cpp` | The same native subset compiled as C++ |
| `:objc` | `.m` | The same native subset compiled as Objective-C |
| `:objcpp` | `.mm` | The same native subset compiled as Objective-C++ |
| `:glsl` | `.glsl` | Functions for inclusion in a shader, with `double` mapped to `float` |

Use one native implementation per binary. Each output contains the function
definitions. The compiler validates all outputs before writing, skips
identical files and refuses to overwrite handwritten files. Use a separate
build directory for modules with the same filename. Removing a format from
`:outputs` leaves any old file in the build directory.

Standalone native modules support scalar math. The language includes typed
`defn`, scoped `let`, `if`, `->`, arithmetic and math intrinsics.
Use floating-point literals such as `0.5` for shared math. Calls may reference
earlier functions in the file. Selecting a native extension does not enable
C++ classes or Objective-C messages.

## Native loop trial

[resolution.h.cjc](resolution.h.cjc) tests the tier selection loop. Inspect
its output in a scratch directory with
`bb tools/cjc/compile.clj tools/cjc/resolution.h.cjc build/trial`.
This header defines only the tier helper. Games use the full handwritten
[resolution.h](../../src/_common/resolution.h).

- Function parameters and `let` bindings are immutable. Declare a mutable
  local with `(var size 64)` and assign with `(set! size (* size 2))`.
  Its initial value determines its type. The last form returns the result.
- Native statements include `while` and `when` with boolean conditions.
  Use `(break)` and `(continue)` inside a `while`. Comparisons between native
  numeric types use C conversions. Integer `min` and `max` accept variables
  and literals. Bind more complex arguments in a `let` first.
- A native function can end in a `loop` with one accumulator. A tail
  `recur` assigns a value of the same type and continues the C loop.
  A value in that position returns from the function.
- Loop branches support boolean `if` conditions and single-binding `let`.
  Binary `and` short-circuits. Use `float` for explicit int-to-float conversions.
- For native integers, binary `+`, `*` and `quot` follow C `int` arithmetic.
  Division truncates toward zero. Inputs must avoid overflow and zero divisors.

## Diagnostics and freshness

The compiler reports located errors with the source line and a caret.
For native debugging, pass `--debug` and compile the result with `-g`.
This adds `#line` directives for functions, declarations and statements.
Keep these builds local because they contain absolute paths. The debugger
uses C names and columns. GLSL output is unchanged.

```sh
bb tools/cjc/compile.clj --debug tools/cjc/resolution.h.cjc build/trial
bb tools/cjc/compile.clj --debug --check tools/cjc/resolution.h.cjc build/trial
```

`--check` exits unsuccessfully for missing or stale outputs without writing
files. Use the same debug setting as the build being checked.

## Shared projection

[The projection module](../../src/_common/projection.clj) uses the same
declaration. Its host supplies vector helpers and stereographic functions.
Use `bb tools/cjc/generate.clj` to refresh marked regions in the
existing C header and shader, plus the sphere function in the film vertex
shader. The games read those checked-in files directly.

- `bb tools/cjc/generate.clj --check` checks freshness without writing.
- `bb tools/cjc/check.clj` exercises all six outputs, checks unchanged
  rebuilds and compares projection results against the original implementations.
  See [editing projection math](../../src/_common/README.md#editing-projection-math).
