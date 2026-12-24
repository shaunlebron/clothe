# Python

Use `:py` for Python 3 scripts. Hy's imports, unpacking and context managers
map directly to Python. Use `def` for module bindings and `set!` for both
initializing and reassigning locals. Python loops keep the enclosing scope.

```clojure implementation
;; implementation
(ns clothe.python
  (:require [clothe.common :as common]
            [clothe.compile :refer [*form* expr statement]]
            [clothe.reader :as reader]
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
arguments. A vector parameter supplies a default value. Prefix a name
with `*` for positional arguments or `**` for keyword arguments. Both
also work in parameter lists. Use `#*` to unpack a form and `#**` to unpack
a mapping in a call or dictionary.

```clojure input
;; input
(import pathlib [Path])
(import math)
(defn forward [f *args **opts] (f *args **opts))
(defn report [values] (print #*(map int values) #**(options)))
(defn read-text [path [encoding "utf-8"]]
  (call (Path path) .read_text :encoding encoding))
```
```python output
# output
from pathlib import Path
import math
def forward(f, *args, **opts):
  return f(*args, **opts)
def report(values):
  return print(*map(int, values), **options())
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

(defn read-symbol [_ x loc]
  (if-let [[_ stars operand] (re-matches #"(\*{1,2})([^*].*)" (str x))]
    (do (when (#{"nil" "true" "false"} operand)
          (reader/fail loc "Expected a name after * or **"))
        (with-meta (list (if (= stars "*") 'py/spread 'py/kwargs)
                         (with-meta (symbol operand) (update loc :col + (count stars))))
                   (assoc loc ::reader/prefix true)))
    (with-meta x loc)))

(defn spread? [x] (and (seq? x) (= 'py/spread (first x))))
(defn mapping? [x] (and (seq? x) (= 'py/kwargs (first x))))

(defn unpack [emit x]
  (check (= 2 (count x)) "Expected one unpacking operand" x)
  (str (if (mapping? x) "**" "*") (emit (second x))))

(defn argument [x]
  (if (mapping? x) (unpack expr x) (expr x)))

(defn arguments [xs]
  (loop [[x value & more :as args] xs, parts []]
    (cond
      (empty? args) (str "(" (s/comma parts) ")")
      (keyword? x)
      (do (check (next args) "Missing keyword argument" *form*)
          (recur more (conj parts (str (s/id (symbol (name x))) "=" (expr value)))))
      :else (recur (next args) (conj parts (argument x))))))

(defn parameters [params]
  (check (vector? params) "Expected parameters" *form*)
  (s/comma (for [x params]
             (cond
               (or (spread? x) (mapping? x)) (unpack s/id x)
               (vector? x) (do (check (= 2 (count x)) "Expected [name default]" x)
                               (str (s/id (first x)) "=" (expr (second x))))
               :else (s/id x)))))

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

Write `()` for an empty tuple, `(x,)` for a singleton and `(x, y)` for
a pair. A comma after the first form selects a tuple. Later commas in
calls are whitespace, so `(f x, y)` calls `f` with two arguments.
The explicit `(tuple x y)` form also works. In an explicit return,
`(return x, y)` emits `return x, y` and packs the same tuple as `(return (x, y))`.

Use native zero-based indices. Inside `#[...]`, write a slice as one
token, omitting any bound. The stop is exclusive. Separate dimensions
with spaces or commas. For a computed bound, use a standalone colon
between forms. Use a comma to separate a full slice from a computed
index. A trailing comma keeps a single index in a tuple.
Outside `#[...]`, `:end` is still a keyword. The older `py/slice` form
uses `nil` for an omitted endpoint.

```clojure input
;; input
(def prefix (get xs #[:end]))
(def backwards (get xs #[::-1]))
(def middle (get xs #[(inc i) : (- n 2)]))
(def block (get matrix #[: 1:4]))
(def column (get matrix #[: 0]))
(def prefix-at (get xs #[: (inc i)]))
(def column-at (get matrix #[:, (inc i)]))
(def row (get matrix #[i,]))
(def trimmed (get-in xs [#[1:] #[::2]]))
(set! xs #[start:stop] values)
```
```python output
# output
prefix = xs[:end]
backwards = xs[::-1]
middle = xs[(i + 1):(n - 2)]
block = matrix[:, 1:4]
column = matrix[:, 0]
prefix_at = xs[:(i + 1)]
column_at = matrix[:, (i + 1)]
row = matrix[i,]
trimmed = xs[1:][::2]
xs[start:stop] = values
```

