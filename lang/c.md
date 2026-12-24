# C

C builds on [common forms](_common.md) and [C-family types](_c_types.md). Each block tracks its local names and indentation.

## Table of Contents

- [Reader forms](#reader-forms)
- [Pointer shorthand](#pointer-shorthand)
- [Numeric literals](#numeric-literals)
- [Variables, literals and calls](#variables-literals-and-calls)
- [Casts and aggregates](#casts-and-aggregates)
- [Callables and pointers](#callables-and-pointers)
- [Local storage](#local-storage)
- [Blocks and conditions](#blocks-and-conditions)
- [Iteration](#iteration)
- [Switches](#switches)
- [If as a statement](#if-as-a-statement)
- [Functions and scope](#functions-and-scope)
- [Includes and macros](#includes-and-macros)
- [Conditional compilation](#conditional-compilation)
- [Type aliases and prototypes](#type-aliases-and-prototypes)
- [Global variables](#global-variables)
- [Structures and enums](#structures-and-enums)
- [Module rules](#module-rules)
- [Dialect](#dialect)

## Reader forms

`##(...)` reads a preprocessor directive. The first symbol selects the
directive and the remaining forms supply its arguments. Shaders use the
same spelling with their own allowed declarations and directives.
See [Includes and macros](#includes-and-macros) for the emitted text.

Place `@(__attribute__ ...)` or `@(__declspec ...)` before a native
declaration. The prefix stays with the declaration when selecting functions
for output. The compiler preserves the order of stacked prefixes and leaves
the meaning of each attribute to the native compiler.

```clojure input
;; input
@(__attribute__ used noinline)
(defn :static marker: void []
  (__asm__ :volatile ""))
```

```c output
// output
__attribute__((used, noinline)) static void marker(void) {
  __asm__ volatile("");
}
```

## Pointer shorthand

Use `*p` and `&p` on names. For a compound operand, use `#*(lookup id)`
or `#&(get rows i)`. Repeat stars on a name for multiple dereferences,
as in `**slot`. The reader expands these spellings to the internal forms
`deref` and `addr`.
See [Callables and pointers](#callables-and-pointers) for the emitted expressions.
A star on its own remains an operator. A suffix like `int*` belongs to
the [type grammar](_c_types.md#type-expressions).

## Numeric literals

Keep the original spelling and normalize the suffix for type inference.
Read ordinary numbers first so the final `F` in `0xFF` remains a hex digit.
The shorthand `2f` needs a decimal point in the generated code.

## Variables, literals and calls

Native C-family languages opt into pointer members for direct paths and selectors.
The arrow in `->faces` selects a field. The separate `->` form threads an expression.

```clojure input expression
;; input expression
(camera.update dt)
```

```c output
// output
camera.update(dt)
```

## Casts and aggregates

A compound literal includes its type when used as a value.

```clojure input expression
;; input expression
(cast x : float)
```

```c output
// output
((float)x)
```

---

```clojure input expression
;; input expression
(init : Point x y)
```

```c output
// output
(Point){x, y}
```

## Callables and pointers

A closure starts a new return context. An indirect call selects the callee before printing the arguments.

```clojure input expression
;; input expression
*p
```

```c output
// output
(*p)
```

---

```clojure input expression
;; input expression
(call-in handlers [i .update] dt)
```

```c output
// output
handlers[i].update(dt)
```

---

```clojure input expression
;; input expression
#&(get rows i)
```

```c output
// output
(&rows[i])
```

## Local storage

Use `var` for mutable storage and `const` for a single initialized constant.
The outermost type of a constant receives
`const`, so a pointer stays fixed while its pointee keeps its declared type.

```clojure input
;; input
(defn square: int [x: int]
  (const y: int (* x x))
  y)
```

```c output
// output
int square(int x) {
  const int y = (x * x);
  return y;
}
```

## Blocks and conditions

A comparison already includes parentheses. A bare test needs a pair.

```clojure input statement
;; input statement
(when (< x limit) (draw x))
```

```c output
// output
if (x < limit) {
  draw(x);
}
```

## Iteration

Each counter belongs to the loop body. C++ also accepts a range binding.

```clojure input statement
;; input statement
(dotimes [i: int, 3] (draw i))
```

```c output
// output
for (int i = 0; i < 3; ++i) {
  draw(i);
}
```

## Switches

Each arm gets its own scope and a break. Separate labels that share a body with commas.

```clojure input statement
;; input statement
(case mode 1, 2 (draw))
```

```c output
// output
switch (mode) {
  case 1:
  case 2: {
    draw();
    break;
  }
}
```

## If as a statement

Print the test as an expression and each branch as a block of statements. Compare [a value-producing if](_common.md#conditions-and-operators).

```clojure input statement
;; input statement
(if visible (draw) (clear))
```

```c output
// output
if (visible) {
  draw();
} else {
  clear();
}
```

---

```clojure input statement
;; input statement
(while ready (step))
```

```c output
// output
while (ready) {
  step();
}
```

---

```clojure input statement
;; input statement
(do (step) :while ready)
```

```c output
// output
do {
  step();
} while (ready);
```

## Functions and scope

In a non-void function the final form supplies a value. Earlier forms are statements.

Basic assembly is always a statement. Supply one string, optionally preceded
by `:volatile`. Line breaks and indentation inside a multiline string are
part of the assembly text.

```clojure input statement
;; input statement
(__asm__ "nop
nop")
```

```c output
// output
__asm__("nop\nnop");
```

---

```clojure input
;; input
(defn choose: int [visible: int]
  (if visible (draw) (clear))
  (if visible 1 0))
```

```c output
// output
int choose(int visible) {
  if (visible) {
    draw();
  } else {
    clear();
  }
  return (visible ? 1 : 0);
}
```

## Includes and macros

Quoted paths can be remapped by the build. Angle brackets keep the host path. Each directive ends its own line.

```clojure input
;; input
##(include :<> "math.h")
##(define LIMIT 8)
##(undef LIMIT)
```

```c output
// output
#include <math.h>
#define LIMIT 8
#undef LIMIT
```

## Conditional compilation

A single `##(if ...)` can wrap a whole module. Compile its branches with separate sets of declarations. Inside a header, only permitted directives can be nested.

```clojure input
;; input
##(if FAST
    (declare draw-fast: void [])
    (declare draw: void []))
```

```c output
// output
#if FAST
void draw_fast(void);
#else
void draw(void);
#endif
```

## Type aliases and prototypes

A forward declaration can name a variable or a function. The parameter vector distinguishes them.

```clojure input
;; input
(typedef Count: unsigned)
@(__declspec dllimport)
(declare size: Count [])
```

```c output
// output
typedef unsigned Count;
__declspec(dllimport) Count size(void);
```

## Global variables

Global declarations return the names they introduce along with the generated text. The next form can use those names.

```clojure input
;; input
(def :static count: int 0)
(def mask 0xFFu)
(def scale 2f)
```

```c output
// output
static int count = 0;
unsigned mask = 0xFFu;
float scale = 2.0f;
```

## Structures and enums

Fields are local to their structure. Enum constants enter the surrounding scope.

```clojure input
;; input
(defstruct Point [x y: float])
(enum Left [Right 2])
```

```c output
// output
struct Point {
  float x;
  float y;
};
enum { Left, Right = 2 };
```

## Module rules

A native module may consist entirely of declarations. A constructor belongs on a source function with no parameters and a void result. A DLL import belongs on a function prototype.

## Dialect

Native dialects extend the C map. [Shader forms](_shader.md) reuse only
the shared module machinery and the handlers they select explicitly.
