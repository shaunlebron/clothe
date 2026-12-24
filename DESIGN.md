# Clothe with direct source generation

Clothe puts other languages in Clojure’s clothes.

Use `.clo` for Clothe source files and `.md` for dialect definitions.

A dialect is one Markdown file. Each handler is a function that takes source
forms and returns text. The parent decides how to print its children.
The host compiler resolves names, types, overloads and conversions.

From the Clothe directory, save a fragment in `square.clo` and compile it
with [C](lang/c.md) and [Swift](lang/swift.md).

```sh
printf '%s\n' '(defn square: int [x: int] (* x x))' > square.clo
bb compile c square.clo
bb compile lang/swift.md square.clo
bb check
```

A language file runs as Babashka code, so use a trusted file. Clothe reads
the source as data.

## Reader forms

[The reader](src/clothe/reader.clj) handles tokens, source locations, ordinary collections
and conditional branches. It reads the namespace first to find the outputs.
While reading a body, each `#?` or `#?@` branch temporarily switches to the
language named by its key.

Outside strings, a semicolon starts a comment that runs to the end of the
line. The reader skips comments, so they never appear in generated code.

Each language can add entries to its `:readers` map. A handler receives the
language map, the token or collected value, and the source location.
It returns a form for the existing compiler. See [C directives](lang/c.md#reader-forms)
and [Objective-C messages](lang/objc.md#reader-forms). A new delimiter
also needs recognition in the shared scanner and delimiter table.

[HTML](lang/html.md#tag-shorthand) uses `:readers :tokens` to keep an
attached ID in `:div#main`. Its `:child-language` handler selects the CSS
or JavaScript reader for forms inside a style or script element.

The base reader recognizes ordinary integers, decimal fractions and
exponents. [C](lang/c.md#numeric-literals) registers `:number` for
suffixes and leading-dot decimals, and `:symbol` for [pointer shorthand](lang/c.md#pointer-shorthand).
Metal reuses the numeric handler. GLSL limits the suffixes it accepts.
Without a symbol handler, `*p` stays a
symbol and the language's identifier rules decide whether it is valid.

The active language validates `^` annotations with `:metadata`. Languages
reserve internal reader symbols and namespaces through `:reader-errors`
so source code cannot bypass the reader by spelling them directly.
Use `:reader-head-errors` to reject a form only in the current language
when its name is still a valid variable, as with `addr` in C.

## Compile a module or project

Use [Clothe module syntax](README.md) in a `.clo` file.
The namespace chooses one or more of `:h`, `:c`, `:cpp`, `:m`, `:mm`,
`:glsl` and `:metal`. Reader conditionals select each output separately.
For example, save this module as `scale.clo`.

```clojure
(ns scale {:outputs [:h :glsl]})
(defn #?@(:h [:static :inline]) twice: float [x: float]
  (+ x x))
```

```sh
bb compile scale.clo build
bb compile --check scale.clo build
bb generate --config /path/to/project/clothe.edn --check
```

The first command writes `build/scale.h` and `build/scale.glsl`. Use
`--debug` to include native source locations. The project command reads
`clothe.edn`, expands `#include_clothe` and checks files in `_clothe/`. It accepts
`--config` and target names. Omit `--check` to publish changes.

[syntax.clj](src/clothe/syntax.clj) tracks names and assembles modules.
[C-family types](lang/_c_types.md) interprets type expressions and
prints declarations. [c.md](lang/c.md) prints expressions and function bodies
directly from source forms. It tracks names, loop scope and return types
as it visits a block. [output.clj](src/clothe/output.clj) handles diagnostics
and publishes files after all outputs pass validation. A language can
wrap its output with `:standalone` and recognize older generated files
with `:previous-output?`. [GLSL](lang/glsl.md#shader-preamble) keeps
the version above the banner. [Headers](lang/header.md) choose a
guard or `#pragma once`. The generator uses the language's
`:previous-section` to recognize a retired template section.

## How a declaration is compiled

Start with a function that takes an array and an index.

```clojure input
;; input
(defn sample-at: float [values: [(const float) 3], i: int]
  (get values i))
```

```c output
// output
float sample_at(const float values[3], int i) {
  return values[i];
}
```

Follow the function from its name to the module that contains it.

1. **Names and types.** `identifier` turns `sample-at` into `sample_at`.
   In [C-family types](lang/_c_types.md), `expand-type` and `array-type` interpret the type vector. `signature`
   checks the parameters and attaches their types to their names.
2. **Declarations.** `prototype` prints the function signature. For the
   first parameter, `array-declaration` puts `const float` before the name
   and `[3]` after it. Pointers to arrays and function pointers have their
   own rules for where the name belongs.
3. **Module assembly.** `emit-forms` walks the top-level forms in order,
   tracks declared names, and calls the selected language's definition
   handler. Here [C](lang/c.md#functions-and-scope) asks for a return
   value and [the shared handler](lang/_common.md#conditions-and-operators)
   prints `(get values i)` as `values[i]`.

For a file with an `ns` declaration, start at `read-module`. It asks the
reader for the declared outputs and reads the body for each one.
`compile-module` names the files using the registered language IDs.
`emit-forms` walks each output in source order. The language's `:module`
map selects a handler for each top-level form. Most handlers return text.
Handlers that introduce names return `:code` with either `:globals` or
`:function` and `:arity`, so later forms can use those names.

Languages also decide which forms make a complete module. Metal permits
overloads with `:overloads?`. GLSL uses `:compact?` to group consecutive
preamble lines. The native compiler checks
whether the resulting C types and operations are compatible.

## Follow one form

```clojure
(get-in camera [->faces i .width])
```

Open [_common.md](lang/_common.md) and find `get-in` in `expressions`.

```clojure
'get-in (fn [x path]
          (require-form (and (vector? path) (seq path)) "Expected a nonempty path" path)
          (reduce selector (expr x) path))
```

The function receives `camera` and the actual path vector. It prints the
receiver once. The ordinary Clojure function `selector` appends one member
or index at a time. The [C dialect](lang/c.md#variables-literals-and-calls)
enables `:pointer-members?` so the first step can use an arrow.

| Step | Text so far |
|---|---|
| `(expr x)` | `camera` |
| `->faces` | `camera->faces` |
| `i` | `camera->faces[i]` |
| `.width` | `camera->faces[i].width` |

An index can be another expression. For example, `(next-index)` produces
`[next_index()]`. A `set-in!` statement reuses the same path translation
for its left side.

## Who asks for a statement?

In `choose`, the first `if` is a statement.
The last one supplies the result of the function.

```clojure input
;; input
(defn choose: int [x: int]
  (var y: int)
  (if (> x 0)
    (set! y (* x x))
    (set! y x))
  (if (< y 0) (- y) y))
```

Here is the C output. The [checks](src/clothe/check.clj) compare it with the source above.

```c output
// output
int choose(int x) {
  int y;
  if (x > 0) {
    y = (x * x);
  } else {
    y = x;
  }
  return ((y < 0) ? (-y) : y);
}
```

The parent chooses the handler by calling `statement` or `expr`.
In [c.md](lang/c.md), the first `if` needs a test and two blocks.
`condition` asks for an expression and supplies parentheses if needed.
Each block asks for statements.

```clojure
'if (fn [test yes no]
      (str "if " (condition test) " " (block [yes]) " else " (block [no])))
```

The final `if` supplies the return value. Its handler in
[_common.md](lang/_common.md) asks for three expressions. If a branch
contains another `if`, that call to `expr` selects this same handler.

```clojure
'if (fn [test yes no]
      (str "(" (expr test) " ? " (expr yes) " : " (expr no) ")"))
```

Both return strings. The [compiler](src/clothe/compile.clj) needs no second
walk to turn expression or statement nodes into text.

## Language boundaries

**Let the native language guide the syntax.** Start with a concrete native
example. Preserve the cues a programmer uses to recognize the construct,
even when another Clothe target spells it differently. Share a spelling
when the languages agree on its meaning.

Before adding a common form, check that every target already has the
construct. An equivalent sequence of statements only shows that Clothe
could emulate it. See [Philosophy](LANGUAGE.md#philosophy).

When a target uses the same spelling to take a value apart and put it
back together, use one emitter for both. For example, [JavaScript
patterns](lang/javascript.md#objects-and-destructuring) and literals
share one translation. Check binding restrictions separately. Clothe
omits destructuring defaults so every pattern can also construct a value.

Reader forms are local to a language. In Objective-C, `#[obj :draw]` is a
message. In [C#](lang/csharp.md), `#[Serializable]` attaches an attribute
to the following declaration. Both can use the same bracket reader because
the active language supplies the interpretation. Within a reader conditional,
use the language of that branch. A plain vector retains its usual meaning.

**Keep standalone operators unambiguous.** When a language already accepts
a prefix inside a symbol, use that shorthand whenever possible. Reserve
`#` dispatch for operands that cannot use the shorthand. Register the
dispatch prefix in the dialect’s `:prefixes` map. In C,
`*p` and `#*(lookup id)` dereference pointers. In Python, `*args` and
`#*(items)` unpack iterables. In both, `(*(f) x)` and `(* (f) x)` multiply.
Whitespace before a delimiter should never change the operator’s meaning.

Keep the compiler core limited to behavior shared by all languages. Before
putting a rule there, ask whether an unrelated target such as Python would
need the same rule. For example, tracking source locations belongs in the
reader. Interpreting `*p` as a pointer dereference belongs in [C](lang/c.md#pointer-shorthand).

Define each feature in the language Markdown file that owns it. When several
languages share a feature, let each opt in by importing a helper or composing
handler maps. Check inherited behavior too. A shared type parser should
accept C++ templates only for languages that select that syntax.

**Use special reader forms to group annotations with their target.**
Prefer a dedicated reader form that preserves the native marker, such
as Swift's `@objc` or C# `#[In]`. It consumes the annotation
and attaches it as metadata to the next target, producing one form.
When a prefix would be ambiguous, use one enclosing form for
the annotation and its target. Proximity or indentation alone is ambiguous.

Attach a declaration attribute to the whole declaration and a field or
parameter attribute to that individual binding. Stack annotations in source
order and reject dangling prefixes. In [Swift](lang/swift.md#fragment-emission),
`@objc (:override draw [_ rect: NSRect] ...)` keeps the attribute on the
method and the modifier inside it. A type attribute such as `@escaping`
belongs to the following function type.

Distinguish declaration modifiers, passing modes and attributes. In C#,
`:readonly` comes before a field name. Keep a parameter's passing mode
with its type, as in `frame: (ref-readonly Frame)`. Attributes such as
`#[Obsolete]` and `#[Out]` carry metadata. The latter describes marshaling
and does not turn the argument into an `out` parameter.

Add a symbol to the [core vocabulary](lang/_common.md#core-vocabulary)
only when every language should reserve it. A language can implement a
form without adding its name to that set. See [reserved forms and native
names](LANGUAGE.md#reserved-forms-and-native-names).

[Shader forms](lang/_shader.md) selects statements and declarations
for GLSL and Metal. Each language builds its own `:type-handlers` map from
[C-family type handlers](lang/_c_types.md#type-handlers). C combines
`value-types` and `pointer-types`. Both shaders select `value-types`.
The same parser checks the type in `(var p: int*)` and `(var p: int* q)`.
Only languages that include the pointer handler can compile either form.

Use input/output pairs only when they demonstrate code emitted by the
adjacent implementation. Explain reader transformations, vocabulary sets,
validation helpers and handler registries in prose. A file that only
combines existing handlers needs no example.

Keep rejection cases and checks across language boundaries in the
[compiler tests](src/clothe/check.clj). Test that another language rejects
the feature or preserves its own interpretation.

## Add a dialect

Review [Language boundaries](#language-boundaries) when choosing which handlers to reuse.

Start with a concrete example like [Metal aggregates](lang/metal.md#aggregates).
The first word on a fence selects syntax highlighting. The rest tells
[the loader](src/clothe/spec.clj) how to use it.

| Fence | Meaning |
| --- | --- |
| `clojure input` | Compile a complete fragment, including declarations. |
| `clojure input expression` | Print one form as a value. |
| `clojure input statement` | Print one form as a statement. |
| `cpp output` | Compare the preceding input with this text. Use the target language for highlighting. |
| `clojure implementation` | Run as Babashka code in document order. |

Repeat the role and context on the first line so they stay visible in rendered
Markdown. Use `;; input expression`, `;; input statement`, `;; input`,
`;; implementation` or `// output`. The fence controls loading. The tests
check that each comment matches its fence and omit it from the comparison.

Use matching backtick fences at the start of a line. Untagged examples
are ignored. The compiler loads only implementation blocks. The test suite
compares input and output pairs after loading the whole dialect, so examples
can precede the handlers they exercise. It ignores trailing newlines.

Copy a dialect file and pass the new path to the CLI. Choose an `:id`
for reader conditionals. The file returns a map with `:module`,
`:expressions` and `:statements` handlers. Reuse the common maps with
`assoc` or `merge`. For example, a dialect can add XOR with one entry.

```clojure
:expressions (assoc common/expressions 'xor (common/binary "^"))
```

Ordinary calls need no entry. The author chooses library names in source,
as in `(sqrt (#?(:c fmax :swift max) x 0.0))`. Keep imports, aliases and
helpers in the enclosing host. Write the type of a calculated local
explicitly. The shorthand `(var total 0)` gets its declaration type from
the literal token.

## Checks

The [checks](src/clothe/check.clj) compile and run C and Swift with Clang and
Swift. They test both uses of `if`, a computed index evaluated once,
loops, reader conditionals and a local `flex-latitude` example.
The harness supplies `real`, `mix` and the math imports.

From Flex FOV, run `bb tools/checks/clothe/check.clj` for a clean project rebuild,
native comparisons and headless shader tests.

The [Java checks](src/clothe/checks/java.clj) need `javac` and `java` on the
path. They compile and run [Meter](test/Meter.java.clo) and an anonymous
callback example with all compiler warnings enabled and treated as errors.

The [Swift checks](src/clothe/checks/swift.clj) also run Sqwift examples
for breathing curves, overloads, closures, optional bindings, enum patterns
and iteration. On macOS they run [Cross](test/prayer.swift.clo) headlessly and
type-check [the Hube touch bridge](test/touches.swift.clo) against SwiftUI.
Neither test needs a Sqwift checkout.

[Swift](lang/swift.md) remains a fragment target. Its own signature
vectors use Swift argument labels, and a bare binding defaults to `let`.
Use `var` for mutable Swift locals, `:var` for mutable fields, `(tuple ...)` for tuple types and
`@objc` or `@(name args...)` before an attributed declaration. Write the result type
after a named function or method. Each overload gets its own declaration.
Prefix a parameter with `_` for a positional argument. Anonymous closures
and function types put the result type on `fn`, as in `(fn: Bool [Int])`.
Swift reads a `stride` bound once. C reads the loop bound on each iteration.
Keep shared loop bounds stable.
