# JavaScript

Use `:js` for JavaScript scripts and ES modules. Squint's direct browser
interop becomes plain dotted names, `get`, `set!` and `new`. Vectors and
maps create native arrays and objects. Use `:export` and `:async` before
the function name. The compiler adds no runtime imports.

```clojure implementation
;; implementation
(ns clothe.javascript
  (:require [clojure.string :as str]
            [clothe.common :as common]
            [clothe.compile :refer [*form* expr statement]]
            [clothe.reader :as reader]
            [clothe.scripts :as s]
            [clothe.syntax :refer [check]]))
```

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

```clojure implementation
;; implementation
(defn import-module [items source]
  (check (string? source) "Expected a module path" *form*)
  (str "import " (if (vector? items) (str "{ " (s/names items) " }") (str "* as " (s/id items)))
       " from " (expr source) ";"))

(defn flags [allowed xs]
  (let [[mods tail] (split-with keyword? xs)]
    (check (and (every? allowed mods) (= (count mods) (count (set mods))))
           "Invalid declaration modifiers" *form*)
    [(set mods) tail]))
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

```clojure implementation
;; implementation
(defn read-vector [_ items _]
  (loop [xs (seq items), after-separator? true, out []]
    (cond
      (empty? xs) out
      (= ::reader/comma (first xs))
      (recur (next xs) true (cond-> out after-separator? (conj ::hole)))
      :else (recur (next xs) false (conj out (first xs))))))

(defn read-object [_ items loc]
  (loop [[x & more :as xs] items, fields []]
    (cond
      (empty? xs) {::fields fields}
      (= x '=) (reader/fail loc "Destructuring defaults are unsupported")
      (symbol? x) (recur more (conj fields [x]))
      (empty? more) (reader/fail loc "Expected a property value")
      :else (recur (next more) (conj fields [x (first more)])))))

(defn element [x]
  (if (and (simple-symbol? x) (str/starts-with? (name x) "..."))
    (let [target (subs (name x) 3)]
      (check (seq target) "Expected a name after ..." *form*)
      (str "..." (s/path (symbol target))))
    (expr x)))

(defn property-key [x]
  (cond
    (vector? x) (do (check (= 1 (count x)) "Expected one computed key" *form*)
                    (str "[" (expr (first x)) "]"))
    (keyword? x) (if (re-matches #"[A-Za-z_]\w*" (name x)) (name x) (expr x))
    (or (string? x) (reader/numeric-literal? x)) (expr x)
    :else (check false "Expected a property name or computed key" *form*)))

(defn object-text [fields]
  (if (empty? fields)
    "{}"
    (str "{ " (s/comma
                (for [[x & value] fields]
                  (if value
                    (str (property-key x) ": " (expr (first value)))
                    (element x)))) " }")))

;; Computed keys are expressions. Only the field targets are patterns.
(defn check-pattern [x]
  (cond
    (vector? x) (doseq [item x] (check-pattern item))
    (::fields x) (doseq [field (::fields x)] (check-pattern (peek field)))
    :else (check (not (or (= x '=) (and (seq? x) (#{'= 'set!} (first x)))))
                 "Destructuring defaults are unsupported" x)))

(defn binding-name [x]
  (check-pattern x)
  (if (or (vector? x) (::fields x)) (expr x) (s/id x)))

(defn literal [x]
  (cond
    (vector? x) (str "[" (s/comma (map #(if (= ::hole %) "" (element %)) x))
                     (when (= ::hole (peek x)) ",") "]")
    (::fields x) (object-text (::fields x))
    (nil? x) "null"
    (keyword? x) (pr-str (name x))
    (string? x) (pr-str x)
    :else (check false "Invalid JavaScript literal" *form*)))

(defn parameters [params]
  (check (vector? params) "Expected function parameters" *form*)
  (check (not-any? #{::hole} params) "Only array patterns can skip parameters" *form*)
  (check-pattern params)
  (s/comma (map element params)))

(defn function-text [& items]
  (let [[mods [n params & forms]] (flags #{:export :async :generator} items)]
    (str (when (:export mods) "export ") (when (:async mods) "async ")
         "function" (when (:generator mods) "*") " " (s/id n) "(" (parameters params) ") " (common/braces (s/function-body forms)))))

(defn arrow [& items]
  (let [[mods [params & forms]] (flags #{:async} items)]
    (str (when (:async mods) "async ") "(" (parameters params) ") => "
         (common/braces (s/function-body forms)))))

(defn global [& items]
  (let [[mods args] (flags #{:export :const} items)]
    (check (= 2 (count args)) "Expected a name and value" *form*)
    (str (when (:export mods) "export ")
         (apply s/local (if (:const mods) "const " "let ") args))))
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

```clojure implementation
;; implementation
(defn assignment [target & args]
  (if (or (vector? target) (::fields target))
    (do (check (= 1 (count args)) "Expected one assignment value" *form*)
        (str (binding-name target) " = " (expr (first args))))
    (apply s/assignment target args)))

(def expressions
  (merge s/expressions
    (select-keys common/expressions '[and or not if bit-and bit-or bit-shift-left bit-shift-right])
    {'= (common/binary "===") 'not= (common/binary "!==")
     'fn arrow
     'set! (fn [& args] (str "(" (apply assignment args) ")"))
     'nil? #(str "(" (expr %) " == null)")
     'some? #(str "(" (expr %) " != null)")
     'new (fn [x & args] (str "new " (s/path x) (s/args args)))
     'await #(str "(await " (expr %) ")")
     'count #(str (expr %) ".length")
     'str (fn [& xs] (str "(\"\".concat" (s/args xs) ")"))}))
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

```clojure implementation
;; implementation
(defn counted [x bound text]
  (let [i (s/id x)]
    (str "for (let " i " = 0; " i " < " bound "; " i "++) " (common/braces text))))

(defn try-block [& xs]
  (let [[main handler cleanup] (s/clauses xs)]
    (str "try " (common/block main)
         (when handler
           (str " catch (" (binding-name (first handler)) ") " (common/block (rest handler))))
         (when cleanup (str " finally " (common/block cleanup))))))

(defn conditional [test yes no]
  (str "if (" (expr test) ") " (common/braces (s/branch yes))
       " else " (common/braces (s/branch no))))

(merge s/script
  {:id :js
   :end ";"
   :binding binding-name
   :readers {"(" common/read-do "{" read-object
             "[" read-vector :group-commas {"[" ::reader/comma}}
   :literal literal
   :expressions expressions
   :module {'import import-module 'defn function-text 'def global}
   :statements
   (merge s/statements
     {'set! (fn [target & args]
              (let [code (apply assignment target args)]
                (str (if (::fields target) (str "(" code ")") code) ";")))
      'defn function-text
      'var (partial s/local "var ")
      'const (partial s/local "const ")
      'let (partial s/local "let ")
      'if conditional
      'when (fn [test & xs] (str "if (" (expr test) ") " (common/block xs)))
      'clothe/do-while (common/do-while common/block)
      'while (fn [test & xs] (str "while (" (expr test) ") " (common/block xs)))
      'try try-block
      'yield #(str "yield " (expr %) ";")
      'throw #(str "throw " (expr %) ";")
      'continue (fn [] "continue;")
      'dotimes (s/iteration counted)
      'doseq (s/iteration #(str "for (const " (binding-name %1) " of " %2 ") " (common/braces %3)))})})
```
