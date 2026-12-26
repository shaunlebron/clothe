# GLSL

Start with the [shared shader handlers](_shader.md). GLSL selects arrays
and value types. It accepts unsuffixed numbers, unsigned integers (`u`)
and floats (`f`). The same rules apply to local and global declarations.

## Table of Contents

- [Shader preamble](#shader-preamble)
- [Interface variables and macros](#interface-variables-and-macros)
- [Discard](#discard)

## Shader preamble

Keep version and extension directives ahead of precision and variable declarations.

```clojure input
;; input
##(version 300 es)
##(extension GL_EXT_clip_cull_distance :enable)
(glsl/precision highp float)
(def uv: "in vec2")
```

```glsl output
// output
#version 300 es
#extension GL_EXT_clip_cull_distance : enable
precision highp float;
in vec2 uv;
```

## Interface variables and macros

Keep consecutive declarations together. A GLSL macro can expand to an expression, and a version test can guard a definition.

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
