# Common forms

C and Swift share calls, member selection and operators. These examples use C.

## Table of Contents

- [Core vocabulary](#core-vocabulary)
- [Generic applications](#generic-applications)
- [Grouped names](#grouped-names)
- [Names and calls](#names-and-calls)
- [Conditions and operators](#conditions-and-operators)
- [Simple function bodies](#simple-function-bodies)
- [Assignments and loops](#assignments-and-loops)

## Core vocabulary

These unqualified names belong to Clothe in every language. Each language
chooses its own syntax and implementation. If a form is unavailable, report
an error instead of calling a host function with the same name.

Use the target language's local declarations. For languages where a
type introduces a variable without a keyword, use `var`. A declaration
uses the target's ordinary scope rules.

| Target | Individual bindings |
| --- | --- |
| C family and shaders | `const`, `var` |
| C# | `const` for typed constants, `var` for other locals |
| Java | `var` with an optional type and `:final` modifier |
| Swift | `let`, `var` |
| JavaScript | `const`, `let`, `var` |
| Lua | `local`, `local :const` |
| Python | `set!` |

The set reserves names only. A language can implement either, both or
neither of `yield` and `await`. Check support when the form is used.

## Generic applications

Languages opt into `<Name Arg ...>` for explicit generic arguments.
Keep the name against the opening bracket. A token starting with `<` and
a letter or underscore opens a generic. In `(< a b)`, the space keeps `<`
a comparison. Only the immediate level of a generic consumes `>` as a
closer, so `<Box (> float const *)>` can end with a type thread.
Member access still works in `(<p->make int> x)`.

The surrounding form determines whether this names a type or a callee.
The language checks the argument types and decides how to spell the name.

## Grouped names

In a typed list, `[x y: float, count: int]` gives each name its own
complete type. Languages choose where to accept groups. Write a separate
declaration for each initializer, argument label or per-name attribute.

## Names and calls

A dot selects a member. [Native C-family languages](c.md#variables-literals-and-calls)
also accept an arrow for pointer members. Other selectors index the previous value.

```clojure input expression
;; input expression
(get-in camera [.faces i .width])
```

```c output
// output
camera.faces[i].width
```

## Conditions and operators

In an expression, all three children of `if` must produce values. Nested branches follow the same rule. See [C statements](c.md#if-as-a-statement) for the other context.

```clojure input expression
;; input expression
(if visible 1 0)
```

```c output
// output
(visible ? 1 : 0)
```

---

```clojure input expression
;; input expression
(if ready (if wide 2 1) 0)
```

```c output
// output
(ready ? (wide ? 2 : 1) : 0)
```

---

```clojure input expression
;; input expression
(cond ready (-> x inc) :else 0)
```

```c output
// output
(ready ? inc(x) : 0)
```

## Simple function bodies

The [fragment helpers](_common.clj) let [Swift](swift.md) supply its own declarations and loop headers. C uses its own block and scope rules.

## Assignments and loops

The target and the assigned value are expressions. The enclosing dialect supplies its statement terminator.

```clojure input statement
;; input statement
(set-in! pixels [i .alpha] 1)
```

```c output
// output
pixels[i].alpha = 1;
```

Both `doseq` and `dotimes` process bindings from left to right. Each
binding starts a nested loop. Directives apply to everything that follows
them in the vector and to the body.

- `:when test` runs the remaining forms only if the test succeeds.
- `:while test` stops the innermost loop so far when the test fails.
