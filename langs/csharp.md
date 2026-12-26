# C#

C# modules use `:cs`. Fields live in vectors, methods and nested types stay
in source order, and locals use `var`. Use `(const n: int 3)` for a typed
compile-time constant.
The return type follows the method name.

## Table of Contents

- [Attributes and numbers](#attributes-and-numbers)
- [Fields and parameters](#fields-and-parameters)
- [LINQ queries](#linq-queries)
- [Expressions](#expressions)
- [Statements](#statements)
- [Properties and methods](#properties-and-methods)
- [Modules](#modules)

## Attributes and numbers

`#[...]` attaches one C# attribute group to the following declaration or
parameter. Stacked groups retain their order. Attributes describe metadata
for any consumer, including Unity, analyzers and native interop. `#[Out]`
describes marshaling. Only the parameter mode `(out T)` requires `out` at
the call site.

## Fields and parameters

Declaration modifiers precede the name. A parameter takes at most one
passing mode after `:`, one of `ref`, `ref-readonly`, `in` and `out`.
Keep `:this`, `:scoped` and `:params` before the name. Adjacent names
can share a type. Use `=` for a single field initializer or parameter default.
In array types, each comma adds a dimension. Nest vectors for jagged arrays.

```clojure input
;; input
(defclass Sample
  [:readonly width height: int, pixels: [float,,]]
  #[(DllImport "Camera")]
  (:static :extern Read: void [#[In] data: [byte], frame: (out Frame)]))
```
```csharp output
// output
class Sample {
  readonly int width, height;
  float[,,] pixels;
  [DllImport("Camera")]
  static extern void Read([In] byte[] data, out Frame frame);
}
```

## LINQ queries

Use `for` to produce a query and `doseq` to run a loop. Each binding
introduces a `from` clause, optionally with a type after `:`. Each
`:when` filters the bindings in scope. The result expression supplies
`select`. Include `(using System.Linq)` for standard LINQ operators.

```clojure input expression
;; input expression
(for [team teams :when team.Active
      user team.Users :when user.Visible]
  user.Name)
```
```csharp output
// output
(from team in teams where team.Active from user in team.Users where user.Visible select user.Name)
```

Keep collection conversions explicit. C# expresses them as method calls.
The parentheses around a query let the next call operate on the whole result.

```clojure input expression
;; input expression
(-> (for [n: int, values :when (> n 0)] (* n n))
    (call .ToArray))
```
```csharp output
// output
(from int n in values where (n > 0) select (n * n)).ToArray()
```

## Expressions

Prefer `obj?.Name` and `(obj?.Refresh x)` when the receiver is a name.
Use `get` and `call` with a single selector for a computed receiver.
Use `get-in` or `call-in` for a path. Place `?` before an index for
conditional indexing. Use `??` to supply a fallback.

```clojure input expression
;; input expression
(get (as item.Operand MethodReference) ?.FullName)
```
```csharp output
// output
(item.Operand as MethodReference)?.FullName
```

---

```clojure input expression
;; input expression
(?? (call-in view [?.Rows ? i ?.Read] key) fallback)
```
```csharp output
// output
(view?.Rows?[i]?.Read(key) ?? fallback)
```

Repeated addition folds left, preserving the order of numeric operations and
string concatenation.

```clojure input expression
;; input expression
(+ "frame " id " ready")
```
```csharp output
// output
(("frame " + id) + " ready")
```

---

```clojure input expression
;; input expression
(FlexPrepare id (out frame))
```
```csharp output
// output
FlexPrepare(id, out frame)
```

## Statements

Write each C# conditional directive separately with `##(...)`. Use
`if` or `elif` with a condition and `else` or `endif` without one.

```clojure input statement
;; input statement
##(if DEBUG)
```
```csharp output
// output
#if DEBUG
```

Use `dotimes` for zero-based loops with a unit increment. C# evaluates
the bound on each iteration. Use `cs/for` for other starts, tests or steps.

```clojure input statement
;; input statement
(dotimes [i 6]
  (RenderFace i))
```
```csharp output
// output
for (int i = 0; (i < 6); i++) {
  RenderFace(i);
}
```

A `doseq` binding can infer its type or specify one with `:`.

```clojure input statement
;; input statement
(doseq [row rows
        :when row.Visible
        item: Item, row.Items]
  (Visit item))
```
```csharp output
// output
foreach (var row in rows) {
  if (row.Visible) {
    foreach (Item item in row.Items) {
      Visit(item);
    }
  }
}
```

---

```clojure input statement
;; input statement
(yield :return nil)
```
```csharp output
// output
yield return null;
```

## Properties and methods

A property accepts a getter expression alone or explicit `:get` and `:set`
clauses. A method starts with its modifiers or its name. Methods marked
`:abstract` or `:extern` end in a semicolon and cannot have a body.
Use `(declare :partial BeforeFaces: void [])` for a partial declaration.
The matching `(:partial BeforeFaces: void [])` has an empty implementation.

```clojure input
;; input
(defclass Camera
  (prop :public Enabled: bool :get player.enabled :set (set! player.enabled value))
  (:public Draw: void [frame: (ref-readonly Frame)] (Render frame)))
```
```csharp output
// output
class Camera {
  public bool Enabled { get { return player.enabled; } set { player.enabled = value; } }
  public void Draw(ref readonly Frame frame) {
    Render(frame);
  }
}
```

## Modules

```clojure input
;; input
(cs/namespace UnityFlex (defstruct Frame [:internal degrees pitch blend: float]))
```
```csharp output
// output
namespace UnityFlex {
  struct Frame {
    internal float degrees, pitch, blend;
  }
}
```
