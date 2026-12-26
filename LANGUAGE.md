# Language design

Clothe gives several languages a familiar way to read source. Each
[dialect](langs/) shows the translation beside the code that implements it.
See [Using and extending Clothe](DESIGN.md) for the compiler and build
commands, and [Formatting](FORMATTING.md) for layout conventions.

## Philosophy

Start with a program you want to read. What should stand out on the page?
In a loop it might be the dimensions of the iteration. In a function
signature it might be a pointer to read-only storage. In a stylesheet
it might be the relationship between a selector and its nested rules.
The [side-by-side comparisons](COMPARISONS.md) show where the syntax
helps and where it can obscure a simple formula.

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

## Where the syntax comes from

Record the source of a new convention and the choice Clothe makes.
Put usage examples in the dialect that implements them.

### Names and control flow

Clojure supplies `ns`, `defn`, `if`, `when`, `set!` and the shape of calls.
These names describe operations the target already supports. Clothe ships
no runtime library. A call to `sqrt` still needs a definition or import
in the target environment.

- Fennel influenced `var` and the goal of readable generated source.
  Hy informed native loop control and evaluation order. Jank inspired
  source diagnostics. Jolt influenced how we thought about compiler passes.
- Clojure’s `cond` pairs tests with results. In a value position every
  path must supply a result, so Clothe requires a final `:else`.
  A statement can fall through.
- Clothe extends `dotimes` with the repeated bindings familiar from
  `doseq`. In `[i 3 j 4]`, the first index varies slowest. Each
  `:when` or `:while` belongs to the loop immediately before it.
- The target determines when a bound is evaluated. A Swift `stride`
  evaluates its bound once. A C loop can read it on each iteration.
  Bind a computed bound before a shared loop if it must run once.
