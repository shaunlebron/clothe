# Python

Use `:py` for Python 3 scripts. Hy's imports, unpacking and context managers
map directly to Python. Use `def` for module bindings and `set!` for both
initializing and reassigning locals. Python loops keep the enclosing scope.

```clojure implementation
;; implementation
(ns clothe.python
  (:require [clothe.common :as common]
            [clothe.compile :refer [*form* expr statement]]
            [clothe.scripts :as s]
            [clothe.syntax :refer [check]]
            [clojure.string :as str]))
```

## Table of Contents

- [Imports and calls](#imports-and-calls)
- [Sequences and comprehensions](#sequences-and-comprehensions)
- [Classes and assignments](#classes-and-assignments)
- [Resources and iteration](#resources-and-iteration)

## Imports and calls

Import one module per form, optionally with `:as` and an alias. A vector selects its names. In a call, a
keyword introduces a named argument. Use strings for positional string
arguments. A vector parameter supplies a default value.

```clojure input
;; input
(import pathlib [Path])
(import math)
(defn read-text [path [encoding "utf-8"]]
  (call (Path path) .read_text :encoding encoding))
```
```python output
# output
from pathlib import Path
import math
def read_text(path, encoding="utf-8"):
    return Path(path).read_text(encoding=encoding)
```

```clojure implementation
;; implementation
(defn import-module
  ([module] (str "import " (s/path module)))
  ([module items]
   (check (and (vector? items) (seq items)) "Expected imported names" *form*)
   (str "from " (s/path module) " import " (s/names items)))
  ([module marker alias]
   (check (= :as marker) "Expected import module :as alias" *form*)
   (str "import " (s/path module) " as " (s/id alias))))

(defn arguments [xs]
  (loop [[x value & more :as args] xs, parts []]
    (cond
      (empty? args) (str "(" (s/comma parts) ")")
      (keyword? x)
      (do (check (next args) "Missing keyword argument" *form*)
          (recur more (conj parts (str (s/id (symbol (name x))) "=" (expr value)))))
      :else (recur (next args) (conj parts (expr x))))))

(defn parameters [params]
  (check (vector? params) "Expected parameters" *form*)
  (s/comma (for [x params]
             (if (vector? x)
               (do (check (= 2 (count x)) "Expected [name default]" x)
                   (str (s/id (first x)) "=" (expr (second x))))
               (s/id x)))))

(defn suite [head text] (str head ":\n" (s/indent text)))

(defn function-text [& items]
  (let [[mods [n params & forms]] (split-with keyword? items)]
    (check (and (every? #{:async :classmethod} mods) (= (count mods) (count (set mods))))
           "Invalid function modifiers" *form*)
    (str (when (some #{:classmethod} mods) "@classmethod\n")
         (suite (str (when (some #{:async} mods) "async ") "def " (s/id n) "(" (parameters params) ")")
                (s/function-body forms)))))
```

## Sequences and comprehensions

Use native zero-based indices. The result of `py/slice` excludes the
upper bound. Use `nil` for an omitted endpoint. Comprehensions accept nested bindings
and `:when` filters. Vectors unpack results, including nested vectors
and a single `py/spread` rest target per level.

```clojure input
;; input
(defn positives [values]
  (py/list [x values :when (> x 0)] (* x x)))
```
```python output
# output
def positives(values):
    return [(x * x) for x in values if (x > 0)]
```

```clojure implementation
;; implementation
(defn binding-name [x]
  (if (vector? x)
    (do (check (seq x) "Expected binding names" *form*)
        (let [spread? #(and (seq? %) (= 'py/spread (first %)))]
          (check (<= (count (filter spread? x)) 1) "Multiple rest bindings" *form*)
          (str (s/comma
                 (for [n x]
                   (cond
                     (vector? n) (str "(" (binding-name n) ")")
                     (spread? n) (do (check (= 2 (count n)) "Expected rest name" n)
                                     (str "*" (s/id (second n))))
                     :else (s/id n))))
               (when (= 1 (count x)) ","))))
    (s/id x)))

(defn comprehension [open close binding value]
  (check (and (vector? binding) (seq binding) (even? (count binding))
              (not= :when (first binding))) "Expected comprehension bindings" *form*)
  (str open (expr value)
       (apply str (for [[x source] (partition 2 binding)]
                    (if (= :when x)
                      (str " if " (expr source))
                      (str " for " (binding-name x) " in " (expr source)))))
       close))

(defn slice-text [x start stop & step]
  (check (<= (count step) 1) "Expected at most one slice step" *form*)
  (str (expr x) "[" (str/join ":" (map #(when (some? %) (expr %)) (list* start stop step))) "]"))

(def expressions
  (merge s/expressions
    (select-keys common/expressions '[bit-and bit-or bit-shift-right])
    {'py/floor-div (common/binary "//")
     'py/is-not (common/binary "is not")
     'bit-xor (common/binary "^")
     'py/bind #(str "(" (s/id %1) " := " (expr %2) ")")
     'and (common/infix "and") 'or (common/infix "or")
     'not #(str "(not " (expr %) ")")
     'is (common/binary "is") 'in (common/binary "in") 'not-in (common/binary "not in")
     'if #(str "(" (expr %2) " if " (expr %1) " else " (expr %3) ")")
     'count #(str "len(" (expr %) ")")
     'str (fn [& xs]
            (if (seq xs)
              (str "(" (str/join " + " (map #(str "str(" (expr %) ")") xs)) ")")
              "\"\""))
     'tuple (fn [& xs] (str "(" (s/comma (map expr xs)) (when (= 1 (count xs)) ",") ")"))
     'fn (fn [params x] (str "(lambda " (parameters params) ": " (expr x) ")"))
     'await #(str "(await " (expr %) ")")
     'py/slice slice-text
     'py/list (partial comprehension "[" "]")
     'py/gen (partial comprehension "(" ")")
     'py/spread #(str "*" (expr %))
     'py/bytes (fn [x]
                 (check (string? x) "Expected a byte string" *form*)
                 (str "b" (pr-str x)))}))
```

## Classes and assignments

Use `defclass` with a vector of bases and ordinary method definitions.
The first parameter is explicit. Use `:classmethod` before the name
for a method bound to the class. In an expression, `py/bind` performs
Python's assignment expression. `py/floor-div` rounds down.

```clojure input
;; input
(defclass Scale []
  (defn :classmethod half [cls n] (py/floor-div n 2)))
```
```python output
# output
class Scale():
    @classmethod
    def half(cls, n):
        return (n // 2)
```

```clojure implementation
;; implementation
(defn class-text [n bases & methods]
  (check (vector? bases) "Expected class bases" *form*)
  (suite (str "class " (s/id n) (s/args bases)) (s/body methods)))
```

## Resources and iteration

```clojure input
;; input
(defn dimensions [path]
  (py/with [image (path.open "rb")]
    (set! [width height] (map int (call (image.readline) .split))))
  (tuple width height))
```
```python output
# output
def dimensions(path):
    with path.open("rb") as image:
        width, height = map(int, image.readline().split())
    return (width, height)
```

```clojure implementation
;; implementation
(defn assign [target & args]
  (if (and (vector? target) (= 1 (count args)))
    (s/local "" target (first args))
    (s/end (apply s/assignment target args))))

(defn with-resource [binding & forms]
  (check (and (vector? binding) (= 2 (count binding))) "Expected [name resource]" *form*)
  (suite (str "with " (expr (second binding)) " as " (s/id (first binding))) (s/body forms)))

(defn try-block [& xs]
  (let [[main handler cleanup] (s/clauses xs)
        [kind n & forms] handler]
    (str (suite "try" (s/body main))
         (when handler
           (str "\n" (suite (str "except " (s/path kind) " as " (s/id n)) (s/body forms))))
         (when cleanup (str "\n" (suite "finally" (s/body cleanup)))))))

(defn conditional [test yes no]
  (str (suite (str "if " (expr test)) (s/branch yes)) "\n" (suite "else" (s/branch no))))

(merge s/script
  {:id :py
   :comment "#"
   :boolean #(if % "True" "False")
   :arguments arguments
   :binding binding-name
   :literal (partial s/literal "None" "[" "]" #(str %1 ": " %2))
   :expressions expressions
   :module {'defclass class-text 'import import-module 'defn function-text 'def (partial s/local "")}
   :statements
   (merge s/statements
     {'set! assign
      'defn function-text
      'if conditional
      'when (fn [test & xs] (suite (str "if " (expr test)) (s/body xs)))
      'while (fn [test & xs] (suite (str "while " (expr test)) (s/body xs)))
      'py/with with-resource
      'import import-module
      'try try-block
      'raise #(str "raise " (expr %))
      'yield #(str "yield " (expr %))
      'continue (fn [] "continue")
      'dotimes (s/iteration #(suite (str "for " (s/id %1) " in range(" %2 ")") %3))
      'doseq (s/iteration #(suite (str "for " (binding-name %1) " in " %2) %3))})})
```
