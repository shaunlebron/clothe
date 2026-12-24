# Shader forms

[GLSL](glsl.md) and [Metal](metal.md) select these forms. Neither inherits
the complete [C](c.md) language.

```clojure implementation
;; implementation
(ns clothe.shader
  (:require [babashka.fs :as fs]
            [clothe.c :as c]
            [clothe.common :as common]
            [clothe.compile :refer [*form*]]
            [clothe.syntax :refer [check]]))
```

## Table of Contents

- [Shader declarations](#shader-declarations)
- [Shared handlers](#shared-handlers)

## Shader declarations

Shaders accept typed interface variables and can include generated fragments
from the same output language. This example uses GLSL.

```clojure input
;; input
##(_include "light.glsl")
(def uv : "in vec2")
```

```glsl output
// output
#_include "light.glsl"
in vec2 uv;
```

```clojure implementation
;; implementation
(defn shader-include [path]
  (check (and (string? path) (re-matches #"[a-zA-Z0-9_-]+\.[a-z]+" path)
              (= (fs/extension path) (name (c/target))))
         "Expected a shader include for the current output" *form*)
  (str "#_include \"" path "\"\n"))

(defn shader-variable [arg & more]
  (check (and (#{2 3} (count more)) (= :clothe/type (first more))) "Expected a shader variable" *form*)
  (apply c/global-variable arg more))
```

## Shared handlers

Each shader language adds its own types, numeric reader and module rules.

```clojure implementation
;; implementation
(defn base [id callee]
  (merge c/module-base
         {:id id :target id
          :float-type 'float
          :identifier c/variable
          :expressions c/expressions
          :statements (select-keys c/statements
                        '[set! set-in! if cond when while clothe/do-while dotimes break continue return])
          :module {'defn c/function 'def shader-variable 'pp/include c/include-file
                   'pp/_include shader-include 'pp/define c/define 'pp/undef c/undefine}
          :readers {"(" common/read-do "##(" common/read-directive}
          :call (fn [op args]
                  (check (simple-symbol? op) "Expected a shader operation" *form*)
                  (c/invoke (callee op) args))}))
```
