# JavaScript

Use `:js` for JavaScript scripts and ES modules. Squint's direct browser
interop becomes plain dotted names, `get`, `set!` and `new`. Vectors and
maps create native arrays and objects. Use `:export` and `:async` before
the function name. The compiler adds no runtime imports.

```clojure implementation
;; implementation
(ns clothe.javascript
  (:require [clothe.common :as common]
            [clothe.compile :refer [*form* expr statement]]
            [clothe.scripts :as s]
            [clothe.syntax :refer [check]]))
```

## Table of Contents

- [Modules and callbacks](#modules-and-callbacks)
- [Browser interop](#browser-interop)
- [Loops and statements](#loops-and-statements)

## Modules and callbacks

Use vectors for array unpacking and `{:keys [a b]}` for object fields.
Function parameters accept a final `& rest` binding. A nested `defn`
creates a local function.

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

(defn binding-name [x]
  (cond
    (vector? x) (str "[" (s/names x) "]")
    (map? x) (do (check (and (= #{:keys} (set (keys x))) (vector? (:keys x)))
                        "Expected {:keys [names]}" *form*)
                 (str "{ " (s/names (:keys x)) " }"))
    :else (s/id x)))

(defn parameters [params]
  (check (vector? params) "Expected a parameter vector" *form*)
  (let [[fixed tail] (split-with #(not= '& %) params)]
    (check (or (empty? tail) (= 2 (count tail))) "Expected a final rest name" *form*)
    (s/comma (concat (map binding-name fixed)
                     (when (seq tail) [(str "..." (s/id (second tail)))])))))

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
(def expressions
  (merge s/expressions
    (select-keys common/expressions '[and or not if bit-and bit-or bit-shift-left bit-shift-right])
    {'= (common/binary "===") 'not= (common/binary "!==")
     'fn arrow
     'set! (fn [& args] (str "(" (apply s/assignment args) ")"))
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
           (str " catch (" (s/id (first handler)) ") " (common/block (rest handler))))
         (when cleanup (str " finally " (common/block cleanup))))))

(defn conditional [test yes no]
  (str "if (" (expr test) ") " (common/braces (s/branch yes))
       " else " (common/braces (s/branch no))))

(merge s/script
  {:id :js
   :end ";"
   :binding binding-name
   :literal (partial s/literal "null" "[" "]" #(str "[" %1 "]: " %2))
   :expressions expressions
   :module {'import import-module 'defn function-text 'def global}
   :statements
   (merge s/statements
     {'defn function-text
      'var (partial s/local "var ")
      'const (partial s/local "const ")
      'let (partial s/local "let ")
      'if conditional
      'when (fn [test & xs] (str "if (" (expr test) ") " (common/block xs)))
      'while (fn [test & xs] (str "while (" (expr test) ") " (common/block xs)))
      'try try-block
      'yield #(str "yield " (expr %) ";")
      'throw #(str "throw " (expr %) ";")
      'continue (fn [] "continue;")
      'dotimes (s/iteration counted)
      'doseq (s/iteration #(str "for (const " (binding-name %1) " of " %2 ") " (common/braces %3)))})})
```
