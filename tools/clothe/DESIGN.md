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

The CLI prints a fragment for an enclosing host. A dialect file runs as
Babashka code, so use a trusted file. The source goes through the
[CJC reader](../cjc/reader.clj) as data. The reader is the only part of CJC
that Clothe loads.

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

The function body calls `statement` on intermediate forms and `expr` on
the final value. A `void` function uses statements throughout. A trailing
`let` or `do` passes the result requirement to its body.

The C statement handler requests a value for the test and a block for
each branch.

```clojure
'if (fn [test yes no]
      (str "if (" (expr test) ") " (block [yes]) " else " (block [no])))
```

The expression handler requests three values.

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

## Scope of the experiment

The [checks](check.clj) compile and run C and Swift with Clang and
Swift. They test both uses of `if`, a computed index evaluated once,
loops, reader conditionals and the actual `flex-latitude` definition from
[projection_shared.cjc](../../src/_common/projection_shared.cjc).
The harness supplies `real`, `mix` and the math imports.

Clothe accepts bare functions with plain types. It does not yet cover CJC
modules, native declarators, preprocessing, Objective-C messages or
shader interfaces. Swift uses immutable `let` bindings and reads a
`stride` bound once. C reads the loop bound on each iteration. Use
`var` for mutation and keep shared loop bounds stable.

CJC still builds the repository. Before replacing any production path,
compare its generated files byte for byte and test the actual callers.
