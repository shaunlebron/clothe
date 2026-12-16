# CJC native and shader modules

[Read C and CJC side by side](COMPARISONS.md) in three examples from the renderer.

See [Design and philosophy](DESIGN.md) for the current language decisions,
where native code belongs and how to evaluate proposed syntax.
See [Where the syntax comes from](DESIGN.md#where-the-syntax-comes-from) for influences and CJC-specific choices.
See [Formatting](../../FORMATTING.md) for section headers, comma placement and member access.

The [CJU proposal](CJU.md) explores how CJC could share form definitions
and compiler infrastructure with Swift and C# dialects.

Use `compile.clj` for standalone CJC modules, `generate.clj` for the
shared helpers and game modules, and `check.clj` for the
language suite. Run these commands from the repository root.

The [reader](reader.clj) runs in Babashka. In CJC, `#(...)` marks a
preprocessor directive. It accepts `define`, `include`, `import`, `if` and `when` and supports
nesting. A Clojure editor may interpret the same spelling as an anonymous
function. `#[...]` sends an Objective-C message. Use the CJC compiler to check the source.

## Dialect prototype

Run `bb tools/cjc/dialects.clj` to list the forms currently controlled by
[dialects.edn](dialects.edn). The matrix covers function definitions, block
bindings, selected control flow and GLSL `discard`. File-scope storage and
other forms still use the existing compiler rules.

- Each format selects a backend, extension and dialect. For example, C++
  uses the C backend with its own form groups. Headers use the C dialect.
  GLSL in a multi-output module uses the smaller `:shared-glsl` set.
- A dialect includes groups by name. Unknown groups and duplicate heads
  fail when loading the registry. To try removing a feature, remove
  `:control` from `:cpp` and compare the C and C++ columns.
- A rule selects a context and analyzer. In a grammar, `:-` matches a
  literal, `:name` matches an identifier, `:params` and `:bindings` capture
  vectors, and `:body+` collects one or more trailing forms. The analyzer
  checks the captured types and expressions in scope. Binding rules use
  the existing binding parser and specify which storage forms are legal.
- The compiler still checks semantics and emits the existing typed nodes.
  For example, `when` and `while` share a grammar and analyzer. The `:loop`
  flag allows loop control inside `while`, and `:op` selects the emitted node.

Run `bb tools/cjc/check.clj` for the dialect and compiler tests.

## Using CJC in another project

Run `bb /path/to/cjc/generate.clj` from the directory containing
`cjc.edn`, or pass `--config /path/to/cjc.edn` first. All paths in the
file are relative to its directory. A minimal project can use this map.

```edn
{:app {:roots ["src"]}}
```

Add `src/count.h.cjc` with `(ns count.h {:outputs [:c-header]})` and
`(defn count-items :- int [] 3)` to generate `src/_cjc/count.h`.
For a single standalone module, `compile.clj` works without configuration.

Use `:modules` to override options by source path. A C host can provide
a header guard with `:guard`, or bind vector types and functions with
`:vector-names` in a mixed module. See [the projection targets](../../cjc.edn).
GLSL uses its built-in vector operations. When a standalone output replaces
a template whose embedded module changed names, set `:previous-section`
to its old project-relative CJC path. Generation recognizes that exact
source marker only after the old source has gone.

Run `bb tools/cjc/check.clj` for the tool's own tests. The
[Flex FOV checks](../checks/cjc/check.clj) run those tests plus native,
engine and shader comparisons against [independent references](../checks/cjc/references/).

## Building the repository

Run `bb tools/cjc/generate.clj` before building directly in an engine tree.
The launcher, patcher, film editor and CJC checks generate their inputs
automatically. Pass target names to limit the build. For example,
`bb tools/cjc/generate.clj manifold` builds Manifold Garden and its shared
dependencies. `bb tools/cjc/generate.clj --check film` checks just the film
shader without writing. Existing commands such as `--manifold` still work.

Add a module anywhere under a target root in [cjc.edn](../../cjc.edn).
The generator finds it recursively and reads its `:outputs`. No file list
needs updating. A new port normally needs just one entry, such as
`:q1 {:roots ["src/q1"] :depends [:common]}`. The engine still controls
which generated files it includes or compiles.

Commit the CJC sources. For mixed files, commit a handwritten `.in` template
with one `#include_cjc "src/_common/projection_shared.cjc"` or similar line per input.
The generator reads those paths relative to the repository. A template consumes only the matching output kind in its target. For example,
`projection_shared.cjc` contributes GLSL to `projection.glsl.in` and emits
`projection_shared.h` separately for the CPU.
Ordinary C includes stay intact. It writes the results into an ignored
`_cjc/` directory beside each module or template. For example,
`src/_common/zoom.h.cjc` produces `src/_common/_cjc/zoom.h`. The film shader
goes in `film/web/_cjc/vertex.glsl`. Identical outputs keep their timestamps.
The separately baked `resolution_table.h` stays in Git in `src/_common/`.

## Standalone modules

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

(defn half-angle :- double [angle :- double]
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
| `:metal` | `.metal` | Standalone Metal library or snippet |
| `:glsl` | `.glsl` | GLSL source or shared functions, with shared `double` mapped to `float` |

Use one native implementation per binary. Each output contains the function
definitions. The compiler validates all outputs before writing, skips
identical files and refuses to overwrite handwritten files. Use a separate
build directory for modules with the same filename. Removing a format from
`:outputs` leaves any old file in the build directory.

Standalone native modules support scalar math, native tables and fixed arrays. The language includes typed
`defn`, scoped `let`, `if`, `->`, arithmetic and math intrinsics.
Use floating-point literals such as `0.5` for shared math. Calls may reference
earlier functions in the file. A native-only function can also call itself
with its declared signature. This emits an ordinary recursive call.
Use `loop` and `recur` when iteration is required. Keep class declarations in the host.

### Native source files

The [WebGL camera](../../src/_common/webgl/camera.c.cjc) builds a complete
C translation unit. Run `bb tools/cjc/generate.clj --common` to generate
`src/_common/webgl/_cjc/camera.c`. The browser build compiles it with
`src/_common/_cjc` on the include path.

```clojure
(ns flex.camera.c
  {:outputs [:c]
   :fn-prefix EMSCRIPTEN_KEEPALIVE})

#(include "emscripten.h")
(static angle :- float)

(defn degrees :- float [] angle)
```

The optional `:fn-prefix` places one identifier before every function's
return type. Here it makes Emscripten retain and export `degrees` as
`_degrees`. The namespace option requires native source outputs. For a single native
definition, use `(defn read-frame :- int {:fn-prefix EMSCRIPTEN_KEEPALIVE} [] ...)`
as in [capture diagnostics](../../src/_common/capture_debug.h.cjc).

### Native definitions and prototypes

[Quake II](../../src/q2/flex/software.h.cjc) defines its renderer in a
header included by one translation unit.

```clojure
(extern q2-flex-upload :- void [slot :- int, w :- int, h :- int, pixels :- (> void const *)])
(var flex-face -1)
(static flex-menu :- qboolean)
```

- `extern` emits a function prototype or a variable declaration such as
  `(extern flex-face :- int)`. CJC writes the C keyword in both cases.
  The parameter vector distinguishes a function from a variable. For example,
  `(extern speed :- float [])` declares `extern float speed(void);` and
  `(extern speed :- float)` declares `extern float speed;`.
  At file scope, `int foo(int *a);` and `extern int foo(int *a);` have the same
  linkage rules. Both use `(extern foo :- int [a :- int*])` in CJC.
  For a variable, omitting `extern` can turn a declaration into a definition.
  A header may contain just declarations. Use it when the caller supplies the
  declaration. The native compiler checks calls against that prototype.
- File-level `var` defines externally visible storage. File-level `static`
  keeps a private copy per translation unit. Use file-level `var` only in a
  native source or a header included by exactly one translation unit.
  Other translation units can use `extern`. A header can own storage
  while all its functions remain private.
  Omitted initializers get C's zero initialization.
- Inside a function, `(static rgba :- Uint32*)` starts as a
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
Supply the declaration through `#(include ...)` or the enclosing translation unit.

Write `state->last-ms` for `state->last_ms` and `point.x` for a value member.
Chains such as `camera->position.x` and computed receivers such as
`(get (fetch state) ->progress)` use the written operators. A receiver is
evaluated once per access. Use `set!` for writes. The native compiler
checks member names, access operators and const restrictions.

In `local`, `var`, `let` and `loop`, omit the type only when the initializer
is a literal. Native examples include `64` (int), `0f` (float), `1e-5`
(double) and `false` (bool). Shared C/GLSL math accepts unsuffixed
floating-point literals. An explicit type is always allowed if it matches.
Variables, fields, calls, casts and arithmetic require a declared type.
An annotation declares storage without inserting a cast. Use an explicit
conversion such as `(float elapsed)` when the expression needs a cast.

```clojure
(local progress :- float state->progress)
(var count 0)
(let [position :- (struct point), (get points i)
      distance :- float, position.x]
  (fmaxf distance 0f))
```

CJC checks known expression types and uses them to select operations
such as `mix`. The host compiler checks field access and
unknown native calls.

## Calling native code

A native-only module may call external functions by name in expressions
and as statements. Provide declarations through an included header or the
enclosing source file. The native compiler checks external names and arguments.
CJC still validates its own operators, intrinsic signatures and calls to
earlier definitions. Shared C/GLSL modules require known functions on both
targets. Standalone GLSL and Metal calls use the shader compiler's own
overloads.

```clojure
(local distance :- float (sqrtf squared))
(when (ready) (update-camera state distance))
```

This calls `sqrtf`, `ready` and `update_camera` directly. You can pass a
result straight to another call or return it without a local.

Native-only modules can read and write names supplied by the host directly.
For example, `(set! sprite-width 1)` emits `sprite_width = 1;`. A CJC binding
in scope takes precedence and keeps its usual type and assignment checks.
Otherwise the native compiler resolves the name and diagnoses undeclared
variables and writes to constants. Use `--debug` to locate those errors in
the CJC source. Shared C/GLSL modules require bound variables on both
targets. Standalone shaders can use names from the enclosing renderer.

### Embedding functions in a native host

Use an optional `:globals` clause after the namespace options. Group names by
the file that defines the storage. For example, Quake's `state.h` declares
the Flex inputs with `extern` and `capture.h` defines them.

```clojure
(ns flex.particle.h
  {:outputs [:c-header]}
  (:globals
    ["capture.h" :reads [flex-player-forward flex-board-weight flex-stock-scale]]
    ["r_main.c" :reads [r-origin]]
    ["vid_sdl.c" :reads [vid]]
    ["r_sprite.c" :writes [sprite-width sprite-height r-spritedesc]]
    ["r_bsp.c" :writes [r-entorigin modelorg]]))
```

Start each entry with a filename string followed by `:reads`, `:writes` or
both. Use unqualified CJC names. For example, an assignment to
`r-spritedesc.pspriteframe` counts as a write to `r-spritedesc`. Include
writes through output pointers and macros. List a name in both vectors
when the module reads and updates it.

CJC checks the syntax only. It never opens the named files or uses these
lists to resolve names, restrict access or generate code.

A native header can give selected functions external linkage. Include it in
one translation unit when using this option. For example, [Quake particles](../../src/q1/WinQuake/flex/particle.h.cjc)
marks the function name with `(defn ^:export FlexParticle ...)`. Both direct compilation
and `bb tools/cjc/generate.clj --q1` honor that declaration. In the emitted
header, `(VectorSubtract p->org r-origin delta)` becomes
`VectorSubtract(p->org, r_origin, delta);`. The C preprocessor expands it.

A native source module with `:fn-prefix static` can mark its public functions
with `^:export` too. See [Portal’s offscreen renderer](../../src/portal/flex/still.m.cjc)
for a complete `.m.cjc` example with `main` as the only public function.

For C++ and Objective-C++ functions called by name from C or a plug-in
loader, `(defn ^:extern-c FlexOpen :- int [] ...)` emits
`extern "C" int FlexOpen(void)`. A header using this form requires a
C++ or Objective-C++ translation unit.

Use `cpp/namespace` to group C++ declarations under a native name. Keep
standard includes outside it. CJC's `ns` still names the source module.
For data shared by translation units, C++17 `inline` gives the whole
program one variable, while `static` gives each translation unit its own.

```clojure
(cpp/namespace marathon
  (inline scale 1.0)
  (inline endpoint 0.0)
  #(include "mesh.h"))
```

Use `^:constructor` on a native source function with signature `:- void []`
to run it at load time on Clang or GCC. For example,
[Hidden.mm.cjc](../../src/_common/Hidden.mm.cjc) installs window handling
when the test library loads. Keep the normal `:fn-prefix static` for a
private function. The attribute adds no CJC runtime.

### Metal shaders

Use a `.metal.cjc` file and a single `:metal` output. Declare stages with
`:fn-prefix` and attach the native attribute to a field or parameter.

```clojure
(ns sample.metal {:outputs [:metal]})

#(include :<> "metal_stdlib")
(using-namespace metal)

(defstruct Vertex
  [^{:metal "position"} pos :- float4])

(defn color :- float4 {:fn-prefix fragment}
  [^{:metal "stage_in"} v :- Vertex,
   ^{:metal "texture(0)"} image :- "texture2d<float>"]
  (image.read (uint2 v.pos.xy)))
```

The field emits `float4 pos [[position]];`. Call an indexed texture's
method with `(call-in faces [i .sample] sampler uv)`. Keep address spaces
and access qualifiers in the native type, such as `"constant Options &"`.
Use `(do ...)` at file scope for a [statement snippet](../../src/witness/shore-foam.metal.cjc).
The [adapter](../../src/_common/adapter.metal.cjc) scopes its `atan` macro
with `#(define atan shared_atan)` and `#(undef atan)` around the shared
math. Leave ordinary Metal names unchanged.

### Quoted native types

Use a string after `:-` to preserve the target language's qualifier order.
The string supplies the text before the variable name. CJC emits the
identifier and any array dimensions.

```clojure
(ns example.glsl {:outputs [:glsl]})
(var uv :- "in vec2")
(var colors :- ["uniform vec4" 8])
(var color :- "layout(location = 0) out highp vec4")

(defn main :- void []
  (set! color (get colors 0)))
```

This emits `uniform vec4 colors[8];` and assigns `colors[0]` to the output.
An embedding shader can supply the version and default precision. For a
complete shader, start with `#(version 300 es)` and `(precision highp float)`.
CJC puts the version before its generated comment. Use `#(_include "guide.glsl")`
to emit `#_include "guide.glsl"`. The host build replaces the marker with
the supplied file contents before compilation. It leaves native `#include`
directives intact. Standalone shader calls
pass through to GLSL. See [Halo](../../src/halo/port/linux/src/flexfov_fragment.glsl.cjc)
for an example and [target-specific lowering](DESIGN.md#target-specific-lowering)
for the rules that apply to shared math.

C, C++, Objective-C and Objective-C++ accept the same convention, for
example `(var counts :- ["unsigned long" 4])`. Keep the spelling on one
line. Leave the name, array bounds and semicolon outside the string.
Use structured types for pointers, callbacks and shared C/GLSL functions.
CJC passes quoted types through without translating or checking qualifiers.

### Threading types

Write `(> uint8_t const *)` for `(* (const uint8_t))`.
Each step wraps the preceding type. A nonempty vector step adds dimensions
in C order. Keep callback and template applications together as complete
types. For example, `(> (std/vector int) *)` points to a vector.

| Type | C declaration |
| --- | --- |
| `(> float const * [2])` | `const float *a[2]` |
| `(> float* const [2])` | `float *const a[2]` |
| `(> float const [2] *)` | `const float (*a)[2]` |

The first array holds pointers to read-only floats. The second has
fixed pointers to writable floats. The last is a pointer to a row.
Both spellings use the same type checker. See the
[formatting rule](../../FORMATTING.md#cjc-type-threading).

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
In a native C++ type position, use `(std/vector float)` for
`std::vector<float>` or `(Box int)` for `Box<int>`. Type constructors
`*`, `&`, `const`, `fn` and `struct` have their own grammar.
For example, `[(std/array float 6) 2]` declares a C array of two
`std::array<float, 6>` values. In an expression, `(Box x)` calls `Box(x)`.
Use `(cpp/new FBO width height)` to allocate with `new FBO(width, height)`.
The caller is responsible for transferring or releasing ownership.

For a native field or parameter, `pick :- (* (fn (* int) [int int]))`
emits `int *(*pick)(int, int)`. The inner pointer belongs to the result.
Use `[]` for no parameters, as in `start :- (* (fn void []))`. CJC emits
`(void)` so C also checks the argument count. Keep variadic callbacks and
custom calling conventions in native declarations. In C++ and Objective-C++,
`(using Adjust :- (* (fn int [int])))` gives the pointer type a name you can
reuse in storage declarations and casts.

Use `(using Points :- (std/vector float))` to emit
`using Points = std::vector<float>;` before the functions that use it.
In C++ aliases and template arguments, bare names denote native types.

Use `bool`, `bool*` and `[bool 4]` for native Boolean data. Write
`#(include :<> "stdbool.h")` in the C or Objective-C source that supplies
`bool`. For shared math, put the include in the C host before the shared
header. Both C and GLSL receive `bool`. Use `int` for an integer flag or
a host function declared to return `int`.

At file scope, `(typedef EndFrame :- (* (fn void [])))` declares
`typedef void (*EndFrame)(void);`. Use the alias directly.
For example, `EndFrame*` points to a slot containing that callback. See the [film capture
helper](../../film/capture/capture.m.cjc) for C callbacks and Metal protocols.

Native pointers preserve the base name. Write `struct` wherever the C
declaration requires a tag. When migrating older modules, check bare
pointers first because their meaning changed.

| Previous CJC | Current CJC | C |
| --- | --- | --- |
| `View*` | `(> View struct *)` | `struct View *p` |
| `(> View typedef *)` | `View*` | `View *p` |
| `(> View typedef const *)` | `(> View const *)` | `const View *p` |
| `[(typedef View) 4]` | `[View 4]` | `View p[4]` |

The compiler rejects `:native-types` and the former `typedef` type constructor.

Use `&view` to take an address and `*p` to read through a pointer.
`(set! *p view)` writes through it. The reader expands these to
`(addr view)` and `(deref p)`. A prefix applies to the entire member
path, so `&cam->eye.x` takes the address of the coordinate. Use the full
forms for expressions like `(addr (get views i))` or `(deref (lookup id))`.

`(init :- View eye pose)` emits a
C99 compound literal in field order. In a local declaration the compiler
uses a brace initializer so the same code also compiles as standard C++. For a named struct with no typedef,
write `(init :- (struct flex-range) lo hi)`. Use `(return)` for an early exit in
a void function. The host compiler validates C expressions and conversions.

## Native literals and math

Use the C suffix `ULL` for unsigned long long values, including IDs
above the signed 64-bit limit. The reader checks the 64-bit range
and preserves decimal, octal and hexadecimal spellings. For example,
`(local high 0x992C8EAEA95811E5ULL)` declares an unsigned long long.
This suffix is native-only.

Use `0.5f` for a native float and `0.5` for a double. Decimal exponents
and uppercase `F` work too. The reader accepts `1f` and emits `1.0f`.
It preserves decimal digits and signed zero so the target compiler
rounds the literal directly. Use `(float expression)` for a conversion.

```clojure
#(include :<> "math.h")

(defn pitch-weight :- float [pitch :- float, pi :- float]
  (fminf 1 (/ (fabsf pitch) (* pi 0.5f))))
```

Declare library dependencies explicitly. CJC adds no standard headers.
Put `math.h` at file scope in the native module or its host.
Native `fminf`, `fabsf` and `atan2` are ordinary calls. The native compiler
checks the arguments and resolves overloads. Native `abs`, `sin`, `min` and
`max` also keep their names. In C, use `abs` for integers and `fabsf` for
floats. Use `(if (< size cap) size cap)` for a C integer minimum.
Shared C/GLSL code uses unsuffixed decimals
and shared operations such as `min` and `max`.

## Stateful camera helpers

Edit [endpoint.h.cjc](../../src/_common/endpoint.h.cjc) for endpoint transitions
and [zoom.h.cjc](../../src/_common/zoom.h.cjc) for magnification and zoom return.
[Billboard](../../src/_common/billboard.h.cjc) supplies sprite rotation.
[Guide](../../src/_common/guide.h.cjc) supplies the slider and fade.
[Visibility](../../src/_common/visibility.h.cjc) computes interval bounds
and subdivides screen regions to find visible faces.
[Stock fit](../../src/_common/stock_fit.h.cjc) computes edge bounds, performs
the FOV search and updates the lower blend.

A native header may contain only struct, enum or external declarations.
Use `(defstruct (typedef Point) [x :- float, y :- float])` for an anonymous
struct named by a typedef. For a tag, declare the struct before functions, for example
`(defstruct flex-range [lo :- double, hi :- double])`. A block-local
`(var r :- (struct flex-range))` needs its fields written before use.
`(static last :- (struct flex-stock-cache))` starts zeroed and persists
across calls within the translation unit. Both forms also accept arrays.
For a function-local scalar that persists, give `static` a literal value,
as in `(static progress 0f)` or `(static released :- double -1000.0)`.
Its value is mutable. Calls and other expressions cannot initialize it.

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
[renderer.m.cjc](../../src/witness/renderer.m.cjc) includes `cubemap.h`, which
includes the generated `capture.h`. Clang therefore reads the Metal messages
in [capture.h.cjc](../../src/witness/capture.h.cjc) as Objective-C.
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

The [shared window helper](../../src/_common/Hidden.h.cjc) uses the selector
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
`static` can call a function to initialize its value. Headers, declarations
and functions retain source order.

Use `objc/block` in translation units with native block support. See
[Manifold Garden's controls](../../src/manifold/Controls.h.cjc).

Use `(> Texture objc/strong *)` for a pointer to a strong object slot,
as in `Texture __strong *`. The object type inside the qualifier here
is an alias. Clang checks ownership and manages writes through the pointer.

Use `(objc/weak T)` for Objective-C weak storage under ARC. For example,
[Wine](../../src/_common/unreal/Wine.h.cjc) captures a weak layer in a timer
and reads it into a strong local for the duration of each tick.

For a borrowed reference that must retain its original ARC semantics,
`(objc/unsafe-unretained T)` emits `__unsafe_unretained`. It neither retains
the object nor clears itself when the owner releases it. Only use the
reference while an independent owner keeps the object alive.

For C11 or Objective-C, `(_Thread_local current :- int)` emits
`static _Thread_local int current;`. A header uses the spelling of
the translation units that include it. Mark the name `^:export` to give
one definition external linkage, as in `(_Thread_local ^:export slot :- int)`.

`(thread_local state :- PassState)` emits `static thread_local PassState state;`
in C++ or Objective-C++. Each thread gets its own instance. See
[ABZÛ](../../src/abzu/Flex.mm.cjc) for the difference between per-command
state and shared Metal resources.

Use `(objc/synchronized lock body ...)` for Objective-C's
`@synchronized (lock) { ... }`. The lock expression is evaluated once.
[ABZÛ](../../src/abzu/Water.h.cjc) uses the same map for synchronized
lookup, insertion and chapter transitions.

`(objc/autoreleasepool ...)` wraps statements in an Objective-C autorelease
pool. `(objc/bridge rows :- CFDataRef)` emits a non-transferring `__bridge`
cast. Keep the owning object alive while its borrowed pointer is in use.

Use `@"project"` for an NSString literal and `"project"` for a C string.
Neither spelling depends on the receiving method. Keep Objective-C messages
and literals out of headers shared with plain C or C++ callers.

Built-in types and aliases accept the same parameter constructors, as in
`[x :- int&, limit :- (const int), count :- (> Count const &)]`.
For C++ reference parameters and initialized `local` bindings, `state :- FRenderState&` emits
`FRenderState &state`. Use a dot to call methods on the reference.
For an indexable reference, `(get rows i)` emits `rows[i]`. A const
reference also protects the indexed elements against assignment.
`(var projection :- VSMatrix)` emits `VSMatrix projection;`
and leaves initialization to the native type.

In a native module compiled as C++ or Objective-C++, `(std/move flags)`
emits `std::move(flags)`. Only a function name can carry this qualifier.
Each part follows the usual hyphen-to-underscore rule. The host must
supply the declaration. Shared shader code rejects qualified calls.

Native calls accept printable ASCII strings plus escaped newlines, carriage
returns and tabs. For example, guide reads
`(local setting :- (> char const *) (getenv "FLEX_STOCK_FRAME"))`.

Use `bb tools/cjc/generate.clj` to refresh the headers. The camera
generator declares loop indices before the loop for OpenCE's GNU89 builds.
The original C functions in
[reference_endpoint.h](../checks/cjc/references/reference_endpoint.h) and [reference_zoom.h](../checks/cjc/references/reference_zoom.h)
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
#(include "counter_helpers.h")
(objc/implementation Counter
  (number :- int []
    (read-number self)))
```

`(declare prepare :- void [])` emits a static forward declaration.
Use `extern` for an external function. Headers may include generated
`.inc` fragments at file scope.

Put parameterless Clang attributes on the declaration name, for example
`(defn ^{:attributes [used noinline]} marker :- void [] (asm :volatile ""))`.
The same metadata works on typedefs, file storage and locals. Include
`:export true` in the map for external linkage in a header. Clang checks
the attributes. Basic `asm` joins literal instruction strings with newlines.
Only a `naked` adapter can end a non-void function with assembly supplying
its own return or jump.

## Native resolution module

Edit [resolution.h.cjc](../../src/_common/resolution.h.cjc) and run
`bb tools/cjc/generate.clj` from the repository root. Game builds include the
generated `_cjc/resolution.h`. The [original functions](../checks/cjc/references/reference_resolution.h)
are a test reference only.

The same generator updates `_cjc/bake_sample.h`
from [bake_sample.h.cjc](../../src/_common/bake_sample.h.cjc). This is
the offline sampler. The [baker](../../src/_common/bake_resolution.c.cjc)
generates `_cjc/bake_resolution.c` alongside it. Run the [baking instructions](../../src/_common/README.md)
to refresh the density table after changing the math. The CJC suite
compares the entire baker output with the checked-in table.

- Function parameters and `let` bindings are immutable. Use `(local step 1)`
  for an immutable binding in the current block. Declare a mutable
  local with `(var size 64)` and assign with `(set! size (* size 2))`.
  The last form returns the result.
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
  branch for an early exit. See the [zoom module](../../src/_common/zoom.h.cjc) for a bounded
  search using both forms. Its host supplies the struct definition.
  Use `(break)` and `(continue)` inside a `while`. Comparisons between native
  numeric types use C conversions. Use variables or literals for the
  first argument of scalar C `mix` and the argument of shared GLSL `sinh`. These expansions repeat the argument.
  Bind more complex expressions in a `let` first.
- A native function can end in a `loop` with one typed accumulator,
  as in `(loop [i 1] (if (< i n) (recur (* i 2)) i))`. A tail
  `recur` assigns a value of the same type and continues the C loop.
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
See [visibility](../../src/_common/visibility.h.cjc) for recursive subdivision
and mask updates, and [coverage](coverage.h.cjc) for shift examples.

### Native selectors

Prefer [direct member access](../../FORMATTING.md#cjc-member-access) for
field-only chains. For indexing or a computed receiver, use `get`,
`set!` or `call` for one selector. Use `get-in`, `set-in!` or `call-in` for a
nonempty vector of selectors. A leading dot selects a value field,
`->` selects a pointer field, and an expression supplies an index.

| CJC | C |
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

Member calls, `call` and `call-in` work in native-only modules as statements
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
#(when (or PORTAL WRAP) (set! view face))
#(if WRAP
  (SetRotation transform &initial 0)
  (SetRotation transform &q 0))
```

These emit `#if PORTAL || WRAP` and `#if WRAP` with an `#else` for the
second form. Undefined and zero-valued flags both select the false branch.
Combine flag names with `and`, `or` and `not`. Each branch has its own scope.
`#(when ...)` takes one or more statements. Give `#(if ...)` two statements and
use `do` to group several. See [the camera](../../src/manifold/Camera.h.cjc).

A single `#(if ...)` can also wrap the entire body after `ns`. Both sides
are complete native modules, each with its own declarations. Use
`(defined NAME)` for a presence test, which succeeds even for `NAME=0`.

```clojure
#(if (defined __EMSCRIPTEN__)
  (extern flex-game-frozen :- int [])
  (defn flex-game-frozen :- int [] 0))
```

[Freeze](../../src/_common/freeze.h.cjc) groups several definitions with
`do` and uses `(cast delta :- void)` to mark an unused parameter.

### C++ compile-time checks

Keep file-scope declarations in dependency order, as in
[VHOLUME](../../src/vholume/Flex.mm.cjc).

```clojure
#(include :<> "mutex")
(constexpr portName :- (> char const *) "VHF")
#(include "Options.h" :refer [Options])
(static_assert (= (sizeof Options) 48))
```

`constexpr` emits a private `static constexpr` definition with a required
initializer. Use an explicit type except for direct numeric and Boolean
literals. Clang checks whether the value is constant and evaluates
`static_assert` using the target's actual type layout. In C11 use
`(_Static_assert condition "diagnostic")`. For a file-local read-only scalar,
write `(static scale :- (const float) 1.25f)`.

### Native includes and imports

```clojure
#(include :<> "stddef.h")
#(include "projection.h" :refer [flex-hud-projection flex-projection-ray])
```

The first line emits `#include <stddef.h>`. Use `:<>` to skip local
and quote-only lookup. The second emits `#include "projection.h"` and
searches beside the including file first. Both can use `-I` directories.
Only quoted paths use the project's `:include-paths` rewrites.

At file scope, group adjacent includes and imports under one condition.
`#(when ...)` accepts one or more directives. Each branch of `#(if ...)`
takes one directive. Both allow nested conditions. In GLSL these can
also guard precision declarations and macro definitions.

```clojure
#(when (defined SHARE_PORTAL_VIEWS)
   #(include "portal_matrix.h")
   #(include "aperture.h"))
```

The Windows player uses
`(extern ^:dllimport CloseHandle :- int [file :- Object])` for a DLL
import and `L"flex.dat"` for a wide filename.

Before an include, `#(define GL_SILENCE_DEPRECATION)` emits a valueless
flag. Test presence with `(defined GL_SILENCE_DEPRECATION)`. For an object-like
macro, add a single integer, identifier or string. For example,
`#(define VIEW_BYTES 0xc8)` preserves the radix and
`#(define CLIENT_EFFECTS 0x16d45218u)` preserves the unsigned suffix.
Use `#(define WORLD_FN fn_168b1780)` to alias a native symbol.
Keep function-like macros and multi-token replacements in native code.

Use the optional `:refer` vector to show which names a module uses from a
project header. Write unqualified CJC symbols, including struct tags, functions
and tables. Usually leave standard library includes bare.

Use `#(import :<> "Metal/Metal.h")` for Objective-C’s
`#import <Metal/Metal.h>`. The preprocessor reads the header at most once
per translation unit. Quoted paths, `:<>` and `:refer` work the same way
for both directives. Header paths may have
subdirectories, as in `#(include "_cjc/projection.h" :refer [flex-latitude])`.
The host compiler searches its include paths. CJC checks the shape of the list
only. Listed names create no bindings, and unlisted names remain available.
The native compiler checks the declarations.

In a native `.in` template, `#include_cjc` marks where the generator inserts
compiled code. The template marker disappears before native compilation.

### Tables and fixed arrays

- `(> Gfx* [7])` stores seven pointers to native commands.
  Use `=` and `not=` to compare pointer addresses.

- Use `[char 4096]` for a log buffer. For an array of a native alias,
  `[GLboolean 4]` preserves the API’s element width.

- `#(include "resolution_table.h" :refer [flex-density])` documents the table.
  Write `(get-in flex-density [i j k group])` to read the table. The native
  compiler uses the header to check the access, including whether a write
  is legal. CJC checks known index types. It cannot check bounds or tell
  whether a partial access was intentional.
- `(enum FRONT SIDE BACK POLE)` emits consecutive constants starting at zero.
  Use `(enum [Slots 32] [TagWidth 137])` for explicit values. The native
  compiler evaluates constant expressions such as `(sizeof Request)`.
- For native C++ ranges, `(doseq [row :- (> Row const &), rows
  x :- int, (row.items)] (visit x))` nests two range-based loops. Each
  item needs a type. Use `continue` or `break` for the innermost loop.
- `(dotimes [group 4] ...)` introduces a scoped integer index. Use a positive
  literal or an immutable `int` name as the bound. For `unsigned` or `size_t` counts,
  match the index type, as in `(dotimes [i :- unsigned, n] ...)`. To evaluate a call once,
  bind it with `local` first. The loop compares against the name each time.
  `(dotimes [i 2 j 2 k 2] ...)` nests loops left to right.
  `break` and `continue` affect the innermost loop.
- A `:- void` function consists of statements. `sizes :- [int 4]`
  declares an output parameter `int sizes[4]`. Write an integer with
  `(set! sizes group value)`. The caller supplies storage. CJC does not add
  runtime bounds checks.
- Use `a :- [(const float) 3]` for a read-only input.
  `(get a i)` reads an element. Writable arrays can also be read and
  passed to read-only parameters. CJC checks element types and lengths
  between known functions. Native callers remain responsible for capacity.
- `(local stock :- [(const float) 4] [(- sx) sx (- sy) sy])` emits a
  local array with a C brace initializer. Supply one expression per element.
  Use `const` on the element to prevent writes.
- Use `(var x :- int)` then `(fill &x)` for a native output parameter.
  Pointers work too. Initialize each variable before reading it.
- `(var normal :- [float 3])` declares uninitialized local storage.
  Fill every element before reading it. CJC does no initialization analysis.
  Elements can be `int`, `unsigned`, `float`, `double` or a host record such as
  `[(struct flex-range) 3]`. Include its native definition first.
  See the [billboard comparison](../../src/_common/billboard.h.cjc) for a complete example.

In type position a vector contains an element type and one or more lengths.
Prefer `[float 4 2]` for `float name[4][2]`. Nesting a row type also works.
`[[float 2] 4]` means four rows of two floats. Each outer vector adds
dimensions **before** the inner dimensions. An initializer needs one vector
per row. In C++ type position `(array float 4)` names a template.

An uninitialized array may use a named bound, as in
`(static previous :- [int FLEX_DEBUG_SERIAL])` or
`(var path :- [char PATH_MAX])`. Use a compile-time constant for portable C++.
Parameter dimensions and initialized arrays still require numeric lengths.

Use a function-local `static` to keep a table between calls. The native
compiler checks the target's requirements for static initializers.

```clojure
(static square :- [(const float) 4 2]
  [[0f 0f] [1f 0f] [1f 1f] [0f 1f]])
(local corners :- (* [(const float) 2]) square)
```

This emits `static const float square[4][2]` and
`const float (*corners)[2] = square;`. The pointer advances one row at
a time. `(get-in corners [i 1])` reads the second coordinate. Choosing
between tables with different row counts preserves the row width.

## Diagnostics and freshness

Both `compile.clj` and `generate.clj` report located errors with the CJC
filename, line, column and a caret. This includes embedded modules and
the film shader. A missing or stale output still names the generated file.
For native debugging, pass `--debug` and compile the result with `-g`.
This adds `#line` directives for functions, declarations and statements.
Keep these builds local because they contain absolute paths. The debugger
uses C names and columns. GLSL output is unchanged.

```sh
bb tools/cjc/compile.clj --debug src/_common/resolution.h.cjc build/trial
bb tools/cjc/compile.clj --debug --check src/_common/resolution.h.cjc build/trial
```

`--check` exits unsuccessfully for missing or stale outputs without writing
files. Use the same debug setting as the build being checked.

## Shared projection

[The projection module](../../src/_common/projection_shared.cjc) uses the same
declaration. The [CPU vector helpers](../../src/_common/projection_math.h.cjc)
implement vector construction, interpolation, normalization and both
stereographic maps. GLSL retains its own rear-hemisphere handling.
Use `bb tools/cjc/generate.clj` to regenerate the
projection header and shader, plus the sphere function in the film vertex
shader. Shared `vec2` components use `plane.x` and `plane.y` in both
backends. The games read those generated files directly.

[projection.h.cjc](../../src/_common/projection.h.cjc) provides the public header.
It includes `projection_math.h` first, then `projection_shared.h`, and uses
the shared projection to find the screen coordinates of a direction.
Copy all three headers together when packaging a native build. The comparison
suite checks the viewport and extended search against the
[previous C implementation](../checks/cjc/references/reference_inverse.h).

## Choosing CJC

Prefer CJC for native code we own, including stateful engine integrations.
Quake's [presentation](../../src/q1/WinQuake/flex/present.h.cjc) keeps the
buffer swaps and palette timing in CJC and calls the browser through
[an Emscripten library](../../src/q1/WinQuake/flex/library.js).
Manifold Garden's [aim module](../../src/manifold/Aim.h.cjc) groups the
whole gravity turn with its foreign declarations and storage. It uses
the same typed field accessors as the player and renderer. Its build entry sets
`:inline? false` to keep plain `static` helpers in the standalone header.
Functions marked `^:export` have external linkage.

`bb tools/checks/cjc/manifold.clj` compares 19 optimized Win64 camera builds
with the [aim](../checks/cjc/references/manifold/reference.h), [face](../checks/cjc/references/manifold/reference_face.h), [channel](../checks/cjc/references/manifold/reference_channel.h),
[HUD](../checks/cjc/references/manifold/reference_hud.h), [camera](../checks/cjc/references/manifold/reference_camera.h) and
[player](../checks/cjc/references/manifold/reference_player.c)
references using the installed Clang.
It runs as part of the suite without launching the game. This is a strict
migration check. If the compiler changes register allocation or you change
the algorithm, inspect the assembly difference before updating the reference.
See the [gravity circuit](../../src/manifold/README.flexfov.md#gravity-circuit)
for the hidden game tests.

- `bb tools/cjc/generate.clj --check` checks freshness without writing.
- `bb tools/checks/cjc/check.clj` exercises all six outputs, checks unchanged
  rebuilds and compares projection results against the original implementations.
  See [editing projection math](../../src/_common/README.md#editing-projection-math).
