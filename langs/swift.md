# Swift

Swift uses [shared expressions](_common.md) with Sqwift syntax for calls, signatures and structs. Use `#clothe {:langs [:swift]}` for a module or run `bb compile swift example.swift.clo` for a fragment.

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

---

```clojure input expression
;; input expression
(call (fetch) ?.refresh 1)
```

```swift output
// output
fetch()?.refresh(1)
```

---

```clojure input expression
;; input expression
(call-in app [?.controllers "main" ?.refresh] 1)
```

```swift output
// output
app?.controllers["main"]?.refresh(1)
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

By default a parameter without an explicit label uses its name at the call site.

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

To omit argument labels by default, start a module with
`#clothe {:langs [:swift] :opts {:swift {:auto-arg-labels? false}}}`.
This applies to functions, methods, initializers and protocol requirements.
Explicit labels take precedence. Write `:x x: Int` to keep the label `x`.
Closures and calls are unchanged.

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

---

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

---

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
`bb compile langs/swift.clj file.swift.clo` from the Clothe directory.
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
The Swift dialect does not provide a module loader or a Swift package build.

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

---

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
