# Objective-C++

Add [Objective-C](objc.md) handlers to [C++](cpp.md). A message can supply an argument to a constructor.

```clojure implementation
;; implementation
(ns clothe.objcpp
  (:require [clothe.cpp :as cpp]
            [clothe.objc :as objc]))
```

```clojure input expression
;; input expression
(cpp/new View #[window :contentView])
```

```objective-c++ output
// output
new View([window contentView])
```

```clojure implementation
;; implementation
(def dialect (assoc (objc/with-objc cpp/dialect) :id :mm))

dialect
```
