# C

C builds on [common forms](_common.md) and [C-family types](_c_types.md). Each block tracks its local names and indentation.

```clojure implementation
;; implementation
(ns clothe.c
  "Direct C-family translations. Each block carries its own scope and indentation."
  (:require [babashka.fs :as fs]
            [clothe.reader :as reader]
            [clothe.syntax :as s :refer [check check-fresh identifier]]
            [clothe.c-types :as types :refer [declaration specifiers tag type-name]]
            [clothe.common :as common]
            [clothe.compile :as clothe :refer [*dialect* *form* expr statement]]
            [clojure.string :as str]))

(def ^:dynamic *ctx* nil)
(def ^:dynamic *env* #{})
(def ^:dynamic *pad* "")
(def ^:dynamic *file-path* nil)

(defn target [] (:target *ctx*))
(defn native? [] (:native? *ctx*))
(defn deeper [] (str *pad* "    "))
(defn arguments [args] (str/join ", " (map expr args)))
(defn invoke [callee args] (str callee "(" (arguments args) ")"))
```

## Table of Contents

- [Reader forms](#reader-forms)
- [Pointer shorthand](#pointer-shorthand)
- [Numeric literals](#numeric-literals)
- [Variables, literals and calls](#variables-literals-and-calls)
- [Casts and aggregates](#casts-and-aggregates)
- [Callables and pointers](#callables-and-pointers)
- [Local storage](#local-storage)
- [Blocks and conditions](#blocks-and-conditions)
- [Iteration](#iteration)
- [Switches](#switches)
- [If as a statement](#if-as-a-statement)
- [Returning from a loop](#returning-from-a-loop)
- [Functions and scope](#functions-and-scope)
- [Includes and macros](#includes-and-macros)
- [Conditional compilation](#conditional-compilation)
- [Type aliases and prototypes](#type-aliases-and-prototypes)
- [Global variables](#global-variables)
- [Structures and enums](#structures-and-enums)
- [Module rules](#module-rules)
- [Shared shader declarations](#shared-shader-declarations)
- [Dialect](#dialect)

## Reader forms

`#(...)` reads a preprocessor directive. The first symbol selects the
directive and the remaining forms supply its arguments. Shaders use the
same spelling with their own allowed declarations and directives.

```clojure input
;; input
#(include "camera.h")
```

```c output
// output
#include "camera.h"
```

```clojure implementation
;; implementation
(defn metadata [annotation loc]
  (cond
    (#{:dllimport :constructor} annotation) {annotation true}
    (map? annotation)
    (let [names (:attributes annotation)]
      (when-not (and (= #{:attributes} (set (keys annotation))) (vector? names) (seq names)
                     (every? simple-symbol? names))
        (reader/fail loc "Expected ^{:attributes [name ...]}"))
      annotation)
    :else (reader/fail loc "Expected declaration metadata")))

(defn read-directive [{:keys [id module]} [head & args] loc]
  (let [op (when (simple-symbol? head) (symbol "pp" (name head)))]
    (when-not (contains? module op)
      (reader/fail loc (str "Unknown preprocessor directive " head " in " id)))
    (cons op args)))
```

## Pointer shorthand

A leading star dereferences a name and an ampersand takes its address.
A star on its own remains an operator. A suffix like `int*` belongs to
the [type grammar](_c_types.md#type-expressions).

```clojure input expression
;; input expression
*p
```

```c output
// output
(*p)
```

```clojure input expression
;; input expression
&view->eye.x
```

```c output
// output
(&view->eye.x)
```

```clojure implementation
;; implementation
(defn read-symbol [_ x loc]
  (let [text (str x)
        op ({\* 'deref \& 'addr} (first text))]
    (if (and op (> (count text) 1) (not (re-matches #"\*+" text)))
      (let [operand (subs text 1)]
        (when-not (and (re-matches #"[A-Za-z_][\w.>-]*" operand)
                       (not (#{"nil" "true" "false"} operand)))
          (reader/fail loc "Expected a name or member path after * or &"))
        (with-meta (list op (with-meta (symbol operand) (update loc :col inc)))
                   (assoc loc ::reader/prefix true)))
      (with-meta x loc))))
```

## Numeric literals

Keep the original spelling and normalize the suffix for type inference.
Read ordinary numbers first so the final `F` in `0xFF` remains a hex digit.
The shorthand `2f` needs a decimal point in the generated code.

```clojure input
;; input
(var mask 0xFFu)
(var scale 2f)
```

```c output
// output
unsigned mask = 0xFFu;

float scale = 2.0f;
```

```clojure implementation
;; implementation
(defn suffixed-integer [text]
  (when-let [[_ digits suffix] (re-matches #"(.+?)([uU](?:ll|LL|l|L)?|(?:ll|LL|l|L)[uU]?)" text)]
    (when-let [integer (reader/integer-value digits)]
      (assoc integer :text text :suffix (str/lower-case suffix)))))

(defn floating-literal [text loc]
  (when-let [[_ digits suffix] (re-matches #"([+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?)([fFlL]?)" text)]
    (let [short? (not (re-find #"[.eE]" digits))]
      (when (and (empty? suffix) (not (Double/isFinite (parse-double digits))))
        (reader/fail loc "Double out of range"))
      (when (or (not short?) (#{"f" "F"} suffix))
        (reader/->NumericLiteral (if short? (str digits ".0" suffix) text)
                                 (str/lower-case suffix) nil)))))

(defn read-number [_ text loc]
  (let [value (or (reader/number-value text loc) (suffixed-integer text) (floating-literal text loc))]
    (when-let [n (:magnitude value)]
      (when (> (.bitLength n) 64) (reader/fail loc "Integer out of range")))
    value))
```

## Variables, literals and calls

Native C-family languages opt into pointer members for direct paths and selectors.
The arrow in `->faces` selects a field. The separate `->` form threads an expression.

```clojure input expression
;; input expression
(get-in camera [->faces i .width])
```

```c output
// output
camera->faces[i].width
```

```clojure input expression
;; input expression
(camera.update dt)
```

```c output
// output
camera.update(dt)
```

```clojure implementation
;; implementation
(defn variable [x]
  (let [[root & path] (str/split (str x) #"(?=->|\.)")
        id (symbol root)]
    (when-not (*env* id) (check-fresh *env* id))
    (common/member-path (identifier id) path x)))

(defn literal [x]
  (check (native?) "Expected a shader expression" x)
  (if (reader/native-string? x)
    (str (:prefix x) (literal (:text x)))
    (do (check (and (string? x) (re-matches #"[ -~\n\t\r]*" x)) "Expected printable ASCII" x)
        (str/replace (pr-str x) "?" "\\?"))))

;; Keep reserved forms and forward references out of the host-call fallback.
(defn external-call? [{:keys [declared]} op]
  (and (simple-symbol? op)
       (not (#{'defn 'var 'when 'while 'dotimes 'discard
                   'ns 'include 'import 'enum 'defstruct 'extern 'cast 'do 'let 'loop 'recur 'return
                   'doseq 'break 'continue 'aget 'aset 'get 'get-in 'set! 'set-in! 'init 'addr 'deref 'not} op))
       (not (declared (identifier op)))))

(defn valid-call? [{:keys [functions] :as ctx} op n]
  (case op
    (and or + * /) (<= 2 n)
    - (pos? n)
    (addr deref not bit-not unsigned double int float) (= n 1)
    (bit-and bit-or bit-xor bit-shift-left bit-shift-right quot rem < > <= >= = not=) (= n 2)
    if (= n 3)
    (if-let [arity (get functions op)]
      (= n arity)
      (external-call? ctx op))))

(defn call [op args]
  (check (symbol? op) "Expected a function name" *form*)
  (cond
    (namespace op)
    (let [scoped (:scoped-name *dialect*)]
      (check scoped "Expected an unqualified function name" *form*)
      (invoke (scoped op) args))

    (re-find #"->|\." (name op)) (invoke (variable op) args)
    :else
    (do (check (valid-call? *ctx* op (count args))
               (str "Invalid call " op " with " (count args) " arguments") *form*)
        (invoke (identifier op) args))))
```

## Casts and aggregates

A compound literal includes its type when used as a value.

```clojure input expression
;; input expression
(cast x :- float)
```

```c output
// output
((float)x)
```

```clojure input expression
;; input expression
(init :- Point x y)
```

```c output
// output
(Point){x, y}
```

```clojure implementation
;; implementation
(defn cast [prefix x sep raw]
  (let [t (types/binding-type (types/expand-type raw))]
    (check (and (= :- sep) t (not (:struct t)) (not (:element (:pointer t))))
           "Invalid cast type" *form*)
    (str "((" prefix (type-name t) ")" (expr x) ")")))

(defn aggregate-text [initializer? sep raw fields]
  (let [item (types/expand-type raw)
        t (or (types/struct-type item) (types/extended-type item) (when (types/host-name? item) item))]
    (check (and (= :- sep) t (seq fields)) "Expected (init :- Type fields...)" *form*)
    (str (cond
           initializer? ""
           (not (:spelling t)) (str "(" (type-name t) ")")
           :else (type-name t))
         "{" (arguments fields) "}")))
```

## Callables and pointers

A closure starts a new return context. An indirect call selects the callee before printing the arguments.

```clojure input expression
;; input expression
(call-in handlers [i .update] dt)
```

```c output
// output
handlers[i].update(dt)
```

```clojure input expression
;; input expression
(addr (get rows i))
```

```c output
// output
(&rows[i])
```

```clojure implementation
;; implementation
(declare body)

(defn callable [f result params forms pad file]
  (let [[f params] (types/signature (native?) *env* f result params *form*)
        ctx (cond-> (assoc (dissoc *ctx* :in-loop) :return-type (tag f))
              (and (native?) (= 'defn (first *form*))) (assoc-in [:functions f] (count params)))]
    (binding [*ctx* ctx *env* (into *env* params) *pad* pad *file-path* file]
      [f params (body forms (when-not (= 'void (tag f)) f))])))

(defn closure [signature]
  (fn [sep result params & forms]
    (check (and (= :- sep) (vector? params) (seq forms)) "Expected a closure signature and body" *form*)
    (let [[f args code] (callable (first *form*) result params forms (deeper) nil)]
      (str (signature (type-name (tag f)) (str/join ", " (map #(declaration %) args)))
           " {\n" code *pad* "}"))))

(defn indirect [x path & args]
  (invoke (expr (list (if (= 'call (first *form*)) 'get 'get-in) x path)) args))

(def expressions
  (assoc common/expressions
         'cond (fn [& _] (expr (s/expand-cond *form* true)))))

(def native-expressions
  (merge expressions
         {'init (fn [sep raw & fields] (aggregate-text false sep raw fields))
          'call-in indirect
          'call indirect
          'addr (fn [x] (str "(&" (expr x) ")"))
          'deref (fn [x] (str "(*" (expr x) ")"))
          'cast (partial cast "")
          'bit-not (fn [x] (str "(~" (expr x) ")"))
          'bit-xor (common/binary "^")
          'quot (common/binary "/")}
         (into {} (for [t '[int unsigned double float]]
                    [t (fn [x] (str "(" t ")" (expr x)))]))))
```

## Local storage

A typed binding supplies the declaration. Its initializer sees the preceding bindings.

```clojure input
;; input
(defn square :- int [x :- int]
  (let [y :- int, (* x x)] y))
```

```c output
// output
int square(int x) {
    int y = (x * x);
    return y;
}
```

```clojure implementation
;; implementation
(defn initializer [table value form]
  (cond
    table
    (do (check (and (vector? value) (= (:magnitude (:length table)) (count value)))
               "Expected one initializer per element" form)
        (let [item (:element table)]
          (str "{" (str/join ", " (map #(initializer (when (:element item) item) % form) value)) "}")))

    (and (native?) (seq? value) (= 'init (first value)))
    (let [[_ sep raw & fields] value]
      (binding [*form* value *pad* ""] (aggregate-text true sep raw fields)))

    :else (binding [*pad* ""] (expr value))))

(defn local [source x value table]
  (check-fresh *env* x)
  (let [t (tag x)]
    (check (or table (native?) (not (or (:pointer t) (:callback t))))
           "Expected a native-only module" x)
    (str (specifiers source) (declaration x) " = " (initializer table value source) ";")))

(defn storage [form]
  (let [[_ x sep raw values] form
        spec (when (= :- sep) (types/expand-type raw))]
    (cond
      (and (= 5 (count form)) (vector? spec))
      (let [t (types/array-type spec)]
        (check (and (:array-initializers? *dialect*) (simple-symbol? x) (not (tag x))) "Expected native array" form)
        [x (local form (vary-meta x assoc :tag t) values t)])

      (and (= 4 (count form)) (= :- sep))
      (let [[x spec] (types/storage-type x spec)
            t (if (vector? spec) (types/array-type spec true)
                (or (when (native?) (types/callback-type spec)) (types/binding-type spec)))]
        (check (and (simple-symbol? x) t (not= 'void t) (not (tag x))) "Expected a storage declaration" form)
        (check-fresh *env* x)
        [x (str (specifiers form) (declaration (vary-meta x assoc :tag t)) ";")])

      :else
      (let [[x value] (types/single-binding (rest form) form)]
        [x (local form x value nil)]))))
```

## Blocks and conditions

A comparison already includes parentheses. A bare test needs a pair.

```clojure input statement
;; input statement
(when (< x limit) (draw x))
```

```c output
// output
if (x < limit) {
    draw(x);
}
```

```clojure implementation
;; implementation
(defn block [forms]
  (check (seq forms) "Expected a block body" *form*)
  (str "{\n" (binding [*pad* (deeper)] (body forms nil)) *pad* "}"))

(defn condition [test]
  (cond
    (and (seq? test) (= 'cond (first test))) (recur (s/expand-cond test true))
    (and (seq? test) (= '-> (first test))) (recur (macroexpand-1 test))
    (and (seq? test) (#{'< '> '<= '>= '= 'not= 'and 'or 'if} (first test))) (expr test)
    :else (str "(" (expr test) ")")))
```

## Iteration

Each counter belongs to the loop body. C++ also accepts a range binding.

```clojure input statement
;; input statement
(dotimes [i :- int, 3] (draw i))
```

```c output
// output
for (int i = 0; i < 3; ++i) {
    draw(i);
}
```

```clojure implementation
;; implementation
(defn iteration [items & forms]
  (let [op (first *form*)
        range? (= op 'doseq)
        _ (check (and (vector? items) (seq forms)) "Expected loop bindings and body" *form*)
        [x spec bound more] (if range?
                              (let [[x sep spec bound & more] items]
                                (check (and (native?) (= sep :-) bound (zero? (mod (count items) 4)))
                                       "Expected [item :- type, collection]" *form*)
                                [x (types/expand-type spec) bound more])
                              (types/take-binding items *form*))
        t (if range? (or (types/binding-op spec) (types/binding-type spec)) (or (types/type-spelling spec) spec))
        _ (check (and (simple-symbol? x)
                      (if range? (and t (not= 'void t) (not (tag x)))
                        (and (or (simple-symbol? t) (:spelling t))
                             (or (reader/positive-integer? bound) (simple-symbol? bound)))))
                 "Invalid loop binding" *form*)
        _ (check-fresh *env* x)
        i (identifier x)
        old? (and (not range?) (:gnu89? *ctx*))
        header (if range?
                 (str (declaration (vary-meta x assoc :tag t)) " : " (expr bound))
                 (str (when-not old? (str (type-name t) " ")) i " = 0; " i " < "
                      (if (symbol? bound) (identifier bound) (:text bound)) "; ++" i))
        pad (if old? (deeper) *pad*)]
    (str (when old? (str "{\n" pad (type-name t) " " i ";\n" pad))
         "for (" header ") "
         (binding [*ctx* (assoc *ctx* :in-loop true) *env* (conj *env* x) *pad* pad]
           (block (if (seq more) [(with-meta (list* op (vec more) forms) (meta *form*))] forms)))
         (when old? (str "\n" *pad* "}")))))
```

## Switches

Each case gets its own scope and a break.

```clojure input statement
;; input statement
(case mode 1 (draw))
```

```c output
// output
switch (mode) {
    case 1: {
        draw();
        break;
    }
}
```

```clojure implementation
;; implementation
(defn switch [test & branches]
  (let [pairs (partition 2 branches)
        labels (map first pairs)
        branch (fn [label form]
                 (binding [*pad* (deeper)]
                   (str *pad* label ": {\n" (binding [*pad* (deeper)] (body [form] nil))
                        (deeper) "break;\n" *pad* "}\n")))]
    (check (and (native?) (seq pairs) (apply distinct? labels)
                (every? #(or (simple-symbol? %) (reader/integer-literal? %)) labels))
           "Expected distinct integer or enum labels and statements" *form*)
    (str "switch (" (expr test) ") {\n"
         (apply str (for [[label form] pairs] (branch (str "case " (expr label)) form)))
         (when (odd? (count branches)) (branch "default" (last branches))) *pad* "}")))
```

## If as a statement

Print the test as an expression and each branch as a block of statements. Compare [a value-producing if](_common.md#conditions-and-operators).

```clojure input statement
;; input statement
(if visible (draw) (clear))
```

```c output
// output
if (visible) {
    draw();
} else {
    clear();
}
```

```clojure input statement
;; input statement
(while ready (step))
```

```c output
// output
while (ready) {
    step();
}
```

```clojure implementation
;; implementation
(defn flag-condition [form]
  (cond
    (simple-symbol? form) (identifier form)
    (and (seq? form) (= 'defined (first form)) (= 2 (count form)) (simple-symbol? (second form)))
    (str "defined(" (identifier (second form)) ")")
    (and (seq? form) (= 'not (first form)) (= 2 (count form)))
    (str "!" (flag-condition (second form)))
    (and (seq? form) (#{'and 'or} (first form)) (<= 3 (count form)))
    (str "(" (str/join (if (= 'and (first form)) " && " " || ") (map flag-condition (rest form))) ")")
    :else (check false "Expected a build flag or an and/or/not expression" form)))

(defn directive [flag & forms]
  (let [two? (= 'pp/if (first *form*))]
    (check (and (native?) (if two? (= 2 (count forms)) (seq forms))) "Invalid build condition" *form*)
    (str "#if " (flag-condition flag) "\n" *pad* (block (if two? [(first forms)] forms)) "\n"
         (when two? (str *pad* "#else\n" *pad* (block [(second forms)]) "\n")) *pad* "#endif")))

(defn loop-control []
  (check (:in-loop *ctx*) "Expected loop control inside a loop" *form*)
  (str (first *form*) ";"))

(defn assignment [& args]
  (let [op (first *form*)]
    (check (or (= 3 (count args)) (and (= op 'set!) (= 2 (count args))))
           "Expected assignment target and value" *form*)
    (apply (common/statements op) args)))

(def statements
  {'set! assignment
   'set-in! assignment
   'if (fn [test yes no] (str "if " (condition test) " " (block [yes]) " else " (block [no])))
   'when (fn [test & forms] (str "if " (condition test) " " (block forms)))
   'while (fn [test & forms]
            (str "while " (condition test) " "
                 (binding [*ctx* (assoc *ctx* :in-loop true)] (block forms))))
   'case switch
   'pp/when directive
   'pp/if directive
   'dotimes iteration
   'break loop-control
   'continue loop-control
   'return (fn [& args]
             (check (= (if (= 'void (:return-type *ctx*)) 0 1) (count args)) "Invalid return" *form*)
             (str "return" (when (seq args) (str " " (expr (first args)))) ";"))
   'asm (fn [& args]
          (let [volatile? (= :volatile (first args))
                lines (if volatile? (rest args) args)]
            (check (and (native?) (seq lines) (every? string? lines)) "Expected assembly strings" *form*)
            (str "__asm__" (when volatile? " volatile") "(" (expr (str/join "\n" lines)) ");")))
   'cast (fn [& _]
           (check (= 'void (last *form*)) "Only a cast to void can stand alone" *form*)
           (str (expr *form*) ";"))})
```

## Returning from a loop

A tail `recur` updates the binding and continues. A value returns from the function.

```clojure input
;; input
(defn down :- int [n :- int]
  (loop [i :- int, n]
    (if (> i 0) (recur (- i 1)) i)))
```

```c output
// output
int down(int n) {
    int i = n;
    for (;;) {
        if ((i > 0)) {
            i = (i - 1);
            continue;
        }
        return i;
    }
}
```

```clojure implementation
;; implementation
(defn loop-binding [[_ items _ :as form]]
  (check (and (native?) (= 3 (count form)) (vector? items)) "Expected one loop binding and body" form)
  (let [[x value] (types/single-binding items form)]
    (check-fresh *env* x)
    [x value]))

;; Keep a pure tail as an expression until a recur or declaration needs statements.
(defn returning [result]
  (if (string? result) result (str *pad* "return " (expr (:value result)) ";\n")))

(defn loop-tail [x form]
  (case (when (seq? form) (first form))
    cond (loop-tail x (s/expand-cond form true))
    let (let [[id value] (loop-binding form)]
          (str *pad* (local id id value nil) "\n"
               (binding [*env* (conj *env* id)] (returning (loop-tail x (last form))))))
    recur (do (check (= 2 (count form)) "Invalid recur" form)
              (str *pad* (identifier x) " = " (expr (second form)) ";\n" *pad* "continue;\n"))
    if (let [[_ test yes no] form
             _ (check (= 4 (count form)) "Invalid loop condition" form)
             a (binding [*pad* (deeper)] (loop-tail x yes))
             b (loop-tail x no)]
         (if (and (map? a) (map? b))
           {:value (list 'if test (:value a) (:value b))}
           (str *pad* "if (" (expr test) ") {\n" (binding [*pad* (deeper)] (returning a))
                *pad* "}\n" (returning b))))
    {:value form}))

(defn result [form]
  (if (and (seq? form) (= 'loop (first form)))
    (let [[x value] (loop-binding form)]
      (str (type-name (tag x)) " " (identifier x) " = " (expr value) ";\n"
           *pad* "for (;;) {\n"
           (binding [*env* (conj *env* x) *pad* (deeper)]
             (returning (loop-tail x (last form))))
           *pad* "}"))
    (str "return " (expr form) ";")))
```

## Functions and scope

In a non-void function the final form supplies a value. Earlier forms are statements.

```clojure input
;; input
(defn choose :- int [visible :- int]
  (if visible (draw) (clear))
  (if visible 1 0))
```

```c output
// output
int choose(int visible) {
    if (visible) {
        draw();
    } else {
        clear();
    }
    return (visible ? 1 : 0);
}
```

```clojure implementation
;; implementation
(defn line-directive [file form]
  (when-let [row (and file (:row (meta form)))]
    (str "#line " row " " (pr-str (str file)) "\n")))

(defn line [source code]
  (str (line-directive *file-path* source) *pad* code "\n"))

(defn scoped [form returning? wrap?]
  (let [[items & forms] (if (= 'do (first form)) (cons [] (rest form)) (rest form))]
    (check (and (vector? items) (seq forms)) "Invalid let" form)
    (let [pairs (types/bindings items form)
          code (binding [*pad* (if wrap? (deeper) *pad*)]
                 (loop [env *env*, [[x value] & more] pairs, text ""]
                   (if x
                     (recur (conj env x) more (str text (binding [*env* env] (line x (local x x value nil)))))
                     (str text (binding [*env* env] (body forms returning?))))))]
      (if wrap? (line form (str "{\n" code *pad* "}")) code))))

(defn body [forms result-name]
  (loop [env *env*, [raw & more :as remaining] forms, lines []]
    (if-not (seq remaining)
      (apply str lines)
      (let [form (types/declaration-form raw)
            op (when (seq? form) (first form))
            returning (when-not more result-name)
            [x code]
            (binding [*env* env]
              (cond
                (#{'let 'do} op)
                [nil (scoped form returning (or more (and (:gnu89? *ctx*) (seq lines)
                                                         (= 'let op) (seq (second form)))))]

                (and returning (not (and (= 'asm op) (some #{'naked} (:attributes (meta returning))))))
                [nil (line form (result form))]

                (= 'var op)
                (let [[x code] (storage form)] [x (line form code)])

                :else [nil (line form (statement form))]))]
        (recur (if x (conj env x) env) more (conj lines code))))))

(defn function [f sep result params & forms]
  (check (and (simple-symbol? f) (= :- sep) (vector? params) (seq forms))
         "Expected defn name :- type [parameters] body" *form*)
  (check (not (#{'call 'call-in} f)) "Reserved call form" f)
  (let [[id args code] (callable f result params forms "    " *file-path*)]
    {:function f :arity (count args)
     :code (str (line-directive *file-path* *form*)
                (when (:constructor (meta id)) "__attribute__((constructor)) ")
                (specifiers *form*) (types/prototype id args) " {\n" code "}\n")}))

(defn check-call [[op :as form]]
  (when (native?)
    (check (and (symbol? op)
                (not (#{'objc/block 'cpp/lambda 'objc/bridge 'get 'get-in 'init} op))
                (or (namespace op) (re-find #"->|\." (name op)) (#{'call 'call-in} op)
                    ((:functions *ctx*) op) (external-call? *ctx* op)))
           "Expected a function call" form)))
```

## Includes and macros

Quoted paths can be remapped by the build. Angle brackets keep the host path. Each directive ends its own line.

```clojure input
;; input
#(include :<> "math.h")
#(define LIMIT 8)
#(undef LIMIT)
```

```c output
// output
#include <math.h>

#define LIMIT 8

#undef LIMIT
```

```clojure implementation
;; implementation
(defn include-file [arg & more]
  (let [op (first *form*)
        angled? (= arg :<>)
        [path & options] (if angled? more (rest *form*))
        [option names] options]
    (check (and (string? path) (re-matches (:include-pattern *dialect*) path))
           (str "Expected a header name after " (name op) " or " (name op) " :<>") *form*)
    (check (or (empty? options)
               (and (= 2 (count options)) (= :refer option) (s/name-vector? names)))
           "Expected :refer followed by a vector of unqualified names" *form*)
    (if angled?
      (str "#" (name op) " <" path ">\n")
      (str "#" (name op) " \"" (get-in *ctx* [:options :include-paths path] path) "\"\n"))))

(defn undefine [arg]
  (check (simple-symbol? arg) "Expected one name" *form*)
  (str "#undef " (identifier arg) "\n"))

(defn macro-value [value]
  (cond
    (reader/integer-literal? value) (:text value)
    (simple-symbol? value) (identifier value)
    (string? value) (expr value)
    :else (check false "Expected an integer, name or string" *form*)))

(defn define [arg & values]
  (check (and (simple-symbol? arg) (<= (count values) 1))
         "Expected #(define NAME) or #(define NAME token)" *form*)
  (str "#define " (identifier arg)
       (when (seq values) (str " " ((:macro-value *dialect*) (first values)))) "\n"))
```

## Conditional compilation

A single `#(if ...)` can wrap a whole module. Compile its branches with separate sets of declarations. Inside a header, only permitted directives can be nested.

```clojure input
;; input
#(if FAST
   (declare draw-fast :- void [])
   (declare draw :- void []))
```

```c output
// output
#if FAST
void draw_fast(void);

#else
void draw(void);

#endif
```

```clojure implementation
;; implementation
(defn header-condition [test & branches]
  (let [two? (= 'pp/if (first *form*))
        branch (fn [form]
                 (check (and (seq? form) ((:conditional-directives *dialect*) (first form)))
                        "Expected a conditional header directive" form)
                 (clothe/definition form))]
    (check (if two? (= 2 (count branches)) (seq branches)) "Expected conditional header branches" *form*)
    (str "#if " ((:flag-condition *dialect*) test) "\n"
         (if two?
           (str (branch (first branches)) "#else\n" (branch (second branches)))
           (apply str (map branch branches)))
         "#endif\n")))

(defn branch-forms [x]
  (if (and (seq? x) (= 'do (first x))) (rest x) [x]))

(defn module-if [test yes no]
  (if (:single? *ctx*)
    (let [emit #(s/emit-forms *dialect* (branch-forms %) (:options *ctx*))]
      (str "#if " (flag-condition test) "\n" (emit yes) "\n#else\n" (emit no) "\n#endif\n"))
    (header-condition test yes no)))
```

## Type aliases and prototypes

A forward declaration can name a variable or a function. The parameter vector distinguishes them.

```clojure input
;; input
(typedef Count :- unsigned)
(declare size :- Count [])
```

```c output
// output
typedef unsigned Count;

Count size(void);
```

```clojure implementation
;; implementation
(defn type-alias [id sep raw]
  (check (and (simple-symbol? id) (= :- sep)) "Expected (typedef Name :- type)" *form*)
  (str "typedef " (declaration (first (types/typed-names *form* [id sep raw]))) ";\n"))

(defn forward [arg sep type & args]
  (check (and (= :- sep) (or (empty? args) (and (= 1 (count args)) (vector? (first args)))))
         "Expected (declare name :- type) with an optional parameter vector" *form*)
  (let [decl (if-let [params (first args)]
               (let [[f params] (types/callable-signature arg type params)]
                 (check (= (count params) (count (set (map identifier params)))) "Duplicate parameter" *form*)
                 (types/prototype f params))
               (declaration (first (types/typed-names *form* (rest *form*) true))))]
    (str (specifiers *form*) (when (:dllimport (meta arg)) "__declspec(dllimport) ") decl ";\n")))

(defn assertion [test & args]
  (let [op (first *form*)]
    (check (and (some? test) (or (and (= op 'static_assert) (empty? args))
                                 (and (= 1 (count args)) (string? (first args)))))
           "Expected an assertion condition and a diagnostic string for C11" *form*)
    (str op "(" (expr test) (when (seq args) (str ", " (expr (first args)))) ");\n")))
```

## Global variables

Global declarations return the names they introduce along with the generated text. The next form can use those names.

```clojure input
;; input
(var :static count :- int 0)
```

```c output
// output
static int count = 0;
```

```clojure implementation
;; implementation
(defn global-variable [arg & more]
  (let [initialized? (not= 2 (count more))
        table? (and (:array-initializers? *dialect*) (= 3 (count more)) (= :- (first more))
                    (vector? (types/expand-type (second more))))
        [x value] (cond
                    table? [(first (types/typed-names *form* (take 3 (rest *form*)))) (last more)]
                    initialized? (types/single-binding (rest *form*) *form*)
                    :else [(first (types/typed-names *form* (rest *form*) true)) nil])
        t (tag x)]
    (check (and (= arg x) (not= t 'void)) "Expected a native storage declaration" *form*)
    (when-let [validate (:check-global *dialect*)] (validate x))
    (when (some #{:constexpr} (:specifiers (meta *form*)))
      (check initialized? "Expected a constexpr initializer" *form*))
    {:globals [arg]
     :code (str (specifiers *form*) (declaration x)
                (when initialized? (str " = " (initializer (when table? t) value *form*)))
                ";\n")}))
```

## Structures and enums

Fields are local to their structure. Enum constants enter the surrounding scope.

```clojure input
;; input
(defstruct Point [x :- float, y :- float])
(enum Left [Right 2])
```

```c output
// output
struct Point {
    float x;
    float y;
};

enum { Left, Right = 2 };
```

```clojure implementation
;; implementation
(defn structure [arg fields]
  (let [spec (types/expand-type arg)
        alias (types/typedef-name spec)
        tag (or alias spec)]
    (check (and (simple-symbol? tag) (vector? fields) (seq fields))
           "Expected (defstruct name [field :- type ...])" *form*)
    (let [members (types/typed-names *form* fields)]
      (check (apply distinct? (map identifier members)) "Duplicate struct field" *form*)
      (str (if alias "typedef struct" (str "struct " (identifier tag))) " {\n"
           (apply str (for [x members] (str "    " (declaration x) ";\n")))
           "}" (when alias (str " " (identifier alias))) ";\n"))))

(defn enum-entry [entry]
  (if (vector? entry)
    (let [[x value] entry]
      (check (= 2 (count entry)) "Expected [name value]" entry)
      [x (str (identifier x) " = " (expr value))])
    [entry (identifier entry)]))

(defn enumeration [& entries]
  (check (seq entries) "Expected enum constants" *form*)
  (let [pairs (mapv enum-entry entries)]
    {:globals (map first pairs)
     :code (str "enum { " (str/join ", " (map second pairs)) " };\n")}))
```

## Module rules

A native module may consist entirely of declarations. A constructor belongs on a source function with no parameters and a void result. A DLL import belongs on a function prototype.

```clojure input
;; input
(declare ^:dllimport load :- int [])
```

```c output
// output
__declspec(dllimport) int load(void);
```

```clojure implementation
;; implementation
(defn check-metadata [{:keys [members constructors? native?]} forms]
  (doseq [raw (mapcat members forms)
          :let [form (types/declaration-form raw)]
          x (tree-seq coll? seq form)
          :when (or (:dllimport (meta x)) (:constructor (meta x)))]
    (if (:dllimport (meta x))
      (check (and native? (seq? form) (= 'declare (first form)) (identical? x (second form))
                  (vector? (nth form 4 nil)))
             "Use ^:dllimport on an external native function" x)
      (check (and constructors? (seq? form) (= 'defn (first form)) (identical? x (second form))
                  (= 'void (nth form 3 nil)) (= [] (nth form 4 nil)))
             "Use ^:constructor on a native source function with signature :- void []" x))))

(defn check-module [language decl forms]
  (check-metadata language [decl])
  (if (and (:native? language) (= 1 (count forms)) (seq? (first forms)) (= 'pp/if (ffirst forms)))
    (let [[_ test yes no :as form] (first forms)]
      (check (= 4 (count form)) "Expected a single #(if flag then else) around the module body" form)
      (flag-condition test)
      (check-metadata language (concat (branch-forms yes) (branch-forms no))))
    (check-metadata language forms)))

(defn prepare [forms options]
  (check (not (contains? options :native-types)) "Use Name* for a native pointer or (> Name struct *) for a struct tag" :native-types)
  (map types/declaration-form forms))

(defn native-module? [forms]
  (or (and (= 1 (count forms)) (seq? (first forms)) (= 'pp/if (ffirst forms)))
      (some #(and (seq? %) (not ('#{pp/if pp/when pp/undef static_assert _Static_assert} (first %)))) forms)))

(defn definition [ctx form]
  (let [{:keys [native? target]} *dialect*
        function? (and (seq? form) (= 'defn (first form)))]
    (binding [*ctx* (assoc ctx :target target :native? native? :gnu89? (get-in ctx [:options :gnu89?]))
              *env* (:globals ctx)
              *file-path* (when (and native? function?) (get-in ctx [:options :debug-file]))]
      (clothe/definition form))))
```

## Shared shader declarations

Shaders accept typed interface variables and can include generated shader fragments from the same output language.

```clojure implementation
;; implementation
(defn shader-include [path]
  (check (and (string? path) (re-matches #"[a-zA-Z0-9_-]+\.[a-z]+" path)
              (= (fs/extension path) (name (target))))
         "Expected a shader include for the current output" *form*)
  (str "#_include \"" path "\"\n"))

(defn shader-variable [arg & more]
  (check (and (#{2 3} (count more)) (= :- (first more))) "Expected a shader variable" *form*)
  (apply global-variable arg more))
```

## Dialect

Native dialects extend this map. [GLSL](glsl.md) and [Metal](metal.md) start with a smaller set of forms.

```clojure implementation
;; implementation
(def dialect
  {:id :c
   :target :c
   :native? true
   :pointer-members? true
   :unsigned-type 'unsigned :float-type 'double
   :previous-section #(str (fs/strip-ext (fs/strip-ext %)) ".h.clo")
   :constructors? true
   :array-initializers? true
   :members vector
   :prepare prepare
   :metadata metadata
   :reader-errors {"pp" "Write a preprocessor directive as #(...)"}
   :check-module check-module
   :valid-module? native-module?
   :include-pattern #"(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-]+(?:\.(?:h|inc))?"
   :conditional-directives '#{pp/include pp/import pp/when pp/if}
   :flag-condition flag-condition
   :macro-value macro-value
   :readers {:symbol read-symbol :number read-number
             "#(" read-directive
             "L\"" (fn [_ text _] (reader/->NativeString "L" text))}
   :identifier variable
   :literal literal
   :call call
   :check-call check-call
   :end ";"
   :fragment #(s/emit-forms *dialect* % {})
   :module {'defn function 'declare forward 'typedef type-alias 'var global-variable
            'static_assert assertion '_Static_assert assertion 'enum enumeration 'defstruct structure
            'pp/include include-file 'pp/import include-file 'pp/define define 'pp/undef undefine
            'pp/when header-condition 'pp/if module-if}
   :expressions native-expressions
   :statements (assoc statements 'cond (fn [& _] (statement (s/expand-cond *form* false))))
   :definition definition})

(defn shader [id callee]
  (assoc dialect
         :id id :target id :previous-section nil :float-type 'float :native? false :constructors? false
         :pointer-members? false
         :expressions expressions
         :module {'defn function 'var shader-variable 'pp/include include-file
                  'pp/_include shader-include 'pp/define define 'pp/undef undefine}
         :readers (select-keys (:readers dialect) ["#(" :number])
         :call (fn [op args]
                 (check (simple-symbol? op) "Expected a shader operation" *form*)
                 (invoke (callee op) args))
         :statements (select-keys (:statements dialect)
                       '[set! set-in! if cond when while dotimes break continue return])))

dialect
```
