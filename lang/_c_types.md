# C-family types

[C](c.md) and its derived languages use these functions to read type annotations and print declarations.
[C++](cpp.md#scoped-names-and-templates) adds scoped names, templates and references.
[Objective-C](objc.md#protocols-and-ownership) adds protocols and ownership qualifiers.

## Table of Contents

- [Type expressions](#type-expressions)
- [Pointers and storage](#pointers-and-storage)
- [Bindings and literal types](#bindings-and-literal-types)
- [Function signatures](#function-signatures)
- [Declarations](#declarations)
- [Type handlers](#type-handlers)

## Type expressions

A suffix applies to a name. A type thread applies each constructor in order.
For example, `(> Byte const *)` builds a pointer to a constant byte.

## Pointers and storage

A pointer to an array needs parentheses around the name. See [Declarations](#declarations).

## Bindings and literal types

An explicit type follows `:`. A literal can supply its own type, as in `(var width 16)`.

## Function signatures

Adjacent parameters can share a type, as in `[x y: float]`. A callback type puts its result after `fn:` and lists only types in the vector.

## Declarations

Place the name inside a function pointer and before any array dimensions.

```clojure input
;; input
(typedef Row: [float 4])
(declare row: (* [float 4]))
(declare visit: void [f: (* (fn: int [float]))])
```

```c output
// output
typedef float Row[4];

float (*row)[4];

void visit(int (*f)(float));
```

## Type handlers

Names and `const` use the shared grammar. Each language chooses its other
declarators. An array asks the active language to parse its element, so
nesting a pointer in an array cannot bypass that language's rules.
