# Using and extending Clothe

Clothe reads `.clo` files as data and emits source for the selected language.
Run these examples from the Clothe directory with [Babashka](https://book.babashka.org/#installation).
A dialect file runs as Babashka code, so use a trusted file.

- [Compile a fragment](#compile-a-fragment) or [build a project](#compile-a-module-or-project).
- Read the [language rationale](LANGUAGE.md), [formatting conventions](FORMATTING.md)
  and [side-by-side comparisons](COMPARISONS.md).
- Set up [Vim highlighting or macOS Quick Look](plugins/README.md).

## Compile a fragment

Pass a dialect ID or a `.clj` path to print a translation to standard output.
Try the same function in C and Swift.

```sh
printf '%s\n' '(defn square: int [x: int] (* x x))' > square.clo
bb compile c square.clo
bb compile langs/swift.clj square.clo
```

Each dialect in [langs/](langs/) pairs a Babashka implementation with notes
and executable examples. For example, [swift.clj](langs/swift.clj) implements
the forms in [swift.md](langs/swift.md). Existing commands that pass a `.md`
path load the sibling `.clj` file.

| Family | Dialects and output IDs |
| --- | --- |
| Native | [C](langs/c.md) `:c`, [C++](langs/cpp.md) `:cpp`, [headers](langs/header.md) `:h` |
| Apple | [Objective-C](langs/objc.md) `:m`, [Objective-C++](langs/objcpp.md) `:mm`, [Swift](langs/swift.md) `:swift` |
| Shaders | [GLSL](langs/glsl.md) `:glsl`, [Metal](langs/metal.md) `:metal` |
| Managed | [Java](langs/java.md) `:java`, [C#](langs/csharp.md) `:cs` |
| Scripts | [JavaScript](langs/javascript.md) `:js`, [Lua](langs/lua.md) `:lua`, [Python](langs/python.md) `:py` |
| Web | [HTML](langs/html.md) `:html`, [CSS](langs/css.md) `:css` |
| Apple property lists | [XML property lists and profiles](langs/plist.md) `:plist`, `:mobileconfig` |

## Compile a module or project

A module starts with `ns` or a `#clothe` header. For one output, include
its extension in the filename and any namespace, as in `count.h.clo` and
`count.h`. For multiple outputs, omit the target extension from both. Each output reads the same
body. Use `#?` to select one form and `#?@` to splice a vector of forms.

An output can accept its own options under its output key. For example,
`(ns meter {:outputs [:swift :java] :swift {:auto-arg-labels? false}})` omits
implicit Swift argument labels. Only the Swift emitter sees this setting.
See [Swift signatures](langs/swift.md#function-signatures).

A `#clothe` header uses an EDN map. List the output IDs in `:langs`.
Each optional `:subs` entry maps a symbol, keyword or call pattern to a
vector with one replacement per language, in the same order. Put per-language
settings in `:opts`. See [header formatting](FORMATTING.md#clothe-file-headers).

```clojure
#clothe
{:langs [              :swift :java]
 :subs  {sj/bool      [Bool   boolean]
         :sj/mutable  [:var   nil]}
 :opts  {:swift {:auto-arg-labels? false}}}

(defclass Flag
  [:sj/mutable active: sj/bool = false]
  (setActive: void [value: sj/bool] (set! active value)))
```

A symbol maps to another symbol. A keyword maps to a keyword or to `nil`
to omit it. A call pattern binds distinct names and uses each argument
once in order. For example, `(sj/eq a b)` can map to
`[(= a b) (call a .equals b)]`. Keyword keys and call heads must be qualified.
Symbol keys may be bare or qualified. A bare symbol matches throughout
the module, including local declarations, regardless of lexical scope.
Replacements do not trigger further substitutions.

Save this as `scale.clo`. Only the header gets the two modifiers.

```clojure
(ns scale {:outputs [:h :glsl]})
(defn #?@(:h [:static :inline]) twice: float [x: float]
  (+ x x))
```

```sh
bb compile scale.clo build
bb compile --check scale.clo build
```

This writes `build/scale.h` and `build/scale.glsl`, then checks both files.
`--check` reports missing or stale files without writing. Clothe validates
all outputs before publishing, skips unchanged files and refuses to
replace handwritten files. Located errors include a filename and caret.

For native debugging, use `bb compile --debug scale.clo build` and compile
the generated code with `-g`. Use the same flags when checking freshness.
Keep debug output local because `#line` directives contain absolute paths.

### Project generation

Put this in `clothe.edn` beside a directory named `src` in your project.

```edn
{:app {:roots ["src"]
       :modules {"src/count.h.clo" {:guard "APP_COUNT_H"}}}}
```

Save this as `src/count.h.clo`.

```clojure
(ns count.h {:outputs [:h]})
(defn :static :inline count-items: int [] 3)
```

From the project directory, run the following commands with the path to
Clothe’s task file. The first generates `src/_clothe/count.h`.

```sh
bb --config /path/to/clothe/bb.edn generate app
bb --config /path/to/clothe/bb.edn generate --check app
```

From Clothe itself, use `bb generate --config /path/to/project/clothe.edn app`.
Omit target names to build all targets. Paths are relative to the project
configuration. Each target can declare `:depends` on other target keywords,
remap native includes with `:include-paths` and select functions by symbol
with a module option such as `:only #{count-items}`.

To embed a module in a C file, give it a `:c` output and put a line like
`#include_clothe "src/math.c.clo"` in `src/main.c.in`. The extension before
`.in` selects the output. The [generator](src/clothe/generate.clj) writes
`src/_clothe/main.c` and skips the standalone copy of the embedded output.
Include each source once per template. When retiring a template, a module’s
`:previous-section` can identify the old source path after that source is gone.

### Embedding functions in a native host

Document external storage by defining file in the optional `:globals` clause.

```clojure
#clothe
{:langs   [:h]
 :globals [["clock.c" :reads [elapsed]]
           ["meter.c" :reads [total] :writes [total]]]}

(defn :static :inline tick: void []
  (set! total (+ total elapsed)))
```

Use unqualified names. Count writes through fields, pointers and macros.
Clothe checks the clause’s shape. The host supplies the declarations and
storage. The clause emits no code and grants no access.

## Reader forms

[The reader](src/clothe/reader.clj) handles tokens, source locations, ordinary collections
and conditional branches. It reads the module header first to find the outputs.
While reading a body, each `#?` or `#?@` branch temporarily switches to the
language named by its key.

Outside strings, a semicolon starts a comment that runs to the end of the
line. The reader skips comments, so they never appear in generated code.

Each language can add entries to its `:readers` map. A handler receives the
language map, the token or collected value, and the source location.
It returns a form for the existing compiler. See [C directives](langs/c.md#reader-forms)
and [Objective-C messages](langs/objc.md#reader-forms). A new delimiter
also needs recognition in the shared scanner and delimiter table.

[HTML](langs/html.md#tag-shorthand) uses `:readers :tokens` to keep an
attached ID in `div#main`. Its `:child-language` handler selects the CSS
or JavaScript reader for forms inside a style or script element.

The base reader recognizes ordinary integers, decimal fractions and
exponents. [C](langs/c.md#numeric-literals) registers `:number` for
suffixes and leading-dot decimals, and `:symbol` for [pointer shorthand](langs/c.md#pointer-shorthand).
Metal reuses the numeric handler. GLSL limits the suffixes it accepts.
Without a symbol handler, `*p` stays a
symbol and the language's identifier rules decide whether it is valid.

The active language validates `^` annotations with `:metadata`. Languages
reserve internal reader symbols and namespaces through `:reader-errors`
so source code cannot bypass the reader by spelling them directly.
Use `:reader-head-errors` to reject a form only in the current language
when its name is still a valid variable, as with `addr` in C.

## Module assembly

[syntax.clj](src/clothe/syntax.clj) reads the body once per output.
`emit-forms` calls the dialect’s `:definition` handler in source order.
A handler can return text or a map with `:code` and the names it introduces
(`:globals` or `:function` with `:arity`). Later forms can use those names.
Metal allows overloads with `:overloads?`.

[output.clj](src/clothe/output.clj) handles diagnostics and publication.
A dialect can wrap output with `:standalone` and recognize earlier output
with `:previous-output?`. [GLSL](langs/glsl.md#shader-preamble) keeps its
version above the banner. [Headers](langs/header.md) choose a guard or
`#pragma once`.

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
   In [C-family types](langs/_c_types.md), `expand-type` and `array-type` interpret the type vector. `signature`
   checks the parameters and attaches their types to their names.
2. **Declarations.** `prototype` prints the function signature. For the
   first parameter, `array-declaration` puts `const float` before the name
   and `[3]` after it. Pointers to arrays and function pointers have their
   own rules for where the name belongs.
3. **Function body.** [C](langs/c.md#functions-and-scope) asks for a return
   value. The [shared handler](langs/_common.md) prints `(get values i)`
   as `values[i]`.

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

The parent chooses the handler. [C](langs/c.md) calls `statement` for
the first `if`. Its handler requests an expression for the condition
and statements for the two blocks. For the return value, C calls
`expr`. The [shared handler](langs/_common.md#conditions-and-operators)
requests three expressions and prints a ternary. Both handlers return
text directly to the [compiler](src/clothe/compile.clj).

## Language boundaries

**Let the native language guide the syntax.** Start with a concrete native
example. Preserve the cues a programmer uses to recognize the construct,
even when another Clothe target spells it differently. Share a spelling
when the languages agree on its meaning.

Keep the core limited to shared behavior. Emulating a feature everywhere
doesn't make it common. Each language opts in to helpers and handler
maps. Check inherited behavior before changing one. See the
[language rationale](LANGUAGE.md#philosophy).

When a target uses the same spelling to take a value apart and put it
back together, use one emitter for both. For example, [JavaScript
patterns](langs/javascript.md#objects-and-destructuring) and literals
share one translation. Check binding restrictions separately. Clothe
omits destructuring defaults so every pattern can also construct a value.

Reader forms are local to a language. In Objective-C, `#[obj :draw]` is a
message. In [C#](langs/csharp.md), `#[Serializable]` attaches an attribute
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

**Use special reader forms to group annotations with their target.**
Prefer a dedicated reader form that preserves the native marker, such
as Swift's `@objc` or C# `#[In]`. It consumes the annotation
and attaches it as metadata to the next target, producing one form.
When a prefix would be ambiguous, use one enclosing form for
the annotation and its target. Proximity or indentation alone is ambiguous.

Attach a declaration attribute to the whole declaration and a field or
parameter attribute to that individual binding. Stack annotations in source
order and reject dangling prefixes. In [Swift](langs/swift.md#fragment-emission),
`@objc (:override draw [_ rect: NSRect] ...)` keeps the attribute on the
method and the modifier inside it. A type attribute such as `@escaping`
belongs to the following function type.

Add a symbol to the [core vocabulary](langs/_common.md#core-vocabulary)
only when every language should reserve it. A language can implement a
form without adding its name to that set. See [reserved forms and native
names](LANGUAGE.md#reserved-forms-and-native-names).

[Shader forms](langs/_shader.md) select statements and declarations
for GLSL and Metal. Each language builds its own `:type-handlers` map from
[C-family type handlers](langs/_c_types.md#type-handlers). C combines
`value-types` and `pointer-types`. Both shaders select `value-types`.
The same parser checks the type in `(var p: int*)` and `(var p: int* q)`.
Only languages that include the pointer handler can compile either form.

Pair examples only for code emitted by the matching implementation.
Keep rejection cases and checks across dialects in the
[compiler tests](src/clothe/check.clj).

## Add a dialect

Review [Language boundaries](#language-boundaries) when choosing which handlers to reuse.

Start with a concrete example like [Metal aggregates](langs/metal.md#aggregates).
The first word on a fence selects syntax highlighting. The rest tells
[the example reader](src/clothe/spec.clj) how to use it.

| Fence | Meaning |
| --- | --- |
| `clojure input` | Compile a complete fragment, including declarations. |
| `clojure input expression` | Print one form as a value. |
| `clojure input statement` | Print one form as a statement. |
| `cpp output` | Compare the preceding input with this text. Use the target language for highlighting. |

Repeat the role and context on the first line so they stay visible in rendered
Markdown. Use `;; input`, `;; input expression` or `;; input statement`.
Mark output with the target’s comment syntax,
such as `// output` or `<!-- output -->`. The tests
check that each comment matches its fence and omit it from the comparison.

Use matching backtick fences at the start of a line. Untagged examples
are ignored. The tests compare each input’s translation with the paired
output, ignoring trailing newlines. When two pairs follow one another
without a heading or prose between them, separate them with `---` on
its own line with a blank line on each side.

Copy a dialect’s `.clj` and `.md` files. Give them the same base name and
pass the `.clj` path to the CLI. Choose an `:id` for reader conditionals.
For module output, register the base name in `language-names` in
[compile.clj](src/clothe/compile.clj) for module output. An `:aliases`
vector gives the same dialect additional output IDs. Prefix shared
helper filenames with `_` and load them before their users.

For a document dialect, see [HTML](langs/html.md) for `:fragment` and
module handlers. For a programming language, start with `:module`,
`:expressions` and `:statements`. Reuse the common maps with
`assoc` or `merge`. For example, a dialect can add XOR with one entry.

```clojure
:expressions (assoc common/expressions 'xor (common/binary "^"))
```

Ordinary calls need no entry. The author chooses library names in source,
as in `(sqrt (#?(:c fmax :swift max) x 0.0))`. The host supplies the imports.

## Checks

Run `bb toc` after editing dialect headings. Run `bb check` to compare
Markdown examples, test diagnostics and module generation, and compile
and execute representative programs. The full suite uses the macOS
toolchain, a JDK and the [script interpreters](src/clothe/checks/scripts.clj).
The [Swift tests](src/clothe/checks/swift.clj) exercise AppKit and SwiftUI.
Keep fixtures local so the checks run from a standalone checkout.
