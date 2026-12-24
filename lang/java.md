# Java

Use `:java` for a Java source file. In `Meter.java.clo` start with
`(ns Meter.java {:outputs [:java]})` and run `bb compile Meter.java.clo build`.
Use `(package demo)` to set the Java package independently of the Clothe
namespace. Keep the filename’s capitalization in sync with the public type.
For a fragment without `ns`, run `bb compile java fragment.java.clo`.

## Table of Contents

- [Annotations and types](#annotations-and-types)
- [Expressions and callbacks](#expressions-and-callbacks)
- [Control flow](#control-flow)
- [Classes and interfaces](#classes-and-interfaces)
- [Packages and imports](#packages-and-imports)

## Annotations and types

Stack annotations before the declaration. Use `@Override` for a marker
and `@(SuppressWarnings "deprecation")` for arguments. Field and parameter
annotations precede the name and its modifiers. Use `<Map String [byte]>`
for a generic type, `[int]` for an array and `<Class ?>` for a wildcard.

## Expressions and callbacks

Use a dotted name for a direct call. Use `call` with a leading dot for a
computed receiver. A method reference can use `this::accept` or
`(java/ref (getSink) accept)`. A lambda with a single expression returns
that expression. Use `do` for a statement body or omit the body for a no-op.

```clojure input expression
;; input expression
(call (new Thread (fn [] (drain queue)) "worker") .start)
```

```java output
// output
new Thread(() -> drain(queue), "worker").start()
```

Write `nil` for Java’s `null`, `(char "/")` for a character and
`(cast value : long)` for a cast. Numeric tokens retain underscores,
radix and suffixes such as `10_000`, `0x80L` and `0.35f`.

Use `(new <HashMap>)` to infer type arguments. Keep `(new HashMap)` for
a raw constructor and `(new <HashMap String Integer>)` for explicit
arguments. Only `new` and `new-proxy` accept a generic without arguments.

```clojure input expression
;; input expression
(new <HashMap> 16)
```

```java output
// output
new HashMap<>(16)
```

Use `(new Foo x y)` for an ordinary constructor call. Use
`(new-proxy Foo [x y] ...)` when the expression also defines an anonymous
class. Like Clojure’s `proxy`, the form groups constructor arguments in a
vector so the fields and methods can follow directly, as in `defclass`.
Even an empty `[]` marks the boundary. The first member can be a field or
an unannotated method, so `@Override` alone cannot signal where the body
begins. This replaces the old `:body` marker.

```clojure input expression
;; input expression
(new-proxy Runnable []
  @Override
  (:public run: void [] (flush)))
```

```java output
// output
new Runnable() {
  @Override
  public void run() {
    flush();
  }
}
```

The element type comes first in both `(java/array byte size)` and
`(java/array-of int [x y])`.

## Control flow

Use `var` for an inferred local or add a type after `:`. A `:final`
modifier goes before the name. `dotimes` and `doseq` support nested
bindings, `:when` and `:while`. For another loop shape, `java/for` takes
an initializer, test and step. Use `nil` for an omitted clause.

```clojure input statement
;; input statement
(doseq [item: String, items :when (not= item nil)]
  (sink.accept item))
```

```java output
// output
for (String item : items) {
  if ((item != null)) {
    sink.accept(item);
  }
}
```

A `case` arm is a scoped block. Separate shared labels with commas, as in
`(case n 1, 2 (break))`. A vector of labels also works. Write `break`
explicitly to prevent fallthrough. A final unpaired form is the default.
Use a resource vector after `try` to close resources automatically.

```clojure input statement
;; input statement
(try [in: InputStream (open file)]
  (return (in.read))
  (catch IOException e (throw (new RuntimeException e))))
```

```java output
// output
try (InputStream in = open(file)) {
  return in.read();
} catch (IOException e) {
  throw new RuntimeException(e);
}
```

## Classes and interfaces

Use vectors for fields and `=` for a single initializer. A constructor
has the class name and no return type. A method has a result type, including
`void`, and uses explicit `return`. Methods marked `:abstract` or `:native`
end in a semicolon and cannot have a body. Interface methods follow the
same rule unless marked `:default`, `:static` or `:private`. An ordinary
class method without statements has an empty body.
Add `:throws [IOException]` after the parameter vector for checked exceptions.
Nested types use the same forms as top-level types.

```clojure input
;; input
(defclass :public :final Meter :implements [Runnable]
  [:private :final scale: double
   :private value: double = 0.0]
  (:public Meter [scale: double]
    (set! this.scale scale))
  @Override
  (:public run: void []
    (*= value scale)))
```

```java output
// output
public final class Meter implements Runnable {
  private final double scale;
  private double value = 0.0;
  public Meter(double scale) {
    this.scale = scale;
  }
  @Override
  public void run() {
    value *= scale;
  }
}
```

## Packages and imports

The package, if present, goes first. Use `:static` before a static import.

```clojure input
;; input
(package demo)
(import java.io.IOException)
(definterface Source
  (read: int [] :throws [IOException]))
```

```java output
// output
package demo;

import java.io.IOException;

interface Source {
  int read() throws IOException;
}
```
