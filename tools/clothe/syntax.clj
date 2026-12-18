(ns clothe.syntax
  "Shared C-family syntax, declarators and module layout."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]))

(load-file (str (fs/path (fs/parent (fs/canonicalize *file*)) "reader.clj")))
(require '[clothe.reader :as reader])

(defn check [ok message form]
  (when-not ok (throw (ex-info (str message " in " (pr-str form)) {:form form}))))

(defn identifier [x]
  (check (and (simple-symbol? x) (re-matches #"[a-zA-Z_][a-zA-Z0-9_-]*" (name x)))
         "Invalid identifier" x)
  (str/replace (name x) "-" "_"))

(defn tag [x] (:tag (meta x)))

;; Keep reserved forms and forward references out of the host-call fallback.
(defn external-call? [{:keys [declared]} op]
  (and (simple-symbol? op)
       (not (#{'defn 'var 'when 'while 'dotimes 'discard
                   'ns 'include 'import 'enum 'defstruct 'extern 'cast 'do 'let 'loop 'recur 'return
                   'doseq 'break 'continue 'aget 'aset 'get 'get-in 'set! 'set-in! 'init 'addr 'deref 'not} op))
       (not (declared (identifier op)))))

(defn struct-type [t]
  (when (and (seq? t) (= 'struct (first t)) (= 2 (count t)) (simple-symbol? (second t)))
    {:struct (second t)}))

(defn host-name? [t]
  (and (simple-symbol? t) (not (#{'void 'bool 'int 'unsigned 'float 'double} t))))

(defn typedef-name [t]
  (when (and (seq? t) (= 'typedef (first t)) (= 2 (count t)) (host-name? (second t)))
    (second t)))

(defn scoped-name [x]
  (if-let [ns (namespace x)]
    (str/join "::" (map #(identifier (symbol %)) (conj (str/split ns #"\." -1) (name x))))
    (identifier x)))

(defn pointer-op? [op]
  (and (simple-symbol? op) (re-matches #"\*+" (name op))))

(defn pointer-form? [t]
  (and (seq? t) (= 2 (count t)) (pointer-op? (first t))))

(def arc-qualifiers {'objc/strong "__strong" 'objc/weak "__weak" 'objc/unsafe-unretained "__unsafe_unretained"})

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
    (check false "Put the pointer or reference suffix after the type name" form)

    (simple-symbol? form)
    (if-let [[_ base op] (re-matches #"([A-Za-z_][\w-]*)(\*+|&)" (name form))]
      (do (check suffix? "Use a type suffix alone or at the start of a type thread" form)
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
                    (or (pointer-op? step) (#{'struct '&} step)
                        (arc-qualifiers step)) (list step t)
                    (and (vector? step) (seq step)) (into [t] step)
                    :else (check false "Expected a unary type constructor or dimensions" form))
                  (meta form)))
              (expand-type-form base true) steps))
    (seq? form) (with-meta (apply list (map #(expand-type-form % false) form)) (meta form))
    (vector? form) (with-meta (mapv #(expand-type-form % false) form) (meta form))
    :else form))

(defn expand-type [form]
  (expand-type-form form true))

;; Reserve built-in constructors before interpreting a list as a template.
(defn template-type [t]
  (when (and (seq? t) (symbol? (first t))
             (not (or (pointer-op? (first t)) (arc-qualifiers (first t))
                      (#{'const 'struct 'typedef 'fn '&} (first t)))))
    {:template (first t) :arguments (rest t)}))

(declare binding-type)

(defn type-symbol [t]
  (if (symbol? t) t (:named t)))

;; One opaque declaration prefix. Clothe still places the name and dimensions.
(defn type-spelling [t]
  (when (string? t)
    (check (and (re-matches #"[A-Za-z_][A-Za-z_0-9 (),=.:*<>&+-]*" t)
                (= t (str/trim t)))
           "Expected a single target-specific type spelling without a name or dimensions" t)
    {:spelling t}))

(defn spelled-type? [t]
  (if (:element t) (recur (:element t)) (boolean (:spelling t))))

(defn array-type [t & [static?]]
  (check (and (vector? t) (<= 2 (count t))
              (every? #(or (reader/positive-integer? %) (and static? (simple-symbol? %))) (rest t)))
         "Expected [element-type length ...] with positive lengths or named static constants" t)
  ;; Wrap the row from the inside out so [[float 2] 4] and [float 4 2] agree.
  (let [[element & lengths] t
        base (if (vector? element) (array-type element static?) (binding-type element))]
    (check (and base (not= 'void (type-symbol base)) (not (:element (:pointer base))))
           "Invalid array element" element)
    (reduce (fn [item n] {:element item :length n}) base (reverse lengths))))

(def bit-operators
  '{bit-and "&" bit-or "|" bit-xor "^" bit-shift-left "<<" bit-shift-right ">>"})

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

(defn check-fresh [env x]
  (check (not (some #{(identifier x)} (map identifier env))) "Duplicate variable" x))

;; Expand to ordinary Clothe branches so each test runs at most once.
(defn expand-cond [[_ & clauses :as form] value?]
  (check (and (seq clauses) (even? (count clauses))) "Expected cond test/branch pairs" form)
  (let [pairs (partition 2 clauses)
        fallback? (= :else (first (last pairs)))]
    (check (not-any? #(= :else (first %)) (butlast pairs)) "Expected :else last in cond" form)
    (check (or fallback? (not value?)) "Expected a final :else value in cond" form)
    (reduce (fn [tail [test branch]]
              (cond
                (= test :else) branch
                (= tail ::no-branch) (with-meta (list 'when test branch) (meta form))
                :else (with-meta (list 'if test branch tail) (meta form))))
            ::no-branch (reverse pairs))))

(defn pointer-type [[op item]]
  (let [t (cond
            (and (seq? item) (arc-qualifiers (first item)))
            (do (check (and (= 2 (count item)) (host-name? (second item)))
                       "Expected an ARC-qualified object alias" item)
                {:pointer (second item) :ownership (arc-qualifiers (first item))})
            (vector? item)
            (do (check (= op '*) "Expected one pointer to an array" item)
                {:pointer (array-type item)})
            :else
            (let [base (binding-type item)]
              (check (and base (not (:element (:pointer base)))) "Invalid pointer target" item)
              {:pointer base}))]
    (reduce (fn [inner _] {:pointer inner}) t (rest (name op)))))

(defn binding-type [t]
  (or (type-spelling t)
      (when (simple-symbol? t) t)
      (struct-type t)
      (template-type t)
      (when (pointer-form? t) (pointer-type t))
      (when (const-form? t)
        (when-let [base (binding-type (second t))]
          (assoc (if (symbol? base) {:named base} base) :const true)))))

(declare reference-type)

;; ARC ownership qualifies the storage. Reads use the underlying object type.
(defn storage-type [x t]
  (if-let [qualifier (and (seq? t) (arc-qualifiers (first t)))]
    (let [object (second t)]
      (check (and (simple-symbol? x) (= 2 (count t))
                  (or (host-name? object) (pointer-form? object) (template-type object)))
             "Expected one object type after an ARC qualifier" t)
      [(vary-meta x assoc :arc qualifier) object])
    [x t]))

(defn- split-specifiers [items]
  (split-with #(or (keyword? %) (string? %)) items))

;; Only direct literals supply a declaration type. Leave wider, platform-dependent
;; integer choices to an explicit annotation.
(defn literal-type [target x]
  (cond
    (boolean? x) 'bool
    (reader/numeric-literal? x)
    (let [{:keys [suffix magnitude]} x]
      (if magnitude
        (case suffix
          nil (when (<= magnitude 2147483647) 'int)
          "u" (when (<= magnitude 4294967295) (if (= target :glsl) 'uint 'unsigned))
          "l" (when (<= magnitude 2147483647) 'long)
          ("ul" "lu") (when (<= magnitude 4294967295) "unsigned long")
          "ll" (when (<= magnitude Long/MAX_VALUE) "long long")
          ("ull" "llu") "unsigned long long")
        (case suffix
          "f" 'float
          "l" "long double"
          "" (if (#{:glsl :metal} target) 'float 'double))))))

(defn take-binding [target args form]
  (let [[x sep t init & more] args]
    (if (= sep :-)
      (do (check (seq (drop 3 args)) "Expected name :- type value" form)
          [x t init more])
      (let [type (if (and (= 'dotimes (first form)) (simple-symbol? sep))
                   'int
                   (literal-type target sep))]
        (check type "Expected name :- type value or name literal" (if (symbol? x) x form))
        [x type sep (nnext args)]))))

(declare callback-type)

(defn bindings [target items form]
  (loop [xs (seq items) pairs []]
    (if-not xs
      pairs
      (let [[specs args] (if (= 'let (first form)) (split-specifiers xs) [nil xs])
            [x spec value more] (take-binding target args form)
            [x t] (storage-type x (expand-type spec))
            type (or (when (#{'var 'let} (first form)) (callback-type t))
                     (binding-type t) (when (#{'var 'let} (first form)) (reference-type t)))]
        (check (and (simple-symbol? x) (not (tag x)) type) "Expected a binding name and type" form)
        (recur more (conj pairs [(vary-meta x assoc :tag type :specifiers (vec specs)) value]))))))

(defn single-binding [target items form]
  (let [pairs (bindings target items form)]
    (check (= 1 (count pairs)) "Expected one binding" form)
    (first pairs)))

(defn value-name? [t]
  (and (simple-symbol? t) (not= 'void t)))

(defn reference-type [t]
  (when (and (seq? t) (= '& (first t)) (= 2 (count t)))
    (let [base (binding-type (second t))]
      (check (and base (not= 'void (type-symbol base))
                  (not (:element (:pointer base)))) "Expected a reference target" t)
      {:reference base})))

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

;; Keep declaration positions stable for signature and binding analysis.
(defn declaration-form [form]
  (if (and (seq? form) (#{'defn 'var 'declare} (first form)))
    (let [[specs args] (split-specifiers (rest form))]
      (check (simple-symbol? (first args)) "Expected a declaration name" form)
      (with-meta (cons (first form) args) (assoc (meta form) :specifiers (vec specs))))
    form))

(defn- specified? [form k]
  (some #{k} (:specifiers (meta form))))

(defn specifiers [form]
  (apply str (for [x (:specifiers (meta form))]
               (str (if (keyword? x) (name x) (pr-str x)) " "))))

;; A callback signature has unnamed parameter types. The pointer stars
;; surround the declared name, separate from any stars in the return type.
(defn callback-type [t]
  (if (const-form? t)
    (when-let [callback (callback-type (second t))]
      (assoc callback :const true))
    (when (and (pointer-form? t) (seq? (second t)) (= 'fn (first (second t))))
      (let [[op spec] t
            [_ result params] spec
            native-type (fn [x]
                          (let [type (binding-type x)]
                            (check (and type (not (:element (:pointer type)))) "Invalid callback type" x)
                            type))]
        (check (and (= 3 (count spec)) (vector? params) (not-any? #{'void} params))
               "Expected (fn result [parameter-types]) with [] for no arguments" spec)
        {:callback (name op) :result (native-type result) :params (mapv native-type params)}))))

(defn typed-names [form args & [static?]]
  (check (zero? (mod (count args) 3)) "Expected name :- type" form)
  (mapv (fn [[x sep t]]
          (check (and (simple-symbol? x) (not (tag x)) (= :- sep)) "Expected name :- type" x)
          (let [[x t] (storage-type x (expand-type t))
                type (or (callback-type t) (binding-type t)
                         (when (symbol? form) (reference-type t))
                         (when (vector? t) (array-type t static?)))]
            (check type "Invalid parameter or field type" t)
            (vary-meta x assoc :tag type)))
        (partition 3 args)))

(defn callable-signature [f raw params]
  (let [result (binding-type (expand-type raw))]
    (check (and result (not (:element (:pointer result))) (not (tag f))) "Invalid return type" f)
    [(vary-meta f assoc :tag result)
     (typed-names f params)]))

(declare type-name)

;; A plain star or ampersand touches the name. A qualifier needs a space.
(defn- type-space [t]
  (when-not (or (:reference t) (and (:pointer t) (not (:const t)))) " "))

(defn callback-declaration [{:keys [result params callback const]} id]
  (str (type-name result) (type-space result)
       "(" callback (when const "const ") id ")("
       (if (empty? params) "void" (str/join ", " (map type-name params))) ")"))

(defn cpp-type-id [arg]
  (if (symbol? arg)
    (scoped-name arg)
    (if-let [callback (callback-type arg)]
      (callback-declaration callback "")
      (let [t (binding-type arg)]
        (check t "Expected a native C++ type" arg)
        (type-name t)))))

(defn template-argument [arg]
  (if (reader/integer-literal? arg) (:text arg) (cpp-type-id arg)))

(defn type-name [t]
  (cond
    (:pointer t) (let [base (:pointer t)]
                   (str (type-name base)
                        (when-let [ownership (:ownership t)] (str " " ownership))
                        (type-space base) "*" (when (:const t) "const")))
    (:reference t) (str (type-name (:reference t)) " &")
    (:const t) (str "const " (type-name (or (:named t) (dissoc t :const))))
    (:spelling t) (:spelling t)
    (:template t) (str (scoped-name (:template t)) "<"
                       (str/join ", " (map template-argument (:arguments t))) ">")
    (:struct t) (str "struct " (identifier (:struct t)))
    :else (identifier t)))

(defn line-directive [file form]
  (when-let [row (and file (:row (meta form)))]
    (str "#line " row " " (pr-str (str file)) "\n")))

(defn array-declaration [name t]
  (loop [item t, suffix ""]
    (if (:element item)
      (let [n (:length item)]
        (recur (:element item) (str suffix "[" (if (symbol? n) (identifier n) (:text n)) "]")))
      (str (type-name item) (type-space item) name suffix))))

(defn attributes [target x]
  (when-let [names (:attributes (meta x))]
    (check (= target :c) "Attributes require native declarations" x)
    (str "__attribute__((" (str/join ", " (map identifier names)) ")) ")))

(defn plain-declaration [x]
  (let [t (tag x)]
    (cond
      (:callback t) (callback-declaration t (identifier x))
      (:element t) (array-declaration (identifier x) t)
      (:element (:pointer t))
      (array-declaration (str "(*" (when (:const t) "const ") (identifier x) ")") (:pointer t))
      :else (str (when-let [q (:arc (meta x))] (str q " ")) (type-name t)
                 (type-space t) (identifier x)))))

(defn declaration [target x]
  (str (attributes target x) (plain-declaration x)
       (when (contains? (meta x) :metal)
         (let [attr (:metal (meta x))]
           (check (and (= :metal target) (string? attr)
                       (re-matches #"[A-Za-z_]\w*(?:\(\d+\))?" attr))
                  "Expected a Metal binding such as texture(0)" x)
           (str " [[" attr "]]")))))

(defn prototype [target name params]
  (let [decl #(declaration target %)]
    (str (decl name) "(" (if (and (= target :c) (empty? params)) "void" (str/join ", " (map decl params))) ")")))

(def formats #{:h :c :cpp :m :mm :glsl :metal})
(defn suffix [kind] (str "." (name kind)))

(def read-forms reader/read-forms)

(defn name-vector? [names]
  (and (vector? names) (every? simple-symbol? names)))

;; Like :refer, this describes dependencies without opening files or binding names.
(defn check-globals [clause]
  (check (and (seq? clause) (= :globals (first clause)) (next clause))
         "Expected (:globals [filename :reads [...] :writes [...]] ...)" clause)
  (doseq [entry (rest clause)]
    (check (and (vector? entry) (string? (first entry)) (not (str/blank? (first entry)))
                (#{3 5} (count entry)))
           "Expected a filename string and :reads or :writes lists" entry)
    (let [pairs (partition 2 (rest entry))]
      (check (apply distinct? (map first pairs)) "Duplicate access key" entry)
      (doseq [[access names] pairs]
        (check (and (#{:reads :writes} access) (name-vector? names))
               "Expected :reads or :writes followed by a vector of unqualified names" entry)))))

;; A whole-module conditional gives each implementation its own declarations
;; and signatures. Neither branch contributes bindings to the other.
(defn module-choice [forms]
  (let [form (first forms)]
    (when (and (= 1 (count forms)) (seq? form) (= 'pp/if (first form)))
      (check (= 4 (count form))
             "Expected a single #(if flag then else) around the module body" form)
      (let [[_ condition yes no] form
            branch (fn [x] (if (and (seq? x) (= 'do (first x))) (rest x) [x]))]
        [(flag-condition condition) (branch yes) (branch no)]))))

(defn- module-members [forms]
  (mapcat (fn [form]
            (if (and (seq? form) (= 'cpp/namespace (first form)))
              (module-members (drop 2 form))
              [form])) forms))

(defn- check-metadata [kind forms]
  (doseq [raw (module-members (if-let [[_ yes no] (module-choice forms)] (concat yes no) forms))
          :let [form (declaration-form raw)]
          x (tree-seq coll? seq form)
          :when (or (:dllimport (meta x)) (:constructor (meta x)))]
    (if (:dllimport (meta x))
      (check (and (seq? form) (= 'declare (first form)) (identical? x (second form))
                  (vector? (nth form 4 nil)) (not= :glsl kind))
             "Use ^:dllimport on an external native function" x)
      (check (and (seq? form) (= 'defn (first form)) (identical? x (second form))
                  (#{:c :cpp :m :mm} kind)
                  (= 'void (nth form 3 nil)) (= [] (nth form 4 nil)))
             "Use ^:constructor on a native source function with signature :- void []" x))))

(defn read-module [source]
  (let [conditional? (str/includes? source "#?")
        [decl & forms] (read-forms source (when conditional? ::reader/header))
        opts (when (seq? decl) (nth decl 2 nil))
        outputs (:outputs opts)]
    (check (and (seq? decl) (= 'ns (first decl)) (simple-symbol? (second decl))
                (#{3 4} (count decl)) (map? opts) (= #{:outputs} (set (keys opts))))
           "Expected (ns name {:outputs [...]} ...) with an optional :globals clause" decl)
    (check (and (vector? outputs) (seq outputs) (every? formats outputs)
                (= (count outputs) (count (set outputs))))
           "Expected distinct supported outputs" outputs)
    (when (= 4 (count decl)) (check-globals (last decl)))
    (check-metadata nil [decl])
    (let [body-for (fn [kind]
                     (let [body (if conditional? (rest (read-forms source kind)) forms)]
                       (check (seq body) "Empty module" decl)
                       (check-metadata kind body)
                       body))]
      (assoc opts :namespace (second decl) :forms (zipmap outputs (map body-for outputs))))))

(defn module-stem [{:keys [namespace outputs]} filename]
  (let [stem (fs/strip-ext (fs/file-name filename))
        suffix (when (= 1 (count outputs)) (suffix (first outputs)))
        target-suffix (fn [s] (some #(when (str/ends-with? s %) %) (map clothe.syntax/suffix formats)))]
    (doseq [[label s] [["filename" stem] ["namespace" (str namespace)]]]
      (check (= suffix (target-suffix s))
             (if suffix
               (str "Expected " label " ending in " suffix (when (= label "filename") (str "." (fs/extension filename))))
               (str "Omit the target extension from the " label " for multiple outputs"))
             s))
    (if suffix (fs/strip-ext stem) stem)))

(defn enum-entry [file-expression target globals entry]
  (if (vector? entry)
    (let [[x value] entry]
      (check (= 2 (count entry)) "Expected [name value]" entry)
      [x (str (identifier x) " = " (file-expression target globals value))])
    [entry (identifier entry)]))

;; The native compiler resolves includes and checks their declarations.
(defn emit-declarations [{:keys [file-expression directives] :as dialect} target globals forms include-paths]
  (reduce
    (fn [[globals lines] [op arg & more :as form]]
      (check (or (= :c target)
                 ((:declarations dialect) op)
                 (contains? directives op)
                 (and (= op 'var) (#{2 3} (count more)) (= :- (first more))))
             "Expected a shader variable" form)
      (if-let [directive (get directives op)]
        [globals (conj lines (directive form))]
        (case op
          pp/undef
          (do (check (and (simple-symbol? arg) (empty? more)) "Expected one name" form)
              [globals (conj lines (str "#undef " (identifier arg) "\n"))])
          (typedef using)
          (do
            (check (and (simple-symbol? arg) (= 2 (count more)) (= :- (first more)))
                   (str "Expected (" op " Name :- type)") form)
            (if (= op 'typedef)
              (let [alias (first (typed-names form (rest form)))]
                [globals (conj lines (str "typedef " (declaration target alias) ";\n"))])
              [globals (conj lines (str "using " (identifier arg) " = " (cpp-type-id (expand-type (second more))) ";\n"))]))
          declare
          (let [[sep type params] more]
            (check (and (= :- sep) (or (= 2 (count more)) (and (= 3 (count more)) (vector? params))))
                   "Expected (declare name :- type) with an optional parameter vector" form)
            (let [decl (if params
                         (let [[f params] (callable-signature arg type params)]
                           (check (= (count params) (count (set (map identifier params)))) "Duplicate parameter" form)
                           (prototype target f params))
                         (declaration target (first (typed-names form (rest form) true))))]
              [globals (conj lines (str (specifiers form) (when (:dllimport (meta arg)) "__declspec(dllimport) ")
                                        decl ";\n"))]))
          (static_assert _Static_assert)
          (do
            (check (and (some? arg) (or (and (= op 'static_assert) (empty? more))
                                        (and (= 1 (count more)) (string? (first more)))))
                   "Expected an assertion condition and a diagnostic string for C11" form)
            [globals (conj lines (str op "(" (file-expression target globals arg)
                                      (when (seq more) (str ", " (file-expression target globals (first more))))
                                      ");\n"))])
          var
          (let [initialized? (not= 2 (count more))
                table? (and (= 3 (count more)) (= :- (first more))
                            (#{:c :metal} target) (vector? (expand-type (second more))))
                [x value] (cond
                            table? [(first (typed-names form (take 3 (rest form)))) (last more)]
                            initialized? (single-binding target (rest form) form)
                            :else [(first (typed-names form (rest form) true)) nil])
                t (tag x)]
            (when (= target :glsl)
              (check (and (or (spelled-type? t) (type-symbol t)) (not (:arc (meta x))))
                     "Expected a shader interface type" form))
            (check (and (= arg x) (not= t 'void))
                   "Expected a native storage declaration" form)
            (check-fresh globals arg)
            (when (specified? form :constexpr) (check initialized? "Expected a constexpr initializer" form))
            [(conj globals arg)
             (conj lines (str (specifiers form) (declaration target x)
                              (when initialized?
                                (str " = " (file-expression target globals value (when table? t) form)))
                              ";\n"))])
          pp/define
          (let [value (first more)]
            (check (and (simple-symbol? arg) (<= (count more) 1))
                   "Expected #(define NAME) or #(define NAME token)" form)
            [globals (conj lines (str "#define " (identifier arg)
                                      (when (seq more)
                                        (str " " (cond
                                                   (reader/integer-literal? value) (:text value)
                                                   (= target :glsl) (file-expression target globals value)
                                                   (simple-symbol? value) (identifier value)
                                                   (string? value) (file-expression target globals value)
                                                   :else (check false "Expected an integer, name or string" form))))
                                      "\n"))])
          (pp/when pp/if)
          (let [branch (fn [directive]
                         (check (and (seq? directive)
                                     (or (#{'pp/include 'pp/_include 'pp/import 'pp/when 'pp/if} (first directive))
                                         (and (= target :glsl) (#{'precision 'pp/define} (first directive)))))
                                "Expected a conditional header directive" directive)
                         (first (second (emit-declarations dialect target globals [directive] include-paths))))]
            (check (if (= op 'pp/if) (= 2 (count more)) (seq more)) "Expected conditional header branches" form)
            [globals (conj lines (str "#if " (if (and (= target :glsl) (seq? arg) (= '>= (first arg)))
                                            (file-expression target globals arg)
                                            (flag-condition arg))
                                      "\n" (if (= op 'pp/if)
                                             (str (branch (first more)) "#else\n" (branch (second more)))
                                             (apply str (map branch more)))
                                      "#endif\n"))])
          pp/_include
          (do (check (and (#{:glsl :metal} target) (empty? more) (string? arg)
                          (re-matches #"[a-zA-Z0-9_-]+\.[a-z]+" arg)
                          (= (fs/extension arg) (name target)))
                     "Expected a shader include for the current output" form)
              [globals (conj lines (str "#_include \"" arg "\"\n"))])
          (pp/include pp/import)
          (let [angled? (= arg :<>)
                [path & options] (if angled? more (rest form))
                [option names] options]
            (check (and (string? path)
                        (re-matches (case target
                                      :metal #"(?:metal_stdlib|[a-zA-Z0-9_-]+\.metal)"
                                      :glsl
                                      #"(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-]+\.glsl"
                                      #"(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-]+(?:\.(?:h|inc))?") path))
                   (str "Expected a header name after " (name op) " or " (name op) " :<>") form)
            ;; :refer documents dependencies without introducing bindings.
            (check (or (empty? options)
                       (and (= 2 (count options)) (= :refer option) (name-vector? names)))
                   "Expected :refer followed by a vector of unqualified names" form)
            [globals (conj lines (if angled?
                                   (str "#" (name op) " <" path ">\n")
                                   (str "#" (name op) " \"" (get include-paths path path) "\"\n")))])
          defstruct
          (let [[fields] more
                spec (expand-type arg)
                alias (typedef-name spec)
                tag (or alias spec)]
            (check (and (simple-symbol? tag) (= 1 (count more)) (vector? fields) (seq fields))
                   "Expected (defstruct name [field :- type ...])" form)
            (let [members (typed-names form fields)]
              (check (apply distinct? (map identifier members)) "Duplicate struct field" form)
              [globals (conj lines (str (if alias "typedef struct" (str "struct " (identifier tag))) " {\n"
                                        (apply str (for [x members] (str "    " (declaration target x) ";\n")))
                                        "}" (when alias (str " " (identifier alias))) ";\n"))]))
          enum
          (let [entries (mapv #(enum-entry file-expression target globals %) (rest form))
                names (map first entries)]
            (check (seq names) "Expected enum constants" form)
            [(reduce (fn [env x] (check-fresh env x) (conj env x)) globals names)
             (conj lines (str "enum { " (str/join ", " (map second entries)) " };\n"))]))))
    [globals []] forms))

(defn emit-forms [{:keys [target definition directives] :as dialect}
                  forms {:keys [only debug-file gnu89?] :as options}]
  (check (not (contains? options :native-types)) "Use Name* for a native pointer or (> Name struct *) for a struct tag" :native-types)
  (let [forms (map declaration-form forms)
        declarations #{'pp/undef 'pp/when 'pp/if 'pp/define 'pp/include 'pp/_include 'pp/import
                       'using 'typedef 'static_assert '_Static_assert 'enum 'defstruct 'declare 'var}
        declaration? #(and (seq? %) (or (declarations (first %)) (get directives (first %))))
        decls (filter declaration? forms)
        native? (= target :c)]
    (check (or (and (= target :glsl) (some #(= 'var (first %)) decls))
               (some (complement declaration?) forms)
               (and native? (some #(#{'using 'typedef 'enum 'defstruct 'declare 'var
                                       'pp/include 'pp/import 'pp/define} (first %)) decls)))
           "Expected a function, declaration or header" forms)
    (loop [forms forms
           ctx {:target target :globals #{}
                :options options
                :gnu89? gnu89? :native? native?
                :declared (into #{} (keep #(when (and (seq? %) (= 'defn (first %)))
                                              (identifier (second %)))) forms)
                :functions {}}
           output []]
      (cond
        (empty? forms) (str/join "\n" output)

        (declaration? (first forms))
        (let [[group more] (split-with declaration? forms)
              [globals lines] (emit-declarations dialect target (:globals ctx) group (:include-paths options))]
          (recur more (assoc ctx :globals globals) (into output lines)))

        (and (seq? (first forms)) (= 'defn (ffirst forms)))
        (let [[_ name _ _ params :as form] (first forms)
              code (definition ctx form (when native? debug-file))]
          (check-fresh (:globals ctx) name)
          (check (or (= :metal target)
                     (not (some #(= (identifier name) (identifier %)) (keys (:functions ctx))))) "Duplicate function" name)
          (recur (next forms) (assoc-in ctx [:functions name] (quot (count params) 3))
                 (cond-> output (or (nil? only) (only name)) (conj code))))

        :else
        (recur (next forms) ctx (conj output (definition ctx (first forms) nil)))))))

(defn emit [dialect forms options]
  (if-let [[test yes no] (module-choice forms)]
    (do (check (= (:target dialect) :c) "Module alternatives require a native target" (first forms))
        (str "#if " test "\n" (emit-forms dialect yes options)
             "\n#else\n" (emit-forms dialect no options) "\n#endif\n"))
    (emit-forms dialect forms options)))

(defn compile-module
  "Validate all requested outputs before the caller writes any files."
  [emit {:keys [outputs forms] :as module} filename options]
  (let [stem (if (:standalone options)
               (module-stem module filename)
               (fs/strip-ext (fs/file-name filename)))]
    (mapv (fn [kind]
            {:kind kind :filename (str stem (suffix kind))
             :code (try (emit kind (forms kind) options)
                        (catch clojure.lang.ExceptionInfo e
                          (throw (ex-info (str kind " " (ex-message e))
                                          (assoc (ex-data e) :output kind) e))))})
          outputs)))

(defn signature [native? env f result params form]
  (let [[f params] (callable-signature f result params)
        valid? #(or (value-name? (type-symbol %)) (spelled-type? %)
                    (and native? (or (:struct %) (:template %) (:pointer %))))
        ids (map identifier params)]
    (check (or (valid? (tag f)) (= 'void (tag f))) "Invalid return type" f)
    (doseq [p params]
      (check (or (valid? (tag p))
                 (and native? (or (:callback (tag p)) (:reference (tag p)) (:element (tag p)))))
             "Invalid parameter type or missing array length" p)
      (check-fresh env p))
    (check (= (count ids) (count (set ids))) "Duplicate parameter" form)
    [f params]))
