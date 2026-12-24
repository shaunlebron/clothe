# Python

Use `:py` for Python 3 scripts. Hy's imports, unpacking and context managers
map directly to Python. Use `def` for module bindings and `set!` for both
initializing and reassigning locals. Python loops keep the enclosing scope.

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
