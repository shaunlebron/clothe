# GLSL

Start with the [C shader subset](c.md#dialect).

```clojure implementation
;; implementation
(ns clothe.glsl
  (:require [clothe.c :as c]
            [clothe.reader :as reader]
            [clothe.syntax :refer [check identifier]]))
```

## Table of Contents

- [Shader preamble](#shader-preamble)
- [Discard](#discard)

## Shader preamble

Keep version and extension directives ahead of precision and variable declarations.

```clojure input
;; input
#(version 300 es)
#(extension GL_EXT_clip_cull_distance :enable)
(precision highp float)
(var uv :- "in vec2")
```

```glsl output
// output
#version 300 es
#extension GL_EXT_clip_cull_distance : enable
precision highp float;
in vec2 uv;
```

```clojure implementation
;; implementation
(defn version [[_ number & profile :as form]]
  (check (and (reader/positive-integer? number) (or (empty? profile) (= '[es] profile)))
         "Expected #(version number [es])" form)
  (str "#version " (:text number) (when (seq profile) " es") "\n"))

(defn extension [[_ id behavior :as form]]
  (check (and (= 3 (count form)) (simple-symbol? id) (#{:enable :require :warn :disable} behavior))
         "Expected #(extension NAME :behavior)" form)
  (str "#extension " (identifier id) " : " (name behavior) "\n"))

(defn precision [[_ level type :as form]]
  (check (and (= 3 (count form)) (#{'highp 'mediump 'lowp} level) (simple-symbol? type))
         "Invalid precision" form)
  (str "precision " level " " (identifier type) ";\n"))
```

## Discard

Discard ends the current fragment.

```clojure input statement
;; input statement
(when (< alpha cutoff) (discard))
```

```glsl output
// output
if (alpha < cutoff) {
    discard;
}
```

```clojure implementation
;; implementation
(-> (c/shader :glsl identifier '#{pp/include pp/_include pp/when pp/if pp/define pp/undef})
    (assoc :directives {'pp/version version 'pp/extension extension 'precision precision})
    (assoc-in [:statements 'discard] (fn [] "discard;")))
```
