# Metal

Metal extends the [shared shader handlers](_shader.md). Use quoted types
for address-space qualifiers such as `"constant Options &"` and `"device Pair *"`.

```clojure implementation
;; implementation
(ns clothe.metal
  (:require [clothe.c :as c]
            [clothe.shader :as shader]
            [clothe.c-types :as types]
            [clothe.compile :refer [*form*]]
            [clothe.cpp :as cpp :refer [scoped-name]]
            [clothe.common :as common]
            [clothe.syntax :refer [check identifier]]))
```

## Table of Contents

- [Aggregates](#aggregates)
- [Binding attributes](#binding-attributes)
- [Namespaces and calls](#namespaces-and-calls)

## Aggregates

Put the type immediately before the braced fields.

```clojure input expression
;; input expression
(init :- Point x y)
```

```cpp output
// output
Point{x, y}
```

```clojure implementation
;; implementation
(defn aggregate [sep type & fields]
  (check (and (= :- sep) (or (simple-symbol? type) (common/generic? type)) (seq fields))
         "Expected (init :- Type fields...) in Metal" *form*)
  (str (cpp/cpp-type-id type) "{" (c/arguments fields) "}"))
```

## Binding attributes

A binding follows the parameter or field name.

```clojure input
;; input
(defn sample :- float [^{:metal "stage_in"} x :- float] x)
```

```cpp output
// output
float sample(float x [[stage_in]]) {
    return x;
}
```

```clojure implementation
;; implementation
(defn metadata [annotation loc]
  (if (and (map? annotation) (= #{:metal} (set (keys annotation))))
    annotation
    (c/metadata annotation loc)))

(defn binding-suffix [x]
  (when (contains? (meta x) :metal)
    (let [attr (:metal (meta x))]
      (check (and (string? attr) (re-matches #"[A-Za-z_]\w*(?:\(\d+\))?" attr))
             "Expected a Metal binding such as texture(0)" x)
      (str " [[" attr "]]"))))
```

## Namespaces and calls

Use a qualified name for a scoped value. Method calls reuse [C's indirect call handler](c.md#callables-and-pointers).

```clojure input
;; input
(using-namespace metal)
(defn one :- int [] 1)
```

```cpp output
// output
using namespace metal;

int one() {
    return 1;
}
```

```clojure input expression
;; input expression
metal/linear
```

```cpp output
// output
metal::linear
```

```clojure implementation
;; implementation
(defn using-namespace [id]
  (str "using namespace " (identifier id) ";\n"))

(-> (shader/base :metal c/variable)
    cpp/with-generics
    (assoc-in [:readers :number] c/read-number)
    (assoc :overloads? true
           :type-handlers types/value-types
           :array-initializers? true
           :unsigned-type 'unsigned
           :macro-value c/macro-value
           :metadata metadata
           :binding-suffix binding-suffix
           :valid-module? (fn [forms] (some #(and (seq? %) (#{'defn 'do} (first %))) forms))
           :include-pattern #"(?:metal_stdlib|[a-zA-Z0-9_-]+\.metal)"
           :identifier #(if (qualified-symbol? %) (scoped-name %) (c/variable %)))
    (update :module merge {'using-namespace using-namespace 'defstruct c/structure 'enum c/enumeration
                           'do (fn [& forms] (c/body forms nil))})
    (update :expressions assoc 'init aggregate 'call-in c/indirect))
```
