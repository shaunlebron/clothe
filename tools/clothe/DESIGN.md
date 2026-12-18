# Clothe with direct source generation

Clothe puts other languages in Clojure’s clothes.

Use `.clo` for Clothe source files and `.clj` for dialect definitions.

A dialect is one Clojure file. Each form is a function that takes source
forms and returns text. The parent decides how to print its children.
The host compiler resolves names, types, overloads and conversions.

Try the [C](c.clj) and [Swift](swift.clj) dialects from
the repository root.

```sh
bb tools/clothe/compile.clj tools/clothe/c.clj tools/clothe/example.clo
bb tools/clothe/compile.clj tools/clothe/swift.clj tools/clothe/example.clo
bb tools/clothe/check.clj
```

These commands print fragments for an enclosing host. A dialect file runs as
Babashka code, so use a trusted file. Clothe reads the source as data.
You can also select a C-family fragment by output name, such as
`bb tools/clothe/compile.clj c tools/clothe/example.clo`.

## Compile a module or project

Use [Clothe module syntax](README.md) in a `.clo` file.
The namespace chooses one or more of `:h`, `:c`, `:cpp`, `:m`, `:mm`,
`:glsl` and `:metal`. Reader conditionals select each output separately.
For example, save this module as `scale.clo`.

```clojure
(ns scale {:outputs [:h :glsl]})
(defn #?@(:h [:static :inline]) twice :- float [x :- float]
  (+ x x))
```

```sh
bb tools/clothe/compile.clj scale.clo build
bb tools/clothe/compile.clj --check scale.clo build
bb tools/clothe/generate.clj --check
```

The first command writes `build/scale.h` and `build/scale.glsl`. Use
`--debug` to include native source locations. The project command reads
`clothe.edn`, expands `#include_clothe` and checks files in `_clothe/`. It accepts
`--config` and target names. Omit `--check` to publish changes.

[syntax.clj](syntax.clj) handles the type grammar, declarations
and module layout. [c.clj](c.clj) prints expressions and function bodies
directly from source forms. It tracks names, loop scope and return types
as it visits a block. [output.clj](output.clj) handles diagnostics
and publishes files after all outputs pass validation.

## Follow one form

```clojure
(get-in camera [->faces i .width])
```

Open [common.clj](common.clj) and find `get-in` in `expressions`.

```clojure
'get-in (fn [x path]
          (require-form (and (vector? path) (seq path)) "Expected a nonempty path" path)
          (reduce selector (expr x) path))
```

The function receives `camera` and the actual path vector. It prints the
receiver once. The ordinary Clojure function `selector` appends one member
or index at a time.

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

In [example.clo](example.clo), the first `if` is a statement.
The last one supplies the result of the function.

```clojure
(defn choose :- int [x :- int]
  (var y :- int)
  (if (> x 0)
    (set! y (* x x))
    (set! y x))
  (if (< y 0) (- y) y))
```

Here is the C output. The [checks](check.clj) compare it with the source above.

```c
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
In [c.clj](c.clj), the first `if` needs a test and two blocks.
`condition` asks for an expression and supplies parentheses if needed.
Each block asks for statements.

```clojure
'if (fn [test yes no]
      (str "if " (condition test) " " (block [yes]) " else " (block [no])))
```

The final `if` supplies the return value. Its handler in
[common.clj](common.clj) asks for three expressions. If a branch
contains another `if`, that call to `expr` selects this same handler.

```clojure
'if (fn [test yes no]
      (str "(" (expr test) " ? " (expr yes) " : " (expr no) ")"))
```

Both return strings. The [compiler](compile.clj) needs no second
walk to turn expression or statement nodes into text.

## Add a dialect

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

The [checks](check.clj) compile and run C and Swift with Clang and
Swift. They test both uses of `if`, a computed index evaluated once,
loops, reader conditionals and the actual `flex-latitude` definition from
[projection_shared.clo](../../src/_common/projection_shared.clo).
The harness supplies `real`, `mix` and the math imports.

Run `bb tools/checks/clothe/check.clj` for a clean project rebuild,
native comparisons and headless shader tests.

Swift remains a fragment dialect with plain types. Swift uses immutable
`let` bindings and reads a `stride` bound once. C reads the loop bound on
each iteration. Use `var` for mutation and keep shared loop bounds stable.
