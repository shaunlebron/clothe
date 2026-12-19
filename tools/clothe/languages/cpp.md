# C++

Start with [C](c.md) and extend its handler maps.

```clojure implementation
;; implementation
(ns clothe.cpp
  (:require [clothe.c :as c]
            [clothe.compile :refer [*dialect* *form*]]
            [clothe.c-types :as types]
            [clothe.syntax :as s :refer [check identifier]]))
```

## Table of Contents

- [Namespaces](#namespaces)
- [Type aliases](#type-aliases)
- [Allocation, lambdas and ranges](#allocation-lambdas-and-ranges)

## Namespaces

Compile the enclosed declarations in the current module settings.

```clojure input
;; input
(cpp/namespace parts #(include "mesh.h"))
```

```cpp output
// output
namespace parts {
#include "mesh.h"
}
```

```clojure implementation
;; implementation
(defn cpp-namespace [scope & members]
  (check (and (simple-symbol? scope) (seq members))
         "Expected (cpp/namespace name declarations...)" *form*)
  (str "namespace " (identifier scope) " {\n"
       (s/emit-forms *dialect* members (:options c/*ctx*)) "}\n"))
```

## Type aliases

A C++ alias puts the name before the type. Nested namespaces contain their own module forms.

```clojure input
;; input
(using Count :- unsigned)
```

```cpp output
// output
using Count = unsigned;
```

```clojure implementation
;; implementation
(defn using-type [id sep raw]
  (check (and (simple-symbol? id) (= :- sep)) "Expected (using Name :- type)" *form*)
  (str "using " (identifier id) " = " (types/cpp-type-id (types/expand-type raw)) ";\n"))

(defn members [form]
  (if (and (seq? form) (= 'cpp/namespace (first form)))
    (mapcat members (drop 2 form))
    [form]))
```

## Allocation, lambdas and ranges

Capture by value and put the result type after the parameter list.

```clojure input expression
;; input expression
(cpp/new Point x y)
```

```cpp output
// output
new Point(x, y)
```

```clojure input expression
;; input expression
(cpp/lambda :- int [x :- int] (+ x 1))
```

```cpp output
// output
[=](int x) -> int {
    return (x + 1);
}
```

```clojure input statement
;; input statement
(doseq [x :- int, values] (draw x))
```

```cpp output
// output
for (int x : values) {
    draw(x);
}
```

```clojure implementation
;; implementation
(def dialect
  (-> c/dialect
      (assoc :id :cpp :members members)
      (assoc-in [:module 'using] using-type)
      (assoc-in [:module 'cpp/namespace] cpp-namespace)
      (assoc-in [:statements 'doseq] c/iteration)
      (update :expressions merge
              {'cpp/lambda (c/closure (fn [result args] (str "[=](" args ") -> " result)))
               'cpp/new (fn [t & args] (c/invoke (str "new " (identifier t)) args))})))

dialect
```
