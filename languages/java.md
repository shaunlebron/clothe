# Java

Use `:java` for a Java source file. In `Meter.java.clo` start with
`(ns Meter.java {:outputs [:java]})` and run `bb compile Meter.java.clo build`.
Use `(package demo)` to set the Java package independently of the Clothe
namespace. Keep the filename’s capitalization in sync with the public type.
For a fragment without `ns`, run `bb compile java fragment.java.clo`.

```clojure implementation
;; implementation
(ns clothe.java
  (:require [clojure.string :as str]
            [clothe.common :as common :refer [identifier variable]]
            [clothe.compile :as compiler :refer [*form* definition expr statement]]
            [clothe.reader :as reader]
            [clothe.syntax :refer [check]]))
```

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

```clojure implementation
;; implementation
(defn read-token [s loc]
  (cond
    (re-matches #"@[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*" s)
    (with-meta (list 'java/annotation (symbol (subs s 1))) loc)
    :else (reader/fail loc (str "Unexpected Java token " s))))

(defn attach [items]
  (loop [xs (seq items), pending [], out []]
    (let [x (first xs)]
      (cond
        (empty? xs)
        (do (check (empty? pending) "Missing Java annotation target" (first pending)) out)
        (and (seq? x) (= 'java/annotation (first x)))
        (let [a (second x)]
          (check (or (simple-symbol? a) (and (seq? a) (simple-symbol? (first a))))
                 "Expected a Java annotation name" x)
          (recur (next xs) (conj pending x) out))
        (or (empty? pending) (keyword? x))
        (recur (next xs) pending (conj out x))
        :else
        (do (check (or (seq? x) (simple-symbol? x)) "Expected a Java declaration" x)
            (let [loc (reader/span (meta (first pending)) (meta x))]
              (recur (next xs) [] (conj out (vary-meta x merge loc {::annotations pending})))))))))

(defn read-number [_ s loc]
  (let [separator (if (re-find #"^[+-]?0[xX]" s) #"(?<=[\da-fA-F])_+(?=[\da-fA-F])" #"(?<=\d)_+(?=\d)")
        digits (str/replace s separator "")]
    (when (and (not (str/includes? digits "_"))
               (or (reader/number-value digits loc)
                   (re-matches #"[+-]?(?:0[xX][\da-fA-F]+|0[bB][01]+|0[0-7]*|[1-9]\d*)[lL]?" digits)
                   (re-matches #"(?i)[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:e[+-]?\d+)?[fd]" digits)))
      (reader/->NumericLiteral s "" nil))))

(defn comma [xs] (str/join ", " xs))
(defn args-text [args] (str "(" (comma (map expr args)) ")"))

(defn annotations [x separator]
  (apply str
    (for [[_ a] (::annotations (meta x))]
      (str "@" (if (seq? a)
                 (str (variable (first a)) (args-text (rest a)))
                 (variable a))
           separator))))

(defn read-generic [language [base & args :as items] loc]
  (if (and (simple-symbol? base) (empty? args))
    (common/->Generic base [])
    (common/read-generic language items loc)))

(defn diamond? [t]
  (and (common/generic? t) (empty? (:args t))))

(defn type-name [t]
  (check (not (diamond? t)) "Java diamond inference is only valid after new or new-proxy" t)
  (cond
    (common/generic? t)
    (common/generic-text (variable (:base t)) #(if (= '? %) "?" (type-name %)) (:args t))
    (and (vector? t) (= 1 (count t))) (str (type-name (first t)) "[]")
    (simple-symbol? t) (variable t)
    :else (check false "Expected a Java type" t)))

(def access #{:public :protected :private})
(defn modifiers [allowed mods]
  (check (and (every? allowed mods) (= (count mods) (count (set mods)))
              (<= (count (filter access mods)) 1))
         "Invalid Java modifiers" mods)
  (apply str (map #(str (name %) " ") mods)))

(defn bindings-text [items fields?]
  (check (vector? items) "Expected a Java binding vector" items)
  (loop [xs (seq items), lines []]
    (if-not (seq xs)
      (str/join (if fields? "\n" ", ") lines)
      (let [[mods more] (split-with keyword? xs)
            [names t tail] (common/typed-group more)
            init? (and fields? (= '= (first tail)))
            prefix (modifiers (if fields? (into access [:static :final :transient :volatile]) #{:final}) mods)
            head (str prefix (type-name t) " ")]
        (when init?
          (check (and (not (next names)) (next tail)) "Expected one initialized field" xs))
        (recur (if init? (nnext tail) tail)
               (conj lines
                 (if fields?
                   (str (annotations (first names) "\n") head (comma (map identifier names))
                        (when init? (str " = " (expr (second tail)))) ";")
                   (comma (for [n names] (str (annotations n " ") head (identifier n)))))))))))
```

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
  (:public run : void [] (flush)))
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

