# Swift fragments

Swift uses [shared expressions](_common.md) with Sqwift syntax for calls, signatures and structs. It supports standalone fragments only.

```clojure implementation
;; implementation
(ns clothe.swift
  (:require [clojure.string :as str]
            [clothe.common :as common :refer [block braces identifier type-name]]
            [clothe.compile :refer [expr require-form]]
            [clothe.reader :as reader]))
```

## Table of Contents

- [Argument labels](#argument-labels)
- [Function signatures](#function-signatures)
- [Structs](#structs)
- [Control flow](#control-flow)

## Argument labels

Keywords label the following argument. The same rule covers constructors, ordinary functions and dotted method calls.

```clojure input expression
;; input expression
(cross.scaledWidth :by 2)
```

```swift output
// output
cross.scaledWidth(by: 2)
```

```clojure implementation
;; implementation
(defn label [k]
  (identifier (symbol (name k))))

(defn call [f args]
  (require-form (symbol? f) "Expected a function name" f)
  (loop [[x & more :as xs] (seq args), values []]
    (cond
      (empty? xs) (str (common/variable f) "(" (str/join ", " values) ")")
      (keyword? x)
      (do (require-form (seq more) "Expected a value after argument label" x)
          (recur (next more) (conj values (str (label x) ": " (expr (first more))))))
      :else (recur more (conj values (expr x))))))
```

## Function signatures

Sqwift signatures use the parameter name as the default label. Prefix a name with
`_` to omit its label or a keyword to change it. A final `:->` introduces the
result type. Omitting it declares a function without a result.

```clojure input
;; input
(defn square [_ x :- Int :-> Int] (* x x))
```

```swift output
// output
func square(_ x: Int) -> Int {
    return (x * x)
}
```

Clothe's existing result-first signatures keep their positional arguments.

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

```clojure implementation
;; implementation
(defn signature [params]
  (require-form (vector? params) "Expected a Swift signature vector" params)
  (loop [[x & more :as xs] (seq params), args []]
    (cond
      (empty? xs) [args nil]
      (= x :->)
      (do (require-form (= 1 (count more)) "Expected one result type after :->" params)
          [args (type-name (first more))])
      :else
      (let [prefix (cond (= x '_) "_ " (keyword? x) (str (label x) " "))
            [local sep t & tail] (if prefix more xs)]
        (require-form (and (= sep :-) t) "Expected parameter :- type" params)
        (recur tail (conj args (str prefix (identifier local) ": " (type-name t))))))))

(defn function [f params & forms]
  (if (= params :-)
    (apply common/function f params forms)
    (let [[args result] (signature params)]
      (str "func " (identifier f) "(" (str/join ", " args) ")"
           (when result (str " -> " result)) " "
           (braces (common/body forms (not (contains? #{nil "Void"} result))))))))
```

## Structs

The field vector declares stored properties. Use `^:var` on mutable fields and
`^:static` on method or computed property names. Swift supplies the memberwise
initializer. The optional `:-` header lists conformances.

```clojure input
;; input
(defstruct Cross :- Equatable [beamHalf :- CGFloat, beamY :- CGFloat]
  (prop width :- CGFloat (* 2 beamHalf))
  (scaledWidth [:by factor :- CGFloat :-> CGFloat] (* width factor))
  (^:static at [height :- CGFloat :-> Cross]
    (Cross :beamHalf (/ height 4) :beamY (/ height 2))))
```

```swift output
// output
struct Cross: Equatable {
    let beamHalf: CGFloat
    let beamY: CGFloat
    var width: CGFloat {
        return (2 * beamHalf)
    }
    func scaledWidth(by factor: CGFloat) -> CGFloat {
        return (width * factor)
    }
    static func at(height: CGFloat) -> Cross {
        return Cross(beamHalf: (height / 4), beamY: (height / 2))
    }
}
```

```clojure implementation
;; implementation
(defn metadata [annotation loc]
  (if (#{:static :var} annotation)
    {annotation true}
    (reader/fail loc "Expected ^:static or ^:var")))

(defn field [[x sep t]]
  (require-form (and (= sep :-) t (not (:static (meta x)))) "Expected stored field name :- type" x)
  (str (if (:var (meta x)) "var " "let ") (identifier x) ": " (type-name t)))

(defn member [form]
  (require-form (seq? form) "Expected a Swift member" form)
  (let [[head x sep t & body] form
        property? (and (= head 'prop) (not (vector? x)))
        id (if property? x head)]
    (require-form (not (:var (meta id))) "Use ^:var on stored fields" form)
    (str (when (:static (meta id)) "static ")
         (if property?
           (do (require-form (= sep :-) "Expected prop name :- type body" form)
               (str "var " (identifier x) ": " (type-name t) " " (braces (common/body body true))))
           (do (require-form (vector? x) "Expected a method signature" form)
               (apply function form))))))

(defn structure [id & items]
  (let [header? (= :- (first items))
        [protocols [fields & members]] (if header?
                                        (split-with #(or (symbol? %) (string? %)) (rest items))
                                        [nil items])]
    (require-form (or (not header?) (seq protocols)) "Expected a conformance after :-" id)
    (require-form (vector? fields) "Expected a stored field vector" id)
    (let [lines (concat (map field (partition-all 3 fields)) (map member members))]
      (str "struct " (identifier id)
           (when header? (str ": " (str/join ", " (map type-name protocols))))
           " " (if (seq lines) (braces (str/join "\n" lines)) "{}")))))
```

## Control flow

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
 :call call
 :end ""
 :scope "do "
 :types '{void "Void" int "Int" double "Double" float "Float" bool "Bool"}
 :metadata metadata
 :module {'defn function 'defstruct structure}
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
