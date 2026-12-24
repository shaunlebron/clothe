# Clothe design

Clothe is a small Clojure dialect for writing C-family code and shared shader
math. We want the expressions we write to read naturally to a Clojure
programmer and the result to look ordinary to someone debugging the game.

This is the running record of language decisions. Update it when a decision
changes. Keep syntax and commands in the [guide](README.md), experiments
and evidence in [goals](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/goals), and rendering behavior in the
[project design](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/DESIGN.md).

## Philosophy

A form belongs in Clothe’s common vocabulary only when every target
language already has the underlying construct. Being able to translate
an idiom everywhere is insufficient. Every target has a `while` loop.
Expressing Clojure’s `loop` and `recur` with assignments and jumps would
add a control flow model of our own. Keep features shared by a subset
of targets in the dialects that use them.

Beautiful Clojure source is a project goal. Prefer Clothe as a general-purpose
syntax layer for native code we own. This includes graphics API calls,
buffer management, callbacks and imperative engine integration. Keep a
whole operation readable in one place. A conversion can
earn its place through consistent vocabulary, clear data layout and readable
control flow even when it saves no lines and shares no math. Keep a direct
connection to native operations so a reader can predict the emitted code.
See the [adoption plan and progress table](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/goals/_done/broaden-cjc-adoption.md).

If a native operation has no clear spelling, prototype it in the native
language first. Check whether existing Clothe forms can express the working
example. Bring the smallest missing operation and a proposed translation
back for discussion before adding syntax. Use the prototype as a reference
when verifying the translation. Document the decision here and any deferred
migration in the [survey](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/goals/survey-clothe-native-coverage.md).

1. **Choose the form by what it does.** A loop that fills four output
   slots is `dotimes`. Calling it `for` would suggest a sequence of results.
   Use local declarations from the target language. In C, use `var`
   where the type itself would introduce a variable.
2. **Make departures from Clojure easy to see.** `(var size 64)` introduces
   mutable storage in Clothe. In Clojure, `var` refers to a Var. We accept
   that difference because the declaration and every subsequent `set!`
   are easy to spot in a loop.
3. **Extend a pattern before inventing another one.** Keywords are grammar.
   `x: float` reads the same in a parameter list and a binding.
   Write the result beside the function name, as in `(defn size: int [] ...)`.
   Repeating index and bound pairs in `[i 2 j 2 k 2]` visibly adds loops.
4. **Let native details stay visible where they matter.** The author chooses
   `point.x` or `state->progress`. A reader can see which access goes through
   a pointer. Similarly, `0.5f` says which precision the author intended.
   Hiding either choice would make native behavior harder to review.
5. **Keep the generated program unsurprising.** Preserve evaluation order,
   branch placement, storage lifetime and the number of times an expression
   runs. If a rewrite would repeat a call, bind its result once or reject the
   form. Inspect the generated source as part of reviewing the dialect.
6. **Design from actual use.** Start with a function we want to maintain.
   Try the spelling on the whole function, including the awkward lines.
   Consider what the next reader gains and what the compiler now has to
   know. Shorter code is one benefit. Consistency across a related group of
   functions matters too.

