# JavaScript

Use `:js` for JavaScript scripts and ES modules. Squint's direct browser
interop becomes plain dotted names, `get`, `set!` and `new`. Vectors and
maps create native arrays and objects. Use `:export` and `:async` before
the function name. The compiler adds no runtime imports.

## Table of Contents

- [Modules and callbacks](#modules-and-callbacks)
- [Objects and destructuring](#objects-and-destructuring)
- [Browser interop](#browser-interop)
- [Loops and statements](#loops-and-statements)

## Modules and callbacks

Use vectors for arrays and braces for objects. Leave an element empty
to create a hole or skip a binding. A single trailing comma adds no hole.
A bare property name is shorthand. A keyword or a computed key in brackets takes the next
form as its value or binding. Patterns nest. Put `...rest` last in a
binding or parameter list. A nested `defn` creates a local function.

```clojure input
;; input
(def points [1, , 3])
(def [x, , z] points)
```
```javascript output
// output
let points = [1, , 3];
let [x, , z] = points;
```

Use a name for a namespace import or a vector for named imports. An
anonymous `fn` emits an arrow function with an implicit final return.

```clojure input
;; input
(import renderer "./renderer.js")
(set! window.flexMinecraft
  (renderer.compositor (fn [] (document.getElementById "game_frame"))))
```
```javascript output
// output
import * as renderer from "./renderer.js";
window.flexMinecraft = renderer.compositor(() => {
  return document.getElementById("game_frame");
});
```

## Objects and destructuring

JavaScript reads braces as ordered fields. Arrays and objects emit the
same text on either side of `=`. JavaScript interprets `...` as rest in
a pattern and spread in a value. It checks where rest is allowed.

Every supported destructuring pattern can also construct a value.
Clothe deliberately omits defaults such as `{x = 0}` because JavaScript
only accepts that shorthand in a pattern. Bind the field first, then
choose a fallback with `(if (= width undefined) 100 width)`. This preserves
`null`, `false` and `0`.

A bare name selects a field with that name.
Write `{[key] value}` when the key comes from an expression. The name
`keys` has no special meaning, so `{:keys [x y]}` unpacks the array
stored in the property `keys` when used as a binding.

```clojure input
;; input
(defn unpack [{x y} data key]
  (const {:x left} data)
  (let {a b :c d} data)
  (var [head ...tail] data.items)
  (const {id ...others} data)
  (const {[key] value} data)
  {x y left a b :c d :items [head ...tail] id ...others [key] value})
```
```javascript output
// output
function unpack({ x, y }, data, key) {
  const { x: left } = data;
  let { a, b, c: d } = data;
  var [head, ...tail] = data.items;
  const { id, ...others } = data;
  const { [key]: value } = data;
  return { x, y, left, a, b, c: d, items: [head, ...tail], id, ...others, [key]: value };
}
```

## Browser interop

`nil?` accepts both `null` and `undefined`. `some?` tests the opposite.
Inside functions, `const` and `let` declare block-scoped names. `var` declares
a function-scoped name. A vector in any of these declarations destructures
an array, as in `(let [x y] point)`.

An assignment can supply a value, as in `(or cache.item (set! cache.item (load)))`.

```clojure input
;; input
(defn :export :async pixels [url]
  (const response (await (fetch url)))
  (when (not response.ok) (throw (new Error "capture failed")))
  (new Uint8Array (await (response.arrayBuffer))))
```
```javascript output
// output
export async function pixels(url) {
  const response = (await fetch(url));
  if ((!response.ok)) {
    throw new Error("capture failed");
  }
  return new Uint8Array((await response.arrayBuffer()));
}
```

## Loops and statements

`doseq` uses `for...of`. Use `Object.entries` to iterate object keys and
values. `dotimes` starts at zero and tests its bound on each iteration.

```clojure input
;; input
(doseq [[name value] (Object.entries settings) :when value]
  (console.log name value))
```
```javascript output
// output
for (const [name, value] of Object.entries(settings)) {
  if (value) {
    console.log(name, value);
  }
}
```
