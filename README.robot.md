# Clothe

Clothe compiles Clojure-style forms directly to native code and shaders.
Each [language](languages/) combines executable examples with its implementation.
Install [Babashka](https://book.babashka.org/#installation) to run the compiler.
Try the [same function in C and Swift](DESIGN.md) without a project file.

[Read C and Clothe side by side](COMPARISONS.md) in three examples from the renderer.

See [Design and philosophy](LANGUAGE.md) for the current language decisions,
where native code belongs and how to evaluate proposed syntax.
See [Where the syntax comes from](LANGUAGE.md#where-the-syntax-comes-from) for influences and Clothe-specific choices.
See [Formatting](FORMATTING.md) for section headers, comma placement and member access.
See [Syntax highlighting](plugins/README.md) for Vim and macOS Quick Look.

See [how Clothe prints a form](DESIGN.md#who-asks-for-a-statement) for a worked example.

Clothe is a standalone Babashka project. Its [bb.edn](bb.edn) puts
[`src/`](src/clothe/) on the classpath. From this directory, run

```sh
bb tasks
bb generate --config /path/to/project/clothe.edn
bb check
bb toc
```

`bb check` runs the language examples and native tests, including tests
that need the macOS toolchain. `bb toc` refreshes the language tables of
contents. The commands using `tools/clothe/` below run from the Flex FOV root.

The [reader](src/clothe/reader.clj) runs in Babashka. In C, `##(...)` marks a
preprocessor directive. It accepts `define`, `include`, `import`, `if` and `when` and supports
nesting. C# uses `##(...)` for individual conditional directives such as
`##(if DEBUG)` and `##(endif)`. Swift uses `#(...)` for shorthand closures
and `##(...)` for build conditions.
`#[...]` sends an Objective-C message. Use the Clothe compiler to check the source.

## Dialects

Each dialect is a Markdown file with Clojure handlers. [Executable examples](DESIGN.md#add-a-dialect)
show the translations beside their emitters. [Common forms](languages/_common.md) cover calls, operators and selectors.
[C-family types](languages/_c_types.md) covers annotations and declaration syntax.
The [compiler](src/clothe/compile.clj) selects a dialect per output. Reader conditionals
use the output name, so a header uses `:h` even when included by Objective-C++.

| Output | Dialect | What it adds |
|---|---|---|
| `:c` | [C](languages/c.md) | Functions, control flow, storage and pointer expressions |
| `:cs` | [C#](languages/csharp.md) | Classes, structs, attributes, properties, iterators and parameter modes |
| `:java` | [Java](languages/java.md) | Classes, interfaces, annotations, lambdas and try-with-resources |
| `:cpp` | [C++](languages/cpp.md) | Namespaces, lambdas, allocation and range loops |
| `:m` | [Objective-C](languages/objc.md) | Messages, classes, blocks and ownership bridges |
| `:mm` | [Objective-C++](languages/objcpp.md) | Objective-C forms combined with C++ |
| `:h` | [Headers](languages/header.md) | Objective-C++ forms without constructor metadata |
| `:glsl` | [GLSL](languages/glsl.md) | Shader version, extensions, precision and discard |
| `:metal` | [Metal](languages/metal.md) | Shader aggregates, methods and namespaces |

Compile and run the [Java example](test/Meter.java.clo) with a JDK.
The module produces `Meter.java` and `javac` creates the package directory.

```sh
bb compile test/Meter.java.clo build
javac -d build build/Meter.java
java -cp build example.Meter
```

[Swift](languages/swift.md) compiles standalone Sqwift fragments. From this
directory, try the [AppKit geometry example](test/prayer.swift.clo) on macOS.

```sh
bb compile languages/swift.md test/prayer.swift.clo | swift -
```

The example checks the path geometry and selector without opening a window.
See [the Swift checks](DESIGN.md#checks) for the other examples and limits.

Run `bb toc` after editing language headings. It lists
second- and third-level headings and skips files without sections.

## Using Clothe in another project

Run `bb --config /path/to/clothe/bb.edn generate` from the directory containing
`clothe.edn`, or pass `--config /path/to/clothe.edn` first. All paths in the
file are relative to its directory. A minimal project can use this map.

```edn
{:app {:roots ["src"]}}
```

Add `src/count.h.clo` with `(ns count.h {:outputs [:h]})` and
`(defn count-items :- int [] 3)` to generate `src/_clothe/count.h`.
For a single standalone module, the `compile` task works without configuration.

Use `:modules` to override options by source path. A C host can provide
a header guard with `:guard`. The [film target](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/clothe.edn) uses `:only`
to select one shared function. When a standalone output replaces
a template whose embedded module changed names, set `:previous-section`
to its old project-relative Clothe path. Generation recognizes that exact
source marker only after the old source has gone.

Run `bb check` for the tool's own tests. The
[Flex FOV checks](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/check.clj) run those tests plus native,
engine and shader comparisons against [independent references](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/references/).

## Building the repository

These examples use [Flex FOV](https://github.com/shaunlebron/flexfov), which pins Clothe
at `tools/clothe`. The linked renderer sources are from the revision at extraction.

Run `bb --config tools/clothe/bb.edn generate` before building directly in an engine tree.
The launcher, patcher, film editor and Clothe checks generate their inputs
automatically. Pass target names to limit the build. For example,
`bb --config tools/clothe/bb.edn generate manifold` builds Manifold Garden and its shared
dependencies. `bb --config tools/clothe/bb.edn generate --check film` checks just the film
shader without writing. Existing commands such as `--manifold` still work.

Add a module anywhere under a target root in [clothe.edn](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/clothe.edn).
The generator finds it recursively and reads its `:outputs`. No file list
needs updating. A new port normally needs just one entry, such as
`:q1 {:roots ["src/q1"] :depends [:common]}`. The engine still controls
which generated files it includes or compiles.

Commit the Clothe sources. For mixed files, commit a handwritten `.in` template
with one `#include_clothe "src/_common/projection_shared.clo"` or similar line per input.
The generator reads those paths relative to the repository. A template consumes only the matching output kind in its target. For example,
`projection_shared.clo` contributes GLSL to `projection.glsl.in` and Metal
to `projection.metal.in`. It emits `projection_shared.h` for the CPU.
Ordinary C includes stay intact. It writes the results into an ignored
`_clothe/` directory beside each module or template. For example,
`src/_common/zoom.h.clo` produces `src/_common/_clothe/zoom.h`. The film shader
goes in `film/web/_clothe/vertex.glsl`. Identical outputs keep their timestamps.
The separately baked `resolution_table.h` stays in Git in `src/_common/`.

## Standalone modules

For one output, include its file extension in both the source filename and
the namespace. For example, `camera.cpp.clo` starts with
`(ns flex.camera.cpp {:outputs [:cpp]})` and produces `camera.cpp`.
Always supply an explicit `:outputs` vector. Each keyword is the file
extension without its dot, as in `(ns flex.camera.h {:outputs [:h]})`.

For multiple outputs, omit the target extension from both names. The
compiler checks both conventions against `:outputs`. Save this example as
`camera.clo` and run `bb compile camera.clo build`.

```clojure
(ns flex.camera
  {:outputs [:h :glsl]})

(defn #?@(:h [:static :inline]) half-angle :- float [angle :- float]
  (* angle 0.5))
```

This writes `build/camera.h` and `build/camera.glsl`. The input filename
supplies the stem. The namespace does not prefix function names.
`half-angle` becomes `half_angle` in both files. The header gets
`static inline` and the shader gets no specifiers.

Use `#?` to select one form by output keyword. For example,
`#?(:h :static)` contributes a single specifier in a header. Use `#?@`
to splice the elements of a selected vector into the surrounding forms.
An unmatched conditional contributes no forms. Leave a blank line between
multiline branches.

Each branch uses the reader for its output, including branches that won't
be emitted. In `#?(:c (get-width window) :m #[window :width])`, the message
belongs to Objective-C. Moving it into the C branch gives a reader error.
Outside conditionals, every declared output must accept the reader syntax.

```clojure
#?@(:h
    [##(include :<> "math.h")
     ##(include :<> "stdbool.h")]

    :glsl
    [##(include "helpers.glsl")])
```

| Output | Extension | Contents |
| --- | --- | --- |
| `:h` | `.h` | Header with `#pragma once` by default |
| `:c` | `.c` | C source |
| `:cpp` | `.cpp` | The same native subset compiled as C++ |
| `:m` | `.m` | The same native subset compiled as Objective-C |
| `:mm` | `.mm` | The same native subset compiled as Objective-C++ |
| `:metal` | `.metal` | Metal source or shared functions |
| `:glsl` | `.glsl` | GLSL source or shared functions |

Use one native implementation per binary. Each output contains the function
definitions. The compiler validates all outputs before writing, skips
identical files and refuses to overwrite handwritten files. Use a separate
build directory for modules with the same filename. Removing a format from
`:outputs` leaves any old file in the build directory.

Standalone native modules support scalar math, native tables and fixed arrays. The language includes typed
`defn`, scoped `let`, `if`, `->`, arithmetic and ordinary function calls.
The thread-first operator `->` works in expressions on every target.
For example, `(-> x (scale k) clamp-value)` emits `clamp_value(scale(x, k))`.
Use floating-point literals such as `0.5` for shared math. Calls may reference
earlier functions in the file. A native function can also call itself
with its declared signature. This emits an ordinary recursive call.
Use `loop` and `recur` when iteration is required. Keep class declarations in the host.

### Target-specific aliases

Use reader conditionals to emit ordinary preprocessor directives. Keep
each alias on one line and undefine it after the last use.

```clojure
#?(:h ##(define real double) :glsl ##(define real float))

(defn half-angle :- real [angle :- real]
  (* angle 0.5))

##(undef real)
```

Clothe emits the name `real` unchanged. The target preprocessor expands it
wherever it appears as a token, including in `real *`. Choose names that
won't collide with existing macros or fields.

### Native source files

The [WebGL camera](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/webgl/camera.c.clo) builds a complete
C translation unit. Run `bb --config tools/clothe/bb.edn generate --common` to generate
`src/_common/webgl/_clothe/camera.c`. The browser build compiles it with
`src/_common/_clothe` on the include path.

```clojure
(ns flex.camera.c
  {:outputs [:c]})

##(include "emscripten.h")
(def :static angle :- float)

(defn :EMSCRIPTEN_KEEPALIVE degrees :- float [] angle)
```

After `defn`, `declare`, `def` or `var`, Clothe reads keywords and strings up to
the name symbol. It emits them in order, stripping the colon from each
keyword and keeping strings quoted. The host compiler checks the resulting
specifiers. Plain forms get no implicit specifiers, even in headers.
Here the macro makes Emscripten retain and export `degrees` as `_degrees`.

### Native definitions and prototypes

Use `def` for storage at module or C++ namespace scope. Use `var` inside
functions, even for a local `:static`. Fields and parameters stay in their
declaration vectors without either form.

[Quake II](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/q2/flex/software.h.clo) defines its renderer in a
header included by one translation unit.

```clojure
(declare :extern q2-flex-upload :- void [slot :- int, w :- int, h :- int, pixels :- (> void const *)])
(def flex-face -1)
(def :static flex-menu :- qboolean)
```

- `declare` takes a parameter vector after the type for a function.
  `(declare :extern speed :- float [])` emits `extern float speed(void);`.
  `(declare :extern speed :- float)` emits `extern float speed;`.
  A vector in the type position describes an array, as in
  `(declare :extern samples :- [float 4])`.
- `def` defines storage. Use `(def :static ...)` for a private copy per
  translation unit. For a shared variable, define it once and use
  `(declare :extern ...)` elsewhere. Omitting `:extern` on a variable
  declaration can define storage. File-scope tables use the same initializer
  as local arrays, with one value per element in each dimension.
  For example, `(def :static axes :- [(const int) 2 3] [[1 2 3] [-3 2 1]])`.
- Inside a function, `(var :static rgba :- Uint32*)` starts as a
  null pointer and persists between calls. `(cast w :- size_t)` converts
  before multiplication. `(const vec3_t)` qualifies a native parameter.

## Signatures and native fields

Write `(defn name :- result [param :- type, ...] body ...)`. The vector
contains only parameters. Use `[]` for a function with no parameters.
In native modules,
`state :- (> flex-endpoint struct *)` declares a pointer to `struct flex_endpoint`.
Use native names directly in value declarations and return types.
For example, `a :- Rotation` emits `Rotation a`. The host compiler resolves
the name.
Use `(struct flex-range)` for a named struct passed or returned by value.
Supply the declaration through `##(include ...)` or the enclosing translation unit.

Write `state->last-ms` for `state->last_ms` and `point.x` for a value member.
Chains such as `camera->position.x` and computed receivers such as
`(get (fetch state) ->progress)` use the written operators. A receiver is
evaluated once per access. Use `set!` for writes. The native compiler
checks member names, access operators and const restrictions.

In `def`, `var`, `let` and `loop`, omit `:- type` only for a direct
numeric or Boolean literal. Names, calls and arithmetic require an explicit
type. Where the target supports deduction, `(var x :- auto (compute))`
leaves it to the target compiler. Each `doseq` item still requires a type.

An annotation declares storage without inserting a cast. Use an explicit
conversion such as `(float elapsed)` when the expression needs a cast.

```clojure
(var progress :- float state->progress)
(var count 0)
(let [position :- (struct point), (get points i)
      distance :- float, position.x]
  (fmaxf distance 0f))
```

For example, `(var x :- unsigned 0)` emits `unsigned x = 0;`.
The host compiler handles conversions in initializers, calls, arithmetic,
assignments and returns. Keep an explicit cast when it changes the
operation, such as `(bit-shift-left (unsigned 1) bit)`.

## Calling native code

Native code can call external functions by name in expressions
and as statements. Provide declarations through an included header or the
enclosing source file. The native compiler checks external names and arguments.
Clothe checks the number of operands for its operators and the argument
count for known functions. Shared modules can also call functions supplied
by each host. Use a reader conditional when the names differ. Each target
compiler checks that the function exists and resolves overloads.

```clojure
(var distance :- float (sqrtf squared))
(when (ready) (update-camera state distance))
```

This calls `sqrtf`, `ready` and `update_camera` directly. You can pass a
result straight to another call or return it without a local.

Native code can read and write names supplied by the host directly.
For example, `(set! sprite-width 1)` emits `sprite_width = 1;`. A Clothe binding
in scope takes precedence. Clothe checks the shape of `set!` and `set-in!` and
analyzes their expressions. The target compiler checks assignability,
conversions and writes through const pointers. Use `--debug` to locate those errors in
the Clothe source. Shaders can use names from the enclosing renderer.

### Embedding functions in a native host

Use an optional `:globals` clause after the namespace options. Group names by
the file that defines the storage. For example, Quake's `state.h` declares
the Flex inputs with `extern` and `capture.h` defines them.

```clojure
(ns flex.particle.h
  {:outputs [:h]}
  (:globals
    ["capture.h" :reads [flex-player-forward flex-board-weight flex-stock-scale]]
    ["r_main.c" :reads [r-origin]]
    ["vid_sdl.c" :reads [vid]]
    ["r_sprite.c" :writes [sprite-width sprite-height r-spritedesc]]
    ["r_bsp.c" :writes [r-entorigin modelorg]]))
```

Start each entry with a filename string followed by `:reads`, `:writes` or
both. Use unqualified Clothe names. For example, an assignment to
`r-spritedesc.pspriteframe` counts as a write to `r-spritedesc`. Include
writes through output pointers and macros. List a name in both vectors
when the module reads and updates it.

Clothe checks the syntax only. It never opens the named files or uses these
lists to resolve names, restrict access or generate code.

Include a header defining externally linked functions in one translation
unit. For example, [Quake particles](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/q1/WinQuake/flex/particle.h.clo)
defines `(defn FlexParticle ...)` with external linkage.
[Portal’s offscreen renderer](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/portal/flex/still.m.clo) uses
`:static` on helpers and a plain `defn` for `main`.

For C++ and Objective-C++ functions called by name from C or a plug-in
loader, `(defn :extern "C" FlexOpen :- int [] ...)` emits
`extern "C" int FlexOpen(void)`. A header using this form requires a
C++ or Objective-C++ translation unit.

Use `cpp/namespace` to group C++ declarations under a native name. Keep
standard includes outside it. Clothe's `ns` still names the source module.
For data shared by translation units, C++17 `inline` gives the whole
program one variable, while `static` gives each translation unit its own.

```clojure
(cpp/namespace marathon
  (def :inline scale 1.0)
  (def :inline endpoint 0.0)
  ##(include "mesh.h"))
```

Use `^:constructor` on a native source function with signature `:- void []`
to run it at load time on Clang or GCC. For example,
[Hidden.mm.clo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/Hidden.mm.clo) installs window handling
when the test library loads. Use `(defn :static ^:constructor start :- void [] ...)`
for a private function. The attribute adds no Clothe runtime.

### Metal shaders

Use `.metal.clo` for Metal alone. For shared shader sources, use `.clo`
with `:outputs [:glsl :metal]` and select target spellings with `#?`. Declare stages with
`:vertex`, `:fragment` or `:kernel` and attach the native attribute to a field or parameter.

```clojure
(ns sample.metal {:outputs [:metal]})

##(include :<> "metal_stdlib")
(using-namespace metal)

(defstruct Vertex
  [^{:metal "position"} pos :- float4])

(defn :fragment color :- float4
  [^{:metal "stage_in"} v :- Vertex,
   ^{:metal "texture(0)"} image :- "texture2d<float>"]
  (image.read (uint2 v.pos.xy)))
```

The field emits `float4 pos [[position]];`. Call an indexed texture's
method with `(call-in faces [i .sample] sampler uv)`. Keep address spaces
and access qualifiers in the native type, such as `"constant Options &"`.
Use `(do ...)` at file scope for a [statement snippet](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/witness/shore-foam.metal.clo).
The [adapter](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/adapter.metal.clo) supplies vector aliases
and `radians`. It includes `projection.metal` and `guide.metal`. A shader
include must match its output language.

### Quoted native types

Use a string after `:-` to preserve the target language's qualifier order.
The string supplies the text before the variable name. Clothe emits the
identifier and any array dimensions.

```clojure
(ns example.glsl {:outputs [:glsl]})
(def uv :- "in vec2")
(def colors :- ["uniform vec4" 8])
(def color :- "layout(location = 0) out highp vec4")

(defn main :- void []
  (set! color (get colors 0)))
```

This emits `uniform vec4 colors[8];` and assigns `colors[0]` to the output.
An embedding shader can supply the version and default precision. For a
complete shader, start with `##(version 300 es)` and `(glsl/precision highp float)`.
Clothe puts the version before its generated comment. Use `##(_include "guide.glsl")`
to emit `#_include "guide.glsl"`. The host build replaces the marker with
the supplied file contents before compilation. It leaves native `#include`
directives intact. Shader calls
pass through to GLSL. See [Halo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/halo/port/linux/src/flexfov_fragment.glsl.clo)
for an example and [target-specific lowering](LANGUAGE.md#target-specific-lowering)
for the rules that apply to shared math.

C, C++, Objective-C and Objective-C++ accept the same convention, for
example `(var counts :- ["unsigned long" 4])`. Keep the spelling on one
line. Leave the name, array bounds and semicolon outside the string.
Use structured types for pointers and callbacks.
Native locals use the same callback spelling as parameters and fields.
For example, `(var :static start :- (* (fn void [])))` stores a function
pointer without requiring a separate typedef.
Clothe preserves quoted type spellings. GLSL rejects pointer and reference
markers even in quoted types. Metal uses quoted spellings for address spaces,
such as `"device Pair *"`. See [shared shader forms](languages/_shader.md).

### Threading types

Write `(> uint8_t const *)` for `(* (const uint8_t))`.
Each step wraps the preceding type. A nonempty vector step adds dimensions
in C order. Keep callback and template applications together as complete
types. For example, `(> (std::vector int) *)` points to a vector.

| Type | C declaration |
| --- | --- |
| `(> float const * [2])` | `const float *a[2]` |
| `(> float* const [2])` | `float *const a[2]` |
| `(> float const [2] *)` | `const float (*a)[2]` |

The first array holds pointers to read-only floats. The second has
fixed pointers to writable floats. The last is a pointer to a row.
Both spellings use the same declaration parser. See the
[formatting rule](FORMATTING.md#clothe-type-threading).

### Pointers, references and aliases

For a scalar pointer, `blend :- float*` emits `float *blend`.
Write `(cast table.contents :- (> char const *))` for a native cast.
Read the value as an expression and the part after `:-` as a type.
A standalone cast must discard its result with `:- void`.
Objective-C ownership bridges use the same order in `(objc/bridge value :- Type)`.

Append stars or a single `&` to the name for a complete type or the base
of a type thread. Inside other constructors keep the operator separate.
For example, use `[(* float) 2]` for an array of pointers. C++ rvalue
references (`&&`) are unsupported.

Each `*` adds a pointer layer. `char**` means `(* (* char))`.
`void***` emits `void ***`. Use `argv :- char**` for
`char **argv` and `tables :- (> char const ** [2])` for
`const char **tables[2]`. In expressions, `(get argv 4)` reads a string
and `(get-in argv [4 0])` reads its first character.
Write `p :- (> float const *)` for `const float *p`, or
`p :- (> camera struct const *)` for `const struct camera *p`.
Use `(double aspect)` when widening a float for double arithmetic.
In a [C++ type position](languages/cpp.md#scoped-names-and-templates), use `<std::vector float>` for
`std::vector<float>` or `<Box int>` for `Box<int>`. The older list spelling
`(Box int)` still works in type positions. Type constructors
`*`, `&`, `const`, `fn` and `struct` have their own grammar.
For example, `[<std::array float 6> 2]` declares a C array of two
`std::array<float, 6>` values. In an expression, `(Box x)` calls `Box(x)`.
Use `(<Box int> x)` for `Box<int>(x)`, `(<std::max int> a b)` for
`std::max<int>(a, b)` and `(cpp/new <Box int> x)` for `new Box<int>(x)`.
The caller is responsible for transferring or releasing ownership.

For a native field or parameter, `pick :- (* (fn (* int) [int int]))`
emits `int *(*pick)(int, int)`. The inner pointer belongs to the result.
Use `[]` for no parameters, as in `start :- (* (fn void []))`. Clothe emits
`(void)` so C also checks the argument count. Keep variadic callbacks and
custom calling conventions in native declarations. In C++ and Objective-C++,
`(using Adjust :- (* (fn int [int])))` gives the pointer type a name you can
reuse in storage declarations and casts.

Use `(using Points :- <std::vector float>)` to emit
`using Points = std::vector<float>;` before the functions that use it.
In C++ aliases and template arguments, bare names denote native types.

Use `bool`, `bool*` and `[bool 4]` for native Boolean data. Write
`##(include :<> "stdbool.h")` in the C or Objective-C source that supplies
`bool`. For shared math, put the include in the C host before the shared
header. Both C and GLSL receive `bool`. Use `int` for an integer flag or
a host function declared to return `int`.

At file scope, `(typedef EndFrame :- (* (fn void [])))` declares
`typedef void (*EndFrame)(void);`. Use the alias directly.
For example, `EndFrame*` points to a slot containing that callback. See the [film capture
helper](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/film/capture/capture.m.clo) for C callbacks and Metal protocols.

Native pointers preserve the base name. Write `struct` wherever the C
declaration requires a tag. When migrating older modules, check bare
pointers first because their meaning changed.

| Previous Clothe | Current Clothe | C |
| --- | --- | --- |
| `View*` | `(> View struct *)` | `struct View *p` |
| `(> View typedef *)` | `View*` | `View *p` |
| `(> View typedef const *)` | `(> View const *)` | `const View *p` |
| `[(typedef View) 4]` | `[View 4]` | `View p[4]` |

The compiler rejects `:native-types` and the former `typedef` type constructor.

Use `&view` to take an address and `*p` to read through a pointer.
`(set! *p view)` writes through it. The reader expands these to
`(addr view)` and `(deref p)`. A prefix applies to the entire member
path, so `&cam->eye.x` takes the address of the coordinate. Use `**slot`
for two dereferences and `#&(get views i)` or `#*(lookup id)` for compound operands.

`(init :- View eye pose)` emits a
C99 compound literal in field order. In a local declaration the compiler
uses a brace initializer so the same code also compiles as standard C++. For a named struct with no typedef,
write `(init :- (struct flex-range) lo hi)`. Use `(return)` for an early exit in
a void function. The host compiler validates C expressions and conversions.

## Native literals and math

The [C-family reader](languages/c.md#numeric-literals) preserves integer radix, suffix case, decimal digits, exponents
and signed zero. The shorthand `1f` emits `1.0f`. Use the suffixes supported
by the target language.

| Literal | Inferred native type |
|---|---|
| `42`, `052`, `0x2A` | `int` |
| `42U` | `unsigned` |
| `42L`, `42UL` | `long`, `unsigned long` |
| `42LL`, `42ULL` | `long long`, `unsigned long long` |
| `0.5f`, `0.5`, `0.5L` | `float`, `double`, `long double` |
| `true`, `false` | `bool` |

Integer magnitudes must fit in 64 bits. Give an explicit type when the
magnitude exceeds the signed or unsigned 32-bit range for its suffix,
or use `LL` or `ULL` for a corresponding 64-bit value.
For example, `(var high 0x992C8EAEA95811E5ULL)` preserves the full ID.

An untyped `0.5` infers `double` in C and `float` in shaders.
Explicit types keep their spelling in both outputs. Use `(float expression)` for a native conversion.

```clojure
##(include :<> "math.h")

(defn pitch-weight :- float [pitch :- float, pi :- float]
  (fminf 1 (/ (fabsf pitch) (* pi 0.5f))))
```

Declare library dependencies explicitly. Clothe adds no standard headers.
Put `math.h` at file scope in the native module or its host.
Native `fminf`, `fabsf` and `atan2` are ordinary calls. The native compiler
checks the arguments and resolves overloads. Native `abs`, `sin`, `min` and
`max` also keep their names. In C, use `abs` for integers and `fabsf` for
floats. Use `(if (< size cap) size cap)` for a C integer minimum.
In shared C/GLSL code, use unsuffixed decimals. The projection module uses
`##(define atan2 atan)` in GLSL so both targets can call `(atan2 y x)`.
Each target compiler checks its own math calls.

## Stateful camera helpers

Edit [endpoint.h.clo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/endpoint.h.clo) for endpoint transitions
and [zoom.h.clo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/zoom.h.clo) for magnification and zoom return.
[Billboard](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/billboard.h.clo) supplies sprite rotation.
[Guide](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/guide.h.clo) supplies the slider and fade.
[Visibility](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/visibility.h.clo) computes interval bounds
and subdivides screen regions to find visible faces.
[Stock fit](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/stock_fit.h.clo) computes edge bounds, performs
the FOV search and updates the lower blend.

A native header may contain only struct, enum or external declarations.
Use `(defstruct (typedef Point) [x :- float, y :- float])` for an anonymous
struct named by a typedef. For a tag, declare the struct before functions, for example
`(defstruct flex-range [lo :- double, hi :- double])`. A block-local
`(var r :- (struct flex-range))` needs its fields written before use.
`(var :static last :- (struct flex-stock-cache))` starts zeroed and persists
across calls within the translation unit. Both forms also accept arrays.
For a function-local scalar that persists, use `var :static`,
as in `(var :static progress :- float 0f)` or `(var :static released :- double -1000.0)`.
The host compiler checks which initializers are legal for static storage.

For Objective-C messages, put the receiver first. Always use a keyword
for the method. A keyword by itself sends a zero-argument message. Each
keyword followed by a value supplies one labeled argument. For example,
`#[obj :count]` emits `[obj count]` and `#[obj :count n]` emits `[obj count:n]`.

```clojure
#[queue :commandBuffer]
#[enc :setFragmentTexture detail :atIndex 6]
#[#[queue :commandBuffer] :commit]
#[lib :newFunctionWithName @"project"]
```

The second form emits `[enc setFragmentTexture:detail atIndex:6]`.
Preserve the label spelling and order. Clang checks the method and types.
Use this syntax only in native modules compiled as Objective-C or Objective-C++.
A header takes its language from the file that includes it. For example,
[renderer.m.clo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/witness/renderer.m.clo) includes `cubemap.h`, which
includes the generated `capture.h`. Clang therefore reads the Metal messages
in [capture.h.clo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/witness/capture.h.clo) as Objective-C.
For a variadic method, put `&` after the last labeled argument.
`#[NSString :stringWithFormat @"%@: %@" & message path]` emits
`[NSString stringWithFormat:@"%@: %@", message, path]`. The trailing values keep their order.

An Objective-C selector is the method name, including its argument labels.
When `#[…]` starts with a keyword, it names a selector. Leave out the
receiver and replace each labeled argument with `_`. Omit variadic extras.

| Message | Selector | Generated selector |
|---|---|---|
| `#[obj :count]` | `#[:count]` | `@selector(count)` |
| `#[obj :count n]` | `#[:count _]` | `@selector(count:)` |
| `#[window :orderWindow mode :relativeTo other]` | `#[:orderWindow _ :relativeTo _]` | `@selector(orderWindow:relativeTo:)` |

The [shared window helper](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/Hidden.h.clo) uses the selector
to look up a method and `using` to name the callback type for the replacement.

Pass a native block as an ordinary argument. Its signature follows `defn`.
The enclosing function's locals are visible inside. A return exits the block.

```clojure
(dispatch_async (dispatch_get_main_queue)
  (objc/block :- void []
    (refresh window)))

#[NSEvent
   :addLocalMonitorForEventsMatchingMask mask
   :handler (objc/block :- NSEvent* [event :- NSEvent*]
              (if (handle-event event) nullptr event))]
```

Clang handles capture and ownership. Keep captured local bindings read-only.
In C++, `(cpp/lambda :- bool [] …)` uses the same signature and emits
a lambda with value capture (`[=]`). At file scope an explicitly typed
`def :static` can call a function to initialize its value. Headers, declarations
and functions retain source order.

Use `objc/block` in translation units with native block support. See
[Manifold Garden's controls](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/Controls.h.clo).

See [Objective-C protocols and ownership](languages/objc.md#protocols-and-ownership).
Use `(> Texture objc/strong *)` for a pointer to a strong object slot,
as in `Texture __strong *`. The object type inside the qualifier here
is an alias. Clang checks ownership and manages writes through the pointer.

Use `(objc/weak T)` for Objective-C weak storage under ARC. For example,
[Wine](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/unreal/Wine.h.clo) captures a weak layer in a timer
and reads it into a strong local for the duration of each tick.

For a borrowed reference that must retain its original ARC semantics,
`(objc/unsafe-unretained T)` emits `__unsafe_unretained`. It neither retains
the object nor clears itself when the owner releases it. Only use the
reference while an independent owner keeps the object alive.

For C11 or Objective-C, `(def :static :_Thread_local current :- int)`
emits `static _Thread_local int current;`. Omit `:static` for external
linkage, as in `(def :_Thread_local slot :- int)`.

`(def :static :thread_local state :- PassState)` emits `static thread_local PassState state;`
in C++ or Objective-C++. Each thread gets its own instance. See
[ABZÛ](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/abzu/Flex.mm.clo) for the difference between per-command
state and shared Metal resources.

Use `(objc/synchronized lock body ...)` for Objective-C's
`@synchronized (lock) { ... }`. The lock expression is evaluated once.
[ABZÛ](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/abzu/Water.h.clo) uses the same map for synchronized
lookup, insertion and chapter transitions.

`(objc/autoreleasepool ...)` wraps statements in an Objective-C autorelease
pool. `(objc/bridge rows :- CFDataRef)` emits a non-transferring `__bridge`
cast. Keep the owning object alive while its borrowed pointer is in use.

Use `@"project"` for an NSString literal and `"project"` for a C string.
Neither spelling depends on the receiving method. Keep Objective-C messages
and literals out of headers shared with plain C or C++ callers.

Built-in types and aliases accept the same parameter constructors, as in
`[x :- int&, limit :- (const int), count :- (> Count const &)]`.
For C++ reference parameters and initialized `var` and `let` bindings, `state :- FRenderState&` emits
`FRenderState &state`. Use a dot to call methods on the reference.
For an indexable reference, `(get rows i)` emits `rows[i]`. A const
reference also protects the indexed elements against assignment.
`(var projection :- VSMatrix)` emits `VSMatrix projection;`
and leaves initialization to the native type.

In C++, Objective-C++, headers and Metal, use `::` for scoped names in
calls, values and types. For example, `(std::move flags)` emits `std::move(flags)`.
Each part follows the usual hyphen-to-underscore rule. The host must
supply the declaration. Use reader conditionals for names that differ across outputs.

Native calls accept printable ASCII strings plus escaped newlines, carriage
returns and tabs. For example, guide reads
`(var setting :- (> char const *) (getenv "FLEX_STOCK_FRAME"))`.

Use `bb --config tools/clothe/bb.edn generate` to refresh the headers. The camera
generator declares loop indices before the loop for OpenCE's GNU89 builds.
The original C functions in
[reference_endpoint.h](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/references/reference_endpoint.h) and [reference_zoom.h](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/references/reference_zoom.h)
are test references.

## Native declarations and entry points

```clojure
(objc/deftype Counter :- NSObject [number :- int]
  (setNumber :- void [n :- int]
    (set! self->number n))

  (number :- int []
    number))
```

This emits an Objective-C interface with public ivars followed by its
implementation. Each instance method takes zero or one explicit parameter.
The selector is `number` or `setNumber:` respectively. Use `self` for the
receiver. When helpers need access to the fields before the methods are
defined, split the same form at the field vector.

```clojure
(objc/interface Counter :- NSObject [number :- int])
##(include "counter_helpers.h")
(objc/implementation Counter
  (number :- int []
    (read-number self)))
```

`(declare :static prepare :- void [])` emits a static forward declaration.
Use `(declare :extern prepare :- void [])` for an external function. Headers may include generated
`.inc` fragments at file scope.

Put parameterless Clang attributes on the declaration name, for example
`(defn ^{:attributes [used noinline]} marker :- void [] (asm :volatile ""))`.
The same metadata works on typedefs, file storage and locals. Clang checks
the attributes. Basic `asm` joins literal instruction strings with newlines.
Only a `naked` adapter can end a non-void function with assembly supplying
its own return or jump.

## Native resolution module

Edit [resolution.h.clo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/resolution.h.clo) and run
`bb --config tools/clothe/bb.edn generate` from the repository root. Game builds include the
generated `_clothe/resolution.h`. The [original functions](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/references/reference_resolution.h)
are a test reference only.

The same generator updates `_clothe/bake_sample.h`
from [bake_sample.h.clo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/bake_sample.h.clo). This is
the offline sampler. The [baker](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/bake_resolution.c.clo)
generates `_clothe/bake_resolution.c` alongside it. Run the [baking instructions](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/README.md)
to refresh the density table after changing the math. The Clothe suite
compares the entire baker output with the checked-in table.

- Use `(let [step 1] ...)` for a name scoped to its body and `(var size 64)`
  for a declaration lasting to the end of the current block. Both allow
  `set!`. Each name in a `let` vector can take leading keywords and
  strings just like `var`. For example, `(let [:static count 0 :const step 1]
  (set! count (+ count step)) count)` increments a persistent counter.
  The native compiler enforces `const`.
- Native statements include `while` and `when` with native truth tests.
  Native `(case side LEFT (turn-left) RIGHT (turn-right) (straight))` evaluates
  the selector once. Each integer or enum label takes one statement and
  ends the branch automatically. The final default statement is optional.
  An unmatched selector with no default does nothing.
  `(cond (< x 0) -1 (> x 0) 1 :else 0)` selects the first matching branch.
  In value position, finish with `:else` and a result. In statement position
  the fallback is optional. Each test runs at most once, in source order.
  A statement `if` takes one statement per branch.
  Use `(do ...)` to group several statements in a branch. In value position
  `if` still emits a conditional expression. Use `(return value)` in a
  branch for an early exit. See the [zoom module](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/zoom.h.clo) for a bounded
  search using both forms. Its host supplies the struct definition.
  Use `(break)` and `(continue)` inside a `while`. Comparisons between native
  numeric types use C conversions.
- A native function can end in a `loop` with one typed accumulator,
  as in `(loop [i 1] (if (< i n) (recur (* i 2)) i))`. A tail
  `recur` assigns the value to the accumulator and continues the C loop.
  A value in that position returns from the function.
- Loop branches support native `if` conditions and single-binding `let`.
  Boolean `and` and `or` short-circuit. Use `float` to convert native integers, doubles or booleans to float.
- For native integers, binary `+`, `-`, `*`, `rem` and `quot` follow C `int` arithmetic.
  Division truncates toward zero. `rem` emits `%` and follows the dividend’s sign. Inputs must avoid overflow and zero divisors.

Native `if`, `cond`, `when`, `while`, `and`, `or` and loop tests use host
truth rules. For example, `(if p 1 0)` tests a pointer and
`(when (bit-and flags 1) (draw))` tests a mask. Shared math uses Boolean tests.

Native modules emit `true` and `false` as written. Use `1` and `0` for
integer arguments, especially when calling overloaded C++ functions.
Use `unsigned` as a type or conversion from `int`. Use `bit-not`, binary
`bit-and`, `bit-or`, `bit-xor`, `bit-shift-left` and `bit-shift-right`.
The host checks native operands, including flag aliases. Mixed `int` and
`unsigned` bitwise operations produce unsigned results. Shifts retain the left operand's
type. Use valid C shift counts and unsigned operands for high bits.
See [visibility](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/visibility.h.clo) for recursive subdivision
and mask updates, and [coverage](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/coverage.h.clo) for shift examples.

### Native selectors

Prefer [direct member access](FORMATTING.md#clothe-member-access) for
field-only chains. For indexing or a computed receiver, use `get`,
`set!` or `call` for one selector. Use `get-in`, `set-in!` or `call-in` for a
nonempty vector of selectors. A leading dot selects a value field,
`->` selects a pointer field, and an expression supplies an index.
Pointer fields are available in C, C++, Objective-C, Objective-C++ and headers.
Swift, GLSL and Metal support dot access and indexing.

| Clothe | C |
| --- | --- |
| `(get r axis)` | `r[axis]` |
| `(get (fetch state) ->progress)` | `fetch(state)->progress` |
| `(set! sizes group value)` | `sizes[group] = value` |
| `(get-in r [axis .lo])` | `r[axis].lo` |
| `(get-in table [i j k])` | `table[i][j][k]` |
| `(set-in! cam->points [i .x] v)` | `cam->points[i].x = v` |
| `(options.complete mask)` | `options.complete(mask)` |
| `(cam->update dt)` | `cam->update(dt)` |
| `(call handlers i x)` | `handlers[i](x)` |
| `(call (fetch state) ->refresh)` | `fetch(state)->refresh()` |
| `(call-in handlers [i .update] dt)` | `handlers[i].update(dt)` |

Member calls, `call` and `call-in` work in native outputs as statements
or expressions. They invoke the final selection with zero or more arguments.
The native compiler checks the callable and its arguments. Bind the result
with an explicit type when storing it in a local.

The receiver and each index appear once in the access. Native evaluation
order applies. A path is compile-time syntax and creates no collection.
The two-argument `(set! target value)` still assigns directly.
Replace older `aget` and `aset` forms with these operations.

### Native build flags

Use these statements inside native functions when a build omits a dependency.

```clojure
##(when (or PORTAL WRAP) (set! view face))
##(if WRAP
    (SetRotation transform &initial 0)
    (SetRotation transform &q 0))
```

These emit `#if PORTAL || WRAP` and `#if WRAP` with an `#else` for the
second form. Undefined and zero-valued flags both select the false branch.
Combine flag names with `and`, `or` and `not`. Each branch has its own scope.
`##(when ...)` takes one or more statements. Give `##(if ...)` two statements and
use `do` to group several. See [the camera](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/Camera.h.clo).

A single `##(if ...)` can also wrap the entire body after `ns`. Both sides
are complete native modules, each with its own declarations. Use
`(defined NAME)` for a presence test, which succeeds even for `NAME=0`.

```clojure
##(if (defined __EMSCRIPTEN__)
    (declare :extern flex-game-frozen :- int [])
    (defn :static :inline flex-game-frozen :- int [] 0))
```

[Freeze](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/freeze.h.clo) groups several definitions with
`do` and uses `(cast delta :- void)` to mark an unused parameter.

### C++ compile-time checks

Keep file-scope declarations in dependency order, as in
[VHOLUME](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/vholume/Flex.mm.clo).

```clojure
##(include :<> "mutex")
(def :static :constexpr portName :- (> char const *) "VHF")
##(include "Options.h" :refer [Options])
(static_assert (= (sizeof Options) 48))
```

`(def :static :constexpr ...)` emits a private definition with a required
initializer. Use an explicit type except for direct numeric and Boolean
literals. Clang checks whether the value is constant and evaluates
`static_assert` using the target's actual type layout. In C11 use
`(_Static_assert condition "diagnostic")`. For a file-local read-only scalar,
write `(def :static scale :- (const float) 1.25f)`. The type constructor
also accepts host types such as `(const Count)` in local and file-scope
bindings. `(> Count const *)` qualifies the value and `(> Count * const)`
qualifies the pointer. Use `:const` for a declaration prefix.

### Native includes and imports

```clojure
##(include :<> "stddef.h")
##(include "projection.h" :refer [flex-hud-projection flex-projection-ray])
```

The first line emits `#include <stddef.h>`. Use `:<>` to skip local
and quote-only lookup. The second emits `#include "projection.h"` and
searches beside the including file first. Both can use `-I` directories.
Only quoted paths use the project's `:include-paths` rewrites.

At file scope, group adjacent includes and imports under one condition.
`##(when ...)` accepts one or more directives. Each branch of `##(if ...)`
takes one directive. Both allow nested conditions. In GLSL these can
also guard precision declarations and macro definitions.

```clojure
##(when (defined SHARE_PORTAL_VIEWS)
    ##(include "portal_matrix.h")
    ##(include "aperture.h"))
```

The Windows player uses
`(declare ^:dllimport CloseHandle :- int [file :- Object])` for a DLL
import and `L"flex.dat"` for a wide filename.

Before an include, `##(define GL_SILENCE_DEPRECATION)` emits a valueless
flag. Test presence with `(defined GL_SILENCE_DEPRECATION)`. For an object-like
macro, add a single integer, identifier or string. For example,
`##(define VIEW_BYTES 0xc8)` preserves the radix and
`##(define CLIENT_EFFECTS 0x16d45218u)` preserves the unsigned suffix.
Use `##(define WORLD_FN fn_168b1780)` to alias a native symbol.
Keep function-like macros and multi-token replacements in native code.

Use the optional `:refer` vector to show which names a module uses from a
project header. Write unqualified Clothe symbols, including struct tags, functions
and tables. Usually leave standard library includes bare.

Use `##(import :<> "Metal/Metal.h")` for Objective-C’s
`#import <Metal/Metal.h>`. The preprocessor reads the header at most once
per translation unit. Quoted paths, `:<>` and `:refer` work the same way
for both directives. Header paths may have
subdirectories, as in `##(include "_clothe/projection.h" :refer [flex-latitude])`.
The host compiler searches its include paths. Clothe checks the shape of the list
only. Listed names create no bindings, and unlisted names remain available.
The native compiler checks the declarations.

In a native `.in` template, `#include_clothe` marks where the generator inserts
compiled code. The template marker disappears before native compilation.

### Tables and fixed arrays

- `(> Gfx* [7])` stores seven pointers to native commands.
  Use `=` and `not=` to compare pointer addresses.

- Use `[char 4096]` for a log buffer. For an array of a native alias,
  `[GLboolean 4]` preserves the API’s element width.

- `##(include "resolution_table.h" :refer [flex-density])` documents the table.
  Write `(get-in flex-density [i j k group])` to read the table. The native
  compiler uses the header to check the access, including whether a write
  is legal. Clothe preserves the index expression and adds no bounds checks.
- `(enum FRONT SIDE BACK POLE)` emits consecutive constants starting at zero.
  Use `(enum [Slots 32] [TagWidth 137])` for explicit values. The native
  compiler evaluates constant expressions such as `(sizeof Request)`.
- For native C++ ranges, `(doseq [row :- (> Row const &), rows
  x :- int, (row.items)] (visit x))` nests two range-based loops. Each
  item needs a type. Use `continue` or `break` for the innermost loop.
- `(dotimes [group 4] ...)` introduces a scoped `int` index. A positive
  integer literal supplies its type, so `[i 8U]` declares an unsigned index.
  A named bound defaults to an `int` index regardless of the bound's type.
  Override it with `[i :- unsigned, n]` or `[i :- size_t, n]`. To evaluate a call once,
  bind it with `var` or `let` first. The loop compares against the name each time.
  `(dotimes [i 2 j 2 k 2] ...)` nests loops left to right.
  `break` and `continue` affect the innermost loop.
- A `:- void` function consists of statements. `sizes :- [int 4]`
  declares an output parameter `int sizes[4]`. Write an integer with
  `(set! sizes group value)`. The caller supplies storage. Clothe does not add
  runtime bounds checks.
- Use `a :- [(const float) 3]` for a read-only input.
  `(get a i)` reads an element. Writable arrays can also be read and
  passed to read-only parameters. Check the buffer length at the call
  site. C array parameters can decay to pointers and lose their length. Native callers remain responsible for capacity.
- `(var stock :- [(const float) 4] [(- sx) sx (- sy) sy])` emits a
  local array with a C brace initializer. Supply one expression per element.
  Use `const` on the element to prevent writes.
- Use `(var x :- int)` then `(fill &x)` for a native output parameter.
  Pointers work too. Initialize each variable before reading it.
- `(var normal :- [float 3])` declares uninitialized local storage.
  Fill every element before reading it. Clothe does no initialization analysis.
  Elements can be `int`, `unsigned`, `float`, `double` or a host record such as
  `[(struct flex-range) 3]`. Include its native definition first.
  See the [billboard comparison](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/billboard.h.clo) for a complete example.

In type position a vector contains an element type and one or more lengths.
Prefer `[float 4 2]` for `float name[4][2]`. Nesting a row type also works.
`[[float 2] 4]` means four rows of two floats. Each outer vector adds
dimensions **before** the inner dimensions. An initializer needs one vector
per row. In C++ type position `<array float 4>` names a template.

An uninitialized array may use a named bound, as in
`(var :static previous :- [int FLEX_DEBUG_SERIAL])` or
`(var path :- [char PATH_MAX])`. Use a compile-time constant for portable C++.
Parameter dimensions and initialized arrays still require numeric lengths.

Use a function-local `var :static` to keep a table between calls. The native
compiler checks the target's requirements for static initializers.

```clojure
(var :static square :- [(const float) 4 2]
  [[0f 0f] [1f 0f] [1f 1f] [0f 1f]])
(var corners :- (* [(const float) 2]) square)
```

This emits `static const float square[4][2]` and
`const float (*corners)[2] = square;`. The pointer advances one row at
a time. `(get-in corners [i 1])` reads the second coordinate. Choosing
between tables with different row counts preserves the row width.

## Diagnostics and freshness

Both `compile` and `generate` report located errors with the Clothe
filename, line, column and a caret. This includes embedded modules and
the film shader. A missing or stale output still names the generated file.
For native debugging, pass `--debug` and compile the result with `-g`.
This adds `#line` directives for functions, declarations and statements.
Keep these builds local because they contain absolute paths. The debugger
uses C names and columns. GLSL output is unchanged.

```sh
bb --config tools/clothe/bb.edn compile --debug src/_common/resolution.h.clo build/trial
bb --config tools/clothe/bb.edn compile --debug --check src/_common/resolution.h.clo build/trial
```

`--check` exits unsuccessfully for missing or stale outputs without writing
files. Use the same debug setting as the build being checked.

## Shared projection

[The projection module](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/projection_shared.clo) uses `#define` and `#undef`
for scalar and vector types and operations. For example, `(mix3 a b t)` calls
`flex_mix3(a, b, t)` in C and `mix(a, b, t)` in both shader languages.
Move longer target-specific expressions into named helpers. C aliases `mix`
to `flex_mix` so all targets use `(mix lat y (max blend 0.0))`.
The [CPU vector helpers](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/projection_math.h.clo)
implement vector construction, interpolation, normalization and both
stereographic maps. Both shaders use the [GPU stereographic maps](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/stereo.clo)
for rear-hemisphere handling.
Use `bb --config tools/clothe/bb.edn generate` to regenerate the
projection header and shaders, plus the sphere function in the film vertex
shader. Shared `vec2` components use `plane.x` and `plane.y` on all
targets. The games read those generated files directly.

[projection.h.clo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/projection.h.clo) provides the public header.
It includes `projection_math.h` first, then `projection_shared.h`, and uses
the shared projection to find the screen coordinates of a direction.
Copy all three headers together when packaging a native build. The comparison
suite checks the viewport and extended search against the
[previous C implementation](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/references/reference_inverse.h).

## Choosing Clothe

Prefer Clothe for native code we own, including stateful engine integrations.
Quake's [presentation](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/q1/WinQuake/flex/present.h.clo) keeps the
buffer swaps and palette timing in Clothe and calls the browser through
[an Emscripten library](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/q1/WinQuake/flex/library.js).
Manifold Garden's [aim module](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/Aim.h.clo) groups the
whole gravity turn with its foreign declarations and storage. It uses
the same typed field accessors as the player and renderer. Its helpers use
`(defn :static ...)` and its externally linked functions use plain `defn`.

`bb tools/checks/clothe/manifold.clj` compares 19 optimized Win64 camera builds
with the [aim](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/references/manifold/reference.h), [face](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/references/manifold/reference_face.h), [channel](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/references/manifold/reference_channel.h),
[HUD](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/references/manifold/reference_hud.h), [camera](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/references/manifold/reference_camera.h) and
[player](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/references/manifold/reference_player.c)
references using the installed Clang.
It runs as part of the suite without launching the game. This is a strict
migration check. If the compiler changes register allocation or you change
the algorithm, inspect the assembly difference before updating the reference.
See the [gravity circuit](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/README.flexfov.md#gravity-circuit)
for the hidden game tests.

- `bb --config tools/clothe/bb.edn generate --check` checks freshness without writing.
- `bb tools/checks/clothe/check.clj` exercises all seven outputs, checks unchanged
  rebuilds and compares projection results against the original implementations.
  See [editing projection math](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/README.md#editing-projection-math).
