# Clothe proposal for declarative Clojure dialects

This is a design sketch. The forms, commands and support matrix are illustrative.

**Clothe could be a framework for defining Clojure dialects**, with CJC becoming its first dialect, and Sqwift becoming another.

The interesting opportunity is that we've already done a lot of the language design work in CJC. We know which forms translate naturally, which require semantic analysis, and where native language differences deserve their own syntax.

I'd try to make **the language definition itself readable as data**.

## 1. Define dialects by composition

Imagine opening `dialects/swift.edn` and being able to see almost everything Swift supports.

```clojure
{:dialect :swift
 :extension ".swift"

 :include
 [:core/expressions
  :core/bindings
  :core/control-flow
  :core/functions
  :core/collections
  :swift/optionals
  :swift/patterns
  :swift/protocols
  :swift/closures]

 :types
 {int    "Int"
  float  "Float"
  double "Double"
  bool   "Bool"
  void   "Void"}

 :syntax
 {:identifier :lower-camel
  :statement-end ""
  :type-position :after
  :type-separator ": "
  :immutable "let"
  :mutable "var"}}
```

And `dialects/csharp.edn`:

```clojure
{:dialect :csharp
 :extension ".cs"

 :include
 [:core/expressions
  :core/bindings
  :core/control-flow
  :core/functions
  :core/collections
  :dotnet/properties
  :dotnet/generics
  :dotnet/attributes
  :dotnet/linq]

 :types
 {int    "int"
  float  "float"
  double "double"
  bool   "bool"
  void   "void"}

 :syntax
 {:identifier :lower-camel
  :statement-end ";"
  :type-position :before}}
```

Likewise C, C++, Objective-C, Metal and GLSL could compose their own sets of features.

I'd favor composition over a dialect inheritance hierarchy. Objective-C++ is a particularly good example of why.

## 2. Make individual forms declarative

This is the part I'd be most excited about.

Each form could declare its grammar, where it's legal, its semantics, and how it's emitted.

For simple operators, the entire definition might be data.

```clojure
{+
 {:kind :infix
  :token "+"
  :args [:numeric :numeric]
  :result :promote
  :precedence 12}

 not=
 {:kind :infix
  :token "!="
  :args [:comparable :comparable]
  :result bool
  :precedence 9}

 not
 {:kind :prefix
  :token "!"
  :args [bool]
  :result bool}}
```

For something a little more interesting, here's a possible definition of `when`.

```clojure
{when
 {:context #{:statement}

  :grammar
  [condition :expr
   body      [:* :statement]]

  :check
  [[:expect condition bool]]

  :emit
  {:default ["if (" condition ") " [:block body]]
   :swift   ["if " condition " " [:block body]]}}}
```

Given:

```clojure
(when (> distance limit)
  (reset-camera))
```

**C**

```c
if (distance > limit) {
    reset_camera();
}
```

**Swift**

```swift
if distance > limit {
    resetCamera()
}
```

**C#**

```csharp
if (distance > limit) {
    ResetCamera();
}
```

The emitter would understand expressions, precedence, indentation, blocks, identifiers and statement termination. Each form only describes what is peculiar to that form.

## 3. Separate syntax from semantics

Some forms look similar across languages but have substantially different implementations.

Take our existing `dotimes`.

```clojure
(dotimes [i 4]
  (draw-face i))
```

We could define the form once.

```clojure
{dotimes
 {:context #{:statement}

  :grammar
  [bindings [:vector [:+ :index-bound]]
   body     [:* :statement]]

  :analyze :core/counted-loop

  :emit
  {:c       :loops/c-style
   :cpp     :loops/c-style
   :glsl    :loops/c-style
   :metal   :loops/c-style
   :csharp  :loops/c-style
   :swift   :loops/swift-range}}}
```

**C**

```c
for (int i = 0; i < 4; ++i) {
    draw_face(i);
}
```

**Swift**

```swift
for i in 0..<4 {
    drawFace(i)
}
```

**C#**

```csharp
for (int i = 0; i < 4; ++i) {
    DrawFace(i);
}
```

The analyzer handles scope, integer types, nested bindings, evaluation rules and validation. The selected emitter handles native syntax.

There are real semantic differences to account for here. For example, a negative upper bound produces zero iterations in the C loop, while constructing that Swift range can fail. The Swift implementation would need to handle that case or require a proven nonnegative bound.

That's why I'd keep arbitrary Babashka functions available as an escape hatch at every stage.

## 4. Support different spellings of the same construct

Looking at the existing Sqwift design, I don't think we should require every dialect to adopt CJC's exact spelling.

CJC currently has:

```clojure
(defn square :- double [x :- double]
  (* x x))
```

Sqwift proposes:

```clojure
(defn square [x :- Double :-> Double]
  (* x x))
```

Those could be two grammars producing the same underlying function representation.

```clojure
{:cjc/defn
 {:head defn
  :grammar
  [name   :identifier
   :-     :literal
   result :type
   params :parameters
   body   [:+ :form]]

  :analyze :core/function}

 :swift/defn
 {:head defn
  :grammar
  [name      :identifier
   signature :swift/signature
   body      [:+ :form]]

  :analyze :core/function}}
```

Likewise, CJC's `(var count 0)` and Sqwift's `^:var` bindings could both produce a mutable binding node.

This gives us freedom to make each dialect beautiful on its own terms while sharing compiler infrastructure.

## 5. Allow completely dialect-specific forms

Swift's `guard` is a lovely example from Sqwift.

```clojure
(guard :let window
       :else (return))
```

```swift
guard let window else { return }
```

Its definition might live entirely in `forms/swift/optionals.clj`.

