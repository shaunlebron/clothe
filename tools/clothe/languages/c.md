# C

C builds on [common forms](_common.md). Each block tracks its local names and indentation.

```clojure implementation
;; implementation
(ns clothe.c
  "Direct C-family translations. Each block carries its own scope and indentation."
  (:require [clothe.reader :as reader]
            [clothe.syntax :as s :refer [check check-fresh declaration identifier specifiers tag type-name]]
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
(defn read-directive [{:keys [id declarations directives]} [head & args] loc]
  (let [op (when (simple-symbol? head) (symbol "pp" (name head)))
        allowed (or declarations '#{pp/undef pp/define pp/if pp/when pp/include pp/import})]
    (when-not (or (allowed op) (contains? directives op))
      (reader/fail loc (str "Unknown preprocessor directive " head " in " id)))
    (cons op args)))
```

## Variables, literals and calls

Keep direct member paths together. Check the argument count when a declaration is available.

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
    (check (or (native?) (every? #(str/starts-with? % ".") path)) "Invalid shader selector" x)
    (reduce common/member (identifier id) path)))

(defn literal [x]
  (check (native?) "Expected a shader expression" x)
  (if (reader/native-string? x)
    (str (:prefix x) (literal (:text x)))
    (do (check (and (string? x) (re-matches #"[ -~\n\t\r]*" x)) "Expected printable ASCII" x)
        (str/replace (pr-str x) "?" "\\?"))))

(defn call [op args]
  (check (symbol? op) "Expected a function name" *form*)
  (cond
    (namespace op)
    (do (check (not= "pp" (namespace op)) "Invalid preprocessor directive" *form*)
        (invoke (s/scoped-name op) args))

    (re-find #"->|\." (name op)) (invoke (variable op) args)
    :else
    (do (check (s/valid-call? *ctx* op (count args))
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
  (let [t (s/binding-type (s/expand-type raw))]
    (check (and (= :- sep) t (not (:struct t)) (not (:element (:pointer t))))
           "Invalid cast type" *form*)
    (str "((" prefix (type-name t) ")" (expr x) ")")))

(defn aggregate-text [initializer? sep raw fields]
  (let [item (s/expand-type raw)
        t (or (s/struct-type item) (s/template-type item) (when (s/host-name? item) item))]
    (check (and (= :- sep) t (seq fields)) "Expected (init :- Type fields...)" *form*)
    (str (cond
           initializer? ""
           (not (:template t)) (str "(" (type-name t) ")")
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
  (let [[f params] (s/signature (native?) *env* f result params *form*)
        ctx (cond-> (assoc (dissoc *ctx* :in-loop) :return-type (tag f))
              (and (native?) (= 'defn (first *form*))) (assoc-in [:functions f] (count params)))]
    (binding [*ctx* ctx *env* (into *env* params) *pad* pad *file-path* file]
      [f params (body forms (when-not (= 'void (tag f)) f))])))

(defn closure [signature]
  (fn [sep result params & forms]
    (check (and (= :- sep) (vector? params) (seq forms)) "Expected a closure signature and body" *form*)
    (let [[f args code] (callable (first *form*) result params forms (deeper) nil)]
      (str (signature (type-name (tag f)) (str/join ", " (map #(declaration :c %) args)))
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
    (check (or table (native?) (not (or (:arc (meta x)) (:template t) (:pointer t)
                                       (:reference t) (:callback t))))
           "Expected a native-only module" x)
    (str (specifiers source) (declaration (target) x) " = " (initializer table value source) ";")))

(defn storage [form]
  (let [[_ x sep raw values] form
        spec (when (= :- sep) (s/expand-type raw))]
    (cond
      (and (= 5 (count form)) (vector? spec))
      (let [t (s/array-type spec)]
        (check (and (#{:c :metal} (target)) (simple-symbol? x) (not (tag x))) "Expected native array" form)
        [x (local form (vary-meta x assoc :tag t) values t)])

      (and (= 4 (count form)) (= :- sep))
      (let [[x spec] (s/storage-type x spec)
            t (if (vector? spec) (s/array-type spec true)
                (or (when (native?) (s/callback-type spec)) (s/binding-type spec)))]
        (check (and (simple-symbol? x) t (not= 'void t) (not (tag x))) "Expected a storage declaration" form)
        (check-fresh *env* x)
        [x (str (specifiers form) (declaration (target) (vary-meta x assoc :tag t)) ";")])

      :else
      (let [[x value] (s/single-binding (target) (rest form) form)]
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
                                [x (s/expand-type spec) bound more])
                              (s/take-binding (target) items *form*))
        t (if range? (or (s/reference-type spec) (s/binding-type spec)) (or (s/type-spelling spec) spec))
        _ (check (and (simple-symbol? x)
                      (if range? (and t (not= 'void t) (not (tag x)))
                        (and (or (simple-symbol? t) (:spelling t))
                             (or (reader/positive-integer? bound) (simple-symbol? bound)))))
                 "Invalid loop binding" *form*)
        _ (check-fresh *env* x)
        i (identifier x)
        old? (and (not range?) (:gnu89? *ctx*))
        header (if range?
                 (str (declaration :c (vary-meta x assoc :tag t)) " : " (expr bound))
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
(defn directive [flag & forms]
  (let [two? (= 'pp/if (first *form*))]
    (check (and (native?) (if two? (= 2 (count forms)) (seq forms))) "Invalid build condition" *form*)
    (str "#if " (s/flag-condition flag) "\n" *pad* (block (if two? [(first forms)] forms)) "\n"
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
  (let [[x value] (s/single-binding :c items form)]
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
(defn line [source code]
  (str (s/line-directive *file-path* source) *pad* code "\n"))

(defn scoped [form returning? wrap?]
  (let [[items & forms] (if (= 'do (first form)) (cons [] (rest form)) (rest form))]
    (check (and (vector? items) (seq forms)) "Invalid let" form)
    (let [pairs (s/bindings (target) items form)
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
      (let [form (s/declaration-form raw)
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
    (str (s/line-directive *file-path* *form*)
         (when (:constructor (meta id)) "__attribute__((constructor)) ")
         (specifiers *form*) (s/prototype (target) id args) " {\n" code "}\n")))

(defn check-call [[op :as form]]
  (when (native?)
    (check (and (symbol? op)
                (not (#{'objc/block 'cpp/lambda 'objc/bridge 'get 'get-in 'init} op))
                (or (namespace op) (re-find #"->|\." (name op)) (#{'call 'call-in} op)
                    ((:functions *ctx*) op) (s/external-call? *ctx* op)))
           "Expected a function call" form)))
```

## Dialect

Native dialects extend this map. [GLSL](glsl.md) and [Metal](metal.md) start with a smaller set of forms.

```clojure implementation
;; implementation
(def dialect
  {:id :c
   :target :c
   :readers {"#(" read-directive
             "L\"" (fn [_ text _] (reader/->NativeString "L" text))}
   :identifier variable
   :literal literal
   :call call
   :check-call check-call
   :end ";"
   :fragment #(s/emit *dialect* % {})
   :module {'defn function}
   :expressions native-expressions
   :statements (assoc statements 'cond (fn [& _] (statement (s/expand-cond *form* false))))
   :definition (fn [ctx form file]
                 (binding [*ctx* ctx *env* (:globals ctx) *file-path* file]
                   (clothe/definition form)))
   :file-expression
   (fn [target globals value & [table form]]
     (binding [*ctx* {:target target :native? (= target :c) :functions {} :declared #{}} *env* globals]
       (if table (initializer table value form) (expr value))))})

(defn shader [id callee declarations]
  (assoc dialect
         :id id :target id :expressions expressions :declarations declarations
         :readers {"#(" read-directive}
         :call (fn [op args]
                 (check (simple-symbol? op) "Expected a shader operation" *form*)
                 (invoke (callee op) args))
         :statements (select-keys (:statements dialect)
                       '[set! set-in! if cond when while dotimes break continue return])))

dialect
```
