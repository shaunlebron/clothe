# C++

Start with [C](c.md) and extend its handler maps.

## Table of Contents

- [Namespaces](#namespaces)
- [Scoped names and templates](#scoped-names-and-templates)
- [References](#references)
- [Type aliases](#type-aliases)
- [Coroutines](#coroutines)
- [Allocation, lambdas and ranges](#allocation-lambdas-and-ranges)

## Namespaces

Compile the enclosed declarations in the current module settings.

```clojure input
;; input
(cpp/namespace parts ##(include "mesh.h"))
```

```cpp output
// output
namespace parts {
#include "mesh.h"
}
```

## Scoped names and templates

Use `<Name Arg ...>` for a type, a constructor or a function with explicit
template arguments. The earlier list spelling still works in type positions.
Keep `::` between native scope names, as in `std::chrono::milliseconds`.
Template arguments can be types or integer literals.
Reserve `id` and the `objc` namespace for Objective-C forms so that a missing ownership qualifier cannot silently become a template.

```clojure input
;; input
(using Rows: <std::array <Box int> 2>)
```

```cpp output
// output
using Rows = std::array<Box<int>, 2>;
```

## References

A reference can bind a parameter or a local variable. The suffix `View&` expands to `(& View)`.

```clojure input
;; input
(declare draw: void [v: View&])
```

```cpp output
// output
void draw(View &v);
```

## Type aliases

A C++ alias puts the name before the type. Nested namespaces contain their own module forms.

```clojure input
;; input
(using Count: unsigned)
```

```cpp output
// output
using Count = unsigned;
```

## Coroutines

In C++20 a coroutine returns through its promise. A final `yield` suspends
and then falls through. A final value produces `co_return`. Nested lambdas
and Objective-C blocks have their own return rules.

```clojure input
;; input
(defn events: Stream []
  (await (ready))
  (yield 42))
```

```cpp output
// output
Stream events(void) {
  co_await ready();
  co_yield 42;
}
```

## Allocation, lambdas and ranges

Capture by value and put the result type after the parameter list.
For `doseq`, reuse the [C iteration handler](c.md#iteration) with a range binding.

```clojure input expression
;; input expression
(cpp/new <Point float> x y)
```

```cpp output
// output
new Point<float>(x, y)
```

---

```clojure input expression
;; input expression
(fn: int [x: int] (+ x 1))
```

```cpp output
// output
[=](int x) -> int {
  return (x + 1);
}
```
