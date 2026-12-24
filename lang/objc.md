# Objective-C

Add messages, classes and blocks to [C](c.md).

```clojure implementation
;; implementation
(ns clothe.objc
  (:require [clothe.c :as c :refer [block callable arguments]]
            [clothe.compile :refer [*form* expr]]
            [clothe.common :as common]
            [clothe.reader :as reader]
            [clothe.syntax :refer [check identifier]]
            [clothe.c-types :as types :refer [declaration tag type-name typed-names]]
            [clojure.string :as str]))
```

## Table of Contents

- [Reader forms](#reader-forms)
- [Protocols and ownership](#protocols-and-ownership)
- [Messages and selectors](#messages-and-selectors)
- [Classes](#classes)
- [Blocks, bridges and scopes](#blocks-bridges-and-scopes)

## Reader forms

`#[...]` starts a message when the first item is a receiver. A leading
keyword selects a method name instead. `@"..."` reads an Objective-C string.
See [Messages and selectors](#messages-and-selectors) for the emitted text.
Objective-C++ inherits these forms.

```clojure implementation
;; implementation
(defn read-message [_ items _]
  (cons (if (keyword? (first items)) 'objc/selector 'objc/send) items))
```

## Protocols and ownership

A protocol narrows an object type. ARC ownership qualifies storage or the object in a pointer slot.

```clojure input
;; input
(typedef Texture: <id MTLTexture>)
(typedef Names: (* <NSArray NSString*>))
(def :static owner: (objc/weak id))
(typedef Slot: (> Texture objc/strong *))
```

```objective-c output
// output
typedef id<MTLTexture> Texture;

typedef NSArray<NSString *> *Names;

static __weak id owner;

typedef Texture __strong *Slot;
```

```clojure implementation
;; implementation
(defn protocol-type [[_ & protocols :as form]]
  (check (and (seq protocols) (every? simple-symbol? protocols)) "Expected protocol names" form)
  (str "id<" (str/join ", " (map identifier protocols)) ">"))

(defn object-argument [arg]
  (let [type (types/binding-type (types/expand-type arg))]
    (check (or (= 'id type) (:pointer type) (= 'id (:base arg)))
           "Expected an Objective-C object type" arg)
    (type-name type)))

(defn generic-type [{:keys [base args]}]
  (if (= 'id base)
    (protocol-type (cons base args))
    (common/generic-text (identifier base) object-argument args)))

(defn ownership [spelling]
  (fn [[_ object :as form] position]
    (check (and (= 2 (count form))
                (or (types/host-name? object)
                    (and (= :storage position)
                         (or (types/pointer-form? object) (types/extended-type object)))))
           "Expected an ARC-qualified object type" form)
    spelling))
```

## Messages and selectors

A message pairs each label with a value. A selector uses underscores to mark the same argument positions.

```clojure input expression
;; input expression
#[obj :setValue x :forKey key]
```

```objective-c output
// output
[obj setValue:x forKey:key]
```

```clojure input expression
;; input expression
#[:setValue _ :forKey _]
```

```objective-c output
// output
@selector(setValue:forKey:)
```

```clojure implementation
;; implementation
(defn objc-label? [label]
  (and (simple-keyword? label) (re-matches #"[A-Za-z_]\w*" (name label))))

(defn check-method [[label sep result args & body :as form]]
  (check (and (simple-symbol? label) (objc-label? (keyword label)) (= :clothe/type sep) (vector? args)
              (#{0 3} (count args)) (seq body))
         "Expected (selector: result [optional argument] body ...)" form))

(defn message-parts [[op & args :as form]]
  (let [selector? (= op 'objc/selector)
        operands (if selector? args (rest args))
        [parts tail] (split-with #(not= '& %) operands)
        unary? (= 1 (count parts))
        labels (take-nth 2 parts)
        values (take-nth 2 (rest parts))]
    (check (and (seq parts)
                (or unary? (even? (count parts)))
                (every? objc-label? labels)
                (if selector?
                  (and (empty? tail) (every? #{'_} values))
                  (or (empty? tail) (and (not unary?) (next tail) (not-any? #{'&} (rest tail))))))
           (if selector?
             "Expected #[:method] or #[:label _ ...]"
             "Expected #[receiver :method] or #[receiver :label value ...]") form)
    {:selector? selector? :unary? unary? :labels labels :values values :tail tail}))

(defn message [& args]
  (let [{:keys [selector? unary? labels values tail]} (message-parts *form*)
        names (map name labels)]
    (if selector?
      (str "@selector(" (if unary? (first names) (apply str (map #(str % ":") names))) ")")
      (str "[" (expr (first args)) " "
           (if unary? (first names) (str/join " " (map #(str %1 ":" (expr %2)) names values)))
           (when (seq tail) (str ", " (arguments (rest tail)))) "]"))))
```

## Classes

A single definition puts the public fields in the interface and the methods in the implementation.

```clojure input
;; input
(objc/deftype Counter: NSObject [number: int]
  (count: int [] number))
```

```objective-c output
// output
@interface Counter : NSObject {
@public
  int number;
}
@end
@implementation Counter
- (int)count {
  return number;
}
@end
```

```clojure implementation
;; implementation
(defn method [[label _ result args & forms :as form]]
  (check-method form)
  (binding [*form* form]
    (let [[f [param] code] (callable label result args forms common/indent-unit nil)]
      (str "- (" (type-name (tag f)) ")" (name label)
           (when param (str ":(" (type-name (tag param)) ")" (identifier param)))
           " {\n" code "}\n"))))

(defn interface [class sep base fields]
  (check (and (simple-symbol? class)
              (= :clothe/type sep) (simple-symbol? base) (vector? fields) (seq fields))
         "Expected (objc/interface Name: Base [public fields])" *form*)
  (let [members (typed-names *form* fields)]
    (check (apply distinct? (map identifier members)) "Duplicate instance variable" *form*)
    (str "@interface " (identifier class) " : " (identifier base) " {\n@public\n"
         (apply str (for [x members] (str common/indent-unit (declaration x) ";\n")))
         "}\n@end\n")))

(defn implementation [class & methods]
  (check (and (simple-symbol? class) (seq methods) (every? seq? methods))
         "Expected (objc/implementation Name methods ...)" *form*)
  (str "@implementation " (identifier class) "\n" (str/join "\n" (map method methods)) "@end\n"))
```

## Blocks, bridges and scopes

Use `fn` for a block in Objective-C. In Objective-C++ and headers, use
`objc/block` because `fn` declares a C++ lambda there.

These handlers also apply to [Objective-C++](objcpp.md).

```clojure input expression
;; input expression
(fn: int [] 1)
```

```objective-c output
// output
^int() {
  return 1;
}
```

```clojure input expression
;; input expression
(objc/bridge handle : id)
```

```objective-c output
// output
((__bridge id)handle)
```

```clojure input statement
;; input statement
(objc/autoreleasepool (draw))
```

```objective-c output
// output
@autoreleasepool {
  draw();
}
```

```clojure input statement
;; input statement
(objc/synchronized lock (draw))
```

```objective-c output
// output
@synchronized(lock) {
  draw();
}
```

```clojure implementation
;; implementation
(defn with-objc [dialect block-op]
  (-> dialect
      (assoc-in [:readers :generic] common/read-generic)
      (assoc :generic-type (fn [form]
                             (if (and (:generic-type dialect) (not= 'id (:base form)))
                               ((:generic-type dialect) form)
                               (generic-type form))))
      (update :reader-errors merge
              (zipmap '[objc/send objc/selector]
                      (repeat "Write an Objective-C message or selector as #[...]")))
      (assoc-in [:type-forms 'id] protocol-type)
      (assoc :qualifiers {'objc/strong (ownership "__strong")
                          'objc/weak (ownership "__weak")
                          'objc/unsafe-unretained (ownership "__unsafe_unretained")})
      (assoc-in [:readers "#["] read-message)
      (assoc-in [:readers "@\""] (fn [_ text _] (reader/->NativeString "@" text)))
      (update :module merge
              {'objc/interface interface
               'objc/implementation implementation
               'objc/deftype (fn [class sep base fields & methods]
                               (str (interface class sep base fields)
                                    (apply implementation class methods)))})
      (update :expressions merge
              {'objc/bridge (partial c/cast "__bridge ")
               'objc/send message
               'objc/selector message
               block-op (c/closure (fn [result args] (str "^" result "(" args ")")))})
      (update :statements merge
              {'objc/autoreleasepool (fn [& forms] (str "@autoreleasepool " (block forms)))
               'objc/synchronized (fn [lock & forms]
                                    (str "@synchronized(" (expr lock) ") " (block forms)))})))

(assoc (with-objc c/dialect 'fn) :id :m)
```
