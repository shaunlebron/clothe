# Script forms

[Lua](lua.md), [Python](python.md) and [JavaScript](javascript.md) select
these helpers explicitly. Clothe emits native calls and collections. No
runtime library, macro expansion environment or package manager is required.

```clojure implementation
;; implementation
(ns clothe.scripts
  (:require [clothe.common :as common]
            [clothe.compile :as compiler :refer [*dialect* *form* expr statement]]
            [clothe.reader :as reader]
            [clothe.syntax :refer [check]]
            [clojure.string :as str]))
```

## Table of Contents

- [Running the example](#running-the-example)
- [Names and values](#names-and-values)
- [Scope and return values](#scope-and-return-values)
- [Iteration](#iteration)
- [Script entry points](#script-entry-points)

## Running the example

From the Clothe checkout, compile [one source](../test/scripts.clo) and
run the three outputs. Each prints `8`. The compiler checks the examples
even when a native interpreter is missing.

```sh
bb compile test/scripts.clo /tmp/clothe-demo
lua /tmp/clothe-demo/scripts.lua
python3 /tmp/clothe-demo/scripts.py
node /tmp/clothe-demo/scripts.js
```

Port Fennel, Hy or Squint source by translating forms to Clothe and checking
the native result. Macros and library calls need individual review. Native
truthiness, equality, index bases and module loading still apply.

## Names and values

Use dotted names for direct access and `get` for an index. In Python and
JavaScript, use `(call (source) .read)` for a computed receiver.
In Lua, use `(call (source) .read)` for a plain function and
`(call (source) :read)` to pass the receiver as `self`. A trailing `?` or `!` on an
identifier becomes `_QMARK_` or `_BANG_`.

```clojure implementation
;; implementation
(defn id [x]
  (check (simple-symbol? x) "Expected a name" x)
  (let [[_ stem suffix] (re-matches #"([A-Za-z_]\w*(?:-\w+)*)([?!]?)" (name x))]
    (check stem "Invalid name" x)
    (str (str/replace stem "-" "_") (case suffix "?" "_QMARK_" "!" "_BANG_" ""))))

(defn path [x]
  (check (simple-symbol? x) "Expected a dotted name" x)
  (str/join "." (map (comp id symbol) (str/split (name x) #"\." -1))))

(defn comma [parts] (str/join ", " parts))
(defn args [xs] (str "(" (comma (map expr xs)) ")"))

(defn call [op xs]
  (str (if (symbol? op) (path op) (str "(" (expr op) ")"))
       ((:arguments *dialect* args) xs)))

(defn receiver [x]
  (if (or (symbol? x) (and (seq? x) (not= 'fn (first x))))
    (expr x)
    (str "(" (expr x) ")")))

(defn method-call [x step & xs]
  (check (and (symbol? step) (str/starts-with? (name step) ".")) "Expected .method" *form*)
  (str (receiver x) "." (id (symbol (subs (name step) 1))) ((:arguments *dialect* args) xs)))

(defn literal [null open close entry x]
  (cond
    (nil? x) null
    (keyword? x) (pr-str (name x))
    (string? x) (pr-str x)
    (vector? x) (str open (comma (map expr x)) close)
    (map? x) (str "{" (comma (map (fn [[k v]] (entry (expr k) (expr v))) x)) "}")
    :else (check false "Invalid literal" x)))

(defn parameters [xs]
  (check (vector? xs) "Expected a parameter vector" *form*)
  (comma (map id xs)))

(defn names [x]
  (if (vector? x)
    (do (check (seq x) "Expected binding names" *form*) (comma (map id x)))
    (id x)))

(defn selector [owner step]
  ((:selector *dialect* common/selector) owner step))

(def expressions
  (merge (select-keys common/expressions '[+ - * / rem = not= < > <= >= -> cond])
         {'get #(selector (receiver %1) %2)
          'get-in (fn [x steps]
                    (check (and (vector? steps) (seq steps)) "Expected a nonempty path" *form*)
                    (reduce selector (receiver x) steps))
          'call method-call
          'inc #(str "(" (expr %) " + 1)")
          'dec #(str "(" (expr %) " - 1)")
          'pos? #(str "(" (expr %) " > 0)")
          'zero? #(str "(" (expr %) " == 0)")}))
```

## Scope and return values

The final expression in a function returns its value. A final statement
such as a loop or assignment stays a statement. Use the target's local
declarations inside the loop body.

```clojure implementation
;; implementation
(defn clauses [xs]
  (let [[main tail] (split-with #(not (and (seq? %) (#{'catch 'finally} (first %)))) xs)
        [handler cleanup & more] (if (= 'finally (ffirst tail)) (cons nil tail) tail)]
    (check (and (seq main) (seq tail) (empty? more)
                (or (nil? handler) (and (seq? handler) (= 'catch (first handler))))
                (or (nil? cleanup) (and (seq? cleanup) (= 'finally (first cleanup)))))
           "Expected try body, optional catch and optional finally" *form*)
    (when handler (check (next handler) "Expected catch body" handler))
    (when cleanup (check (next cleanup) "Expected finally body" cleanup))
    [main (next handler) (next cleanup)]))

(defn lines [xs] (str/join "\n" xs))
(defn indent [s] (str/replace s #"(?m)^" common/indent-unit))
(defn end [s] (str s (:end *dialect*)))

(defn assignment-target [x]
  (check (or (symbol? x) (and (seq? x) (#{'get 'get-in} (first x))))
         "Expected an assignment target" *form*)
  (expr x))

(defn assignment
  ([x step value] (assignment (list 'get x step) value))
  ([x value] (str (assignment-target x) " = " (expr value))))

(defn local [prefix x value]
  (end (str prefix ((:binding *dialect* id) x) " = " (expr value))))

;; Only returns and Lua bindings unpack a result list. A nested call
;; must never silently gain arguments.
(defn read-results [items loc]
  (when-not (and (odd? (count items))
                 (every? #{::reader/comma} (take-nth 2 (rest items)))
                 (not-any? #{::reader/comma} (take-nth 2 items)))
    (reader/fail loc "Expected values separated by commas"))
  (apply list 'clothe/values (take-nth 2 items)))

(defn results? [x]
  (and (seq? x) (= 'clothe/values (first x))))

(defn result-text [x]
  (if (results? x) (comma (map expr (rest x))) (expr x)))

(defn return-results
  ([] "return")
  ([x] (str "return " (result-text x))))

(defn returning [x]
  (let [[op & xs] (when (seq? x) x)
        wrap #(with-meta % (meta x))]
    (case op
      do (do (check (seq xs) "Missing body" x)
             (wrap (apply list op (concat (butlast xs) [(returning (last xs))]))))
      if (do (check (= 3 (count xs)) "Expected two branches" x)
             (wrap (list 'if (first xs) (returning (second xs)) (returning (last xs)))))
      (set! set-in!) x
      cond (returning (common/branches xs))
      (if (and (get-in *dialect* [:statements op]) (not (get-in *dialect* [:expressions op])))
        x
        (wrap (list 'return x))))))

(defn body [forms]
  (check (seq forms) "Expected a body" *form*)
  (lines (map statement forms)))

(defn function-body [forms]
  (check (seq forms) "Expected a function body" *form*)
  (body (concat (butlast forms) [(returning (last forms))])))

(defn branch [x]
  (if (and (seq? x) (= 'do (first x))) (body (rest x)) (statement x)))

(def statements
  {'set! (fn [& args] (end (apply assignment args)))
   'set-in! #(end (assignment (list 'get-in %1 %2) %3))
   'do (fn [& forms] (body forms))
   'cond (fn [& xs] (statement (common/branches xs)))
   'return (fn ([] (end "return")) ([x] (end (str "return " (expr x)))))
   'break (fn [] (end "break"))})
```

## Iteration

The [shared loop rules](_common.md#assignments-and-loops) handle nesting,
`:when` and `:while`. Script loops take untyped name/value pairs.
Each target supplies its own iteration order and indexing.

```clojure implementation
;; implementation
(defn iteration [emit]
  (fn [items & forms]
    (check (and (vector? items) (<= 2 (count items)) (not= :clothe/type (second items)))
           "Expected untyped loop bindings" *form*)
    (let [[x source & tail] items]
      (emit x (expr source) (body (common/iteration-body tail forms))))))
```

## Script entry points

A script accepts definitions and executable statements in source order.

```clojure implementation
;; implementation
(defn top [form]
  (check (seq? form) "Expected a definition or statement" form)
  (check (not (#{'var 'let 'const 'local} (first form))) "Use def for module storage" form)
  (if (get-in *dialect* [:module (first form)])
    (compiler/definition form)
    (statement form)))

(def script
  {:identifier path
   :call call
   :fragment (fn [forms] (str (lines (map top forms)) "\n"))
   :prepare (fn [forms _] forms)
   :valid-module? seq
   :compact? (constantly true)
   :definition (fn [_ form] (str (top form) "\n"))})
```
