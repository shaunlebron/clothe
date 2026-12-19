# Headers

Headers can be included from every native language. They use the [Objective-C++](objcpp.md) handlers with the `:h` reader key. Constructor functions belong in source files.

```clojure implementation
;; implementation
(ns clothe.header
  (:require [clothe.objcpp :as objcpp]))
```

```clojure input
;; input
(declare width :- int [])
```

```c output
// output
int width(void);
```

```clojure implementation
;; implementation
(assoc objcpp/dialect :id :h :constructors? false)
```
