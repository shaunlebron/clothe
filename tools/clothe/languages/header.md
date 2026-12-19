# Headers

Headers can be included from every native language. They use the [Objective-C++](objcpp.md) handlers with the `:h` reader key. Constructor functions belong in source files.
Standalone headers use `#pragma once` unless the project specifies a guard.

```clojure implementation
;; implementation
(ns clothe.header
  (:require [clothe.objcpp :as objcpp]
            [clothe.output :as output]
            [clojure.string :as str]))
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
(defn standalone [code {:keys [guard source]}]
  (if guard
    (do
      (when-not (and (string? guard) (re-matches #"[A-Za-z_]\w*" guard))
        (throw (ex-info "Invalid C header guard" {:source source})))
      (str output/header-banner "#ifndef " guard "\n#define " guard "\n" code "\n#endif\n"))
    (str output/banner "#pragma once\n" code)))

(defn previous-output? [old {:keys [guard origin]}]
  (and guard (str/starts-with? old (str "#ifndef " guard "\n"))
       (str/includes? old (str "BEGIN GENERATED from " origin))))

(assoc objcpp/dialect :id :h :constructors? false :previous-section nil
       :guard? true :standalone standalone :previous-output? previous-output?)
```