```clojure
{guard
 {:context #{:statement}

  :grammar
  [conditions :swift/conditions
   :else      :literal
   failure    [:+ :statement]]

  :analyze :swift/guard
  :emit    :swift/guard}}
```

C# would get its own forms for properties, events, attributes, `using`, `async`, etc.

For example, a possible C# spelling:

```clojure
(defproperty ^:public Position :- Vector3
  :get
  :private-set)
```

```csharp
public Vector3 Position { get; private set; }
```

There would be no obligation to figure out what that means in C or GLSL.

## 6. Generate a language support matrix

One of the biggest benefits of declaring the language this way is that we could generate the syntax reference automatically.

An illustrative matrix might look like this.

| Form | C | C++ | Obj-C | GLSL | Swift | C# |
|---|:---:|:---:|:---:|:---:|:---:|:---:|
| `defn` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `let` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `dotimes` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `doseq` | | ✓ | | | ✓ | ✓ |
| `addr` | ✓ | ✓ | ✓ | | | |
| `deref` | ✓ | ✓ | ✓ | | | |
| `#[...]` | | | ✓ | | | |
| `guard` | | | | | ✓ | |
| `defproperty` | | | | | | ✓ |
| `async` | | | | | ✓ | ✓ |

We could even ask the compiler questions.

```sh
bb clothe forms swift
bb clothe describe dotimes
bb clothe compare c swift
bb clothe compare swift csharp
```

And provide much better compiler errors.

```text
camera.swift.clothe:24:5

  (addr position)
  ^^^^

  `addr` is unavailable in the Swift dialect.

  Supported by C, C++, Objective-C and Objective-C++.
```

This would also solve a problem in today's CJC, where we have to explicitly prevent unsupported special forms from accidentally falling through to native function calls.

## 7. Compiler architecture

I'd keep the pipeline fairly small.

```text
┌────────┐  resolve   ┌───────────┐  analyze  ┌─────────────┐  emit  ┌────────┐
│ Source │───────────▶│ Form case │──────────▶│ Typed nodes │───────▶│ Output │
└────────┘            └───────────┘           └─────────────┘        └────────┘
```

The important thing is that the dialect participates throughout the pipeline.

| Stage | Shared infrastructure | Dialect customization |
|---|---|---|
| Reader | Lists, symbols, vectors, metadata | `#[...]`, `#(...)`, literal syntax |
| Grammar | Matching, repetition, optional arguments | Signatures, patterns, declarations |
| Analysis | Scopes, bindings, control flow | Native types, ownership, overloads |
| Emission | Blocks, indentation, precedence | Native syntax and conventions |
| Validation | Diagnostics, source locations | Supported forms and restrictions |

I'd organize the implementation something like:

```text
clothe/
  reader.clj
  grammar.clj
  analyzer.clj
  emitter.clj
  dialect.clj

  dialects/
    c.edn
    cpp.edn
    objc.edn
    objcpp.edn
    glsl.edn
    metal.edn
    swift.edn
    csharp.edn

  forms/
    core/
      expressions.clj
      bindings.clj
      functions.clj
      control_flow.clj
    c/
      pointers.clj
      preprocessor.clj
    cpp/
      references.clj
      templates.clj
    objc/
      messages.clj
    swift/
      optionals.clj
      patterns.clj
    dotnet/
      properties.clj
      attributes.clj
```

## 8. What I'd change about CJC today

Looking at [compiler.clj](compiler.clj), we already have the beginnings of this architecture. The biggest limitation is that dialect knowledge is distributed throughout the compiler.

For instance, these are our current output definitions:

```clojure
{:h     [:c ".h" :c]
 :c     [:c ".c" :c]
 :cpp   [:c ".cpp" :cpp]
 :m     [:c ".m" :objc]
 :mm    [:c ".mm" :objcpp]
 :metal [:metal ".metal" :metal]
 :glsl  [:glsl ".glsl" :glsl]}
```

C, C++, Objective-C and Objective-C++ all collapse into the same `:c` target. Then the compiler relies on combinations of `native?`, `shader?`, `shared?`, `scalar-only?` and other conditions.

I'd separate three concepts that currently overlap.

| Concept | Example |
|---|---|
| **Dialect** | C++, Swift, C# |
| **Output format** | Header, implementation, shader snippet |
| **Feature set** | Pointers, closures, vector arithmetic, optional binding |

This would also make our existing shared projection math a natural consequence of the design.

```clojure
(ns flex.projection
  {:outputs [:h :glsl :swift :csharp]})
```

A shared module would have to satisfy every selected dialect's rules. Each dialect could then emit its own native implementation. Where semantics differ, we'd require an explicit compatible translation or reject the construct.

## 9. How declarative should we go?

I'd aim for three levels of extensibility.

| Level | How it's defined | Examples |
|---|---|---|
| 1 | Pure data | Operators, constants, primitive types |
| 2 | Grammar and emission templates | `when`, `while`, `return`, simple declarations |
| 3 | Named analyzer and emitter functions | `loop/recur`, Swift `guard`, Objective-C messages, complex types |

I'd resist building a declarative language powerful enough to express every compiler operation. We'd eventually be reinventing Clojure inside EDN.

Babashka is already an excellent language for implementing the difficult parts.

---

**My recommendation would be to prototype this inside CJC before renaming anything.** Extract the definitions for `when`, `dotimes`, `var` and `defn`, then introduce a minimal Swift dialect that can compile one of our real math functions. Require existing CJC output to remain byte-for-byte identical throughout.

That would test the design against both our accumulated CJC decisions and the existing Sqwift ideas.

The overarching philosophy I'd give Clothe is:

> **Clojure supplies the vocabulary and composition. Each host language supplies its semantics. Share forms wherever they mean the same thing.**

I think that preserves what makes CJC compelling while giving us a practical way to grow a whole family of dialects.