The first three principles come from the questions in
[Sqwift's philosophy](https://github.com/shaunlebron/sqwift/blob/19f7c9bbcc0023d54703c00da056f7e17e336e1b/README.md#philosophy).
The sibling dialects can answer them differently. Sqwift uses `^:var` in
a binding group. In [resolution](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/resolution.h.clo)
standalone `var` declarations make it clear that the two accumulators reset
once per face group and survive all eight samples.

## Where the syntax comes from

When adding or changing syntax, update this section in the same commit.
Name the source, show a Clothe example and say what changed here. If we
arrived at a choice locally, say so. A resemblance alone is weak evidence
of borrowing. Keep usage details in the [language guide](README.md) and
layout conventions in [Formatting](FORMATTING.md).

Metal uses its native stages and binding attributes. We chose
`^{:metal "texture(0)"} image: "texture2d<float>"` locally, following
Clothe's existing use of Clojure metadata for declaration attributes.
The type describes the resource. The name carries the binding because
another parameter of that type can occupy a different slot. Metal spells
it `texture2d<float> image [[texture(0)]]`. Use `:vertex`, `:fragment` or
`:kernel` before the function name. Metal's C++ syntax
motivated `(using-namespace metal)` and preserving `filter::linear`. A top-level `do` groups statements in an inline Metal
snippet, following Clojure's sequencing form. It emits no function wrapper.

Clojure’s `cond` gives each alternative a test and a result. Quake III and
Mario use it to pick a cube face. Clothe expands `(cond front a :else b)`
to `(if front a b)`. A value requires a final `:else` because Clothe has no
implicit nil result. A statement can fall through.

Take `(defn read-value: float [p: (> float const *)] *p)`. Sqwift supplies
the parameter syntax. Shaun proposed a shorter spelling, `>`, inspired by Clojure’s `->`,
to read jank-style type constructors from the inside out. In type
position, `(> float const *)` expands to `(* (const float))`.
Clothe adds a vector step to wrap an array, so `(> float const * [2])`
holds two pointers to read-only floats. Moving `const` after the star
makes the pointers themselves read-only. In expressions, `>` compares values
and `->` uses Clojure’s ordinary macro.

Shaun chose C and C++ declarator order for shorthand. In `p: float*`
the star follows the type name. In `*p` it precedes the expression.
Similarly, `row: Row&` declares a reference while `&row` takes an address.
Use a suffix on the entire type or on the base of a type thread. Keep
nested constructors explicit so the grouping remains visible. In aliases, Shaun’s `:` marks the start
of the type DSL even when the name denotes a type.

We borrowed jank’s rule that a type constructor wraps another type.
For example, jank’s `(:* (:* char))` becomes `(* (* char))` in Clothe.
Shaun suggested combining adjacent stars as in C. Clothe accepts `(** char)`
for the same type. We tried keyword constructors and preferred the lighter
symbol spelling in signatures with several nested types.
Clothe implements a subset of [jank’s DSL][jank-types]. For function pointers,
`(* (fn: int [int]))` follows jank’s pointer around a function type.
Unity’s [Metal interface](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/unity/metal/FlexNative.mm.clo) keeps
the slots in ABI order, including callbacks we never call. The return type
and unnamed parameter types describe each slot without a separate typedef.
Unity passes the Metal interface ID as two unsigned 64-bit words.
Clothe preserves C’s `ULL` suffix and original digits. Both halves exceed
the largest signed 64-bit integer the reader previously accepted.
The Unity patcher already embeds the shader. It now supplies the complete
`world.h` declaration so each plug-in uses an ordinary include. There is
no special syntax for a directive in the middle of an initializer.

Rvalue references and member pointers still need native declarations.
The Clothe emitter leaves name lookup and overload resolution to the host compiler.

| Clothe spelling | Where it came from | How we use it |
| --- | --- | --- |
| `ns`, `defn`, `if`, `when`, `set!` | Clojure | Keep familiar binding and control forms. A write updates native storage. |
| `(defn sample: float [x: float] ...)` | [Sqwift syntax vectors][sq-types]. Sqwift credits Schema for `:-`. | Clothe attaches `:` to the declared name. Shaun proposed moving the result beside the function name to match `var`. |
| `(defn square: Int [x: Int = 2] (* x x))` | Swift declarations and a local choice to use standalone markers | Use `=` for field initializers and parameter defaults where supported. Swift also uses `=` for enum raw values and puts closure and function type results on `fn`. In expression position, `=` compares values and `->` threads them. |
| `(cast table.contents : (> char const *))` | Shaun’s extension of Sqwift’s annotation order to Clothe casts | The marker tells readers when to switch from expressions to the type DSL. A leading `(* …)` could otherwise look like multiplication. |
| `(* T)`, `(const T)` | [jank’s native type DSL][jank-types] via the [language audit][audit] | Compose types as data. We tried list metadata, then moved the type after `:`. Clothe uses symbols for the constructors and distinguishes struct tags from typedef names explicitly. |
| `(new-proxy Foo [x] ...)` | Clojure’s [`proxy`](https://clojure.github.io/clojure/clojure.core-api.html#clojure.core/proxy) and Java’s [anonymous classes](languages/java.md#expressions-and-callbacks) | Shaun proposed a separate form so readers know from the start to expect a class body. Java takes one base type. The argument vector ends where the [fields and methods](src/clothe/checks/java.clj) begin, leaving ordinary `new` with a single calling convention. |
| `(var x 1)` | Fennel’s [var][native-trial] | A standalone C declaration lasts to the end of the block. |
| `##(when ...)`, `##(if ...)` | Clothe uses the C preprocessor’s `#` with Clojure’s branching forms | The prefix marks a build decision. A bare flag tests its value. `(defined FLAG)` tests presence, like C’s `defined` operator. |
| `while`, `break` | [Hy’s native loop control][native-trial] | Emit the host loop and exit directly. Preserve the number and order of condition evaluations. |
| `(case side LEFT (turn) (straight))` | Clojure’s label and branch pairs, C’s `switch` | Statement only. Each arm has a scope and an automatic break. With no default, unmatched values leave Mario’s front projection unchanged. |
| `(for [x xs :when test] result)` | [C# LINQ queries](languages/csharp.md#linq-queries) and [Python comprehensions](languages/python.md#sequences-and-comprehensions) | Python’s `:list`, `:set` and `:dict` select native comprehension syntax. C# query syntax ends in a projection or grouping. Keep collection conversions such as `ToArray` and `ToDictionary` explicit so the caller chooses when to enumerate the query and which overload to use. |
| `(dotimes [i n j m] ...)` | Clojure’s `dotimes` with the binding pattern of `doseq` and `for` | Clothe extends the counted loop to nested indices in binding order. |
| Post-test loops | Native loop syntax | C, C++, Objective-C, Objective-C++, shaders, C#, Java and JavaScript use `(do body... :while test)`. Swift uses `(repeat body... :while test)`. Lua uses `(repeat body... :until test)` and stops when the test succeeds. All run the body at least once. |
| `:when`, `:while` | Clojure iteration directives | Both `doseq` and `dotimes` support nested bindings. The directives filter the remaining body or stop the current loop. See [Assignments and loops](languages/_common.md#assignments-and-loops). |
| `(doseq [wall: HWWall*, walls] ...)` | Clojure’s `doseq`, Sqwift’s typed bindings and C++ range loops | Each pair emits one range loop. A reference binding preserves the object’s identity. |
| `get`, `set!`, `call` and their path forms | [Sqwift selectors][sq-paths], which credit js-interop | A literal path such as `[axis .lo]` interleaves indices and members. `call-in` invokes the final selection once. |
| `(get polygon i)` on `(> Polygon const &)` | Clothe’s existing indexed access and C++ references | Emit the same subscript as for a value. Keep the owner’s const restriction through the index. |
| `state: FRenderState&` | C++ references expressed in Clothe’s jank-inspired type grammar | Bind a parameter or local to existing storage. A capture batch must survive updates made by another worker. |
| `#[NSString :stringWithFormat @"%@" & value]` | Objective-C variadic messages and Clojure’s `&` rest marker | Keep the selector labels distinct from the trailing arguments. |
| `(objc/bridge value : Type)`, `(objc/autoreleasepool ...)` | Clang’s `__bridge` and Objective-C’s `@autoreleasepool`, qualified like `cpp/new` | The programmer chooses the ownership boundary. Clothe adds no memory manager. |
| `##(define FLAG)`, `##(define OFFSET 0x90u)` | C object-like macros | Preserve presence flags and single-token replacements, including unsigned hexadecimal constants. |
| `@"project"` | Objective-C NSString literals | Preserve the explicit prefix. Ordinary string literals still emit C strings. |
| `#[enc :setFragmentTexture t :atIndex i]` | Shaun’s bracket proposal combines Objective-C’s message syntax with Clothe reader dispatch. [ClojureC](https://github.com/schani/clojurec#objective-c-bridge) is a precedent for bare names and keyword labels. | Keep the selector in call order and emit each operand once. |
| `(std::clamp columns 2 64)` | C++ scope resolution | Emit `std::clamp(columns, 2, 64)`. The host resolves overloads. No namespace import is implied. |
| `*p`, `&view->eye` | C unary operators, expanded by the reader like Clojure’s `@p` for `deref` | Repeat stars for nested dereferences. Use `#*(lookup id)` and `#&(get xs i)` for compound operands so bare operators remain independent of whitespace. |
| `a.b->c`, `0.5f`, `static`, `extern` | C-family spelling and semantics | Make pointer access, float precision, storage duration and linkage visible in source. |
| `[float 4 2]`, `[[float 2] 4]` | Shaun’s vector syntax for Clothe | Prefer dimensions in C order. Nesting lets a row type compose like any other element type. Both spellings lower to the same array before type checks. |
| `(> Gfx* [7])` | Clothe composes array vectors and pointer forms using C declarator order | Mario stores seven command addresses in `Gfx *faces[7]`. Use `(* [float 4])` for the opposite nesting. |
| `[GLboolean 4]` | Clothe extends the existing type constructors to native API buffers | Use the exact element type from the C header so a write advances by the right number of bytes. |
| `(defstruct (typedef Request) [...])`, `(enum [Slots 32])` | Clothe applies the existing `typedef` constructor and name/value vectors to C declarations | Preserve anonymous struct aliases and numeric constants on both sides of a binary interface. |
| `##(_include "guide.glsl")` | Shaun’s convention for project build directives | Clothe emits `#_include`. The host expands it using explicitly supplied shader files. Native `#include` stays intact. |
| `##(include :<> "math.h" :refer [fabsf])` | C headers and Clojure’s `:refer` | The include emits a directive. The names document uses. |
| `(defn :static :inline f ...)` | Native declaration specifiers | Preserve order and keep linkage beside the definition. |
| `@(__attribute__ constructor) (defn f: void [] ...)` | Native `__attribute__((constructor))` extension | Run a parameterless `void` function when the library loads. Keep it out of headers so inclusion cannot register it twice. |
| `:globals`, `:reads`, `:writes`, `:outputs` | Clothe’s own integration conventions | Document who owns state separately from choosing generated files and native linkage. |

The [language audit][audit] also records compiler influences. Fennel
guided readable source emission, Hy informed evaluation order, and jank
inspired source diagnostics. We studied Jolt for organizing compiler
passes over data. We have no syntax attributed to Jolt so far.

[sq-types]: https://github.com/shaunlebron/sqwift/blob/19f7c9bbcc0023d54703c00da056f7e17e336e1b/syntax.md#declarations-and-type-annotations
[sq-paths]: https://github.com/shaunlebron/sqwift/blob/19f7c9bbcc0023d54703c00da056f7e17e336e1b/syntax.md#L1039-L1075
[jank-types]: https://book.jank-lang.org/cpp-interop/dsl.html
[audit]: https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/goals/_done/audit-cjc-language-design.md
[native-trial]: https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/goals/_done/explore-cjc-for-native-code.md#second-experiment
[sq-trial]: https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/goals/_done/simplify-cjc-with-sqwift.md#1-establish-native-syntax

## Type markers

Shaun’s rule is to show `:` when switching from ordinary Clothe to the type
DSL. Apply it to names, aliases, casts, bridges and initializers. In
`(init : (struct flex-range) lo hi)`, the marker introduces one type.
The remaining forms are expressions. Nested constructors and template arguments
are already inside the type DSL. Function types keep the colon on `fn:`
so the result annotation has the same spelling in a signature and an
implementation. For example, `(* (fn: int [float]))` emits `int (*)(float)`.

Track exceptions here and revisit them when the corresponding grammar
changes or a new use makes the boundary hard to see.

- `(defstruct (typedef Request) ...)` names an anonymous struct and
  declares its alias. It shares the spelling of a type constructor.
  Revisit when extending struct declarations.
- GNU label addresses use `&&label` in expressions. C++ rvalue references
  use `T&&` in types. Both are deferred until a native integration needs
  them. Jank represents the latter with `(:&& T)` in its type DSL.

## Target-specific type spellings

Shaun proposed `: "in vec3"` while considering GLSL interfaces. Storage,
precision, interpolation and layout describe separate properties. Nesting
them made the emitted order hard to predict. Preserve the native order in
one string. Array dimensions still wrap the type as in `["uniform vec4" 8]`.
The same escape hatch works for C-family declarations.

A string is an opaque declaration prefix. Clothe keeps the name and bounds
structural and leaves type compatibility and qualifier legality to the
target compiler. When a type spelling varies by target, select it
with a reader conditional.

## Which native spellings Clothe normalizes

| Native source | Clothe choice | What to review |
| --- | --- | --- |
| `#ifdef X` and `#if defined(X)` | `##(when (defined X) …)` emits the latter | A bare `X` tests its value, so a flag defined as zero behaves differently. |
| Include guard or `#pragma once` | Standalone headers default to `#pragma once` | Set `:guard` in `clothe.edn` to preserve a named guard. Keep deliberately repeatable includes in native code. |
| Initialized locals | Use `var` or `const` for a C block declaration. | Both accept the same leading specifiers. The target compiler checks assignments. |
| Floating types | Explicit types keep their spelling. The projection module defines `real` per target. | Check precision before migrating. |

Keep `#import` and `#include` distinct, along with angle and quoted
lookup. Check the original directives even when guards make the resulting
machine code identical.

## Target-specific lowering

Clothe wraps the syntax of the selected language. A shader targeting GLSL
alone uses GLSL call names, constructors and operators directly. Apply
the same principle to Metal. Do not infer another language's API from
a familiar function name. Preserve special translations only where the
source explicitly shares math or a documented existing rule requires it.

[Shared projection](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/projection_shared.clo) uses `#define` and
`#undef` around its formulas. The preprocessor resolves type names and
function names. A reader conditional selects `scale2` or `*` at the call
site because both shader languages support vector multiplication.

| Operation | C header | GLSL | Metal |
| --- | --- | --- | --- |
| `real` | `double` | `float` | `float` |
| Vector type | `flex_vec2`, `flex_vec3` | `vec2`, `vec3` | `float2`, `float3` |
| Construction | `flex_make2`, `flex_make3` | `vec2`, `vec3` | `float2`, `float3` |
| Scalar interpolation | `flex_mix` | `mix` | `mix` |
| Vector interpolation | `flex_mix2`, `flex_mix3` | `mix` | `mix` |
| Scale | `flex_scale2` | `*` | `*` |
| Normalize | `flex_normalize` | `normalize` | `normalize` |
| Two-argument arctangent | `atan2` | `atan` | `atan2` |

Keep long expressions out of reader conditionals. The C branch aliases `mix` to
`flex_mix`. This preserves the original rounding order while all three
targets use the same latitude formula. The [GLSL template](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/projection.glsl.in)
includes [`sinh`](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/sinh.glsl.clo) for WebGL 1 and desktop
GLSL before 1.30. Metal and newer GLSL use their built-in `sinh`.

Five Metal programs include the [adapter](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/adapter.metal.clo).
It supplies vector aliases and `radians`, then includes the
[Metal projection](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/projection.metal.in) and Metal guide.
The shader sources select `:constant` and vector comparisons with `all`
in their Metal branches. Hosts expand includes without rewriting shader code.

## Reserved forms and native names

The [core vocabulary](languages/_common.md#core-vocabulary) lists the
unqualified names reserved across languages. Languages supply their own
handlers. A language can omit any core form. Only using an unsupported
form is an error. For example, Swift supports `(await (load))` while
`(yield value)` is unavailable in its current grammar. C++20 coroutines
use both forms. Neither form requires a language prefix.

Prefer qualified names for language-specific extensions such as
`objc/bridge` and `cpp/namespace`. These names stay reserved when another
language is active. An unqualified handler is local to its language.
For example, `(discard)` emits `discard;` in GLSL and calls `discard()`
in C. The host compiler resolves ordinary calls.

Use the native spelling `__asm__` for basic assembly. The author supplies
one string with the exact instruction separators. Clothe emits a statement
even in return position. Other names such as `__builtin_sqrtf` remain ordinary
calls. Reserve `/` for Clothe extensions and use `::` for native C++ scopes.

## Where translation stops

| Question | Decision |
| --- | --- |
| What runs in a game? | The existing native code and shaders. Babashka reads and emits source at build time. Clothe adds no runtime, allocator or collection model. |
| What should Clothe know? | Lexical scope, source positions, declaration syntax and function arity. The target compilers resolve expression types. |
| Who understands a host header? | Its native compiler. Clothe accepts explicit selectors and ordinary external calls. It needs no header scan, record schema or registry entry per API. |
| Where do declaration types come from? | Only direct literals supply a type in `def`, `var` and `const`. A `dotimes` index takes the literal bound’s type or defaults to `int` for a named bound. An explicit type takes precedence. |
| What if the return type is unknown? | Pass the value on when possible. At a declaration, write `(var distance: float (sqrtf squared))`. A declaration and an explicit conversion such as `(float elapsed)` express different intentions. |
| What does a C `const` declaration qualify? | The outermost type. Use the type DSL to qualify the pointee. |
| Can every form target every language? | Each output uses its own dialect after reader conditionals are resolved. For example, a C branch may declare a pointer and a GLSL branch may declare a uniform in the same module. |
| How do we add syntax? | Start with a small compiler-owned expansion over data. Preserve scope and debug locations. Keep input separate from executable Babashka code. |

Preserve the original operation order where rounding matters. The
[CPU vector blend](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/projection_math.h.clo) uses
`(1-t)*a + t*b`. The latitude function writes `a + t*(b-a)` explicitly
in its C branch and calls `mix` in GLSL. The C branch reuses a local
latitude so it computes the expensive expression once.

Keep native data layouts beside their operations. The CPU vector helpers
use anonymous typedefs while the inverse mapping takes a pointer to a
tagged `struct flex_hud_projection`. The [public header](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/projection.h.clo)
includes `projection_math.h` before `projection_shared.h` so the C compiler
sees vector types and helpers before their uses. Templates consume one
output kind at a time. The same forms compile identically for a given output
whether the module lists that output alone or alongside others.

[Marathon’s sprite mesh](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/marathon/flex/mesh.h.clo) stores two
`std::vector<GLfloat>` fields using one `VertexData` alias. A free function
borrows the view and position and fills the caller’s `Arcboard`. The engine
keeps the vectors alive through the draw and glow passes. Leave the C++17
inline state in the namespace header so both translation units see the
same lens settings.

## What belongs in a module

Keep related behavior together. Try the whole native file first, including
its side effects. Keep resource acquisition, failure paths and cleanup in
execution order. If a native construct needs a handwritten boundary, name
the construct and keep the boundary small. [Marathon’s browser calls](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/marathon/flex/capture.h.clo)
use Emscripten’s existing `EM_ASM` and `EM_ASM_DOUBLE` macros with quoted
JavaScript. Each string calls a browser function or reads one property.
Keep the browser behavior in ClojureScript. The generated JavaScript and
Wasm matched the original build byte for byte.
Avoid a wrapper per API call. Revisit missing language features when they
would make a real file easier to maintain.
In [Manifold Garden](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/Aim.h.clo), keeping the quaternion
helpers, turn selection and landing spring together justified a migration
that a single dot product could not.

Keep graphics state changes in order. [Halo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/halo/port/linux/src/flexfov_gl.h.clo)
calls GL directly and restores the engine's vertex array before invalidating
its cache. A small helper groups the four repeated sampling parameters.
The generator maps local include names to paths in the engine overlay.
Keep shader text separate from native declarations. Halo’s fog snippet
expands inside a call, and its fragment initializer joins literal strings
around shared includes. Both need literal contents in place. When a build
owns a whole named shader, as in Mario, `embed-header` can provide its C
declaration. Keep `embed` for consumers that surround the literals with
their own declarations or calls.

Keep standard library includes explicit. A reusable native header can
include `math.h` directly. A host that embeds shared math supplies it
before the shared code, as [projection.h.clo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/projection.h.clo)
does for C. This also keeps system headers outside C++ namespaces.
Manifold Garden builds its [face rotations](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/Face.h.clo)
without a Windows SDK. Its freestanding host supplies the declarations
it needs, so the generator has no reason to test `__STDC_HOSTED__`.

Keep upstream edits in the host language in patch documents. A small hook
can include a generated header and call a function. A larger self-contained
addition can live under `src/<game>/`. Keep Clothe out of diff hunks and leave
installer and debugger directives to the patcher. This preserves the exact
edits reviewers see and keeps patch replay independent of the Clothe reader.

Use `foo.h.clo` and a namespace ending in `.h` for a single header output.
Use `foo.clo` for multiple outputs. Track Clothe inputs and handwritten
`.in` templates. Write generated headers and shaders into the ignored
`_clothe/` subdirectory of the module or template directory. Prefer one self-contained module. Use a template only when combining
handwritten code and generated functions. Each `#include_clothe "src/_common/projection_shared.clo"`
names a registered input from the repository root. Expand it once during generation.

## How a proposal becomes a decision

- Show a real source example, the proposed Clothe spelling and the desired
  native output. Include one case where the spelling could mislead.
- Check the smaller alternative first. A local declaration or native helper
  may solve the problem without a new language feature.
- Exercise the relevant targets and check a failure case. Match the original
  behavior on the important boundaries, including floating-point precision.
  Exact assembly comparisons are useful evidence for a migration when the
  toolchain permits them.
- Record the choice here, document supported syntax in the guide and link
  the experiment. Keep unimplemented proposals in the goal.

See the [native source survey](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/goals/survey-clothe-native-coverage.md)
for the file-by-file assessment and proposed experiments. The
[native trials](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/goals/_done/cjc-native-boundaries.md) illustrate the boundary.
Marathon's lens and mesh share a scale factor and can use the same
projection code as the shader. Quake II's particle loop reads best beside
its local tables. A host typedef can express a pointer to an array if a
future module needs one.

Mirror's Edge uses the same signed axis table to aim each capture and to
recover player rays in the [sun material](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/mirror/flex/views.h.clo).
Clothe accepted its nested initializer inside a function but rejected it at
file scope. Both scopes now use the same array shape checks and initializer
emitter for fixed native tables. See the [grid test](src/clothe/check.clj).

## Native selectors

Prefer [direct member access](FORMATTING.md#clothe-member-access) when
one symbol can express the whole chain. For indexing and computed receivers,
follow Sqwift's single-step and path forms. Use `get`, `set!` or `call` for one
index or field and `get-in`, `set-in!` or `call-in` for a literal path. For example,
`(get-in r [axis .lo])` emits `r[axis].lo`. The author writes `->points`
when the receiver is a pointer. The target compiler checks indexing,
argument conversions and assignments to elements. For a native table, include its header
once and use its name directly. Repeating a rank and an approximate element
type in Clothe let the two declarations drift. For example, the resolution
table stores `unsigned short` values and Clothe used to describe them as `int`.
See the [selector examples](README.md#native-selectors).

## Documenting native dependencies

Shaun suggested `:<>` for angle-bracket lookup, echoing Reagent's
fragment marker `[:<> ...]`. Here the keyword selects C's include search
order. Paths stay strings in both forms. The reader accepts the exact keyword
and keeps `<` and `>` as ordinary token characters. The compiler never guesses
the lookup rule from the filename.

Use [`:refer` on an include](README.md#native-includes) when it helps a reader
connect a name to its header. Prefer it for project headers. Familiar standard
library calls rarely need the extra explanation.

The spelling borrows Clojure's convention for listing names. In Clothe the list
is documentation only. It leaves name resolution and generated code unchanged.
Keep types and signatures in the header so there is only one declaration to
maintain. Clothe neither scans headers nor restricts calls to the listed names.
If stale lists become a problem, consider a separate lint for unused entries.

The optional [`:globals` clause](README.md#embedding-functions-in-a-native-host)
groups `:reads` and `:writes` by defining filename. Like `:refer`, it documents
dependencies without importing anything. The filename helps readers find
the storage even when a separate header declares it. For example, [Quake particles](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/q1/WinQuake/flex/particle.h.clo)
reads both WinQuake state and inputs defined in our [capture code](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/q1/WinQuake/flex/capture.h.clo).
[Manifold aim](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/Aim.h.clo) owns `flexActive` alongside
the turn and spring state. [Camera](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/Camera.h.clo)
documents its writes to that flag and to the channel and slot in Grade.
The Win64 assembly comparison caught a change in inlining when the
last template fragment became a standalone header. Use `(defn :static ...)`
for helpers in this camera and the GNU89 visibility header. Plain `defn`
leaves linkage to the host language.
When a template disappears, allow a standalone module to replace an
old generated section only if its banner names that exact source.

## Compiler audit

Use this test when reviewing a special case. Does it change emitted code,
protect a Clothe guarantee, or repeat something the host already checks?

- **Boolean ABI.** Native modules preserve `bool` in values, arrays, pointers
  and callbacks. Keep `true` and `false` in expressions too. Emitting `1`
  and `0` selects the integer overload of a C++ function. The native
  Boolean type matches Mario's `gfx_flex_capture_state` and removes
  the need for aliases in ABZÛ, Doom and The Witness. In C, `<stdbool.h>`
  supplies the spelling even in Clang's GNU89 and freestanding builds.
  Portal explicitly returns `int` to match Source's `rt_mouse_released`.
  Manifold's `keepAim` stays an `int` to retain the Win64 reference's
  four-byte storage and instructions. Both projection targets use `bool`
  for `warp`. The C entry header includes `<stdbool.h>` before the shared
  code, so the shared module needs no target conditional.
- **Native math calls.** Pass float functions and native `atan2` through
  together. The billboard nests `cosf` and `sinf` inside `atan2`. Checking just
  the outer call would require Clothe to know the signatures of the inner
  calls. Clang checks arity against `math.h`.
- **One syntax for each declaration.** Use `:` for result and parameter types,
  `[int n]` for typed arrays and `v.x` or `v.y` for vector components.
  The reader keeps source locations for diagnostics. Type annotations in
  metadata and the old selector calls are no longer part of the language.
- **Host types.** Native value declarations name the type directly. Write
  `View*` for `View *` and `(> camera struct *)` for `struct camera *`.
  A pointer adds a star to the type the author wrote. Only an explicit
  `struct` adds the tag keyword, just as for values and array elements.
  Generating either spelling requires no knowledge of host headers.
- **Const declarations.** Apply `const` to the selected type layer. A host
  alias and a built-in type use the same rule. Array qualifiers apply to
  the element. Keep pointer qualifiers after the corresponding star.
  The host checks initialization and writes.
- **References and const values.** C++ permits both `int &` and
  `Count &` for an alias of `int`. Keep the constructor on the declaration
  and emit reads directly. Emit assignments to
  parameters, members and indexed elements directly. The host compiler
  knows which targets are writable and which conversions apply.
- **Local storage.** A C output parameter can initialize an ordinary
  scalar, pointer or aggregate through its address. Only vectors in type
  position need array bounds checks. A pointer to const data is writable
  even though its pointee is read-only.
- **Native tests and masks.** Emit the same operator for a literal and
  a named mask. Only the host knows which aliases support bit operations
  and contextual conversion to Boolean. Preserve short-circuit evaluation
  and use the same truth rules in a ternary, statement or loop.
- **Host variables.** Resolve Clothe bindings first. In native outputs,
  pass remaining identifiers through for reads and writes just as we do
  for external calls. Quake can assign to `sprite-width` and Manifold to
  `wallTurn` without duplicating a list of globals in the generator.
  The host compiler checks scope and qualifiers. A local or parameter
  can shadow a host name, so choose distinct names when both are needed.
  The optional `:refer` list has no effect on resolution.

## Reading source

Like [Fennel](https://github.com/bakpakin/Fennel/blob/main/CONTRIBUTING.md)
and [Hy](https://hylang.org/hy/doc/v1.1.0/api#readers), Clothe owns the step
that turns source text into forms. The implementation is original Babashka.
It returns ordinary lists, vectors, maps and symbols, with a small record
for float tokens. This keeps signed zero and decimal precision intact
without rewriting source text before parsing. Source spans use one-based
rows and columns with an exclusive end.

In typed languages, the reader treats `name: Type` and `name : Type`
alike. In `a b c: Type` the type applies to all three names. Inside Python
`#[...]`, a colon separates slice bounds, including a full slice `#[:]`.
A colon attached to the start of a name marks a keyword. Internal colons stay in the symbol so
each target can interpret them. Lua reads `(camera:Apply pitch)` as a
method call with an implicit receiver. Java reads `this::accept` as a
method reference. C++ and Metal use `::` for scope resolution.

The reader selects `#?` and `#?@` branches per output before analysis.
Each output keyword pairs with one form. With `#?@`, that form must be
a vector whose elements splice into the surrounding sequence. For
example, `#?@(:h [:static :inline])` contributes two specifiers.
The host preprocessor still selects `##(if ...)` branches.

## Build targets

Keep output formats with the module and insertion points with the native
host. [clothe.edn](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/clothe.edn) describes source roots, dependencies and
exceptions imposed by consumers, such as GNU89, header paths and film’s
subset of the shared projection functions. A game name should never
change how the compiler interprets an expression.

Treat the tool directory as independently installable. The calling project
supplies the configuration path and owns the names of C vector types,
constructors, normalization, scaling and interpolation helpers. Clothe owns
the operations and emits GLSL built-ins directly. The adoption survey and
game comparisons belong with the [project checks](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/).

The generator discovers modules and templates together. It checks for
conflicting outputs before publishing and passes the same paths to the
patcher so existing checkouts can pick up new modules. The port still
owns native compilation, linking and launch. Keep those steps out of Clothe.

## Native build conditions

Keep presence tests composable. Use `(defined X)` and `(not (defined X))`
inside either conditional. The number of branches determines the outer form.

Use `##(when ...)` or `##(if ...)` when a statement depends on symbols that only exist
in particular builds. The [Manifold camera](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/Camera.h.clo)
can call `trackAim` only in the play and gravity builds. Clothe checks both
branches and emits scoped blocks. Clang evaluates the flags. Use ordinary
`when` and `if` for decisions made during play.

[Freeze](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/freeze.h.clo) needs either two browser
prototypes or two desktop definitions with the same names. A single
`##(if ...)` around the module body lets the compiler check each side
independently. Keep separate declarations and function signatures
inside each alternative. The native preprocessor still selects the
implementation, so one generated header serves both builds.

The [Clothe reader](src/clothe/reader.clj) uses `##(...)` for C-family, C# and Swift
directives. The first `#` selects a reader form and the second represents the
native directive. This leaves `#(...)` available for Swift shorthand closures.
Indent each body two spaces from the opening parenthesis.
Keep Objective-C’s `#import` distinct from `#include`. Even an unguarded
header is read once with `#import`. Search order is an independent choice. The template marker
`#include_clothe` belongs to the generator and disappears during assembly.

[Manifold Garden’s Win64 player](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/camera.c.clo) uses
file-scope `##(when …)` and `##(if …)` around header directives. Clang
selects the mode after the Unity declarations and before the render
callbacks. Header branches introduce no Clothe bindings. `@(__declspec dllimport)` before
an external function preserves the Windows `__declspec(dllimport)`
attribute. C’s `L"…"` prefix distinguishes wide strings from byte strings.
Keep the gameplay frame counter inside the branch that decides
when to advance it. The checks poll title and camera state in different
orders, and a common early return changed the optimized code.

## Native macros

Write a function-like C macro as a native call. The host preprocessor
expands it in the translation unit that includes the generated header.
[Quake particles](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/q1/WinQuake/flex/particle.h.clo) uses
`VectorSubtract` as a statement and `DotProduct` as an expression.
Neither requires a compiler entry. A macro can use an argument more than
once. Bind any side effect that should run once to a local first.

## Calling a selected function

Clothe dropped leading-dot calls because `(.foo x)` looked like Swift's
implicit member expression `.foo(x)` but emitted `x.foo()`. Removing the
shorthand also lets us see whether `call` and `call-in` work well for both
simple calls and paths that mix optional chaining with dynamic indices.
In Swift, `(call (fetch) .foo x)` emits `fetch().foo(x)`, and
`(call-in app [?.rows i ?.foo] x)` emits `app?.rows[i]?.foo(x)`.

In Swift and C#, prefer `obj?.foo` when the receiver fits in a symbol.
A computed receiver needs a selector. Since `?.foo` is one selector,
`get` and `call` accept it directly. For example, C# reads
`(get (as i.Operand MethodReference) ?.FullName)` as
`(i.Operand as MethodReference)?.FullName`. Keep a whole chain in one
path when it crosses an index so the native optional chain stays intact.

[Sqwift](https://github.com/shaunlebron/sqwift/blob/19f7c9bbcc0023d54703c00da056f7e17e336e1b/syntax.md)
uses `call` and `call-in` to invoke the last selection in a path. Clothe uses
the same distinction for native calls. Write `(p->update dt)` for
`p->update(dt)` and `(call handlers i x)` for
an indexed callback. A path vector in `(call-in handlers [i .update] dt)`
separates selectors from arguments. Each receiver, index and argument
appears once in the emitted call. Native evaluation order applies.

The [Doom sprite mesh](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/doom/flex/sprite_mesh.h.clo) uses
`(call-in buffer.first [index .Set] x y z u v)` to emit
`buffer.first[index].Set(x, y, z, u, v)`. The same binding holds the
allocation’s pointer and starting vertex index.

## C++ constants and layout checks

[VHOLUME](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/vholume/Flex.mm.clo) needs its port label before the
shared headers and checks the packet size immediately after including
Options.h. Keep the C++ spellings `constexpr` and `static_assert` and the
same declaration order. The former uses Clothe binding syntax with internal
linkage. The latter uses an ordinary expression. Clang evaluates both,
so Clothe needs no model of alignment or constant evaluation. Extensionless
headers such as `mutex` use the usual include form.

## C++ range loops

[Doom sprite masks](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/doom/flex/sprite_mask.h.clo) visit the
engine’s existing draw lists. Keep the element type explicit and use
`(> Row const &)` to borrow an element without copying it. The host
evaluates each range once on entry to its loop, including when an inner
range depends on an outer binding. Clothe adds no sequence abstraction.

## C++ references

Both Unreal plug-ins declare their own `Options` before including the
same generated [camera update](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/unreal/Prepare.h.clo).
One concrete type per translation unit makes a template unnecessary.
[ABZÛ](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/abzu/Options.h.clo) and [VHOLUME](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/vholume/Options.h.clo)
each define `calibrate` and `complete-view` as free functions taking an
explicit `Options&`. The native hosts assert the Metal packet sizes.
Preparation takes a pointer because it can replace the entire packet with
`(set! *options previous)`. A native alias preserves the ARC ownership
of the optional texture slot.

[Doom’s scene](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/doom/flex/scene.h.clo) passes `FRenderState &state`
through several methods. Write `state: FRenderState&` on the parameter
and call `(state.SetViewport ...)`. The standalone `&` is a C++ reference
constructor in the jank-inspired type grammar. An attached `&state` in
an expression takes an address. The name `addr` keeps this operation
distinct from a reference binding. Likewise `float*` declares a pointer,
`*p` dereferences one and `(* x y)` multiplies. None requires type inference.

[Manifold Garden](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/Composite.h.clo) uses
`(var batch: Captures& (get captures serial))`. A value copy would
lose writes and miss the updates made while the condition variable released
the lock. A reference keeps the same slot throughout the wait. The C++ spelling
`[=]` inspired `(fn: bool [] …)`. It copies the serial while
each invocation reads the shared capture array again. An Objective-C
block installs the hook once. Both forms reuse Clothe function signatures.
Emit headers and functions in source order so Unity sees `backendReady`
and the view map exists before `(def :static installed: bool (start))` runs.

## C++ qualified calls

The [Marathon capture loop](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/marathon/flex/passes.h.clo) uses
`(std::move saved-flags)` when restoring the player’s flags. An unqualified
`move` triggered Clang’s warning about C++ cast functions. Retain the
qualification at the call site. Keep each `::` in nested scopes such as
`std::chrono::milliseconds`. The same spelling works for values, calls and types
in C++, Objective-C++, headers and Metal.

## C++ template types

Follow [jank's C++ DSL][jank-types] for template application. The enclosing
form tells us when to read a type. Keep the Clothe constructors `*`, `&`,
`const`, `fn`, `struct` and `typedef` reserved there. A different list
head names a template, including unqualified names such as `TArray`.
Leave name lookup, specialization and overload resolution to the C++ compiler.

[Marathon](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/marathon/flex/passes.h.clo) owns seven framebuffers
with `[(std::unique_ptr FBO) 7]`. Borrow each slot by reference.
The engine's destructor releases the framebuffer and depth buffer only,
so delete the old GL texture explicitly before resetting the owner.
`(cpp/new FBO width height)` follows jank's allocation spelling and emits
ordinary C++ construction. Keep the transfer of ownership visible at
the call site.

Marathon names the render flag vector explicitly with
`(using Flags: (std::vector uint16))`. This matches the pinned engine’s
`RenderFlagList`. Check the element type when updating the pin.

The `using` form follows the C++ alias declaration. Use it when the same
type appears repeatedly or when an API type deserves a name. For example,
`(using SpriteFlats: (TArray (* HWFlat)))` gives the engine's
array a short name for both mutable and read-only references. Emit the
alias in place. The native compiler resolves its uses like any host type.
Names inside a C++ alias or template argument retain their C++ meaning,
including `bool`. A qualified name such as `OutlineMap::iterator` can refer
to a nested type.

## Forced includes

Source’s [Portal](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/portal/flex/portal1.h.clo),
[Half-Life 2](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/portal/flex/hl2.h.clo) and
[Portal 2](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/portal/flex/portal2.h.clo) builds select one header
with Clang’s `-include`. Keep the depot-specific constants together.
The reader preserves integer tokens in a define so a reviewer can compare
a hexadecimal offset directly with the engine layout. Do not convert the
numeric flag `1` into an empty macro. The former also works in `#if`.

## Browser callbacks

Doom’s [view](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/doom/flex/view.h.clo) uses typed functions and
`EM_ASM_INT`, `EM_ASM_DOUBLE` or `EM_ASM` according to the result.
The original `EM_JS` imports were local to their translation units.
Inline browser calls change the Wasm import mechanism, so check actual
callbacks as well as compilation. Preserve the conversion to float at
the C++ boundary when the browser returns a double.

The [sprite header](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/doom/flex/screen_sprite.h.clo) passes a
pointer to the browser. Convert byte offsets to float indices before
slicing the heap. Consume that view synchronously while the vector lives.

## C++ namespace and shared state

`cpp/namespace` follows the C++ namespace block, including its placement
relative to headers. Clothe’s `ns` controls output naming separately. Marathon
opens the same native namespace in two translation units. Its C++17
`inline` variables keep the renderer’s scale and endpoint visible to the
mesh in the other unit. The compiler test writes in one file and checks
the result in another. Header-local `static` storage would fail that test.

## C++ vector ownership

[Marathon’s mesh](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/marathon/flex/mesh.h.clo) calls
`(arc->points.push_back x)` directly. The generated [header](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/marathon/flex/arcboard.h.clo)
keeps both vectors alive through the draw. The vertex helper takes a pointer
to the surface parameters that the original lambda captured. No allocation
or copying of the vectors crosses that call.

Doom’s [wall splitter](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/doom/flex/wall_split.h.clo) passes the
wall geometry by const reference to the distance calculation. Four edge
labels select the two endpoint rays, floor and ceiling. The original
C++ lambdas needed the same geometry. The generated code swaps vectors
to retain the inside polygon and saves outside triangles only when a
caller needs them. The splitter selects the initializer-list overload with
`(init : (std::initializer_list FFlatVertex) a b c)`. An explicit template type
uses C++ list initialization in expression position.

The [Doom outline map](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/doom/flex/outline.h.clo) uses a scoped
C++ lock guard. Clothe names the template specializations with `using`. A local
constructs the guard in place under C++17 and releases it on every return,
including a duplicate actor. The render thread consumes the map after
the workers finish.

## Objective-C messages

In [Unity’s Metal draw](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/unity/metal/FlexNative.mm.clo),
`#[enc :endEncoding]` emits `[enc endEncoding]`. A message with
arguments alternates selector keywords and values. Preserve the spelling
of each keyword because it names part of a native method. The receiver can
itself be a call, such as `(metal->buffer)`, or a nested message.
Shaun chose keywords for every method component so a reader can always
spot the method after the receiver. A value after a keyword adds the colon
in Objective-C. A lone keyword sends a zero-argument message.
[Clozure Common Lisp](https://ccl.clozure.com/manual/chapter14.4.html)
alternates labels and values. Sqwift uses `:label value` for Swift argument labels. Clothe preserves
the first Objective-C selector component even with no arguments. It uses
`#[...]` to distinguish a send from a vector or a preprocessor directive. Clang checks the selector
and ARC ownership rules. The Unity texture helper uses `(objc/bridge (get view->textures index) : Texture)`
to borrow a Metal object from a plug-in slot without a transfer of ownership.

[VHOLUME](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/vholume/Render.h.clo) also sends class messages to build
texture descriptors and copies the stock view with a blit encoder. Its [shared Metal helper](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/unreal/Shader.h.clo)
asks a live queue for the command buffer class and saves the method before
the first draw. Both VHOLUME and ABZÛ pass the original selector to that
saved implementation. Sending the same message to the command buffer
would enter the capture callback again.

[ABZÛ](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/abzu/Capture.h.clo) uses a named `var` lock guard so
the C++ destructor releases the lock at block exit. Metal fences still
order the GPU work. To replace a texture, read the selected slot and write
back only on allocation. This keeps ARC ownership on the original slots
without adding a type form for references to strong Objective-C pointers.

[ABZÛ’s draw](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/abzu/Composite.h.clo) uses separate helpers for
each Metal pass. Pass the same Options packet by reference so `sizeof`
and `addr` describe the uniforms. Keep asynchronous readback in the host
where a completion block captures its own copy for the submitted frame.

[Source focus](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/portal/flex/focus.m.clo) keeps the weak window,
observer blocks and SDL transitions together. Four calls to one observer
helper list the notifications in registration order. This avoids creating
an Objective-C array solely to iterate over it.

## OpenGL buffers and strings

The [Portal still renderer](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/portal/flex/still.m.clo) calls
`fscanf`, allocates NSMutableData with a class message and passes its
bytes to OpenGL. Keep the owning object in scope through the upload.
Keep a fixed set of suffixes in a local array of NSString pointers.
`objc/bridge` borrows the bytes for Core Graphics while ARC owns the data.
The autorelease pool encloses the work of the command-line tool. Its
`argv: char**` argument uses two explicit pointer layers.

[Unreal shader setup](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/unreal/Shader.h.clo) uses NSString
literals directly for function names and log formats. In Objective-C++ the
same angle brackets used for C++ template types express protocol qualification.
`(id MTLLibrary)` emits `id<MTLLibrary>`. Clang interprets the type.
[ABZÛ water](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/abzu/Water.h.clo) uses the same grammar for
`NSMapTable<NSNumber *, Buffer>`. Objective-C's `@synchronized` maps
directly to `(objc/synchronized lock body ...)`. The native statement
evaluates the lock once and handles cleanup when the scope exits. Keep
the address conversion as an explicit NSNumber message. The map holds
weak values because the renderer reuses addresses across chapters.

In [Source](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/portal/flex/targets.h.clo), keep `GLint` for queried
bindings and `GLuint` for allocated object names. Cast the saved binding
when choosing between them. The color copy restores separate read and
draw targets. Pair each scalar uniform name directly with its value so
adding a uniform does not require editing parallel arrays.

The Source build passes `PORTAL_FLEX_PATH` to [live.m.clo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/portal/flex/live.m.clo).
The shader stays beside its source when `__FILE__` moves into `_clothe/`.
Clothe appends projection, guide and compositor in that order.
Pass UTF-8 to the linker so the aperture shader can use a plain C string.

[Portal clipping](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/portal/flex/portal_views.h.clo) uses an explicit
`V3` type supplied by Clang. Native operators retain vector arithmetic.
[Source camera axes](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/portal/flex/camera.h.clo) use `(- f)` to
reverse a named vector. As with binary arithmetic on host types, pass
unary minus through to the native compiler. Shared math keeps its own
operator checks. Preserve the yaw at a cubeface pole, while an aperture
uses its own heading. Both use the same roll calculation.

The [portal views header](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/portal/flex/portal_views.h.clo) keeps the
thread-local current view separate from the per-face matrix history.
Use C11’s `_Thread_local` spelling in C and Objective-C and C++’s
`thread_local` in C++ and Objective-C++. Header filenames cannot tell
the compiler which language includes them. Both forms have internal
linkage. Include the camera basis after defining the projection type.
Prepare the viewport in the world module after loading aperture state.
This order eliminates both forward declarations.

The [Source world draw](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/portal/flex/world.h.clo) keeps guest
addresses in `uint32_t` and uses `GPTR` at host access sites. Keep the
argument words beside each guest call. A named view stack carries the
Portal 2 material context through push and pop. The template-free
[host](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/portal/flex/live.m.clo) delegates the camera layout to
[layout.h.clo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/portal/flex/layout.h.clo). C11 `_Static_assert` and
`offsetof` let Clang check the guest offsets. The two Half-Life 2 words use
`(def :_Thread_local ...)` so other translation units can reach them. The overscan constants use C’s file-local `static const`. [Controls](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/portal/flex/controls.h.clo)
keeps the SDL window reference weak in function-local static storage.
A saved AppKit block reads that slot each time the monitor receives an event.

The [Unity OpenGL callback](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/unity/opengl/FlexNative.mm.clo)
passes a four-element color mask to `glGetBooleanv`. Keep the API's
`GLboolean` element type for the correct pointer signature and stride. Shader logs use `char` arrays and Clojure string
escapes for tabs and line endings. Emit those as C escapes so each call
still occupies one source line.

## Objective-C blocks

[Manifold Garden](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/Controls.h.clo) posts keys to its own
hidden window on the main thread. The camera channel dispatches requests
on a serial queue. Keep the lifetime and scheduling decisions visible at
the call site. Following Shaun’s Sqwift closure convention, a block is an
ordinary argument with its target's label, including `:handler` in an AppKit
message. In Objective-C, `fn` emits a block. In Objective-C++ and headers,
`fn` emits a C++ lambda and `objc/block` selects the block explicitly. The
function and block share parameter and result checks. A block starts a new
return and loop scope. Clang emits the native capture and ARC operations.

[Wine](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/unreal/Wine.h.clo) schedules a repeating timer.
A strong capture would keep a detached Metal layer alive. The spelling
`(objc/weak T)` follows Clothe's type constructors and maps directly to ARC's
`__weak` storage qualifier. ARC clears the reference on deallocation.
A strong local holds the layer only while the callback uses it.

## Per-thread encoder state

[ABZÛ](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/abzu/Flex.mm.clo) uses `(def :static :thread_local ...)`
for private C++ thread-local state. Each Wine worker can be partway through a
different command list. The ARC qualifiers follow Clang's native spelling
and the Clothe type constructors. `objc/weak` clears a deallocated command
buffer. `objc/unsafe-unretained` preserves a borrowed pipeline or encoder
identity while its native owner is responsible for the lifetime. A Metal
completion block holds resources needed after submission.

[Readback](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/abzu/Readback.h.clo) keeps unsigned loop indices for
image dimensions and uses `PATH_MAX` for uninitialized path storage.
Both follow native declarations. Clang resolves the named bound.

## Objective-C selectors

[Hidden.h.clo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/Hidden.h.clo) looks up a window method
before replacing it. Both spellings follow Objective-C's message order
and Clothe's convention of marking literal names. A leading keyword in
`#[…]` names a selector. A receiver expression starts a send. Replace each
labeled argument with `_` to preserve the colons in Objective-C's
`@selector`. This keeps `#[:count]` distinct from `#[:count _]` without
using a bare symbol for a literal method name. The placeholder has this
meaning only inside a standalone selector. Clang checks
the selector. A C++ `using` alias keeps the saved implementation and
the cast from `IMP` on the same function pointer type.

## Native input callbacks

[Walk](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/witness/walk.h.clo) retains a pointer to the game's
previous direction. In `(def :static last-direction: (> float const *))`,
`const` qualifies the floats. Rebinding the pointer is legal. Writing
through it is an error. Put the calling convention before the function with
`@(__attribute__ used noinline preserve_all)`.

The [gesture plane](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/witness/cursor.h.clo) stores three packed
floats per direction. Copy the field's size, 12 bytes, when loading
or storing a 16-byte SIMD vector. Check the struct layout with
`_Static_assert` beside the fields. Keep the register-preserving entry in the host.

[Witness capture](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/witness/capture.h.clo) copies four packed
quaternion components into SIMD locals for named component access. Keep
the original arithmetic order when taking the product. Use native
`bool` at the reflection callback boundary to match the engine.
The host extracts borrowed Metal objects. Clothe owns the textures and
shares one centered blit between color and compatible depth formats.

[Witness composition](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/witness/composite.h.clo) keeps the
strong slot type, shader loading and texture bindings together. The host
retains the calling convention of the sun callbacks. [Display](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/witness/display.h.clo) takes
the forwarding object explicitly so its first-draw scissor and restoration
are visible together. Class declarations and selector forwarding methods
belong in the Objective-C implementation file. The generated headers
inherit that file’s language mode.

[Bindings](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/witness/bindings.h.clo) names each callback signature
once and casts the opaque arguments where they enter the renderer.
[Upload](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/witness/upload.h.clo) reuses matching buffers under
`objc/synchronized`. The native completion block uses `objc_precise_lifetime`
to hold the replaced slot through the GPU read. [Water](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/witness/water.h.clo)
owns the ordered shader substitutions. The Witness build embeds the
[shore foam snippet](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/witness/shore-foam.metal.clo) as one line so
later Metal diagnostics keep their original line numbers. The runtime method replacement and
its retained-result declaration stay together in [material.h.clo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/witness/material.h.clo).

## Objective-C classes and native entry points

The method shape in [renderer.m.clo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/witness/renderer.m.clo)
borrows from Clojure's `deftype` and `reify`. A symbol introduces a method,
just as it introduces a function. Keywords identify selectors in sends.
Clothe takes the superclass and public fields directly from the Objective-C
interface. It keeps the implicit receiver and emits ordinary instance
methods. A single argument adds the selector colon. Defer multi-part
definitions until a native example needs them.

`objc/deftype` emits both halves together. Keep `objc/interface` and
`objc/implementation` separate when a helper needs the fields and the
methods need that helper. This preserves C declaration order. For a
static function called before its definition, write `(declare :static ...)`
with the same signature.

Clojure metadata carries Clang's parameterless attributes on names.
The attribute spellings and the optional `volatile` on basic assembly
come from native C. Assembly remains literal text in the architecture
adapter. Clothe supplies quoting and line breaks. Compare optimized assembly
for both translation units whenever changing this boundary.

## Asynchronous Metal readback

[Film capture](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/film/capture/capture.m.clo) records one drawable
or six cube slices. The native completion block holds the path and buffer
until the GPU finishes. Check command status, write the rows and publish
completion with an atomic increment. Keep the output count separate from
the frame counter.

Clothe follows C declarators for a file-level `(typedef Name: type)`. The name
occupies the same position as a variable in a declaration, including inside
a function pointer. Refer to an existing alias by name, including in
pointers and arrays. Reserve `typedef` for declarations. The film camera uses `bool*` at the player boundary
so each write touches only the active flag.

## Declaration-only headers

[Mario’s public interface](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/sm64/src/game/flexfov.h.clo) uses
`declare :extern` for both objects and functions. Preserve each engine typedef.
For example, `Vec4f*` points to the whole four-element array.
Replacing that with a pointer to one float would change indexing.

[Manifold Garden’s channel](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/Channel.h.clo) carries
plain C packets between Win64 and macOS. A named `defstruct` emits a
struct tag. Wrapping the name in `typedef` emits an anonymous struct with
that alias. Keep explicit enum values as expressions so `GradeOffset`
follows both packet sizes. Let the host check constant expressions.
Check sizes and field offsets against the independent protocol layout.

## Display-list addresses

[Mario input](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/sm64/src/game/controls.h.clo) reads a clock in
milliseconds. Keep the platform choice inside the function with `##(if ...)`
so native builds never parse the browser call. Put `:EMSCRIPTEN_KEEPALIVE`
before the name of each exported function. For the two FOV functions
compiled on both platforms, [platform.h.clo](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/sm64/src/game/platform.h.clo)
defines FLEX_WEB_EXPORT to expand to that attribute only on the web.
A single `##(if (defined TARGET_WEB) ... ...)` selects the branch even
when a macro has an empty replacement. Use typed fallback functions for
native calls. Keep GLSL in shader files and let the Makefile supply named
C strings to the generated host.

[Mario’s callbacks](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/sm64/src/game/display_list.h.clo) compare
command pointers by address. Keep the pointer to each reserved command
before advancing the display-list head, then pass that address to the
native macro. This retains the original increment order even if the macro
expands the argument more than once.

## Native storage

The [WebGL camera](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/webgl/camera.c.clo) owns the state
shared by its frame update and queries. Use file-level `static` in native
source modules so the state has one owner. Putting it in a header would
give each translation unit its own copy. Keep function-local state inside
its function, as with the independent frame visibility timer.

[Unity’s view map](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/unity/FlexNative.h.clo) uses
`(std::map int View)`. Insert a value-initialized `(View)` on open to zero
the timers and texture slots. Look up delayed render events with `find`
so they cannot recreate a closed view. Use `at` when the caller owns a
live view. `FlexOpen` installs one AppKit event monitor for the first view.
`FlexClose` removes it when the map becomes empty. The block returns the
original event unless the active player handles it. Clang manages its lifetime.

The [Metal cache](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/unity/metal/FlexNative.mm.clo)
uses the same template with a pixel format key and a protocol-qualified
value type named with `using` in Clothe. Cache a null pipeline on failure to avoid
compiling the same broken shader every frame.

Unity looks up five entry points by name. Write `(defn :extern "C" ...)`
to give them C linkage. The reader accepts a string among the keywords
before the function name. Private helpers and the view map stay in C++.

[Unreal](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/unreal/Camera.h.clo) uses the same type DSL for
Clang ARC qualifiers and pointer layers. In `(> Texture objc/strong *)`,
the slot owns a texture. Qualifying the slot matters because a store
must release the old object and retain its replacement.

The [desktop plan](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/desktop.h.clo) is a header shared by both
camera modules. Put the common six-face decision here. Unity chooses
the largest visible size for all faces. Unreal tags each visible size
with the face direction. Neither policy needs a flag in the shared code.

A native header can own private `static` state even when all its functions
are private. Each translation unit gets its own copy. The [AppKit controls](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/controls.h.clo)
use one copy per plug-in. Keep locks and event hookup in the host. Choose
`advance-unity` or `advance-unreal` explicitly when stock FOV changes.
Native flag typedefs can participate in bit operations. The host compiler
checks the underlying integer type. Native comparisons such as
`(>= serial 12)` preserve C’s usual conversions between an unsigned
frame number and an integer literal. Binary `+`, `-`, `*`, `quot` and `rem` with
an unsigned operand and another unsigned or int operand preserve the
unsigned result, including wraparound of a frame serial. Use an explicit cast when the
signedness of a variable matters.

File-level `def` defines storage independently of function linkage. A native
header with such a definition needs a single owning translation unit.
[Doom’s scene](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/doom/flex/scene.h.clo) keeps its helpers private,
while [sprite construction](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/doom/flex/sprite_mesh.h.clo) reads
the same view state through `extern`. Use `bool` on both sides of that declaration.
In [Quake II](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/q2/flex/software.h.clo),
`def` defines the basis that other renderer files read. File-level
`static` keeps menu state private. The upload buffer and capacity are
function-local statics. Preserve the cast to `size_t` before multiplication
so the width and height are multiplied at the native allocation width.

A function-local `static` scalar keeps its value across calls. The host
compiler checks whether the initializer is legal. This keeps timers such as
`(var :static released -1000.0)` beside the transition they track.

After `defn`, `def`, `var`, `const` and `declare`, take leading keywords and strings up
to the first symbol. Emit keywords without their colon and quote strings.
This covers storage, function specifiers, shader stages, language linkage
and host macros without a list of recognized identifiers.

Use `(defn :EMSCRIPTEN_KEEPALIVE ...)` on each WebGL camera function and
the two [capture diagnostics](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/capture_debug.h.clo)
that JavaScript calls. Use plain `(defn FlexParticle ...)` in the native
header included by one translation unit. Write `:static` explicitly for
private helpers and add `:inline` where needed.

Native functions and extern declarations use the same pointer constructors
for results as for parameters. For example, the [Manifold Garden HUD](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/Hud.h.clo)
uses `: (> char const *)` for a borrowed class name. Leave callback
typedefs in the host and call the typed bindings by name.

Keep texture creation, capture and release together. In Manifold Garden’s
[grading callbacks](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/Grade.h.clo), the lookup bytes survive
across frames in a function-local static array. The Unity texture that
receives them belongs to one frame and is destroyed after the final view.

Write the qualifier on the element, as in `[(const float) 3]`.
Passing a writable array to a reader preserves its storage and identity.
A parameter borrows storage. A local array reserves space for its block
without initializing it. Neither form allocates a collection or adds a
length argument. Keep the caller's and callee's declared lengths consistent.

Use the same array form for additional dimensions. A pointer to a row
wraps the row type in `(* ...)`. Quake II can choose between four and six
rows because each row has two floats. The caller keeps the count.
Use a name for a variable `dotimes` bound so the loop
test stays simple and cannot repeat a call expression.

Native recursion uses the declared function signature and the host call
stack. Shared shader code stays acyclic. Bit operations preserve the native
integer width. Keep signedness explicit at the source of a mask, especially
before a shift or complement. See the [visibility implementation](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/visibility.h.clo).

For a native operation with partial results, document which outputs the
caller consumes. [Doom's sprite span](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/doom/flex/sprite_edge.h.clo)
returns success only when the foot position and head height are available.
The caller never needs a reconstructed head X coordinate. Keep the search
and recovery together so a caller only has to test success once.

## Decision history

| Decision | Evidence |
| --- | --- |
| Keep the inverse search in a native module alongside the shared forward map | [HUD projection](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/projection.h.clo) and [forward projection](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/projection_shared.clo) |
| Keep the static cache in a small wrapper and pass it explicitly to the update function | [Stock fit](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/stock_fit.h.clo) |
| Use explicit struct tags in native initializers and arrays | [Sampler](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/bake_sample.h.clo) and [visibility](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/visibility.h.clo) |
| Extend arrays to read-only inputs and local scratch space | [Billboard](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/billboard.h.clo) and [resolution sampler](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/bake_sample.h.clo) |
| Build in Babashka and share only the portable core | [Projection experiments](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/goals/_done/replace-c-with-lightweight-clojure.md) |
| Support explicit mutation and ordinary native control flow | [Resolution adoption](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/goals/_done/adopt-cjc-resolution.md) |
| Prefer signature vectors, explicit selectors and a small analyzer over Clang introspection | [Language audit](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/goals/_done/audit-cjc-language-design.md) and [Sqwift follow-up](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/goals/_done/simplify-cjc-with-sqwift.md) |
| Accept float literals and native function calls, preserve host-owned structs | [Endpoint and zoom](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/goals/_done/adopt-cjc-camera-state.md) |
| Evaluate a whole native responsibility before deciding on isolated helpers | [Manifold Garden](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/goals/_done/explore-cjc-manifold-aim.md) |
