# Lua

Use `:lua` for Lua scripts. Like Fennel, a function can close over locals
and return several values. Prefer Clothe's `defn`, `local`, `set!`, `get`
and `doseq`. A file-level `def` or `defn` is local to the chunk by
default. Use `:global` for callbacks the host looks up by name.

## Table of Contents

- [Tables and methods](#tables-and-methods)
- [Functions and callbacks](#functions-and-callbacks)
- [Iteration](#iteration)

## Tables and methods

Vectors create one-based tables. Map keys, including keywords, become
explicit table keys. A dot calls a plain function. A colon passes the
receiver as `self`. Write `(camera:Apply pitch)` for a direct call or
`(call (get-camera) :Apply pitch)` for a computed receiver. Only the
selector in `call` has this meaning. `(get camera :Apply)` indexes the
string key `"Apply"`.

```clojure input
;; input
(def angles [0 90 180])
(def camera {:pitch 0})
(set! camera.pitch (get angles 2))
(camera:Apply camera.pitch)
```
```lua output
-- output
local angles = {0, 90, 180}
local camera = {["pitch"] = 0}
camera.pitch = angles[2]
camera:Apply(camera.pitch)
```

## Functions and callbacks

Use `local` for a mutable binding and `(local :const x value)` for
an immutable binding on Lua 5.4 or later.

Write `(x, y)` as a function result or the value of a multiple assignment.
Lua returns the values separately. An explicit `(return x, y)` does the same.
Use `(return (pair))` to forward all results of a call.

```clojure input
;; input
(defn pair []
  (local [x y] (1, 2))
  (y, x))
(def [a b] (pair))
```
```lua output
-- output
local function pair()
  local x, y = 1, 2
  return y, x
end
local a, b = pair()
```

---

```clojure input
;; input
(defn :global check-swim []
  (local start (os.clock))
  (fn []
    (if (< (- (os.clock) start) 2) 1 6)))
```
```lua output
-- output
function check_swim()
  local start = os.clock()
  return function()
    if ((os.clock() - start) < 2) then
      return 1
    else
      return 6
    end
  end
end
```

## Iteration

```clojure input statement
;; input statement
(repeat (step) :until done)
```

```lua output
-- output
repeat
  step()
until done
```

`dotimes` counts from zero. `doseq` uses `ipairs` for a single value
binding. A vector captures results from an explicit iterator such as
`(pairs table)` or `(ipairs table)`. Lua has no native `continue`.

```clojure input
;; input
(doseq [[index angle] (ipairs angles) :when (> angle 0)]
  (print index angle))
```
```lua output
-- output
for index, angle in ipairs(angles) do
  if (angle > 0) then
    print(index, angle)
  end
end
```
