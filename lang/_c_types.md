# C-family types

[C](c.md) and its derived languages use these functions to read type annotations and print declarations.
[C++](cpp.md#scoped-names-and-templates) adds scoped names, templates and references.
[Objective-C](objc.md#protocols-and-ownership) adds protocols and ownership qualifiers.

```clojure implementation
;; implementation
(ns clothe.c-types
  (:require [clothe.compile :refer [*dialect* expr]]
            [clothe.common :as common]
            [clothe.reader :as reader]
            [clothe.syntax :refer [check check-fresh identifier]]
            [clojure.string :as str]))
```

## Table of Contents

- [Type expressions](#type-expressions)
- [Pointers and storage](#pointers-and-storage)
- [Bindings and literal types](#bindings-and-literal-types)
- [Function signatures](#function-signatures)
- [Declarations](#declarations)
- [Type handlers](#type-handlers)

## Type expressions

A suffix applies to a name. A type thread applies each constructor in order.
For example, `(> Byte const *)` builds a pointer to a constant byte.

```clojure implementation
;; implementation
(defn tag [x] (:tag (meta x)))

(defn struct-type [t]
  (when (and (seq? t) (= 'struct (first t)) (= 2 (count t)) (simple-symbol? (second t)))
    {:struct (second t)}))

(defn host-name? [t]
  (and (simple-symbol? t) (not (#{'void 'bool 'int 'unsigned 'float 'double} t))))

(defn typedef-name [t]
  (when (and (seq? t) (= 'typedef (first t)) (= 2 (count t)) (host-name? (second t)))
    (second t)))

(defn pointer-op? [op]
  (and (simple-symbol? op) (re-matches #"\*+" (name op))))

(defn type-handler [kind]
  (get-in *dialect* [:type-handlers kind]))

(defn pointer-form? [t]
  (and (seq? t) (= 2 (count t)) (pointer-op? (first t))))

(defn qualifier [form position]
  (when (seq? form)
    (when-let [handler (get-in *dialect* [:qualifiers (first form)])]
      (handler form position))))

(defn- const-form? [t]
  (and (seq? t) (= 'const (first t)) (= 2 (count t))))

;; An array qualifier belongs on its innermost element.
(defn- const-type [t]
  (if (vector? t)
    (assoc t 0 (const-type (first t)))
    (list 'const t)))

;; Only a complete type or the base of a thread can carry a suffix.
(defn- expand-type-form [form suffix?]
  (cond
    (::reader/prefix (meta form))
    (check false "Put the type suffix after the type name" form)

    (simple-symbol? form)
    (if-let [[_ base op] (re-matches #"((?:[A-Za-z_][\w-]*::)*[A-Za-z_][\w-]*)([^\w-]+)" (name form))]
      (do (check (or (pointer-op? (symbol op)) (get-in *dialect* [:binding-ops (symbol op)]))
                 "Unsupported type suffix" form)
          (check suffix? "Use a type suffix alone or at the start of a type thread" form)
          (with-meta (list (symbol op) (symbol base)) (meta form)))
      form)

    (const-form? form) (const-type (expand-type-form (second form) false))

    (and (seq? form) (= '> (first form)))
    (let [[_ base & steps] form]
      (check (seq steps) "Expected (> base type-step ...)" form)
      (reduce (fn [t step]
                (with-meta
                  (cond
                    (= 'const step) (const-type t)
                    (or (pointer-op? step) (= 'struct step)
                        (get-in *dialect* [:binding-ops step]) (get-in *dialect* [:qualifiers step])) (list step t)
                    (and (vector? step) (seq step)) (into [t] step)
                    :else (check false "Expected a unary type constructor or dimensions" form))
                  (meta form)))
              (expand-type-form base true) steps))
    (seq? form) (with-meta (apply list (map #(expand-type-form % false) form)) (meta form))
    (vector? form) (with-meta (mapv #(expand-type-form % false) form) (meta form))
    :else form))

(defn expand-type [form]
  (expand-type-form form true))

(defn scoped-name [x]
  (when (and (simple-symbol? x) (str/includes? (name x) "::"))
    (when-let [emit (:scoped-name *dialect*)] (emit x))))

;; Resolve built-in constructors before the language's general type syntax.
(defn extended-type [t]
  (cond
    (common/generic? t)
    (when-let [emit (:generic-type *dialect*)] {:spelling (emit t)})

    (symbol? t)
    (when-let [text (scoped-name t)] {:spelling text})

    (and (seq? t) (symbol? (first t)))
    (let [op (first t)]
      (when-not (or (pointer-op? op) (#{'const 'struct 'typedef 'fn} op)
                    (get-in *dialect* [:binding-ops op]) (get-in *dialect* [:qualifiers op]))
        (when-let [handler (or (get-in *dialect* [:type-forms op]) (:type-application *dialect*))]
          {:spelling (handler t)})))))

(declare binding-type)

(defn type-symbol [t]
  (if (symbol? t) t (:named t)))

;; One opaque declaration prefix. Clothe still places the name and dimensions.
(defn checked-spelling [t]
  (when (string? t)
    (check (and (re-matches #"[A-Za-z_][A-Za-z_0-9 (),=.:*<>&+-]*" t)
                (= t (str/trim t)))
           "Expected a single target-specific type spelling without a name or dimensions" t)
    {:spelling t}))

(defn type-spelling [t]
  (when (string? t)
    (when-let [parse (type-handler :spelling)] (parse t))))

(defn spelled-type? [t]
  (if (:element t) (recur (:element t)) (boolean (:spelling t))))

(defn array-type [t & [static?]]
  (let [parse (type-handler :array)]
    (check parse "Array types are unavailable" t)
    (parse t static?)))

(defn array-declarator [t static?]
  (check (and (vector? t) (<= 2 (count t))
              (every? #(or (reader/positive-integer? %) (and static? (simple-symbol? %))) (rest t)))
         "Expected [element-type length ...] with positive lengths or named static constants" t)
  ;; Wrap the row from the inside out so [[float 2] 4] and [float 4 2] agree.
  (let [[element & lengths] t
        base (if (vector? element) (array-type element static?) (binding-type element))]
    (check (and base (not= 'void (type-symbol base)) (not (:element (:pointer base))))
           "Invalid array element" element)
    (reduce (fn [item n] {:element item :length n}) base (reverse lengths))))
```

## Pointers and storage

A pointer to an array needs parentheses around the name. See [Declarations](#declarations).

```clojure implementation
;; implementation
(defn pointer-type [[op item]]
  (let [q (qualifier item :pointer)
        t (cond
            q {:pointer (second item) :qualifier q}
            (vector? item)
            (do (check (= op '*) "Expected one pointer to an array" item)
                {:pointer (array-type item)})
            :else
            (let [base (binding-type item)]
              (check (and base (not (:element (:pointer base)))) "Invalid pointer target" item)
              {:pointer base}))]
    (reduce (fn [inner _] {:pointer inner}) t (rest (name op)))))

(defn immutable [t]
  (if (:element t)
    (update t :element immutable)
    (assoc (if (symbol? t) {:named t} t) :const true)))

(defn binding-type [t]
  (or (type-spelling t)
      (when (simple-symbol? t) t)
      (when-let [parse (type-handler :struct)] (parse t))
      (extended-type t)
      (when (pointer-form? t)
        (let [parse (type-handler :pointer)]
          (check parse "Pointer types are unavailable" t)
          (parse t)))
      (when (const-form? t)
        (when-let [base (binding-type (second t))]
          (immutable base)))))

(defn binding-op [t]
  (when (seq? t)
    (when-let [handler (get-in *dialect* [:binding-ops (first t)])]
      (handler t))))

(defn storage-type [x t]
  (if-let [q (qualifier t :storage)]
    (do (check (simple-symbol? x) "Expected a storage name" x)
        [(vary-meta x assoc :qualifier q) (second t)])
    [x t]))

(defn- split-specifiers [items]
  (split-with #(or (keyword? %) (string? %)) items))
```

## Bindings and literal types

An explicit type follows `:`. A literal can supply its own type, as in `(var width 16)`.

```clojure implementation
;; implementation
;; Only direct literals supply a declaration type. Leave wider, platform-dependent
;; integer choices to an explicit annotation.
(defn literal-type [x]
  (cond
    (boolean? x) 'bool
    (reader/numeric-literal? x)
    (let [{:keys [suffix magnitude]} x]
      (if magnitude
        (case suffix
          nil (when (<= magnitude 2147483647) 'int)
          "u" (when (<= magnitude 4294967295) (:unsigned-type *dialect*))
          "l" (when (<= magnitude 2147483647) 'long)
          ("ul" "lu") (when (<= magnitude 4294967295) "unsigned long")
          "ll" (when (<= magnitude Long/MAX_VALUE) "long long")
          ("ull" "llu") "unsigned long long")
        (case suffix
          "f" 'float
          "l" "long double"
          "" (:float-type *dialect*))))))

(defn take-binding [args form]
  (let [[x sep t init & more] args]
    (if (= sep :clothe/type)
      (do (check (seq (drop 3 args)) "Expected name: type value" form)
          [x t init more])
      (let [type (if (and (= 'dotimes (first form)) (simple-symbol? sep))
                   'int
                   (literal-type sep))]
        (check type "Expected name: type value or name literal" (if (symbol? x) x form))
        [x type sep (nnext args)]))))

(defn callback-type [t]
  (when-let [parse (type-handler :callback)] (parse t)))

(defn single-binding [items form]
  (let [[x spec value more] (take-binding items form)
        [x t] (storage-type x (expand-type spec))
        storage? (#{'def 'var 'const} (first form))
        type (or (when storage? (callback-type t))
                 (binding-type t) (when storage? (binding-op t)))]
    (check (empty? more) "Expected one binding" form)
    (check (and (simple-symbol? x) (not (tag x)) type) "Expected a binding name and type" form)
    [(vary-meta x assoc :tag type) value]))

(defn value-name? [t]
  (and (simple-symbol? t) (not= 'void t)))

;; Keep declaration positions stable for signature and binding analysis.
(defn declaration-form [form]
  (if (and (seq? form) (#{'defn 'def 'var 'const 'declare} (first form)))
    (let [[specs args] (split-specifiers (rest form))]
      (check (simple-symbol? (first args)) "Expected a declaration name" form)
      (with-meta (cons (first form) args) (assoc (meta form) :specifiers (vec specs))))
    form))

(defn declaration-forms [raw]
  (let [form (declaration-form raw)]
    (if-let [[names t] (when (and (seq? form) (#{'def 'var 'declare} (first form)))
                         (common/storage-group (rest form)))]
      (for [x names] (with-meta (list (first form) x :clothe/type t) (meta form)))
      [form])))

(defn attribute-item [x]
  (if (seq? x)
    (str (identifier (first x)) "(" (str/join ", " (map expr (rest x))) ")")
    (identifier x)))

(defn native-attribute [[op & items]]
  (case op
    __attribute__ (str "__attribute__((" (str/join ", " (map attribute-item items)) ")) ")
    __declspec (str "__declspec(" (str/join " " (map attribute-item items)) ") ")))

(defn specifiers [form]
  (str (apply str (map native-attribute (:native-attributes (meta form))))
       (apply str (for [x (:specifiers (meta form))]
                    (str (if (keyword? x) (name x) (pr-str x)) " ")))))
```

## Function signatures

Adjacent parameters can share a type, as in `[x y: float]`. A callback type puts its result after `fn:` and lists only types in the vector.

```clojure implementation
;; implementation
;; A callback signature has unnamed parameter types. The pointer stars
;; surround the declared name, separate from any stars in the return type.
(defn callback-declarator [t]
  (if (const-form? t)
    (when-let [callback (callback-declarator (second t))]
      (assoc callback :const true))
    (when (and (pointer-form? t) (seq? (second t)) (= 'fn (first (second t))))
      (let [[op spec] t
            [_ marker result params & extra] spec
            native-type (fn [x]
                          (let [type (binding-type x)]
                            (check (and type (not (:element (:pointer type)))) "Invalid callback type" x)
                            type))]
        (check (and (= marker :clothe/type) (vector? params) (empty? extra)
                    (not-any? #{'void} params))
               "Expected (fn: result [parameter-types]) with [] for no arguments" spec)
        {:callback (name op) :result (native-type result) :params (mapv native-type params)}))))

(defn typed-names [form args & [static?]]
  (mapv (fn [[x t]]
          (check (not (tag x)) "Expected name: type" x)
          (let [[x t] (storage-type x (expand-type t))
                type (or (callback-type t) (binding-type t)
                         (when (symbol? form) (binding-op t))
                         (when (vector? t) (array-type t static?)))]
            (check type "Invalid parameter or field type" t)
            (vary-meta x assoc :tag type)))
        (common/typed-pairs args)))

(defn callable-signature [f raw params]
  (let [result (binding-type (expand-type raw))]
    (check (and result (not (:element (:pointer result))) (not (tag f))) "Invalid return type" f)
    [(vary-meta f assoc :tag result)
     (typed-names f params)]))

(defn signature [native? env f result params form]
  (let [[f params] (callable-signature f result params)
        valid? #(or (value-name? (type-symbol %)) (spelled-type? %)
                    (and native? (or (:struct %) (:pointer %))))
        ids (map identifier params)]
    (check (or (valid? (tag f)) (= 'void (tag f))) "Invalid return type" f)
    (doseq [p params]
      (check (or (valid? (tag p))
                 (and native? (or (:callback (tag p)) (:element (tag p)))))
             "Invalid parameter type or missing array length" p)
      (check-fresh env p))
    (check (= (count ids) (count (set ids))) "Duplicate parameter" form)
    [f params]))
```

## Declarations

Place the name inside a function pointer and before any array dimensions.

```clojure input
;; input
(typedef Row: [float 4])
(declare row: (* [float 4]))
(declare visit: void [f: (* (fn: int [float]))])
```

```c output
// output
typedef float Row[4];

float (*row)[4];

void visit(int (*f)(float));
```

```clojure implementation
;; implementation
(declare type-name)

;; A plain star touches the name. A qualifier needs a space.
(defn- type-space [t]
  (when-not (or (:tight? t) (and (:pointer t) (not (:const t)))) " "))

(defn callback-declaration [{:keys [result params callback const]} id]
  (str (type-name result) (type-space result)
       "(" callback (when const "const ") id ")("
       (if (empty? params) "void" (str/join ", " (map type-name params))) ")"))

(defn type-name [t]
  (cond
    (:pointer t) (let [base (:pointer t)]
                   (str (type-name base)
                        (when-let [q (:qualifier t)] (str " " q))
                        (type-space base) "*" (when (:const t) "const")))
    (:const t) (str "const " (type-name (or (:named t) (dissoc t :const))))
    (:spelling t) (:spelling t)
    (:struct t) (str "struct " (identifier (:struct t)))
    :else (or (scoped-name t) (identifier t))))

(defn array-declaration [name t]
  (loop [item t, suffix ""]
    (if (:element item)
      (let [n (:length item)]
        (recur (:element item) (str suffix "[" (if (symbol? n) (identifier n) (:text n)) "]")))
      (str (type-name item) (type-space item) name suffix))))

(defn attributes [x]
  (when-let [names (:attributes (meta x))]
    (check (:native? *dialect*) "Attributes require native declarations" x)
    (str "__attribute__((" (str/join ", " (map identifier names)) ")) ")))

(defn plain-declaration [x]
  (let [t (tag x)]
    (cond
      (:callback t) (callback-declaration t (identifier x))
      (:element t) (array-declaration (identifier x) t)
      (:element (:pointer t))
      (array-declaration (str "(*" (when (:const t) "const ") (identifier x) ")") (:pointer t))
      :else (str (when-let [q (:qualifier (meta x))] (str q " ")) (type-name t)
                 (type-space t) (identifier x)))))

(defn declaration [x]
  (str (attributes x) (plain-declaration x)
       (when-let [suffix (:binding-suffix *dialect*)] (suffix x))))

(defn prototype [name params]
  (str (declaration name) "("
       (if (and (:native? *dialect*) (empty? params)) "void" (str/join ", " (map declaration params)))
       ")"))
```

## Type handlers

Names and `const` use the shared grammar. Each language chooses its other
declarators. An array asks the active language to parse its element, so
nesting a pointer in an array cannot bypass that language's rules.

```clojure implementation
;; implementation
(def value-types {:array array-declarator :spelling checked-spelling})
(def pointer-types {:pointer pointer-type :callback callback-declarator})
```
