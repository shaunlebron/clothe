# Swift fragments

Swift uses [shared expressions](_common.md) with Sqwift syntax for calls, signatures and structs. It supports standalone fragments only.

```clojure implementation
;; implementation
(ns clothe.swift
  (:require [clojure.string :as str]
            [clothe.common :as common :refer [block braces identifier type-name]]
            [clothe.compile :refer [expr require-form statement definition *form* *dialect*]]
            [clothe.reader :as reader]))
```

## Table of Contents

- [Types, values and bindings](#types-values-and-bindings)
- [Argument labels and access paths](#argument-labels-and-access-paths)
- [Function signatures](#function-signatures)
- [Closures and overloads](#closures-and-overloads)
- [Structs, classes and enums](#structs-classes-and-enums)
- [Patterns and iteration](#patterns-and-iteration)
- [Conditional queries](#conditional-queries)
- [Conditional compilation](#conditional-compilation)
- [Fragment emission](#fragment-emission)
  - [Control flow](#control-flow)

## Types, values and bindings

Use `\(...)` to interpolate a value or a Clothe expression. The parentheses
can enclose a call directly. Write `\((now))` for a call without arguments
and `\\(` for a literal backslash followed by a parenthesis.
Use `===` and `!==` for object identity and `is` for a type test.

```clojure input
;; input
(def message "Open \(host)? Total: \(+ subtotal tax)")
(when (and (=== current conn) (!== current old) (is value [String]))
  (show message))
```

```swift output
// output
let message = "Open \(host)? Total: \((subtotal + tax))"

if ((current === conn) && (current !== old) && (value is [String])) {
  show(message)
}
```

Use `(let x value)` for a constant and `(var x value)` for a variable.

A vector holds array elements and a map holds dictionary entries. Write
`(x, y)` for a tuple and `(:x x, :y y)` for a labeled tuple. The first
comma follows the first element, including its label. A later comma in
`(f x, y)` leaves the call intact. The explicit `tuple` form and quoted
literal tuples also work. A string in type position passes through as Swift type syntax.

```clojure input
;; input
(import Foundation)
(deftypealias Words (:breathIn String, :breathOut String))
(def words: {String Words} {})
(def points: [(Int, Int)] [(1, 2) (3, 4)])
(def :var language: String? nil)
(def ids: <Set Int> (<Set Int>))
```

```swift output
// output
import Foundation

typealias Words = (breathIn: String, breathOut: String)

let words: [String: Words] = [:]

let points: [(Int, Int)] = [(1, 2), (3, 4)]

var language: String? = nil

let ids: Set<Int> = Set<Int>()
```

```clojure implementation
;; implementation
(defn label [k]
  (identifier (symbol (name k))))

(defn labeled [emit items]
  (loop [[x & more :as xs] (seq items), values []]
    (cond
      (empty? xs) (str/join ", " values)
      (keyword? x)
      (do (require-form (and (not= :clothe/type x) (seq more)) "Expected a label and value" x)
          (recur (next more) (conj values (str (label x) ": " (emit (first more))))))
      :else (recur more (conj values (emit x))))))

(defn tuple [emit xs]
  (str "(" (labeled emit xs) ")"))

(def ^:dynamic *short?* false)

(defn variable [x]
  (let [s (str x)]
    (cond
      (str/includes? s "->") (common/variable x)
      (and *short?* (str/starts-with? s "%"))
      (let [[_ index suffix] (re-matches #"%(\d*)(.*)" s)]
        (str "$" (dec (if (empty? index) 1 (parse-long index))) suffix))
      :else
      (do (require-form (re-matches #"\.?[A-Za-z_][\w-]*[?!]?(?:\.(?:[A-Za-z_][\w-]*|\d+)[?!]?)*" s)
                        "Expected a Swift name or member chain" x)
          (str/replace s "-" "_")))))

(defn tuple-items [items]
  (if (= 'tuple (first items)) (rest items) items))

(defn read-parens [_ items loc]
  (let [size (if (keyword? (first items)) 2 1)
        form (if (and (#{'case 'match} (first items)) (not= ::reader/comma (second items)))
               (apply list items)
               (reader/tuple-or-call items loc size))]
    (when (and (= ::reader/comma (get items size)) (= size (count (rest form))))
      (reader/fail loc "Swift has no single-element tuples"))
    form))

(defn attribute? [x]
  (or (and (symbol? x) (str/starts-with? (str x) "@"))
      (and (seq? x) (= 'swift/attribute (first x)))))

;; Attach attributes in source order. Declaration keywords stay in the
;; sequence because Swift also uses keywords as external argument labels.
(defn read-items [items]
  (loop [[x & more :as xs] (seq items), attrs [], out []]
    (cond
      (empty? xs)
      (do (require-form (empty? attrs) "Expected a target after Swift attribute" (first attrs))
          out)
      (attribute? x) (recur more (conj attrs x) out)
      (or (empty? attrs) (keyword? x)) (recur more attrs (conj out x))
      :else
      (do (require-form (or (simple-symbol? x) (seq? x) (vector? x))
                        "Expected a Swift declaration or type after attribute" x)
          (recur more [] (conj out (vary-meta x assoc ::attributes attrs)))))))

(defn attribute [x]
  (if (symbol? x)
    (str x)
    (let [form (second x)
          [id & args] (when (seq? form) form)]
      (require-form (and (simple-symbol? id) (seq args)) "Expected @(name arguments ...)" x)
      (str "@" (identifier id) "("
           (if (= id 'available)
             (do (require-form (= 3 (count args)) "Expected @(available platform version *)" x)
                 (str (identifier (first args)) " " (expr (second args)) ", " (last args)))
             (labeled #(if (or (= '* %) (str/starts-with? (str %) "\\.")) (str %) (expr %)) args))
           ")"))))

(declare swift-type parameter-type)

(defn function-type [[_ marker result signature & extra :as form] parameter?]
  (let [params (when (vector? signature) signature)
        attrs (concat (::attributes (meta form)) (::attributes (meta signature)))
        [args effects] (split-with (complement keyword?) params)
        names (map attribute attrs)]
    (require-form (and params (= marker :clothe/type) result (empty? extra) (not-any? #{'->} params)
                       (contains? #{[] [:async] [:throws] [:async :throws]} (vec effects)))
                  "Expected (fn: result [types ...])" form)
    (when (some #{"@escaping" "@autoclosure"} names)
      (require-form parameter? "Expected a direct closure parameter" form))
    (when (some #{"@autoclosure"} names)
      (require-form (empty? args) "An autoclosure takes no arguments" form))
    (str (apply str (map #(str % " ") names))
         (tuple parameter-type args)
         (apply str (map #(str " " (name %)) effects))
         " -> " (swift-type result))))

(defn parameter-type [t]
  (cond
    (and (seq? t) (#{'inout 'consuming 'borrowing} (first t)))
    (do (require-form (= 2 (count t)) "Expected one parameter type" t)
        (str (first t) " " (swift-type (second t))))
    (and (seq? t) (= 'fn (first t))) (function-type t true)
    :else (swift-type t)))

(defn swift-type [t]
  (when (::attributes (meta t))
    (require-form (and (seq? t) (= 'fn (first t))) "Expected a function type after attribute" t))
  (cond
    (common/generic? t) (common/generic-text (variable (:base t)) swift-type (:args t))
    (string? t) t
    (vector? t)
    (do (require-form (= 1 (count t)) "Expected one array element type" t)
        (str "[" (swift-type (first t)) "]"))
    (and (map? t) (not (record? t)))
    (do (require-form (= 1 (count t)) "Expected one dictionary type pair" t)
        (let [[k v] (first t)] (str "[" (swift-type k) ": " (swift-type v) "]")))
    (seq? t)
    (case (first t)
      tuple (tuple swift-type (rest t))
      fn (function-type t false)
      (require-form false "Unknown Swift type form. Write tuple types as (Int, String)" t))
    (simple-symbol? t)
    (let [s (str t)]
      (if (re-find #"[?!]$" s)
        (str (swift-type (symbol (subs s 0 (dec (count s))))) (last s))
        (if (str/includes? s ".") (variable t) (type-name t))))
    :else (require-form false "Expected a Swift type" t)))

(defn literal [x]
  (cond
    (nil? x) "nil"
    (string? x) (pr-str x)
    (vector? x) (str "[" (str/join ", " (map expr x)) "]")
    (map? x) (str "[" (if (empty? x) ":"
                       (str/join ", " (for [[k v] x] (str (expr k) ": " (expr v))))) "]")
    :else (require-form false "Expected a Swift value" x)))

(defn interpolate [& parts]
  (str "\""
       (apply str
         (map-indexed
           (fn [i part]
             (if (even? i)
               (let [s (pr-str part)] (subs s 1 (dec (count s))))
               (str "\\(" (expr part) ")")))
           parts))
       "\""))

(defn quoted [x]
  (cond
    (seq? x) (tuple quoted (tuple-items x))
    (or (reader/numeric-literal? x) (boolean? x) (string? x) (nil? x)) (expr x)
    :else (require-form false "Expected literal tuple elements" x)))

(defn raw [s]
  (require-form (string? s) "Expected Swift source text" s)
  s)

(defn binding-name [x]
  (if (seq? x)
    (let [items (tuple-items x)]
      (require-form (and (seq items)
                         (not-any? #(:var (meta %)) items))
                    "Expected a tuple binding with mutability on the whole tuple" x)
      (tuple binding-name items))
    (identifier x)))

(defn bindings [pairs mode]
  (require-form (and (vector? pairs) (seq pairs)) "Expected Swift bindings" pairs)
  (loop [xs (seq pairs), lines []]
    (if (empty? xs)
      lines
      (let [flag? (= :var (first xs))
            [x & more] (if flag? (rest xs) xs)
            variable? (or (= mode :var) flag? (:var (meta pairs)) (:var (meta x)))
            typed? (= :clothe/type (first more))
            values (if typed? (drop 2 more) more)
            value (first values)]
        (require-form (not (and (= mode :let) variable?))
                      "Use var for mutable locals" x)
        (require-form (seq values) "Expected a binding initializer" x)
        (require-form (not (and (seq? x) (= '_ value))) "Tuple binding requires a source" x)
        (recur (next values)
               (conj lines
                     (str (if variable? "var " "let ")
                          (binding-name x)
                          (when typed? (str ": " (swift-type (second more))))
                          (when-not (= '_ value) (str " = " (expr value))))))))))

(defn single-binding [mode & items]
  (let [lines (bindings (vec items) mode)]
    (require-form (= 1 (count lines)) "Expected one binding" items)
    (first lines)))

(defn var-statement [& items]
  (cond
    (common/storage-group items) (apply common/var-statement items)
    (and (= :clothe/type (second items)) (= 3 (count items))) (apply single-binding :var (concat items ['_]))
    :else (apply single-binding :var items)))

(defn build-test [x]
  (cond
    (simple-symbol? x) (identifier x)
    (boolean? x) (str x)
    (and (seq? x) (#{'os 'arch 'canImport 'targetEnvironment 'hasFeature 'hasAttribute} (first x))
         (= 2 (count x)) (simple-symbol? (second x)))
    (str (first x) "(" (variable (second x)) ")")
    :else (require-form false "Expected a Swift build condition" x)))

(defn branch-forms [x]
  (if (and (seq? x) (= 'do (first x)))
    (do (require-form (next x) "Expected a build branch" x)
        (rest x))
    [x]))

(defn build-directive [emit flag & forms]
  (let [[yes no] (common/build-branches forms)
        branch #(emit (mapcat branch-forms %))]
    (str "#if " (common/build-condition build-test flag) "\n"
         (branch yes) "\n"
         (when no (str "#else\n" (branch no) "\n"))
         "#endif")))

(declare conditions)

(defn body [forms result?]
  (require-form (seq forms) "Expected a Swift body" forms)
  (let [tail (last forms)
        op (when (seq? tail) (first tail))]
    (str/join "\n"
      (concat (map statement (butlast forms))
              (cond
                (= op 'do) [(body (rest tail) result?)]
                (or (not result?) (#{'return 'match 'case} op)) [(statement tail)]
                (= op 'pp/if)
                [(binding [*form* tail] (apply build-directive #(body % true) (rest tail)))]
                (= op 'cond) [(body [(common/branches (rest tail))] true)]
                (and (= op 'if) (or (vector? (second tail))
                                    (some #(and (seq? %) (= 'return (first %))) (drop 2 tail))))
                (let [[_ test yes no] tail]
                  (require-form (= 4 (count tail)) "Expected two result branches" tail)
                  [(str "if " (conditions test) " " (braces (body [yes] true))
                        " else " (braces (body [no] true)))])
                :else [(str "return " (expr tail))])))))

```

## Argument labels and access paths

Keywords label the following argument. The same rule covers constructors, ordinary functions and dotted method calls.
Prefer `obj?.foo` and `(obj?.foo x)` for a named receiver. Use
`(get (fetch) ?.foo)` or `(call (fetch) ?.foo x)` for a computed receiver. A trailing dot marks an enum constructor.
`get`, `call` and `set!` take one selector. The `-in` variants take a path
with optional `?` and forced `!` steps. Only `call-in` permits those markers
after the final selector.

```clojure input expression
;; input expression
(cross.scaledWidth :by 2)
```

```swift output
// output
cross.scaledWidth(by: 2)
```

```clojure input expression
;; input expression
(call (fetch) ?.refresh 1)
```

```swift output
// output
fetch()?.refresh(1)
```

```clojure input expression
;; input expression
(call-in app [?.controllers "main" ?.refresh] 1)
```

```swift output
// output
app?.controllers["main"]?.refresh(1)
```

```clojure implementation
;; implementation
(defn path [root steps invoke?]
  (common/access-path root steps variable #{'? '!} invoke?))

(defn single-path [root x]
  (path root [x] false))

(defn constructor [head]
  (let [s (str head)
        base (subs s 0 (dec (count s)))]
    (str (when-not (str/includes? base ".") ".") (variable (symbol base)))))

(defn call [f args]
  (require-form (or (symbol? f) (common/generic? f)) "Expected a function name" f)
  (let [s (str f)]
    (cond
      (common/generic? f) (str (swift-type f) (tuple expr args))
      (str/starts-with? s ".")
      (throw (ex-info "Use call with a receiver and .method" {:form *form*}))
      (str/ends-with? s ".") (str (constructor f) (tuple expr args))
      :else (str (variable f) (tuple expr args)))))

(defn selector [method labels]
  (require-form (and (qualified-symbol? method) (vector? labels)) "Expected Type/method and labels" method)
  (str "#selector(" (identifier (symbol (namespace method))) "." (identifier (symbol (name method)))
       "(" (apply str (map #(str (if (keyword? %) (label %) (identifier %)) ":") labels)) "))"))

(def access
  {'get single-path
   'get-in (fn [x steps] (path x steps false))
   'call (fn [x step & args] (str (single-path x step) (tuple expr args)))
   'call-in (fn [x steps & args] (str (path x steps true) (tuple expr args)))
   'tuple (fn [& xs] (tuple expr xs))
   'quote quoted
   'selector selector
   'swift* raw
   '?? (common/binary "??")
   'as? (fn [v t] (str "(" (expr v) " as? " (swift-type t) ")"))
   'as! (fn [v t] (str "(" (expr v) " as! " (swift-type t) ")"))
   'try? (fn [x] (str "(try? " (expr x) ")"))
   'try! (fn [x] (str "(try! " (expr x) ")"))
   'await (fn [x] (str "(await " (expr x) ")"))
   'inout (fn [x] (str "&" (expr x)))})
```

## Function signatures

Keep external labels before the local parameter name. Put `inout`,
`borrowing` or `consuming` around a parameter type. Use `fn` for a
function type. Its attributes prefix the whole function type. Place
`:async` and `:throws` at the end of the parameter vector.

```clojure input
;; input
(defn register [_ handler: @escaping @Sendable (fn: Void [(inout Int) :async :throws])])
```

```swift output
// output
func register(_ handler: @escaping @Sendable (inout Int) async throws -> Void) {}
```

Sqwift signatures use the parameter name as the default label. Prefix a name with
`_` to omit its label or a keyword to change it. Put the result type after the
name of a function, method or protocol requirement. Omit it for no result.

Put `=` and a default expression after one parameter’s type in a function,
method or initializer. Declare that parameter separately from grouped names.
Closures and protocol requirements cannot declare defaults.

```clojure input
;; input
(defn square: Int [_ x: Int = 2] (* x x))
```

```swift output
// output
func square(_ x: Int = 2) -> Int {
  return (x * x)
}
```

A parameter without an explicit label uses its name at the call site.

```clojure input
;; input
(defn twice: int [x: int] (+ x x))
```

```swift output
// output
func twice(x: Int) -> Int {
  return (x + x)
}
```

```clojure implementation
;; implementation
(defn parameters [params context]
  (require-form (vector? params) "Expected a Swift signature vector" params)
  (require-form (not-any? #{'->} params) "Unexpected -> in Swift parameters" params)
  (loop [[x & more :as xs] (seq params), args []]
    (if (empty? xs)
      args
      (let [prefix (cond (= x '_) "_ " (keyword? x) (str (label x) " "))
            [names t tail] (common/typed-group (if prefix more xs))
            default? (= '= (first tail))]
        (require-form (not (and prefix (or (= context :closure) (next names))))
                      "Labels require an individual function parameter" params)
        (require-form (not-any? #{'_} names) "Expected a local parameter name" params)
        (when default?
          (require-form (and (= context :function) (not (next names)) (next tail))
                        "Expected a default value on one function parameter" params))
        (recur (if default? (nnext tail) tail)
               (into args (for [local names]
                            (str prefix (identifier local) ": " (parameter-type t)
                                 (when default? (str " = " (expr (second tail))))))))))))

(defn function [protocol? f & items]
  (let [typed? (= :clothe/type (first items))
        result (when typed? (swift-type (second items)))
        [params & forms] (if typed? (nnext items) items)
        args (parameters params (if protocol? :protocol :function))]
    (require-form (not= '-> (first forms)) "Put the result type after the function name" *form*)
    (require-form (or (not protocol?) (empty? forms)) "Protocol requirements have no body" *form*)
    (str "func " (identifier f) "(" (str/join ", " args) ")"
         (when result (str " -> " result))
         (when-not protocol?
           (str " " (if (and (empty? forms) (nil? result)) "{}"
                      (braces (body forms (not (contains? #{nil "Void" "()"} result))))))))))
```

## Closures and overloads

Write one `defn` per overload. Anonymous closures and function types put
the result type on `fn`, before any captures and parameters. Closure
parameters have no external labels. Swift supplies the positional names
`$0`, `$1` and so on for shorthand closures. A single expression
can return implicitly. Use `return` or an explicit result type for a closure
with several statements.

```clojure input
;; input
(defn answer: Int [] 42)
(defn answer: String [_ text: String] text)
(def doubled (numbers.map #(* % 2)))
(def addOne (fn: Int [x: Int] (+ x 1)))
```

```swift output
// output
func answer() -> Int {
  return 42
}

func answer(_ text: String) -> String {
  return text
}

let doubled = numbers.map({ ($0 * 2) })

let addOne = { (x: Int) -> Int in return (x + 1) }
```

Put `:captures` and a capture vector before the parameter vector. Use a
name for a strong capture, `[:weak name]` or `[:unowned name]` for a
non-owning capture. Keep `[]` for a closure with no parameters.

```clojure input expression
;; input expression
(fn :captures [[:weak self] prefix] [value]
  (self?.update prefix value))
```

```swift output
// output
{ [weak self, prefix] value in self?.update(prefix, value) }
```

```clojure implementation
;; implementation
(defn read-token [s loc]
  (cond
    (re-matches #"(?:\\\.[A-Za-z_][\w.]*|%(?:[1-9]\d*)?(?:\.\w+)*|[@~][A-Za-z_][\w-]*)" s)
    (with-meta (symbol s) loc)
    :else (reader/fail loc (str "Unexpected token " s))))

(defn read-short [_ items loc]
  (when (some #(and (seq? %) (= 'swift/short (first %))) (tree-seq coll? seq items))
    (reader/fail loc "Nested shorthand closures are unavailable"))
  (list 'swift/short (apply list items)))

(defn short-closure [form]
  (binding [*short?* true]
    (str "{ " (statement form) " }")))

(defn capture [entry]
  (if (vector? entry)
    (let [[mode id] entry]
      (require-form (and (= 2 (count entry)) (#{:unowned :weak} mode)) "Expected a capture mode and name" entry)
      (str (name mode) " " (identifier id)))
    (identifier entry)))

(defn emit-closure [result captures params forms]
  (let [typed? (or result (some keyword? params) (some #{'->} params))
        args (if typed? (parameters params :closure) (map identifier params))
        names (str/join ", " args)
        header (str (when (seq captures) (str "[" (str/join ", " (map capture captures)) "] "))
                    (if typed? (str "(" names ")") names)
                    (when result (str " -> " result)))
        item (first forms)
        lines (cond
                result (body forms (not (#{"Void" "()"} result)))
                (next forms) (body forms false)
                (and (seq? item) (get-in *dialect* [:statements (first item)])) (statement item)
                :else (expr item))]
    (let [prefix (when (seq header) (str " " (str/trim header) " in"))]
      (if (str/includes? lines "\n")
        (str "{" prefix (subs (braces lines) 1))
        (str "{" prefix " " lines " }")))))

(defn closure [& items]
  (let [typed? (= :clothe/type (first items))
        result (when typed? (swift-type (second items)))
        [head & tail :as signature] (if typed? (nnext items) items)
        [captures params & forms] (if (= :captures head) tail (cons nil signature))]
    (when (= :captures head)
      (require-form (and (vector? captures) (seq captures)) "Expected a nonempty capture vector" *form*))
    (require-form (and (vector? params) (seq forms)) "Expected closure parameters and body" *form*)
    (require-form (not= '-> (first forms)) "Put the result type on fn" *form*)
    (emit-closure result captures params forms)))
```

## Structs, classes and enums

Place Swift attributes before the declaration. The reader stores them in
order on the form. Modifiers like `:override` stay inside the declaration.

```clojure input
;; input
@MainActor
(defclass Canvas: NSView []
  @objc (:override draw [_ dirtyRect: NSRect]
    (super.draw dirtyRect)))
```

```swift output
// output
@MainActor class Canvas: NSView {
  @objc override func draw(_ dirtyRect: NSRect) {
    super.draw(dirtyRect)
  }
}
```

The same member declarations work in classes, structs and enums. The
experimental forms `defprotocol`, `extension` and `defactor` reuse this syntax.
Use `swift*` for observers, setters, subscripts and
other declarations without a dedicated form. [Cross](../test/prayer.swift.clo)
and [TouchesView](../test/touches.swift.clo) show native integration.

```clojure input
;; input
(defenum Reply [:case empty :case (message. :code Int :text String)])
```

```swift output
// output
enum Reply {
  case empty
  case message(code: Int, text: String)
}
```

The field vector declares stored properties. Use `:var` before a mutable field group, as in `[:var x y: Int]`, and
`:static` on method or computed property names. Swift supplies the memberwise
initializer. The optional `:` header lists conformances. Put `=` before a
stored property's initializer or an enum case's raw value. A name after
`=` is a value, so it cannot be mistaken for the next field.

```clojure input
;; input
(defstruct Sizes [:static height: Int = 10, :var width: Int = 5])
(defenum Mode: String [:case auto = "Auto", :case manual = "Manual"])
```

```swift output
// output
struct Sizes {
  static let height: Int = 10
  var width: Int = 5
}

enum Mode: String {
  case auto = "Auto"
  case manual = "Manual"
}
```

```clojure input
;; input
(defstruct Cross: Equatable [beamHalf beamY: CGFloat]
  (swift/prop width: CGFloat (* 2 beamHalf))
  (scaledWidth: CGFloat [:by factor: CGFloat] (* width factor))
  (:static at: Cross [height: CGFloat]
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

Use `swift/prop` for a property with a body. A shorthand getter returns its
last expression. Explicit `get` and `set` bodies can contain several statements.
To index a collection in a getter, write `(get (get items 0))`. The outer
`get` introduces the accessor. Protocol requirements use `:get` or `:get :set`.

Put `=` before an observed property's initial value. Use `willSet` and
`didSet` to observe writes. Setters and observers may name their argument
in a one-element vector. Stored fields can use `:weak :var` for a weak
reference and `:(private set) :var` for a private setter.

Write a modifier with an argument as `:(name argument)`. Setter visibility
accepts `private`, `fileprivate`, `internal`, `package` and `public`.
Use `:(unowned unsafe)` or `:(nonisolated unsafe)` for the corresponding
Swift modifiers. A space after the colon is optional. Only declaration
modifiers interpret the following list this way.

```clojure input
;; input
(defclass Meter [:(private set) :var count: Int = 0]
  (swift/prop value: Int = 0
    (didSet (set! count (+ count 1))))
  (swift/prop doubled: Int
    (get (* value 2))
    (set [amount]
      (set! value (/ amount 2)))))
```

```swift output
// output
class Meter {
  private(set) var count: Int = 0
  var value: Int = 0 {
    didSet {
      count = (count + 1)
    }
  }
  var doubled: Int {
    get {
      return (value * 2)
    }
    set(amount) {
      value = (amount / 2)
    }
  }
}
```

```clojure implementation
;; implementation
(defn metadata [annotation loc]
  (cond
    (#{:static :var :override :required :convenience :mutating} annotation) {annotation true}
    (and (symbol? annotation) (str/starts-with? (str annotation) "@")) {:attribute (str annotation)}
    (and (map? annotation) (contains? annotation :captures))
    (reader/fail loc "Use (fn :captures [...] [params] body)")
    (and (map? annotation) (every? #{:swift-attributes :objc :static :override :var} (keys annotation))
         (or (not (contains? annotation :swift-attributes))
             (and (vector? (:swift-attributes annotation))
                  (every? string? (:swift-attributes annotation))))) annotation
    :else (reader/fail loc "Expected Swift modifiers or an attribute")))

(def modifier-order
  [:private :fileprivate :internal :package :public :open ::setter :final :override
   :required :convenience :static :mutating ::isolation :weak ::ownership])

(defn modifier-argument [form]
  (require-form (and (seq? form) (= 2 (count form))) "Expected :(modifier argument)" form)
  (let [[id arg] form]
    (cond
      (and (#{'private 'fileprivate 'internal 'package 'public} id) (= 'set arg)) ::setter
      (= '(unowned unsafe) form) ::ownership
      (= '(nonisolated unsafe) form) ::isolation
      :else (require-form false "Unknown Swift modifier or argument" form))))

(defn split-modifiers [items]
  (loop [[x & more :as xs] (seq items), flags {}]
    (cond
      (= x :clothe/type)
      (let [form (first more)
            k (modifier-argument form)]
        (require-form (not (contains? flags k)) "Duplicate Swift modifier" form)
        (recur (next more) (cond-> (assoc flags k form)
                             (::attributes (meta form))
                             (update ::attributes concat (::attributes (meta form))))))

      (keyword? x)
      (do (require-form (or (= :var x) (some #{x} modifier-order)) "Unknown Swift modifier" x)
          (recur more (assoc flags x true)))

      :else [flags xs])))

(defn declaration-items [items]
  (let [[flags [id & tail]] (split-modifiers items)]
    (require-form (simple-symbol? id) "Expected a Swift declaration name" items)
    (require-form (not (or (:weak flags) (::ownership flags))) "Expected a stored field" items)
    (cons (vary-meta id merge flags) tail)))

(defn modifiers [form id]
  (let [attrs (merge (meta form) (meta id))]
    (str (apply str (for [x (concat (::attributes (meta form)) (::attributes (meta id)))]
                      (str (attribute x) " ")))
         (apply str (map #(str % " ") (:swift-attributes attrs)))
         (when (:objc attrs) "@objc ")
         (when-let [attr (:attribute attrs)] (str attr " "))
         (apply str (for [k modifier-order :let [value (attrs k)] :when value]
                      (if (seq? value)
                        (str (first value) "(" (second value) ") ")
                        (str (name k) " ")))))))

(defn stored-fields [fields]
  (loop [xs (seq fields), lines []]
    (if xs
      (let [[flags rest-fields] (split-modifiers xs)
            [names t tail] (common/typed-group rest-fields)
            init? (= '= (first tail))]
        (when (or (:weak flags) (::setter flags))
          (require-form (:var flags) "Weak references and setter modifiers require :var" xs))
        (require-form (not (and (:weak flags) (::ownership flags))) "Conflicting ownership modifiers" xs)
        (when init?
          (require-form (and (not (next names)) (next tail)) "Expected one initialized field" xs))
        (recur (if init? (nnext tail) tail)
               (into lines
                 (for [x names]
                   (let [id (vary-meta x merge flags)]
                     (require-form (not (:static (meta x))) "Use :static before the field name" x)
                     (str (modifiers nil id)
                          (if (:var (meta id)) "var " "let ")
                          (identifier id) ": " (swift-type t)
                          (when init? (str " = " (expr (second tail))))))))))
      lines)))

(defn constructor? [form]
  (and (seq? form) (symbol? (first form)) (str/ends-with? (str (first form)) ".")))

(defn enum-cases [items]
  (loop [[directive id & more :as xs] (seq items), lines []]
    (if (empty? xs)
      lines
      (let [value? (= '= (first more))
            payload? (constructor? id)]
        (require-form (and (= directive :case) (not (and value? payload?))) "Expected :case and a case declaration" xs)
        (when value? (require-form (next more) "Expected an enum raw value after =" xs))
        (recur (if value? (nnext more) more)
               (conj lines
                     (str "case "
                          (if payload?
                            (str (identifier (symbol (str/replace (str (first id)) #"\.$" "")))
                                 (tuple swift-type (rest id)))
                            (identifier id))
                          (when value? (str " = " (expr (second more)))))))))))

(defn alias-decl [id t]
  (str "typealias " (identifier id) " = " (swift-type t)))

(declare container)

(defn accessor [[op & forms :as form]]
  (let [named? (and (not= 'get op) (vector? (first forms)))
        arg (when named? (first forms))]
    (when named?
      (require-form (and (= 1 (count arg)) (simple-symbol? (first arg)))
                    "Expected one accessor parameter" form))
    (str op (when named? (str "(" (identifier (first arg)) ")")) " "
         (braces (body (if named? (next forms) forms) (= 'get op))))))

(defn property-body [protocol? forms]
  (let [init? (= '= (first forms))
        clauses (if init? (nnext forms) forms)
        ops (mapv #(when (seq? %) (first %)) clauses)]
    (cond
      protocol?
      (do (require-form (#{[:get] [:get :set]} (vec forms)) "Expected property accessors" *form*)
          (str " { " (str/join " " (map name forms)) " }"))

      (or init? (some #{'get 'set 'willSet 'didSet} ops))
      (do (require-form (or (and (not init?) (#{'[get] '[get set] '[set get]} ops))
                            (#{'[willSet] '[didSet] '[willSet didSet] '[didSet willSet]} ops))
                        "Expected a getter with optional setter, or property observers" *form*)
          (str (when init? (str " = " (expr (second forms))))
               " " (braces (str/join "\n" (map accessor clauses)))))

      :else (str " " (braces (body forms true))))))

(defn member-code [protocol? form]
  (require-form (seq? form) "Expected a Swift member" form)
  (let [property? (= 'swift/prop (first form))
        [head x sep :as items] (declaration-items (if property? (rest form) form))
        form (with-meta items (meta form))]
    (require-form (or property? (not (::setter (meta head)))) "Expected a property for setter visibility" form)
    (require-form (not (:var (meta head))) "Use :var on stored fields" form)
    (str (modifiers form head)
         (cond
           property?
           (do (require-form (= x :clothe/type) "Expected swift/prop name: type body" form)
               (str "var " (identifier head) ": " (swift-type sep)
                    (property-body protocol? (drop 3 form))))
           (= head 'swift*) (apply raw (rest form))
           (and (#{'struct 'class 'enum} head) (not (vector? x))) (apply container form)
           (= head 'typealias) (apply alias-decl (rest form))
           (= head 'deinit)
           (do (require-form (= [] x) "Expected deinit []" form) (str "deinit " (block (nnext form))))
           (#{'init 'init? 'init!} head)
           (let [args (parameters x (if protocol? :protocol :function))]
             (require-form (not= '-> sep) "Initializer has no result annotation" form)
             (str head "(" (str/join ", " args) ")" (when-not protocol? (str " " (block (nnext form))))))
           :else (apply function protocol? form)))))

(defn member [protocol? form]
  (if (and (seq? form) (#{'pp/when 'pp/if} (first form)))
    (binding [*form* form]
      (apply build-directive #(str/join "\n" (map (partial member protocol?) %)) (rest form)))
    (member-code protocol? form)))

(defn container [kind id & items]
  (let [header? (= :clothe/type (first items))
        [protocols tail] (if header?
                           (split-with #(or (symbol? %) (string? %)) (rest items))
                           [nil items])
        [fields & members] (if (#{'protocol 'extension} kind) (cons [] tail) tail)]
    (require-form (or (not header?) (seq protocols)) "Expected a conformance after :" id)
    (require-form (vector? fields) "Expected a field or enum case vector" id)
    (let [lines (concat (if (= kind 'enum) (enum-cases fields) (stored-fields fields))
                        (map #(member (= kind 'protocol) %) members))]
      (str kind " " (identifier id)
           (when header? (str ": " (str/join ", " (map swift-type protocols))))
           " " (if (seq lines) (braces (str/join "\n" lines)) "{}")))))

(defn declaration [emit]
  (fn [& items]
    (let [[id & tail] (declaration-items items)]
      (when (::setter (meta id))
        (require-form (and (= 'def (first *form*)) (:var (meta id))) "Expected a mutable binding" id))
      (require-form (or (= 'def (first *form*)) (not (:var (meta id))))
                    "Use :var on a binding" id)
      (str (modifiers *form* id) (apply emit id tail)))))
```

## Patterns and iteration

Patterns bind names with `let`. A trailing dot marks an enum constructor.
In a `match` pattern, `~name` compares an existing value. A type after `:`
tests the value at the start of a pattern or casts the preceding pattern.

```clojure input statement
;; input statement
(doseq [:case (message. code text) replies :when (= code 200)]
  (print text))
```

```swift output
// output
for case .message(let code, let text) in replies where (code == 200) {
  print(text)
}
```

In `case` and `match`, separate alternatives with commas. Patterns in the
same arm must bind the same names with matching types.

```clojure input statement
;; input statement
(match point (~expected y), (~fallback y) (print y) (print "Other"))
```

```swift output
// output
switch point {
case (expected, let y), (fallback, let y): print(y)
default: print("Other")
}
```

```clojure implementation
;; implementation
(declare take-pattern)

(defn pattern-elements [items existing?]
  (loop [[x & more :as xs] (seq items), out []]
    (if (empty? xs)
      (str "(" (str/join ", " out) ")")
      (let [label? (and (keyword? x) (not= :clothe/type x))
            [part tail] (take-pattern (if label? more xs) existing?)]
        (recur tail (conj out (str (when label? (str (label x) ": ")) part)))))))

(defn pattern [x existing?]
  (require-form (not (:var (meta x))) "Pattern captures are immutable" x)
  (cond
    (constructor? x) (str (constructor (first x)) (pattern-elements (rest x) existing?))
    (and (seq? x) (not= 'swift* (first x))) (pattern-elements (tuple-items x) existing?)
    (= x '_) "_"
    (and existing? (symbol? x) (str/starts-with? (str x) "~")) (identifier (symbol (subs (str x) 1)))
    (and (symbol? x) (not (str/includes? (str x) "."))) (str "let " (identifier x))
    :else (expr x)))

(defn take-pattern [[x & more :as xs] existing?]
  (require-form (seq xs) "Expected a pattern" xs)
  (cond
    (= x :clothe/type) [(str "is " (swift-type (first more))) (next more)]
    (= :clothe/type (first more)) [(str (pattern x existing?) " as " (swift-type (second more))) (nnext more)]
    :else [(pattern x existing?) more]))

(defn iteration [query & forms]
  (require-form (and (vector? query) (seq query)) "Expected doseq bindings" *form*)
  (let [[p [source & tail :as items]]
        (cond
          (= :case (first query))
          (let [[pattern more] (take-pattern (rest query) false)]
            [(str "case " pattern) more])

          (= :clothe/type (second query))
          [(str (binding-name (first query)) ": " (swift-type (nth query 2 nil))) (drop 3 query)]

          :else [(binding-name (first query)) (rest query)])
        where? (and (= :when (first tail)) (= 2 (count tail)))]
    (require-form (seq items) "Expected a sequence" query)
    (str "for " p " in " (expr source)
         (when where? (str " where " (expr (second tail)))) " "
         (block (common/iteration-body (when-not where? tail) forms)))))

(defn switch [matching? subject & clauses]
  (let [take-one (if matching? #(take-pattern % true) #(vector (expr (first %)) (next %)))
        arms (common/switch-arms clauses take-one)]
    (require-form (seq arms) "Expected switch clauses" subject)
    (str "switch " (expr subject) " {\n"
         (str/join "\n" (for [[labels form] arms]
                          (str (if labels (str "case " (str/join ", " labels)) "default")
                               ": " (statement form))))
         "\n}")))
```

## Conditional queries

Guards use flat conditions up to `:else`. Other conditionals take one expression
or a query vector. Each section preserves the visibility of earlier bindings.

```clojure input statement
;; input statement
(guard :let window [screen window.screen] :when screen.isVisible :else (return))
```

```swift output
// output
guard let window, let screen = window.screen, screen.isVisible else {
  return
}
```

```clojure input statement
;; input statement
(when [:case text: String item :when (not text.isEmpty)]
  (print text))
```

```swift output
// output
if case let text as String = item, (!text.isEmpty) {
  print(text)
}
```

```clojure implementation
;; implementation
(def directives #{:let :var :case :when})

(defn section [mode items]
  (require-form (seq items) "Expected a nonempty query section" mode)
  (case mode
    :when (map expr items)
    :case (let [[p tail] (take-pattern items false)]
            (require-form (= 1 (count tail)) "Expected one source after the pattern" items)
            [(str "case " p " = " (expr (first tail)))])
    (:let :var)
    (mapcat (fn [x]
              (if (vector? x)
                (bindings x mode)
                (do (require-form (simple-symbol? x) "Expected a binding name or vector" x)
                    (bindings [x '_] mode))))
            items)))

(defn conditions [test]
  (if-not (vector? test)
    (expr test)
    (do (require-form (seq test) "Empty conditional query" test)
        (loop [[x & more :as xs] (seq test), parts []]
          (if (empty? xs)
            (str/join ", " parts)
            (let [mode (or (directives x) :when)
                  [items tail] (split-with (complement directives) (if (directives x) more xs))]
              (recur tail (into parts (section mode items)))))))))

(defn guard [& items]
  (let [[checks [_ & forms]] (split-with #(not= :else %) items)]
    (require-form (not (vector? (first checks))) "Guard takes flat conditions" items)
    (require-form (and (seq forms) (not-any? #{:else} forms)) "Expected guard conditions :else body" items)
    (str "guard " (conditions (vec checks)) " else " (block forms))))

(defn conditional [test yes & no]
  (require-form (<= (count no) 1) "Expected one optional else branch" no)
  (str "if " (conditions test) " " (block [yes])
       (when (seq no)
         (let [other (first no)]
           (str " else " (if (and (seq? other) (#{'if 'when} (first other)))
                           (statement other)
                           (block no)))))))
```

## Conditional compilation

Use `##(if ...)` for two alternatives and `##(when ...)` for one or more
forms. Group a branch with `do`. Indent two spaces from the opening `(`.
These directives work at file scope, among members and in function bodies.
Swift selects the branch at compile time. `#(...)` still reads a closure.

Combine flags with `and`, `or` and `not`. Swift also accepts `os`, `arch`,
`canImport`, `targetEnvironment`, `hasFeature` and `hasAttribute` tests.

```clojure input
;; input
##(when (canImport UIKit)
    (import UIKit))
(defn verbose: Bool []
  ##(if (or DEBUG (targetEnvironment simulator))
      true
      false))
```

```swift output
// output
#if canImport(UIKit)
import UIKit
#endif

func verbose() -> Bool {
  #if (DEBUG || targetEnvironment(simulator))
  return true
  #else
  return false
  #endif
}
```

## Fragment emission

Top-level Swift code may mix declarations and statements. Compile a file with
`bb compile languages/swift.md file.swift.clo` from the Clothe directory.
Write `@objc (:override draw [_ rect: NSRect] ...)` for an attributed method. Use `@(name args...)`
for attributes with arguments. The reader attaches consecutive attributes
to the next form in source order.
For example, `@(available iOS 17.0 *) @discardableResult (defn start: Bool [] true)`
emits both attributes before the function. The target Swift compiler checks availability, types and overloads.

A simple expression `if` emits a ternary. Conditional queries work in
statements and in the final `if` or `cond` of a result-bearing function.
Use explicit `return` in `case` and `match` arms that exit a function.
Nested query expressions and arbitrary switch expressions have no settled
lowering. Use raw Swift for generic constraints and advanced switch clauses.
This file does not provide a module loader or a Swift package build.

### Control flow

```clojure input statement
;; input statement
(repeat (step) :while ready)
```

```swift output
// output
repeat {
  step()
} while ready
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
(defn if-value [test yes no]
  (require-form (not (vector? test)) "Use a query in a statement or function result" test)
  ((common/expressions 'if) test yes no))

(defn fragment [forms]
  (str (str/join "\n\n"
         (for [form forms]
           (cond
             (not (seq? form)) (expr form)
             (get-in *dialect* [:module (first form)]) (definition form)
             (and (#{'if 'cond} (first form))
                  (some (complement seq?) (if (= 'if (first form))
                                            (drop 2 form)
                                            (take-nth 2 (drop 2 form))))) (expr form)
             :else (statement form))))
       "\n"))

(def module-directive (partial build-directive #(str/trim-newline (fragment %))))
(def statement-directive (partial build-directive #(body % false)))

{:id :swift
 :typed? true
 :identifier variable
 :literal literal
 :generic-type swift-type
 :readers {:items read-items :generic common/read-generic :token read-token
           "(" read-parens :group-commas {"(" ::reader/comma}
           :interpolation (fn [_ parts _] (cons 'swift/interpolate parts))
           "#(" read-short "##(" common/read-directive}
 :reader-errors {"pp" "Write a build condition as ##(...)" 'swift/interpolate "Use string interpolation"}
 :prefixes {"'" 'quote "@" 'swift/attribute}
 :metadata-target? #(or (simple-symbol? %) (seq? %) (vector? %))
 :call call
 :end ""
 :scope "do "
 :types '{void "Void" int "Int" double "Double" float "Float" bool "Bool"}
 :metadata metadata
 :fragment fragment
 :module {'pp/if module-directive 'pp/when module-directive
          'import (fn [id] (str "import " (variable id)))
          'def (declaration (partial single-binding :def))
          'swift* raw
          'deftypealias (declaration alias-decl)
          'defn (declaration (partial function false))
          'defstruct (declaration (partial container 'struct))
          'defclass (declaration (partial container 'class))
          'defenum (declaration (partial container 'enum))
          'defprotocol (declaration (partial container 'protocol))
          'defactor (declaration (partial container 'actor))
          'extension (declaration (partial container 'extension))}
 :local (fn [kind x t value] (str (name kind) " " x ": " t (when value (str " = " value))))

 :expressions (merge common/expressions access
                {'fn closure 'swift/short short-closure 'if if-value
                 'swift/interpolate interpolate
                 '=== (common/binary "===") '!== (common/binary "!==")
                 'is (fn [x t] (str "(" (expr x) " is " (swift-type t) ")"))})
 :statements
 (merge common/statements
        {'pp/if statement-directive 'pp/when statement-directive
         'let (partial single-binding :let)
         'var var-statement
         'if conditional
         'when (fn [test & forms] (str "if " (conditions test) " " (block forms)))
         'repeat (common/post-test :while
                   (fn [forms test] (str "repeat " (block forms) " while " (expr test))))
         'while (fn [test & forms] (str "while " (conditions test) " " (block forms)))
         'guard guard
         'doseq iteration
         'case (partial switch false)
         'match (partial switch true)
         'defer (fn [& forms] (str "defer " (block forms)))
         'dotimes (common/counted-loop
                    (fn [i _ n] (str "for " i " in Swift.stride(from: 0, to: " n ", by: 1)")))})}
```
