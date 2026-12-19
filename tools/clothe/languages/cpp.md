# C++

Start with [C](c.md) and extend its handler maps.

```clojure implementation
;; implementation
(ns clothe.cpp
  (:require [clothe.c :as c]
            [clothe.reader :as reader]
            [clojure.string :as str]
            [clothe.compile :refer [*dialect* *form*]]
            [clothe.c-types :as types]
            [clothe.syntax :as s :refer [check identifier]]))
```

## Table of Contents

- [Namespaces](#namespaces)
- [Scoped names and templates](#scoped-names-and-templates)
- [References](#references)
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

## Scoped names and templates

Use a slash before the final name. Template arguments can be types or integer literals.
Reserve `id` and the `objc` namespace for Objective-C forms so that a missing ownership qualifier cannot silently become a template.

```clojure input
;; input
(using Rows :- (std/array (Box int) 2))
```

```cpp output
// output
using Rows = std::array<Box<int>, 2>;
```

```clojure implementation
;; implementation
(defn scoped-name [x]
  (if-let [ns (namespace x)]
    (str/join "::" (map #(identifier (symbol %)) (conj (str/split ns #"\." -1) (name x))))
    (identifier x)))

(defn cpp-type-id [arg]
  (if (symbol? arg)
    (scoped-name arg)
    (if-let [callback (types/callback-type arg)]
      (types/callback-declaration callback "")
      (let [t (types/binding-type arg)]
        (check t "Expected a native C++ type" arg)
        (types/type-name t)))))

(defn template-argument [arg]
  (if (reader/integer-literal? arg) (:text arg) (cpp-type-id arg)))

(defn template-type [[op & args :as form]]
  (check (and (not= "objc" (namespace op)) (not= 'id op))
         "Expected a C++ template name" form)
  (str (scoped-name op) "<" (str/join ", " (map template-argument args)) ">"))
```

## References

A reference can bind a parameter or a local variable. The suffix `View&` expands to `(& View)`.

```clojure input
;; input
(declare draw :- void [v :- View&])
```

```cpp output
// output
void draw(View &v);
```

```clojure implementation
;; implementation
(defn reference-type [t]
  (when (and (seq? t) (= '& (first t)) (= 2 (count t)))
    (let [base (types/binding-type (second t))]
      (check (and base (not= 'void (types/type-symbol base))
                  (not (:element (:pointer base)))) "Expected a reference target" t)
      {:spelling (str (types/type-name base) " &") :tight? true})))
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
  (str "using " (identifier id) " = " (cpp-type-id (types/expand-type raw)) ";\n"))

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
      (assoc :id :cpp :members members
             :scoped-name scoped-name :type-application template-type
             :binding-ops {'& reference-type})
      (assoc-in [:module 'using] using-type)
      (assoc-in [:module 'cpp/namespace] cpp-namespace)
      (assoc-in [:statements 'doseq] c/iteration)
      (update :expressions merge
              {'cpp/lambda (c/closure (fn [result args] (str "[=](" args ") -> " result)))
               'cpp/new (fn [t & args] (c/invoke (str "new " (identifier t)) args))})))

dialect
```
