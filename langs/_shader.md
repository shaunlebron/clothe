# Shader forms

[GLSL](glsl.md) and [Metal](metal.md) select these forms. Neither inherits
the complete [C](c.md) language.

## Table of Contents

- [Shader declarations](#shader-declarations)
- [Shared handlers](#shared-handlers)

## Shader declarations

Shaders accept typed interface variables and can include generated fragments
from the same output language. This example uses GLSL.

```clojure input
;; input
##(_include "light.glsl")
(def uv: "in vec2")
```

```glsl output
// output
#_include "light.glsl"
in vec2 uv;
```

## Shared handlers

Each shader language adds its own types, numeric reader and module rules.