```clojure implementation
;; implementation
(defn block [lines]
  (if (seq lines) (common/braces (str/join "\n" lines)) "{}"))

(defn body [forms] (block (map statement forms)))
(defn branch [x] (if (and (seq? x) (= 'do (first x))) (body (rest x)) (body [x])))

(declare members assignments)

(defn construct [t & args]
  (check (or (simple-symbol? t) (common/generic? t)) "Expected a Java constructor type" t)
  (let [target (if (diamond? t) (str (variable (:base t)) "<>") (type-name t))]
    (str "new " target (args-text args))))

(defn new-proxy [t params & forms]
  (check (vector? params) "Expected a constructor argument vector after the new-proxy type" *form*)
  (str (apply construct t params) " " (members nil forms)))

(defn lambda [params & forms]
  (check (vector? params) "Expected lambda parameters" params)
  (str "(" (if (some #{:clothe/type} params) (bindings-text params false) (comma (map identifier params))) ") -> "
       (let [x (first forms)]
         (cond
           (not= 1 (count forms)) (body forms)
           (and (seq? x) (= 'do (first x))) (body (rest x))
           (and (seq? x) (assignments (first x))) (body forms)
           (and (seq? x) (get-in compiler/*dialect* [:statements (first x)])
                (not (get-in compiler/*dialect* [:expressions (first x)]))) (body forms)
           :else (expr x)))))

(defn character [s]
  (check (and (string? s) (= 1 (count s))) "Expected one Java character" s)
  (str "'" (if (= s "'") "\\'" (let [q (pr-str s)] (subs q 1 (dec (count q))))) "'"))

(defn literal [x]
  (cond
    (nil? x) "null"
    (string? x) (pr-str x)
    :else (check false "Expected a Java literal" x)))

(defn reference [owner method]
  (str (expr owner) "::" (identifier method)))

(defn value-name [x]
  (if-let [[_ owner method] (re-matches #"([^:]+)::([^:]+)" (str x))]
    (reference (symbol owner) (symbol method))
    (variable x)))

(defn method-call [owner member & args]
  (check (and (simple-symbol? member) (str/starts-with? (name member) "."))
         "Expected .method" member)
  (str (common/member (expr owner) member *form*) (args-text args)))

(def assignments
  (into {} (for [[op token] '{set! "=" += "+=" -= "-=" *= "*=" div! "/=" rem! "%="
                              bit-or! "|=" bit-and! "&=" bit-xor! "^="
                              >>= ">>=" <<= "<<=" >>>= ">>>="}]
             [op (fn [target value] (str (expr target) " " token " " (expr value)))])))

(def expressions
  (merge common/expressions
    (into {} (for [[op emit] assignments]
               [op (fn [target value] (str "(" (emit target value) ")"))]))
    {'new construct
     'new-proxy new-proxy
     'call method-call
     'fn lambda
     'char character
     'java/ref reference
     'java/array (fn [t n]
                   (let [[_ base suffix] (re-matches #"(.+?)((?:\[\])*)" (type-name t))]
                     (str "new " base "[" (expr n) "]" suffix)))
     'java/array-of (fn [t xs]
                      (check (vector? xs) "Expected array elements" xs)
                      (str "new " (type-name t) "[] {" (comma (map expr xs)) "}"))
     'cast (fn [x marker t]
             (check (= marker :clothe/type) "Expected cast value : Type" *form*)
             (str "((" (type-name t) ") " (expr x) ")"))
     'instanceof (fn [x t] (str "(" (expr x) " instanceof " (type-name t) ")"))
     'bit-xor (common/binary "^")
     'unsigned-bit-shift-right (common/binary ">>>")
     'bit-not #(str "(~" (expr %) ")")
     'java/inc #(str (expr %) "++")
     'java/dec #(str (expr %) "--")}))
```

