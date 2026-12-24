# C++

Start with [C](c.md) and extend its handler maps.

```clojure implementation
;; implementation
(ns clothe.cpp
  (:require [clothe.c :as c]
            [clothe.common :as common]
            [clothe.reader :as reader]
            [clojure.string :as str]
            [clothe.compile :refer [*dialect* *form* expr]]
            [clothe.c-types :as types]
            [clothe.syntax :as s :refer [check identifier]]))
```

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

```clojure implementation
;; implementation
(defn cpp-namespace [scope & members]
  (check (and (simple-symbol? scope) (seq members))
         "Expected (cpp/namespace name declarations...)" *form*)
  (str "namespace " (identifier scope) " {\n"
       (s/emit-forms *dialect* members (:options c/*ctx*)) "}\n"))
```

## Scoped names and templates

Use `<Name Arg ...>` for a type, a constructor or a function with explicit
template arguments. The earlier list spelling still works in type positions.
Keep `::` between native scope names, as in `std::chrono::milliseconds`.
Template arguments can be types or integer literals.
Reserve `id` and the `objc` namespace for Objective-C forms so that a missing ownership qualifier cannot silently become a template.

```clojure input
;; input
(using Rows : <std::array <Box int> 2>)
```

```cpp output
// output
using Rows = std::array<Box<int>, 2>;
```

```clojure implementation
;; implementation
(defn scoped-name [x]
  (check (simple-symbol? x) "Use :: between C++ scope names" x)
  (str/join "::" (map #(identifier (symbol %)) (str/split (name x) #"::" -1))))

;; A scoped type can carry a pointer or reference suffix. A scoped value
;; can continue into a pointer member path.
(def scoped-token #"(?:\*+|&)?(?:[A-Za-z_][\w-]*::)+[A-Za-z_][\w.>-]*(?:\*+|&)?")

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
  (common/generic-text (scoped-name op) template-argument args))

(defn generic-argument [arg]
  (template-argument (types/expand-type arg)))

(defn generic-type [{:keys [base args]}]
  (template-type (cons base (map types/expand-type args))))

(defn with-generics [dialect]
  (-> dialect
      (assoc-in [:readers :generic] common/read-generic)
      (assoc :generic-type generic-type :scoped-name scoped-name
             :call (fn [op args]
                     (if (common/generic? op)
                       (let [callee (c/variable (:base op))]
                         (c/invoke (common/generic-text callee generic-argument (:args op)) args))
                       ((:call dialect) op args))))))
```

## References

A reference can bind a parameter or a local variable. The suffix `View&` expands to `(& View)`.

```clojure input
;; input
(declare draw : void [v : View&])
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
(using Count : unsigned)
```

```cpp output
// output
using Count = unsigned;
```

```clojure implementation
;; implementation
(defn using-type [id sep raw]
  (check (and (simple-symbol? id) (= :clothe/type sep)) "Expected (using Name : type)" *form*)
  (str "using " (identifier id) " = " (cpp-type-id (types/expand-type raw)) ";\n"))

(defn members [form]
  (if (and (seq? form) (= 'cpp/namespace (first form)))
    (mapcat members (drop 2 form))
    [form]))
```

## Coroutines

In C++20 a coroutine returns through its promise. A final `yield` suspends
and then falls through. A final value produces `co_return`. Nested lambdas
and Objective-C blocks have their own return rules.

```clojure input
;; input
(defn events : Stream []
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

```clojure implementation
;; implementation
(defn coroutine-returns [forms]
  (letfn [(suspends? [x]
            (cond
              (vector? x) (some suspends? x)
              (seq? x) (case (first x)
                         (yield await) true
                         (cpp/lambda objc/block) false
                         (some suspends? (rest x)))))]
    (when (some suspends? forms)
      {:keyword "co_return" :tail-statements '#{yield return}})))

(defn suspend [op]
  (fn [value] (str op " " (expr value) ";")))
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

```clojure input expression
;; input expression
(cpp/lambda : int [x : int] (+ x 1))
```

```cpp output
// output
[=](int x) -> int {
  return (x + 1);
}
```

```clojure implementation
;; implementation
(def dialect
  (-> c/dialect
      with-generics
      (assoc-in [:readers :symbol-pattern] scoped-token)
      (assoc :check-call (fn [[op :as form]] (when-not (common/generic? op) (c/check-call form))))
      (assoc :id :cpp :members members :returns coroutine-returns
             :type-application template-type
             :binding-ops {'& reference-type})
      (assoc-in [:module 'using] using-type)
      (assoc-in [:module 'cpp/namespace] cpp-namespace)
      (update :statements merge {'doseq c/iteration
                                 'yield (suspend "co_yield")
                                 'await (suspend "co_await")})
      (update :expressions merge
              {'await (fn [x] (str "(co_await " (expr x) ")"))
               'cpp/lambda (c/closure (fn [result args] (str "[=](" args ") -> " result)))
               'cpp/new (fn [t & args] (c/invoke (str "new " (cpp-type-id t)) args))})))

dialect
```