- A comprehension produces a result. [Python](langs/python.md) chooses
  a collection or generator. [C#](langs/csharp.md) uses LINQ. This is
  why Clothe distinguishes `for` from a loop run for its effects.

**Open question.** Shaun found the comma in `[n: int, values]` awkward
and considered `[n: int :in values]` for `doseq` and comprehensions across
dialects. The compiler would accept either spelling, with the formatting
guide calling for `:in` only on typed bindings. Shaun is still weighing
the change. For now, keep the comma.

### Types and access

[Sqwift’s syntax vectors][sq-types] build on Schema’s `:-`. Shaun proposed
attaching `:` to the declared name and writing a function’s result beside
its name. This puts the return type in the same place as the type of a
variable. Swift uses `=` for a parameter default or field initializer.

The [Sqwift selectors][sq-paths] credit js-interop. Clothe extends this
pattern to paths like `(get-in camera [->faces i .width])`. Read the path
left to right. The generated access is `camera->faces[i].width`. A write
uses the same path, so a computed index occurs once on the left of an
assignment.

We borrowed jank’s rule that a type constructor wraps another type.
For example, jank’s `(:* (:* char))` becomes `(* (* char))` in Clothe.
Shaun suggested combining adjacent stars as in C. Clothe accepts `(** char)`
for the same type. We tried keyword constructors and preferred the lighter
symbol spelling in signatures with several nested types.
Clothe implements a subset of [jank’s DSL][jank-types]. For function pointers,
`(* (fn: int [int]))` follows jank’s pointer around a function type.

Shaun proposed threading types from the inside out, inspired by Clojure’s
`->`. In type position `(> float const *)` means `(* (const float))`.
Moving `const` after the star makes the pointer itself read-only.
A vector step wraps the previous type in an array. `(> float* [2])` is
an array of two pointers. `(> float [2] *)` points to an array of two floats.

[sq-types]: https://github.com/shaunlebron/sqwift/blob/19f7c9bbcc0023d54703c00da056f7e17e336e1b/syntax.md#declarations-and-type-annotations
[sq-paths]: https://github.com/shaunlebron/sqwift/blob/19f7c9bbcc0023d54703c00da056f7e17e336e1b/syntax.md#L1039-L1075
[jank-types]: https://book.jank-lang.org/cpp-interop/dsl.html

### Native cues

- C and C++ put a star after a type name in `p: float*` and before an
  expression in `*p`. A reference declaration `row: Row&` and the address
  expression `&row` follow the same distinction.
- The preprocessor prefix in `##(when FLAG ...)` marks a build decision.
  A bare flag tests its value. `(defined FLAG)` tests its presence.
- Shaun’s `#[receiver :draw]` spelling combines Objective-C brackets
  with Clojure reader dispatch. [ClojureC](https://github.com/schani/clojurec#objective-c-bridge)
  is a precedent for bare names and keyword labels. The `&` before
  trailing variadic arguments borrows Clojure’s rest marker.
- Java’s `new-proxy` draws on Clojure’s [proxy](https://clojure.github.io/clojure/clojure.core-api.html#clojure.core/proxy).
  A distinct head tells readers to expect an anonymous class body.
  The argument vector separates constructor arguments from its members.
- In Metal, the binding belongs to the parameter because two resources
  of the same type can occupy different slots. Preserve the native
  attribute marker and the order of stacked attributes.

### Documents and stylesheets

[HTML](langs/html.md) uses Hiccup vectors. Huff2 inspired its tag shorthand
and attribute handling. The surrounding tag gives a child its language.
For example, `[.note]` in HTML makes a div with a class. Inside `style`
it names a CSS rule. The reader must know the language before it encounters
a JavaScript array hole or an object with shorthand properties.

[CSS](langs/css.md) builds on Shaun’s Clojure `->css` gist. Spaces between
selector parts keep their CSS meaning. Separate declaration maps allow
repeated properties in source order while preserving the duplicate-key
check within each map.

[Property lists](langs/plist.md) keep the declaration and DOCTYPE visible.
Once inside the root, maps and vectors distinguish dictionaries from
arrays. Both `.plist` and `.mobileconfig` use this grammar. Applications
decide which keys have meaning.

## Type markers

Shaun’s rule is to show `:` when switching from ordinary Clothe to the type
DSL. Apply it to names, aliases, casts, bridges and initializers. In
`(init : (struct Range) lo hi)`, the marker introduces one type.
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

## Reserved forms and native names

The [core vocabulary](langs/_common.md#core-vocabulary) lists the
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

The compiler reads source as data. It checks the structure of forms,
tracks names where the dialect needs them and preserves source locations.
The host compiler resolves names in external headers, overloads, expression
types and conversions. Use the target’s parser or validator to check the
generated document when its contents have a separate schema.

Keep details that affect behavior visible in the source.

| Choice | Why it matters |
| --- | --- |
| `0.5f` or `0.5` | Changing precision can change an overload or a rounded result. |
| `(var distance: float (sqrtf squared))` | The native compiler knows the return type of a library call. Clothe can infer a C declaration from a direct literal. |
| `(1-t)*a + t*b` or `a + t*(b-a)` | Algebraically equivalent expressions can round differently. Keep the original operation order. |
| `:static`, `:inline`, `:extern` | A header may appear in several translation units. The author controls storage and linkage. |
| `:outputs` and `:globals` | One selects generated files. The other records which host files own external state. |

Use reader conditionals where the operations genuinely differ. A module
should produce the same translation for a given output whether that output
is requested alone or alongside others. See the [module example](DESIGN.md#compile-a-module-or-project).

## How a proposal becomes a decision

- Show a real source example, the proposed Clothe spelling and the desired
  native output. Include one case where the spelling could mislead.
- Check the smaller alternative first. A local declaration or native helper
  may solve the problem without a new language feature.
- Exercise the relevant targets and check a failure case. Match the original
  behavior on the important boundaries, including floating-point precision.
  Exact assembly comparisons are useful evidence for a migration when the
  toolchain permits them.
- Record the rationale here and the translation in the relevant dialect.
  Follow the [language boundaries](DESIGN.md#language-boundaries) when
  deciding which targets opt in. Keep cross-language and rejection tests
  in the compiler suite.
