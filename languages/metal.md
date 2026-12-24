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
            [clothe.cpp :as cpp]
            [clothe.common :as common]
            [clothe.reader :as reader]
            [clojure.string :as str]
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
(init : Point x y)
```

```cpp output
// output
Point{x, y}
```

```clojure implementation
;; implementation
(defn aggregate [sep type & fields]
  (check (and (= :clothe/type sep) (or (simple-symbol? type) (common/generic? type)) (seq fields))
         "Expected (init : Type fields...) in Metal" *form*)
  (str (cpp/cpp-type-id type) "{" (c/arguments fields) "}"))
```

## Binding attributes

Put each binding after the complete parameter or field type. Use a name
for a flag and a call for an indexed binding. Groups keep their source order.

```clojure input
;; input
(defn :fragment sampleColor : float4
  [cube : <texturecube float> #[(texture 0)],
   s : sampler #[(sampler 0)], pos : float4 #[position]]
  (cube.sample s pos.xyz))
```

```cpp output
// output
fragment float4 sampleColor(texturecube<float> cube [[texture(0)]], sampler s [[sampler(0)]], float4 pos [[position]]) {
  return cube.sample(s, pos.xyz);
}
```

```clojure implementation
;; implementation
(defn metadata [annotation loc]
  (if (and (map? annotation) (= #{:metal} (set (keys annotation))))
    annotation
    (c/metadata annotation loc)))

(defn read-attributes [_ items loc]
  (when (empty? items) (reader/fail loc "Expected a Metal attribute"))
  {::group items})

(defn attach-bindings [_ items _]
  (reduce
    (fn [out item]
      (if-let [group (::group item)]
        (let [i (- (count out) 3)
              target (get out i)]
          (when-not (and (simple-symbol? target) (= :clothe/type (get out (inc i))))
            (reader/fail (meta item) "Place Metal attributes after name : type"))
          (assoc out i (vary-meta target update ::bindings (fnil conj []) group)))
        (conj out item)))
    [] items))

(defn attribute-text [attr]
  (let [[id n] (if (seq? attr) attr [attr])]
    (check (and (simple-symbol? id) (re-matches #"[A-Za-z_]\w*" (name id)))
           "Expected a Metal attribute name" attr)
    (if (seq? attr)
      (do (check (and (= 2 (count attr)) (reader/integer-literal? n)
                      (re-matches #"\d+" (:text n))) "Expected a Metal binding index" attr)
          (str id "(" (:text n) ")"))
      (str id))))

(defn legacy-binding [x]
  (when (contains? (meta x) :metal)
    (let [attr (:metal (meta x))]
      (check (and (string? attr) (re-matches #"[A-Za-z_]\w*(?:\(\d+\))?" attr))
             "Expected a Metal binding such as texture(0)" x)
      (str " [[" attr "]]"))))

(defn binding-suffix [x]
  (apply str (legacy-binding x)
         (for [group (::bindings (meta x))]
           (str " [[" (str/join ", " (map attribute-text group)) "]]"))))
```

## Namespaces and calls

Use `::` for a scoped value such as `filter::linear`. Method calls reuse [C's indirect call handler](c.md#callables-and-pointers).

```clojure input
;; input
(using-namespace metal)
(defn one : int [] 1)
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
metal::linear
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
    (assoc-in [:readers "#["] read-attributes)
    (assoc-in [:readers "["] attach-bindings)
    (assoc :overloads? true
           :type-handlers types/value-types
           :array-initializers? true
           :unsigned-type 'unsigned
           :macro-value c/macro-value
           :metadata metadata
           :binding-suffix binding-suffix
           :valid-module? (fn [forms] (some #(and (seq? %) (#{'defn 'do} (first %))) forms))
           :include-pattern #"(?:metal_stdlib|[a-zA-Z0-9_-]+\.metal)")
    (update :module merge {'using-namespace using-namespace 'defstruct c/structure 'enum c/enumeration
                           'do (fn [& forms] (c/body forms nil))})
    (update :expressions assoc 'init aggregate 'call-in c/indirect))
```