Comprehensions accept nested bindings
and `:when` filters. Vectors unpack results, including nested vectors
and a single `*rest` target per level. Use `*items` in lists and `**options`
in dictionaries. A binding can also assign to an attribute (`obj.x`) or
a subscript (`get` or `get-in`). Each iteration updates that target.

Bare `for` emits a generator. Select a collection with `:list`, `:set` or
`:dict`. Give `:dict` a single-entry map or a mapping unpack such as `**m`.
Unpacking in the result of a comprehension requires Python 3.15 or newer.
Put `:async` before each binding that iterates an asynchronous source.
Unmarked bindings iterate synchronously. Use `:when` after either kind.
The older `py/list` and `py/gen` forms still work.

```clojure input
;; input
(defn positives [values]
  (for :list [x values :when (> x 0)] (* x x)))
(defn :async names [pages]
  (for :list [:async page pages user page] user.name))
(def projections (for :list [camera.fov angles] camera.projection))
(def samples (for :list [(get a 0) values] (get a 0)))
(def totals (for [row rows] (sum row)))
(def unique (for :set [row rows x row] x))
(def squares (for :dict [x values] {x (* x x)}))
(def merged (for :dict [m maps] **m))
(def flat (for :list [row rows] *row))
(def options {**defaults :width 1920})
(def [head *tail] [0 *values])
```
```python output
# output
def positives(values):
  return [(x * x) for x in values if (x > 0)]
async def names(pages):
  return [user.name async for page in pages for user in page]
projections = [camera.projection for camera.fov in angles]
samples = [a[0] for a[0] in values]
totals = (sum(row) for row in rows)
unique = {x for row in rows for x in row}
squares = {x: (x * x) for x in values}
merged = {**m for m in maps}
flat = [*row for row in rows]
options = {**defaults, "width": 1920}
head, *tail = [0, *values]
```

