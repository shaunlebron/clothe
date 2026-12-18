# Metal

Metal extends the [C shader subset](c.md#dialect).

```clojure implementation
;; implementation
(ns clothe.metal
  (:require [clothe.c :as c]
            [clothe.compile :refer [*form*]]
            [clothe.syntax :refer [check identifier scoped-name]]))
```

## Table of Contents

- [Aggregates](#aggregates)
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
  (check (and (= :- sep) (simple-symbol? type) (seq fields))
         "Expected (init :- Type fields...) in Metal" *form*)
  (str (identifier type) "{" (c/arguments fields) "}"))
```

## Namespaces and calls

Use a qualified name for a scoped value and a selector for a method.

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

```clojure input expression
;; input expression
(call-in tex [.read] pos)
```

```cpp output
// output
tex.read(pos)
```

```clojure implementation
;; implementation
(defn using-namespace [[_ id :as form]]
  (check (= 2 (count form)) "Expected one namespace" form)
  (str "using namespace " (identifier id) ";\n"))

(-> (c/shader :metal c/variable '#{pp/include pp/_include pp/define pp/undef defstruct enum})
    (assoc :directives {'using-namespace using-namespace}
           :identifier #(if (qualified-symbol? %) (scoped-name %) (c/variable %)))
    (assoc-in [:module 'do] (fn [& forms] (c/body forms nil)))
    (update :expressions assoc 'init aggregate 'call-in c/indirect))
```
