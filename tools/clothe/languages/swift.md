# Swift fragments

Swift uses [shared expressions](_common.md) with its own function signatures and control flow. It supports standalone fragments only.

```clojure implementation
;; implementation
(ns clothe.swift
  (:require [clothe.common :as common :refer [block]]
            [clothe.compile :refer [expr]]))
```

```clojure input
;; input
(defn twice :- int [x :- int] (+ x x))
```

```swift output
// output
func twice(_ x: Int) -> Int {
    return (x + x)
}
```

```clojure input statement
;; input statement
(if ready (draw) (clear))
```

```swift output
// output
if ready {
    draw()
} else {
    clear()
}
```

```clojure implementation
;; implementation
{:id :swift
 :identifier common/variable
 :call common/call
 :end ""
 :scope "do "
 :types '{void "Void" int "Int" double "Double" float "Float" bool "Bool"}
 :module {'defn common/function}
 :signature (fn [f result args] (str "func " f "(" args ") -> " result))
 :parameter (fn [x t] (str "_ " x ": " t))
 :local (fn [kind x t value] (str (name kind) " " x ": " t (when value (str " = " value))))

 :expressions common/expressions
 :statements
 (merge common/statements
        {'if (fn [test yes no]
               (str "if " (expr test) " " (block [yes]) " else " (block [no])))
         'when (fn [test & forms] (str "if " (expr test) " " (block forms)))
         'while (fn [test & forms] (str "while " (expr test) " " (block forms)))
         'dotimes (common/counted-loop
                    (fn [i _ n] (str "for " i " in Swift.stride(from: 0, to: " n ", by: 1)")))})}
```