```clojure implementation
;; implementation
(defn binding-target [x]
  (if (vector? x)
    (do (check (seq x) "Expected binding names" *form*)
        (check (<= (count (filter spread? x)) 1) "Multiple rest bindings" *form*)
        (str (s/comma
               (for [n x]
                 (cond
                   (vector? n) (str "(" (binding-target n) ")")
                   (spread? n) (unpack s/assignment-target n)
                   :else (s/assignment-target n))))
             (when (= 1 (count x)) ",")))
    (s/assignment-target x)))

(defn read-dict [_ items loc]
  (if-not (some mapping? items)
    (reader/collection-value {} "{" items loc)
    (loop [[k v & more :as xs] items, entries []]
      (cond
        (empty? xs) {::entries entries}
        (mapping? k) (recur (next xs) (conj entries [k]))
        (empty? (next xs)) (reader/fail loc "Expected a value for each map key")
        :else (recur more (conj entries [k v]))))))

(defn entry [[k v]]
  (if (mapping? k) (unpack expr k) (str (expr k) ": " (expr v))))

(defn literal [x]
  (check (not (::subscript x)) "Use #[...] as a subscript" x)
  (if-let [entries (::entries x)]
    (str "{" (s/comma (map entry entries)) "}")
    (s/literal "None" "[" "]" #(str %1 ": " %2) x)))

(defn dict-result [x]
  (if (mapping? x)
    (unpack expr x)
    (do (check (and (map? x) (not (::entries x)) (= 1 (count x)))
               "Expected one dictionary entry or **mapping" *form*)
        (entry (first x)))))

(defn comprehension-clauses [bindings]
  (check (and (vector? bindings) (seq bindings) (not= :when (first bindings)))
         "Expected comprehension bindings" *form*)
  (loop [xs bindings, clauses []]
    (if (seq xs)
      (let [async? (= :async (first xs))
            [x source & more :as pair] (if async? (next xs) xs)]
        (check (next pair) "Expected a binding and source or a filter" *form*)
        (if (and (not async?) (= :when x))
          (recur more (conj clauses (str " if " (expr source))))
          (do (check (not (keyword? x)) "Expected a comprehension target" *form*)
              (recur more (conj clauses (str (if async? " async for " " for ")
                                             (binding-target x) " in " (expr source)))))))
      (apply str clauses))))

(defn comprehension [kind binding value]
  (let [[open close] (case kind
                       nil ["(" ")"]
                       :list ["[" "]"]
                       (:set :dict) ["{" "}"]
                       (check false "Unknown comprehension kind" *form*))]
    (str open (if (= :dict kind) (dict-result value) (expr value))
         (comprehension-clauses binding) close)))

(defn for-expression
  ([binding value] (comprehension nil binding value))
  ([kind binding value]
   (check (keyword? kind) "Expected a comprehension keyword" *form*)
   (comprehension kind binding value)))

(defn read-index [text loc read-atom]
  (if (or (str/starts-with? text "\"") (not (str/includes? text ":")))
    (read-atom text loc)
    (let [parts (str/split text #":" -1)]
      (when (> (count parts) 3) (reader/fail loc "Expected at most two slice colons"))
      (loop [[part & more] parts, col (:col loc), bounds []]
        (let [end (+ col (count part))
              bound (when (seq part) (read-atom part (assoc loc :col col :end-col end)))
              bounds (conj bounds bound)]
          (if more
            (recur more (inc end) bounds)
            {::slice bounds}))))))

(defn read-dimensions [items loc]
  (when (empty? items) (reader/fail loc "Expected a subscript"))
  (let [colon? #(= [nil nil] (::slice %))]
    (if (and (some seq? items) (some colon? items))
      (let [parts (cond-> items (colon? (peek items)) (conj nil))
            parts (if (colon? (first parts)) (into [nil] parts) parts)]
        (when-not (and (#{3 5} (count parts))
                       (every? colon? (take-nth 2 (rest parts)))
                       (not-any? ::slice (take-nth 2 parts)))
          (reader/fail loc "Expected computed slice bounds separated by colons"))
        [{::slice (take-nth 2 parts)}])
      items)))

(defn read-subscript [_ items loc]
  (loop [xs items, dimensions []]
    (let [[group tail] (split-with #(not= ::comma %) xs)
          result (into dimensions (read-dimensions (vec group) loc))]
      (if (next tail)
        (recur (next tail) result)
        {::subscript result ::trailing-comma? (boolean (seq tail))}))))

(defn slice-bounds [bounds]
  (str/join ":" (map #(when (some? %) (expr %)) bounds)))

(defn selector [owner step]
  (if-let [items (::subscript step)]
    (str owner "[" (s/comma (for [item items]
                              (if-let [bounds (::slice item)]
                                (slice-bounds bounds)
                                (expr item))))
         (when (::trailing-comma? step) ",") "]")
    (common/selector owner step)))

(defn slice-text [x start stop & step]
  (check (<= (count step) 1) "Expected at most one slice step" *form*)
  (str (expr x) "[" (slice-bounds (list* start stop step)) "]"))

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
     'for for-expression
     'py/list (partial comprehension :list)
     'py/gen (partial comprehension nil)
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
  (width, height))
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
(defn read-parens [_ items loc]
  (cond
    (empty? items) '(tuple)
    (and (= 'return (first items)) (= ::reader/comma (get items 2)))
    (if (= 3 (count items))
      (list 'return (list 'tuple (second items)))
      (list 'return (s/read-results (rest items) loc)))
    :else (reader/tuple-or-call items loc 1)))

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
   :binding binding-target
   :selector selector
   :prefixes {"#*" 'py/spread "#**" 'py/kwargs}
   :reader-errors {'py/spread "Use *items or #*(expression) to unpack an iterable"
                   'py/kwargs "Use **opts or #**(expression) to unpack a mapping"}
   :readers {:symbol read-symbol "{" read-dict
             "#[" read-subscript :group-atoms {"#[" read-index}
             "(" read-parens
             :group-commas {"#[" ::comma "(" ::reader/comma}}
   :literal literal
   :expressions expressions
   :module {'defclass class-text 'import import-module 'defn function-text 'def (partial s/local "")}
   :statements
   (merge s/statements
     {'set! assign
      'return s/return-results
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
      'doseq (s/iteration #(suite (str "for " (binding-target %1) " in " %2) %3))})})
```
