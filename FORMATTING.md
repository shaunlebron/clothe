# Formatting

## Clojure dialects

List one namespace per line in both `:require` clauses and standalone
`(require ...)` forms. This applies to all Clojure dialects in this repo,
including Babashka and ClojureScript via Squint.

```clojure
(ns clothe.generate
  (:require [babashka.fs :as fs]
            [clojure.string :as str]))

(require '[clothe.compile :as compile]
         '[clothe.compiler :as compiler])
```

## Clothe file headers

In a `#clothe` header, write `:langs`, `:subs`, `:globals`, then `:opts`. Omit
unused keys. Without substitutions, use ordinary map formatting.

```clojure
#clothe {:langs [:glsl :metal]}

#clothe
{:langs [:swift :java]
 :opts  {:swift {:auto-arg-labels? false}}}
```

With substitutions, put `#clothe` on its own line. Use `:langs` as the
table header. Align each language keyword with the first character of its
replacements. Start each replacement vector on the same line as its key
and align the opening brackets.

Use bare symbol keys for familiar notation such as `vec2` or `mix` when
every occurrence in the file should have the same meaning. Qualify a
symbol if it could collide with a local name or a native operation.
Always qualify keyword keys and the function name in a call pattern.

When using a namespace, repeat it on each key.
Each row then reads on its own, and searching for a qualified name finds
both its definition and its uses. LLMs make the repetition cheap to
maintain, so we favor readability over saving a few keystrokes.

```clojure
#clothe
{:langs [                :swift      :java]
 :subs  {sj/bool        [Bool        boolean]
         sj/defprotocol [defprotocol definterface]
         :sj/const      [nil         :final]
         :sj/var        [:var        nil]}
 :opts  {:swift {:auto-arg-labels? false}}}
```

Use the same alignment for call patterns.

```clojure
#clothe
{:langs [                   :swift                :java]
 :subs  {sj/bool           [Bool                  boolean]
         (sj/eq a b)       [(= a b)               (call a .equals b)]
         (sj/suffix? s x)  [(call s .hasSuffix x) (call s .endsWith x)]}}
```

## Generated code

Use two spaces per indentation level in every target language. The shared
`common/indent-unit` sets the indentation for generated blocks.

When sibling forms print on separate lines, preserve the exact number of
blank lines between them, including zero. This applies at the top level
and inside blocks, member lists and conditional directives. A single form
may expand to several lines. Leave blank lines free of indentation.

## Clothe section headers

Use section headers in long Clothe files to group related definitions.
Put a short sentence-case title on its own `;; ` line between two
80-character dividers. Each divider starts with `;;` followed immediately
by 78 em dashes. Leave a blank line above and below the three-line block.

```clojure
;;——————————————————————————————————————————————————————————————————————————————
;; Keyboard springs
;;——————————————————————————————————————————————————————————————————————————————
```

Maintain the sections as you edit. Add a heading when a new group emerges,
rename or split a section when its purpose changes, and merge or remove
sections that no longer help navigation. Keep explanatory `;;` comments
with the definitions they describe. Short, single-purpose files can go
without headings.

## Clothe conditionals

Use `if` for two alternatives. Prefer `cond` for a chain of alternatives
that would otherwise nest an `if` in the next else branch. Keep an inner
decision inside its branch when it depends on that branch's setup.
Follow Parinfer indentation. A test and its result are siblings. Put
short pairs on one line each. If a result starts on its own line, align
it with its test and separate pairs with blank lines. Finish a value
with `:else`.

```clojure
(cond
  (< x 0) -1
  (> x 0) 1
  :else 0)

(cond
  (visible? face)
  (draw-face face)

  :else
  (draw-background))
```

## Clothe native math

Put `##(include :<> "math.h")` at file scope in the native module or
its host. Spell native functions at the intended precision, as in `(fabsf pitch)`
and `(fminf a b)`. Use `min` and `max` in shared C/GLSL math or when
the native host provides those names.

## Clothe preprocessor directives

Preserve `#import` versus `#include` and the original header search order. Use `:<>` for angle
brackets and a bare string for quoted includes.

In a shader, use `##(_include "adapter.metal")` for project-expanded
source. Keep `##(include :<> "metal_stdlib")` for the native compiler.

Keep `##` against the opening parenthesis. Indent the body two spaces
from the opening `(`, including nested directives.

```clojure
##(import :<> "Metal/Metal.h")
##(include :<> "stddef.h")
##(include "camera.h" :refer [render])

##(when PLAY
    ##(when DEBUG (log-frame))
    (render camera))
```