## Control flow

Use `var` for an inferred local or add a type after `:`. A `:final`
modifier goes before the name. `dotimes` and `doseq` support nested
bindings, `:when` and `:while`. For another loop shape, `java/for` takes
an initializer, test and step. Use `nil` for an omitted clause.

```clojure input statement
;; input statement
(doseq [item : String, items :when (not= item nil)]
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
(try [in : InputStream (open file)]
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

```clojure implementation
;; implementation
(defn local [items separator]
  (let [[mods [n & tail]] (split-with keyword? items)
        typed? (= :clothe/type (first tail))
        init (if typed? (drop 2 tail) tail)]
    (check (or (= 1 (count init)) (and typed? (empty? init) (= separator " = ")))
           "Expected one local variable" items)
    (str (modifiers #{:final} mods) (if typed? (type-name (second tail)) "var")
         " " (identifier n) (when (seq init) (str separator (expr (first init)))))))

(defn iteration [items & forms]
  (check (vector? items) "Expected doseq bindings" *form*)
  (let [size (if (= :clothe/type (second items)) 4 2)
        [pair more] (split-at size items)]
    (check (and (simple-symbol? (first items)) (= size (count pair))) "Missing loop binding" items)
    (str "for (" (local pair " : ") ") " (body (common/iteration-body more forms)))))

(defn for-loop [header & forms]
  (check (and (vector? header) (= 3 (count header))) "Expected [init test step]" header)
  (let [[init test step] header
        clause #(when (some? %) (str/replace (statement %) #";$" ""))]
    (str "for (" (clause init) "; " (when (some? test) (expr test)) "; " (clause step) ") " (body forms))))

(defn switch [x & arms]
  (check (seq arms) "Expected switch arms" *form*)
  (str "switch (" (expr x) ") "
       (block
         (for [[group form] (common/switch-arms arms common/take-label)]
           (if (nil? group)
             (str "default: " (branch form))
             (let [labels (if (and (= 1 (count group)) (vector? (first group))) (first group) group)]
               (check (seq labels) "Missing case label" group)
               (str (str/join "\n" (map #(str "case " (expr %) ":") labels)) " " (branch form))))))))

(defn try-body [& forms]
  (let [resource (when (vector? (first forms)) (first forms))
        [main clauses] (split-with #(not (and (seq? %) (#{'catch 'finally} (first %))))
                                   (if resource (rest forms) forms))
        [catches tail] (split-with #(and (seq? %) (= 'catch (first %))) clauses)]
    (check (or resource (seq clauses)) "Expected resources, catch or finally" *form*)
    (check (or (empty? tail) (and (= 1 (count tail)) (seq? (first tail)) (= 'finally (ffirst tail))))
           "Expected finally after catches" *form*)
    (str "try " (when resource
                  (do (check (= 4 (count resource)) "Expected [name : Type initializer]" resource)
                      (str "(" (local resource " = ") ") ")))
         (body main)
         (apply str (for [[_ t n & xs] catches]
                      (str " catch (" (type-name t) " " (identifier n) ") " (body xs))))
         (when (seq tail) (str " finally " (body (rest (first tail))))))))

(def statements
  (merge common/statements
    (into {} (for [[op emit] (dissoc assignments 'set!)]
               [op (fn [target value] (str (emit target value) ";"))]))
    {'var (fn [& items] (str (local items " = ") ";"))
     'throw #(str "throw " (expr %) ";")
     'do (fn [& forms] (body forms))
     'when (fn [test & forms] (str "if (" (expr test) ") " (body forms)))
     'if #(str "if (" (expr %1) ") " (branch %2) " else " (branch %3))
     'while (fn [test & forms] (str "while (" (expr test) ") " (body forms)))
     'clothe/do-while (common/do-while body)
     'java/for for-loop
     'dotimes (common/counted-loop
                (fn [i t n] (str "for (" t " " i " = 0; " i " < " n "; " i "++)")))
     'doseq iteration
     'case switch
     'synchronized (fn [lock & forms] (str "synchronized (" (expr lock) ") " (body forms)))
     'try try-body}))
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
  [:private :final scale : double
   :private value : double = 0.0]
  (:public Meter [scale : double]
    (set! this.scale scale))
  @Override
  (:public run : void []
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

```clojure implementation
;; implementation
(defn type-list [types]
  (check (and (vector? types) (seq types)) "Expected a nonempty list of types" types)
  (comma (map type-name types)))

(defn method-text [owner form]
  (let [[mods [n & tail]] (split-with keyword? form)
        decl? (or (some #{:abstract :native} mods)
                  (and (= owner :interface) (not-any? #{:default :static :private} mods)))
        constructor? (vector? (first tail))
        [params & more] (if constructor? tail (drop 2 tail))
        throws? (= :throws (first more))
        forms (if throws? (drop 2 more) more)]
    (check (and (simple-symbol? n) (vector? params)
                (if constructor? (= n owner) (= :clothe/type (first tail))))
           "Expected a constructor or method signature" form)
    (check (or (not decl?) (empty? forms)) "Unexpected declaration body" form)
    (str (annotations form "\n")
         (modifiers (if constructor? access
                      (into access [:static :abstract :final :synchronized :default :native :strictfp])) mods)
         (when-not constructor? (str (type-name (second tail)) " "))
         (identifier n) "(" (bindings-text params false) ")"
         (when throws? (str " throws " (type-list (second more))))
         (if decl? ";" (str " " (body forms))))))

(defn members [owner forms]
  (block
    (for [form forms]
      (cond
        (vector? form) (bindings-text form true)
        (not (seq? form)) (check false "Expected a Java member" form)
        (#{'defclass 'definterface} (first form)) (definition form)
        :else (method-text owner form)))))

(defn aggregate [kind & items]
  (let [[mods [n & tail]] (split-with keyword? items)
        interface? (= kind "interface")
        extends? (= :extends (first tail))
        more (if extends? (drop 2 tail) tail)
        implements? (= :implements (first more))]
    (check (not (and interface? implements?)) "An interface extends other interfaces" *form*)
    (str (annotations *form* "\n") (modifiers (into access [:abstract :static :final :strictfp]) mods)
         kind " " (identifier n)
         (when extends? (str " extends " ((if interface? type-list type-name) (second tail))))
         (when implements? (str " implements " (type-list (second more))))
         " " (members (if interface? :interface n) (if implements? (drop 2 more) more)))))
```

## Packages and imports

The package, if present, goes first. Use `:static` before a static import.

```clojure input
;; input
(package demo)
(import java.io.IOException)
(definterface Source
  (read : int [] :throws [IOException]))
```

```java output
// output
package demo;

import java.io.IOException;

interface Source {
  int read() throws IOException;
}
```

```clojure implementation
;; implementation
(defn import-name [& items]
  (let [static? (= :static (first items))
        names (if static? (rest items) items)
        id (first names)]
    (check (and (= 1 (count names)) (simple-symbol? id)) "Expected a Java import" *form*)
    (str "import " (when static? "static ")
         (if (str/ends-with? (str id) ".*")
           (str (variable (symbol (subs (str id) 0 (- (count (str id)) 2)))) ".*")
           (variable id))
         ";")))

{:id :java
 :typed? true
 :reader-head-errors {'java/do-while "Use (do ... :while test)"}
 :readers {"(" common/read-case :group-commas {"(" ::reader/comma}
           :token read-token :number read-number :items attach :generic read-generic}
 :prefixes {"@" 'java/annotation}
 :reader-errors {'java/annotation "Write a Java annotation with @"}
 :identifier value-name
 :literal literal
 :end ";"
 :call common/call
 :expressions expressions
 :statements statements
 :module {'package #(str "package " (variable %) ";")
          'import import-name
          'defclass (partial aggregate "class")
          'definterface (partial aggregate "interface")}
 :prepare (fn [forms _] forms)
 :valid-module? seq
 :compact? #(= 'import (first %))
 :definition (fn [_ form] (str (definition form) "\n"))}
```
