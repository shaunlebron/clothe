# Metal

Metal extends the [shared shader handlers](_shader.md). Use quoted types
for address-space qualifiers such as `"constant Options &"` and `"device Pair *"`.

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

## Binding attributes

Put each binding after the complete parameter or field type. Use a name
for a flag and a call for an indexed binding. Groups keep their source order.

```clojure input
;; input
(defn :fragment sampleColor: float4
  [cube: <texturecube float> #[(texture 0)],
   s: sampler #[(sampler 0)], pos: float4 #[position]]
  (cube.sample s pos.xyz))
```

```cpp output
// output
fragment float4 sampleColor(texturecube<float> cube [[texture(0)]], sampler s [[sampler(0)]], float4 pos [[position]]) {
  return cube.sample(s, pos.xyz);
}
```

## Namespaces and calls

Use `::` for a scoped value such as `filter::linear`. Method calls reuse [C's indirect call handler](c.md#callables-and-pointers).

```clojure input
;; input
(using-namespace metal)
(defn one: int [] 1)
```

```cpp output
// output
using namespace metal;
int one() {
  return 1;
}
```

---

```clojure input expression
;; input expression
metal::linear
```

```cpp output
// output
metal::linear
```