## Clothe Objective-C messages

Keep `#[` together. For a selector, start with a keyword and use `_` for
each argument, as in `#[:count]` and `#[:setValue _ :forKey _]`.

For a send, put the receiver first, then a keyword for every method
component. A lone keyword after the receiver sends a zero-argument message. Keep each
label with its argument. For long messages, break after the receiver
and indent the labels two spaces from the opening `[` (three from `#`).
The labels start one column to the right of the receiver.

```clojure
#[enc :endEncoding]
#[enc :setFragmentTexture detail :atIndex 6]
#[compute
   :dispatchThreads (MTLSizeMake width height 1)
   :threadsPerThreadgroup (MTLSizeMake 16 16 1)]
```

## Clothe Objective-C classes

Use `objc/deftype` when the fields and methods can stay together. Split
the interface and implementation when an intervening declaration needs
the fields. Indent methods two spaces, leave a blank line between them,
and use symbols for definitions, as in `(count: NSUInteger [] ...)`.
Keep selector keywords for sends and selector literals.

## Clothe globals

In a `:globals` clause, start each defining filename on its own line.
For a file with both `:reads` and `:writes`, align the keys under the filename
when wrapping. See the [header example](DESIGN.md#embedding-functions-in-a-native-host).

## Attributes and modifiers

Place a native prefix attribute immediately before the complete form it
describes. Keep declaration modifiers inside. If the declaration has no
enclosing form, as with a field in a vector, prefix the field name and
its modifiers. Keep the native marker and capitalization.

In Swift, attach the colon to a parameterized modifier, as in
`:(private set) :var count: Int = 0`. Keep the argument inside the list.

```clojure
@MainActor
(defclass Canvas: NSView []
  @objc (:override draw [_ rect: NSRect] (super.draw rect)))

@(available iOS 17.0 *) @discardableResult
(defn ready: Bool [] true)
```

In native C-family declarations, put `@(__attribute__ used noinline)` or
`@(__declspec dllimport)` on its own line before the declaration.
Pass one literal string to `__asm__`. Preserve intentional indentation
inside multiline strings.

In Metal, place binding attributes after the complete parameter or field
type, as in `cube: <texturecube float> #[(texture 0)]`.

Write Swift tuple types as `(Int, String)`. Write a closure parameter as
`handler: @escaping @Sendable (fn: Void [Int])`. Leave argument labels
before the parameter name. Put a Swift default value after the type,
as in `failed: Bool = false`.

## Clothe syntax vectors

Use `def` at module scope and `var` for local storage. Fields and parameters
are implicit declarations in their vectors.

Attach the colon to the declared name and put a space before the type.
Adjacent fields, parameters and uninitialized variables can share a type.
In `[a b c: float, n: int]`, all three names before the first colon are
`float`. Keep a name with its own initializer,
argument label or attribute separate.

Put commas between complete declarations in a vector. Include the initializer
or default before the comma, as in `[n: Int = 1, ready: Bool = false]`.
Put the result type after the function name, as in `(defn square: Int [x: Int = 2] (* x x))`.
Swift closures and function types put the result on `fn`, as in `(fn: Bool [Int])`.
Separate a typed loop index from its bound with a comma. Standalone
declarations take the initializer directly after the type.

```clojure
(defn visit-all: void [values: [(const float) 3], count: int]
  (dotimes [i: int, count]
    (visit (get values i))))
```

Omit the comma before `]` in declaration lists. In a call, separate the
function name and first argument with whitespace only. Commas usually
count as whitespace. Use them deliberately in these contexts.

- Write Python subscripts as `#[:, (inc i)]` or `#[i,]`.
- Write Swift and Python tuples and Lua value lists as `(x, y)`.
  Use `(return x, y)` for an explicit Python or Lua return.
- Separate labels sharing a switch arm as in `(case n 1, 2 (run))`.
- Keep C# array rank commas together, as in `[float,,]`.
- Space JavaScript holes as in `[1, , 3]` and `[x, , z]`.

## Clothe type markers

Introduce the type DSL with `:`. Attach it to a name in declarations and
aliases. Keep it separate for casts, bridges and initializers, as in
`(cast x : float)` and `(init : Position x y z)`. Once inside a type,
write nested constructors and arguments without repeating the marker.
Keep the colon on `fn:` even inside a callback type, as in `(* (fn: int [float]))`.
Put a function’s return type immediately after its name, before any options
and the parameter vector. Anonymous blocks and lambdas put it after the form
name, as in `(fn: void [] ...)`. Keep `[]` for zero parameters.
In Objective-C++ and headers, use `(objc/block : void [] ...)` for a block
and `fn` for a C++ lambda.
Record exceptions and when to revisit them
in the [design notes](LANGUAGE.md#type-markers).

Prefer the structured type DSL when it already expresses a type clearly.
Use a quoted native spelling for target-specific qualifiers, as in
`(def uv: "in vec2")`. Keep dimensions in the array vector, as in
`(def colors: ["uniform vec4" 8])`.

Use `bool` directly for native Boolean values, including callback signatures
and pointers. Write `int` when the host requires an integer flag.

## Clothe expression threading

In a multiline `->` form, align each step with the first expression after
`->`. Keep nested arguments indented relative to their own step.

```clojure
(-> (field.getText)
    (call .toString)
    (call .trim))
```

## Clothe type threading

Prefer `>` whenever it reduces the nesting depth of a type. Read from the
base type outward. Put each constructor after the type it wraps. Combine
adjacent pointer layers in one step. A vector step supplies array dimensions.

| Prefer | Equivalent nested type |
| --- | --- |
| `(> float const *)` | `(* (const float))` |
| `(> View struct *)` | `(* (struct View))` |
| `(> Frame const &)` | `(& (const Frame))` |
| `(> char const ***)` | `(*** (const char))` |
| `(> char const * [7])` | `[(* (const char)) 7]` |
| `(> float const [2] *)` | `(* [(const float) 2])` |

Use `View*` for `View *` and `(> View struct *)` for `struct View *`.
Use `typedef` only when declaring an alias.

Use `<Name Arg ...>` for explicit generic arguments, including nested types
such as `<std::vector <Box int>>`.

When nesting depth is equal, use the shorter spelling. Attach pointer
and reference suffixes to the whole type or the base of a type thread,
as in `float*`, `char**`, `Frame&` and `(> float* const [2])`.
Keep nested constructors and later steps explicit, as in `[(* float) 2]`.
Apply the same rules to casts, callbacks and template arguments.
Keep the comma after the entire annotation, as in `[p: (> char const *), n: int]`.

## Clothe array types

Prefer one vector with dimensions in C order. Write `[float 4 2]` for
four rows of two floats. The nested spelling `[[float 2] 4]` is equivalent.
Keep initializers nested by row. Use `(* [float 2])` for a pointer to a
row and `[(* float) 2]` for a pair of pointers.

## Clothe pointer expressions

Prefer `*p` and `&value` for names and member paths, including `(set! *out value)`
and `&view->frame`. Write `**slot` for a second indirection.
Use `#*(lookup id)` or `#&(get rows i)` for a compound operand.

## Clothe member access

Prefer direct member access when the whole chain fits in one symbol.
Use `.` for a value and `->` for a pointer, including on assignment.

| Prefer | Avoid |
| --- | --- |
| `point.x` | `(get point .x)` |
| `cam->position.x` | `(get-in cam [->position .x])` |
| `a.b->c` | `(get-in a [.b ->c])` |
| `(set! a.b->c v)` | `(set-in! a [.b ->c] v)` |
| `(options.complete mask)` | `(call options .complete mask)` |
| `(cam->update dt)` | `(call cam ->update dt)` |

For a computed receiver, use `(call (fetch id) .complete mask)`. In a
`->` chain, use `call` to invoke a method and `get` to read a field.

| Clothe | Output |
| --- | --- |
| `(-> (source) (call .read) (call .take 2))` | `source().read().take(2)` |
| `(-> (source) (get .read) (call .take 2))` | `source().read.take(2)` |

In Swift and C#, prefer `obj?.foo` to `(get obj ?.foo)` and `(obj?.foo x)`
to `(call obj ?.foo x)`. For a computed receiver, use `(get (fetch) ?.foo)`
or `(call (fetch) ?.foo x)`. Use `get-in` and `call-in` when an index breaks
the chain. For example, `(call-in app.rows [i ?.cell.refresh] x)` emits
`app.rows[i]?.cell.refresh(x)`. Only the final selector is called.

In the C family, use selectors for indices and computed receivers. Keep
the direct prefix when possible, as in `(get cam->points i)` or
`(get-in cam->points [i .x])`. Use `(get (fetch state) ->progress)` to read
a field and `(call (fetch state) ->update dt)` to invoke a member.

For indexed callbacks in the C family, use `(call handlers i x)` for one index and
`(call-in handlers [i .update] dt)` for a path. Put the arguments after
the selector or path. These targets reject `((get handlers i) x)`.
