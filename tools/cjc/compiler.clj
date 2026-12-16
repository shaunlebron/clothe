(ns cjc.compiler
  "Compile typed CJC forms to native code and GLSL."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]))

(load-file (str (fs/path (fs/parent (fs/canonicalize *file*)) "reader.clj")))
(load-file (str (fs/path (fs/parent (fs/canonicalize *file*)) "dialects.clj")))
(require '[cjc.dialects :as dialects]
         '[cjc.reader :as reader])

(defn check [ok message form]
  (when-not ok (throw (ex-info (str message " in " (pr-str form)) {:form form}))))

(defn identifier [x]
  (check (and (simple-symbol? x) (re-matches #"[a-zA-Z_][a-zA-Z0-9_-]*" (name x)))
         "Invalid identifier" x)
  (str/replace (name x) "-" "_"))

(defn tag [x] (:tag (meta x)))

;; Signatures put the result first. Native functions can also call themselves.
(def builtins
  '{vec2 [vec2 double double] vec3 [vec3 double double double]
    sin [double double] cos [double double] tan [double double]
    atan [double double] sinh [double double]
    normalize [vec3 vec3]})

;; Fallback belongs only in the default arm of signature. An invalid
;; intrinsic or a forward reference must never become an external call.
(defn external-call? [{:keys [native? declared]} op]
  (and native? (simple-symbol? op)
       (not (or (builtins op) (dialects/heads op)
                (#{'ns 'include 'import 'enum 'defstruct 'extern 'cast 'do 'let 'loop 'recur 'return
                   'doseq 'break 'continue 'aget 'aset 'get 'get-in 'set! 'set-in! 'init 'addr 'deref 'not} op)))
       (not (declared (identifier op)))))

(defn struct-type [t]
  (when (and (seq? t) (= 'struct (first t)) (= 2 (count t)) (simple-symbol? (second t)))
    {:struct (second t)}))

;; Native type names come from the translation unit. Keep CJC's own types
;; distinct, especially the vectors with target-specific operations.
(defn host-name? [t]
  (and (simple-symbol? t) (not (#{'void 'bool 'int 'unsigned 'float 'double 'vec2 'vec3} t))))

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

    (and (seq? form) (= '> (first form)))
    (let [[_ base & steps] form]
      (check (seq steps) "Expected (> base type-step ...)" form)
      (reduce (fn [t step]
                (with-meta
                  (cond
                    (or (pointer-op? step) (#{'const 'struct '&} step)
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

(declare pointer-type)

;; One opaque declaration prefix. CJC still places the name and dimensions.
(def ^:dynamic *shared-types* false)

(defn type-spelling [t]
  (when (string? t)
    (check (not *shared-types*) "Use portable types in shared C/GLSL modules" t)
    (check (and (re-matches #"[A-Za-z_][A-Za-z_0-9 (),=.:*<>&+-]*" t)
                (= t (str/trim t)))
           "Expected a single target-specific type spelling without a name or dimensions" t)
    {:spelling t}))

(defn spelled-type? [t]
  (if (:element t) (recur (:element t)) (boolean (:spelling t))))

(defn array-element [element]
  (let [readonly (and (seq? element) (= 'const (first element)) (= 2 (count element)))
        item (if readonly (second element) element)
        pointer (when (pointer-form? item) (pointer-type item))
        base (or (type-spelling item) pointer (template-type item) (struct-type item) item)]
    (check (or (:spelling base) pointer (:template base) (#{'char 'int 'unsigned 'float 'double} base)
               (host-name? item) (:struct base)) "Invalid array element" element)
    [base (boolean readonly)]))

(defn array-type [t & [static?]]
  (check (and (vector? t) (<= 2 (count t))
              (every? #(or (pos-int? %) (and static? (simple-symbol? %))) (rest t)))
         "Expected [element-type length ...] with positive lengths or named static constants" t)
  ;; Wrap the row from the inside out so [[float 2] 4] and [float 4 2] agree.
  (let [[element & lengths] t
        [base readonly] (if (vector? element)
                          (let [row (array-type element static?)] [row (:readonly row)])
                          (array-element element))]
    (reduce (fn [item n] {:element item :length n :readonly readonly})
            base (reverse lengths))))

;; A conditional choosing tables of different heights still points to one row type.
(defn decay [t]
  (if (:element (:element t)) {:pointer (:element t) :readonly (:readonly t)} t))

(def bit-operators
  '{bit-and "&" bit-or "|" bit-xor "^" bit-shift-left "<<" bit-shift-right ">>"})

(defn signature [{:keys [target functions native?] :as ctx} op [a b c :as types]]
  (let [scalar? (#{'double 'float} a)
        integer? (and (= target :c) (= a 'int))]
    (case op
      (+ * - /) (cond
                  (and native? (#{'+ '-} op) (= 2 (count types)) (or (:pointer a) (:record a))
                       (#{'int 'unsigned} b)) [a a b]
                  (and native? (some host-name? types) (<= 2 (count types))) (cons :native types)
                  (and native? (#{'[int double] '[double int]} types))
                  (cons 'double types)
                  (and (= target :c) (= 2 (count types)) (#{'[int float] '[float int]} types))
                  (cons 'float types)
                  (and native? (#{'+ '* '-} op) (= 2 (count types))
                       (some #{'unsigned} types) (every? #{'int 'unsigned} types)) ['unsigned a b]
                  (and integer? (#{'+ '* '-} op)) '[int int int]
                  (and (= op '*) (= types '[vec2 double])) '[vec2 vec2 double]
                  (and (= op '-) (= 1 (count types))
                       (or scalar? (and native? (host-name? a)))) [a a]
                  (and scalar? (<= 2 (count types)) (every? #{a} types)) (cons a types))
      (addr deref) (when (and native? (= 1 (count types))) [:native a])
      not (when (and native? (= 1 (count types))) ['bool a])
      unsigned (when (and native? (= types '[int])) '[unsigned int])
      bit-not (when (and native? (#{'int 'unsigned} a)) [a a])
      (bit-and bit-or bit-xor bit-shift-left bit-shift-right)
      (when (and native? (= 2 (count types)) (every? #{'int 'unsigned} types))
        [(if (or (#{'bit-shift-left 'bit-shift-right} op) (= a b)) a 'unsigned) a b])
      (quot rem) (cond
                   (and native? (= 2 (count types)) (every? #{'int 'unsigned} types))
                   [(if (= a b) a 'unsigned) a b]
                   integer? '[int int int])
      (< > <= >= = not=) (cond
                      (and native? (#{'= 'not=} op) (or (:pointer a) (:record a))
                           (map? b) (= (dissoc a :readonly) (dissoc b :readonly))) ['bool a b]
                      (and (#{'= 'not=} op) (= a b 'bool)) ['bool a b]
                      (and native? (or (host-name? a) (host-name? b))) ['bool a b]
                      (and native? (every? #{'int 'unsigned} types) (= 2 (count types))) ['bool a b]
                      (and (= target :c) (#{'int 'float 'double} a) (#{'int 'float 'double} b))
                      ['bool a b]
                      scalar? ['bool a a])
      (and or) (when (and (= target :c) (<= 2 (count types)) (every? #(or (#{'bool :native} %) (host-name? %)) types))
                 (cons 'bool types))
      double (when (and native? (#{'float 'int} a)) ['double a])
      int (when (and (= target :c) scalar?) ['int a])
      abs (when (and (= target :c) (= a 'float)) '[float float])
      (min max) (when (or scalar? integer?) [a a a])
      float (when (and (= target :c) (#{'double 'int 'bool} a)) ['float a])
      mix (when (and (= a b) (#{'double 'vec2 'vec3} a)) [a a a 'double])
      if (when (and (#{'int 'bool} a) b (= (decay b) (decay c))) [(decay b) a b c])
      (or (functions op) (when (external-call? ctx op) (cons :native types))))))

;; Native members and unregistered calls have no CJC schema. Keep their type unknown until a
;; declaration or a call with a known result gives us a concrete type.
(defn compatible? [expected actual]
  (or (= expected actual) (:spelling expected) (:spelling actual) (= :native actual)
      (= (or (:reference expected) (:qualified expected)) actual)
      (and (host-name? expected) (contains? #{'bool 'int} actual))
      (and (:pointer expected) (= expected (decay actual)))
      (and (:readonly expected) (map? actual)
           (= expected (assoc actual :readonly true)))))

(defn member [owner selector]
  (let [[_ access field] (re-matches #"(->|\.)([a-zA-Z_][a-zA-Z0-9_-]*)" (str selector))]
    (check (not (:element (:type owner))) "Index the array before selecting a field" selector)
    (check field "Expected .field or ->field" selector)
    {:owner owner :access access :field (symbol field) :type :native
     :readonly (or (:readonly owner)
                   (and (or (= access "->") (:reference (:type owner))) (:readonly (:type owner))))}))

(defn check-fresh [env x]
  (check (not (some #{(identifier x)} (map identifier (keys env)))) "Duplicate variable" x))

(defn variable [{:keys [target native? shader?]} locals form]
  (let [[root & path] (str/split (str form) #"(?=->|\.)")
        x (symbol root)
        t (or (locals x)
              (when native?
                ;; A different spelling of a binding (x-y vs x_y) cannot bypass its checks.
                (check-fresh locals x)
                :native))]
    (check t "Unknown variable" form)
    (reduce (fn [owner selector]
              (cond
                (and (not shader?) (= 'vec2 (:type owner)) (#{".x" ".y"} selector))
                (assoc (member owner selector) :type 'double)
                (or (and (= target :c) (not (#{'vec2 'vec3} (:type owner))))
                    (and (or shader? (:spelling (:type owner))) (str/starts-with? selector "."))) (member owner selector)
                :else (check false "Invalid shader selector" form)))
            {:type (or (:reference t) (:qualified t) t) :name x
             :readonly (and (or (:reference t) (:qualified t)) (:readonly t))} path)))

(defn native-signature [op types]
  (when (some #{:native} types)
    (let [n (count types)
          result (case op
                   (+ * /) (when (<= 2 n) :native)
                   (quot rem) (when (= n 2) :native)
                   - (when (pos? n) :native)
                   (< > <= >= = not=) (when (= 2 n) 'bool)
                   float (when (= 1 n) 'float)
                   int (when (= 1 n) 'int)
                   unsigned (when (= 1 n) 'unsigned)
                   (bit-and bit-or bit-xor bit-shift-left bit-shift-right)
                   (when (and (= n 2) (every? #(or (#{:native 'int 'unsigned} %) (host-name? %)) types)) :native)
                   if (when (and (= 3 n) (#{'bool 'int :native} (first types)))
                        (let [[_ yes no] types]
                          (cond
                            (= (decay yes) (decay no)) (decay yes)
                            (and (:element yes) (:element no)) nil
                            :else :native)))
                   nil)]
      (when result (cons result types)))))

(declare analyze-call analyze-callable expression binding-type)

(defn selection [ctx env [op receiver selector :as form]]
  (let [path (if (#{'get-in 'set-in! 'call-in} op) selector [selector])]
    (check (and (vector? path) (seq path)) "Expected a nonempty selector vector" form)
    (reduce
      (fn [{t :type :as owner} step]
        (if (and (simple-symbol? step) (re-find #"^(?:\.|->)" (name step)))
          (member owner step)
          (let [index (expression ctx env step)]
            (check (or (:element t) (:template t) (= :native t) (:pointer t) (:record t) (:reference t) (host-name? t))
                   "Expected an array or native receiver" form)
            (check (or (:spelling (:type index)) (#{'int 'unsigned 'size_t :native} (:type index)))
                   "Expected an integer index" form)
            {:owner owner :index index
             :readonly (or (:readonly owner) (:readonly t))
             :type (or (:element t) (when (map? (:pointer t)) (:pointer t)) :native)})))
      (expression ctx env receiver) path)))

;; A standalone shader uses its own builtins and overloaded operators.
;; Keep shared math on the checked path so its C translations remain valid.
(defn shader-expression [ctx env form]
  (let [expr #(expression ctx env %)]
    (cond
      (and (= :metal (:target ctx)) (reader/float-literal? form)) {:value (:text form)}
      (and (= :metal (:target ctx)) (qualified-symbol? form)) {:value (scoped-name form)}
      (symbol? form) (variable (assoc ctx :native? true) env form)
      (boolean? form) {:value (str form)}
      (or (int? form) (double? form)) {:value form}
      (seq? form)
      (let [[op & args] form]
        (check (and (simple-symbol? op) (not (dialects/heads op))) "Expected a shader operation" form)
        (case op
          (get get-in) (selection ctx env form)
          (asm addr deref cast) (check false "Unsupported shader operation" form)
          (if not rem = not= > < >= <= bit-and bit-or bit-shift-left bit-shift-right + - * / and or)
          (do
            (check (case op if (= 3 (count args)) not (= 1 (count args))
                         - (seq args) (+ * / and or) (<= 2 (count args)) (= 2 (count args)))
                   "Invalid shader operator arity" form)
            {:op op :args (mapv expr args)})
          init (let [[sep t & fields] args]
                 (check (and (= :metal (:target ctx)) (= :- sep) (simple-symbol? t) (seq fields))
                        "Expected (init :- Type fields...) in Metal" form)
                 {:op :aggregate :result t :args (mapv expr fields)})
          call-in (do (check (and (= :metal (:target ctx)) (<= 2 (count args))) "Expected a Metal method path" form)
                      {:op :invoke :callee (selection ctx env form) :args (mapv expr (drop 2 args))})
          {:op :invoke :callee (if (= :metal (:target ctx))
                                (variable (assoc ctx :native? true) env op)
                                {:name op})
           :args (mapv expr args)}))
      :else (check false "Expected a shader expression" form))))

;; Expand to ordinary CJC branches so each test runs at most once.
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

;; Expand only supported syntax. Never evaluate the input as Babashka code.
(defn expression [{:keys [target] :as ctx} locals form]
  (cond
    (and (seq? form) (= 'cond (first form))) (expression ctx locals (expand-cond form true))
    (:shader? ctx) (assoc (shader-expression ctx locals form) :type :native)
    (and (seq? form) (= '-> (first form))) (expression ctx locals (macroexpand-1 form))
    (reader/native-string? form)
    (do (check (:native? ctx) "Prefixed strings require a native module" form)
        (update (expression ctx locals (:text form)) :value #(str (:prefix form) %)))
    (and (:native? ctx) (string? form))
    (do (check (re-matches #"[ -~\n\t\r]*" form) "Expected printable ASCII or a line break or tab" form)
        {:type :native :value (str/replace (pr-str form) "?" "\\?")})
    (and (:native? ctx) (boolean? form)) {:type 'bool :value (if form 1 0)}
    (and (int? form) (= target :c)) {:type 'int :value form}
    (reader/unsigned-long-long? form)
    (do (check (:native? ctx) "ULL suffixes require a native module" form)
        {:type :native :value (:text form)})
    (reader/float-literal? form)
    (do (check (= target :c) "Float suffixes require a native target" form)
        {:type 'float :value (:text form)})
    (double? form) {:type 'double :value form}
    (symbol? form) (variable ctx locals form)
    (and (= target :c) (seq? form) (#{'get 'get-in} (first form)))
    (do (check (= 3 (count form)) "Expected receiver and selector or path" form)
        (selection ctx locals form))
    (and (:native? ctx) (seq? form) (#{'cast 'objc/bridge} (first form)))
    (let [[op value sep type] form
          _ (check (and (= 4 (count form)) (= :- sep))
                   (str "Expected (" op " value :- Type)") form)
          t (binding-type (expand-type type))]
      (check (and t (not (:struct t)) (not (:element (:pointer t)))) "Invalid cast type" form)
      {:op op :type t :args [(expression ctx locals value)]})
    (and (:native? ctx) (seq? form) (= 'init (first form)))
    (let [[_ sep raw & args] form
          item (expand-type raw)
          t (or (struct-type item) (template-type item) (when (host-name? item) item))]
      (check (and (= :- sep) t (seq args)) "Expected (init :- Type fields...)" form)
      {:type t :op 'init :args (mapv #(expression ctx locals %) args)})
    (seq? form) (analyze-call ctx locals form false)
    :else (check false "Expected a number, variable or call" form)))

(defn named-call [ctx locals [op & args :as form] statement?]
  (let [nodes (mapv #(expression ctx locals %) args)
        types (mapv #(let [t (:type %)] (if (:spelling t) :native t)) nodes)
        [result & params] (or (native-signature op types) (signature ctx op types))]
    (check (and result (or statement? (not= 'void result)) (= (count types) (count params))
                (every? true? (map compatible? params types))
                (not (and (some #{:native} types) (#{'min 'max 'mix} op))))
           (str "Invalid call " op " " types) form)
    (when statement?
      (check (or (get (:functions ctx) op) (external-call? ctx op))
             "Expected a function call" form))
    ;; Only the arguments repeated by the target expansion need a binding.
    (let [repeated (cond
                     (and (= result 'int) (#{'min 'max} op)) nodes
                     (and (= :c (:target ctx)) (= op 'mix) (= result 'double)) (take 1 nodes)
                     (and (= :glsl (:target ctx)) (= op 'sinh)) nodes)]
      (doseq [node repeated]
        (check (or (:name node) (:value node))
               (str "Bind the repeated argument of " op " to a local first") form)))
    (cond-> {:type result :op op :args nodes}
      (= op 'deref) (assoc :readonly (:readonly (first types))))))

(defn objc-label? [label]
  (and (simple-keyword? label) (re-matches #"[A-Za-z_]\w*" (name label))))

(defn analyze-call [ctx locals [op & args :as form] statement?]
  (check (symbol? op) "Expected a function name, member, call or call-in" form)
  (check (not= op 'case) "case is a statement" form)
  (check (not (#{'pp/when 'pp/if 'pp/define 'pp/include 'pp/_include 'pp/import} op)) "Invalid preprocessor directive in expression" form)
  (let [explicit? (#{'call 'call-in} op)]
    (cond
      (= op 'asm) (check false "Assembly is a statement" form)

      (#{'objc/bridge 'objc/autoreleasepool 'objc/synchronized} op)
      (check false "Invalid Objective-C form in expression" form)

      (#{'objc/block 'cpp/lambda} op)
      (let [[sep result params & body] args]
        (check (and (:native? ctx) (not statement?) (= :- sep) (vector? params) (seq body))
               (str "Expected (" op " :- result [parameters] body ...)") form)
        ;; Captures are read-only. Loop exits and returns belong to this block.
        (let [inner (-> ctx (dissoc :in-loop)
                        (update :mutable #(set (filter (set (keys (:globals ctx))) %))))
              node (analyze-callable inner locals op result params body form)]
          {:op op :type :native :result (tag (:name node))
           :params (:params node) :body (:body node)}))

      (#{'objc/selector 'objc/send} op)
      (let [selector? (= op 'objc/selector)
            operands (if selector? args (rest args))
            [parts tail] (split-with #(not= '& %) operands)
            unary? (= 1 (count parts))
            labels (take-nth 2 parts)
            values (take-nth 2 (rest parts))]
        (check (and (:native? ctx) (seq parts)
                    (or unary? (even? (count parts)))
                    (every? objc-label? labels)
                    (if selector?
                      (and (empty? tail) (every? #{'_} values))
                      (or (empty? tail) (and (not unary?) (next tail) (not-any? #{'&} (rest tail))))))
               (if selector?
                 "Expected #[:method] or #[:label _ ...]"
                 "Expected #[receiver :method] or #[receiver :label value ...]") form)
        (if selector?
          {:type :native
           :value (str "@selector(" (if unary? (name (first labels))
                                      (apply str (map #(str (name %) ":") labels))) ")")}
          {:op :message :type :native :owner (expression ctx locals (first args))
           :labels (mapv name labels)
           :args (mapv #(expression ctx locals %) (concat values (rest tail)))}))

      (= op 'cpp/new)
      (let [[t & values] args]
        (check (and (:native? ctx) (simple-symbol? t)) "Expected a native type name" form)
        {:op :invoke :type :native :callee {:value (str "new " (identifier t))}
         :args (mapv #(expression ctx locals %) values)})

      (namespace op)
      (do
        (check (:native? ctx) "Qualified calls require a native-only module" form)
        {:op :invoke :type :native
         :callee {:value (scoped-name op)}
         :args (mapv #(expression ctx locals %) args)})

      (or explicit? (re-find #"->|\." (name op)))
      (do
        (check (:native? ctx) "Selected calls require a native-only module" form)
        (when explicit?
          (check (<= 2 (count args)) "Expected a receiver and selector or path" form))
        {:op :invoke :type :native
         :callee (if explicit? (selection ctx locals form) (variable ctx locals op))
         :args (mapv #(expression ctx locals %) (if explicit? (drop 2 args) args))})
      :else (named-call ctx locals form statement?))))

;; Inspect the source token before expansion. A call or variable always needs a
;; declared type, even when its result is known to the expression checker.
(defn literal-type [form]
  (cond
    (reader/unsigned-long-long? form) :ull
    (reader/float-literal? form) 'float
    (int? form) 'int
    (double? form) 'double
    (boolean? form) 'bool))

(defn pointer-type [[op item]]
  (let [readonly (and (seq? item) (= 'const (first item)) (= 2 (count item)))
        base (if readonly (second item) item)
        tag (struct-type base)
        t (cond
            (and (seq? item) (arc-qualifiers (first item)))
            (do (check (and (= 2 (count item)) (host-name? (second item)))
                       "Expected an ARC-qualified object alias" item)
                {:pointer (second item) :ownership (arc-qualifiers (first item))})
            (pointer-form? item) {:pointer (pointer-type item)}
            (template-type item) {:pointer (template-type item)}
            tag {:record (:struct tag)}
            (simple-symbol? base) {:pointer base}
            :else (check false "Expected pointer target or (const type)" item))]
    (reduce (fn [inner _] {:pointer inner})
            (cond-> t readonly (assoc :readonly true))
            (rest (name op)))))

(defn binding-type [t]
  (or (type-spelling t)
      (when (simple-symbol? t) t)
      (struct-type t)
      (template-type t)
      (when (pointer-form? t)
        (let [item (second t)]
          (if (and (= '* (first t)) (vector? item))
            (let [row (array-type item)]
              {:pointer row :readonly (:readonly row)})
            (pointer-type t))))))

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

(defn bindings [items form]
  (loop [xs (seq items) pairs []]
    (if-not xs
      pairs
      (let [[x sep t] xs
            typed? (= sep :-)
            [x t] (if typed? (storage-type x (expand-type t)) [x t])
            type (if typed?
                   (or (binding-type t) (when (= 'local (first form)) (reference-type t)))
                   (literal-type sep))
            values (if typed? (drop 3 xs) (next xs))]
        (check (and (simple-symbol? x) (not (tag x))
                    type (seq values))
               "Expected name :- type value or name literal" (if (symbol? x) x form))
        (recur (next values) (conj pairs [(vary-meta x assoc :tag type) (first values)]))))))

(defn single-binding [items form]
  (let [pairs (bindings items form)]
    (check (= 1 (count pairs)) "Expected one binding" form)
    (first pairs)))

(defn bind-local [ctx env x init]
  (check-fresh env x)
  (let [t (tag x)
        value (expression ctx env init)]
    (check (or (:native? ctx) (not (or (:arc (meta x)) (:template t) (:pointer t) (:record t) (:reference t))))
           "Expected a native-only module" x)
    (check (and (compatible? t (:type value))
                (or (not= :native (:type value))
                    (#{'int 'float 'double 'bool 'unsigned :ull} t)
                    (:shader? ctx) (:spelling t) (:struct t) (:template t) (:pointer t) (:record t) (:reference t) (and (:native? ctx) (host-name? t))))
           "Initializer does not match declared type" x)
    [(assoc env x t) {:op :declare :name x :value value :source x}]))

(defn loop-binding [ctx env [_ items _ :as form]]
  (check (and (= 3 (count form)) (vector? items)) "Expected one loop binding and body" form)
  (let [[x init] (single-binding items form)]
    (bind-local ctx env x init)))

;; A native loop has one accumulator. Only a tail branch can jump back.
(defn loop-tail [ctx env x result form]
  (let [op (when (seq? form) (first form))]
    (case op
      cond (loop-tail ctx env x result (expand-cond form true))
      let (let [[scope {:keys [name value]}] (loop-binding ctx env form)]
            {:binding name :value value
             :body (loop-tail ctx scope x result (last form))})
      if (let [[_ test yes no] form
               pred (expression ctx env test)]
           (check (and (= 4 (count form)) (= 'bool (:type pred))) "Invalid loop condition" form)
           (let [a (loop-tail ctx env x result yes)
                 b (loop-tail ctx env x result no)]
             (if (and (:return a) (:return b))
               {:return {:op 'if :type result :args [pred (:return a) (:return b)]}}
               {:test pred :yes a :no b})))
      recur (let [value (expression ctx env (second form))]
              (check (and (= 2 (count form)) (= (env x) (:type value))) "Invalid recur" form)
              {:update x :value value})
      (let [value (expression ctx env form)]
        (check (= result (:type value)) "Wrong loop return type" form)
        {:return value}))))

(defn analyze-result [ctx env f form]
  (if (and (seq? form) (= 'loop (first form)))
    (do (check (= :c (:target ctx)) "Expected a native loop" form)
        (let [[scope {:keys [name value]}] (loop-binding ctx env form)]
          {:type (tag f) :binding name :value value
           :body (loop-tail ctx scope name (tag f) (last form))}))
    (expression ctx env form)))

(defn value-name? [t]
  (and (simple-symbol? t) (not= 'void t)))

(defn reference-type [t]
  (when (and (seq? t) (= '& (first t)) (= 2 (count t)))
    (let [item (second t)
          readonly (and (seq? item) (= 'const (first item)) (= 2 (count item)))
          base (if readonly (second item) item)]
      (check (or (value-name? base) (template-type base)) "Expected a named reference target" t)
      {:reference (or (template-type base) base) :readonly (boolean readonly)})))

(declare analyze-block)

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

(defn statement [{:keys [mutable in-loop] :as ctx} env form]
  (check (or (= :c (:target ctx)) (:shader? ctx))
         "Native statements are unavailable in shaders" form)
  (check (seq? form) "Expected a statement" form)
  (let [[op arg & body] form
        rule (dialects/lookup (:dialect ctx) :statement form)
        parsed (when rule (dialects/parse rule form))]
    (check (and (symbol? op) (or rule (not (dialects/heads op)))) "Expected a statement" form)
    (case (or (:analyze rule) op)
      cond (statement ctx env (expand-cond form false))
      asm
      (let [volatile? (= :volatile arg)
            lines (if volatile? body (rest form))]
        (check (and (:native? ctx) (seq lines) (every? string? lines))
               "Expected (asm string ...) with optional :volatile before the strings" form)
        {:op :asm :value (expression ctx env (str/join "\n" lines)) :volatile? volatile?})
      return
      (if (= 'void (:return-type ctx))
        (do (check (= 1 (count form)) "Expected (return)" form) {:op :return})
        (let [value (expression ctx env arg)]
          (check (and (= 2 (count form)) (compatible? (:return-type ctx) (:type value)))
                 "Invalid early return" form)
          {:op :return :value value}))
      if
      (let [test (expression ctx env arg)]
        (check (and (compatible? 'bool (:type test)) (= 2 (count body))) "Expected condition and two statements" form)
        {:op :when :test test
         :body (analyze-block ctx env [(first body)])
         :otherwise (analyze-block ctx env [(second body)])})
      case
      (let [pairs (partition 2 body)
            labels (map first pairs)]
        (check (and (:native? ctx) (seq pairs) (apply distinct? labels)
                    (every? #(or (simple-symbol? %) (integer? %)) labels))
               "Expected distinct integer or enum labels and statements" form)
        {:op :case :test (expression ctx env arg)
         :branches (mapv (fn [[label branch]]
                           [(expression ctx env label) (analyze-block ctx env [branch])])
                         pairs)
         :otherwise (when (odd? (count body)) (analyze-block ctx env [(last body)]))})
      objc/synchronized
      (do (check (and (:native? ctx) (seq body)) "Expected (objc/synchronized lock body ...)" form)
          {:op :synchronized :value (expression ctx env arg) :body (analyze-block ctx env body)})
      objc/autoreleasepool
      (do (check (and (:native? ctx) (next form)) "Expected a native autorelease pool body" form)
          {:op :pool :body (analyze-block ctx env (rest form))})
      cast
      (do (check (= (last form) 'void) "Only a cast to void can stand alone" form)
          {:op :call :value (expression ctx env form)})
      (set! set-in!)
      (let [direct? (and (= op 'set!) (= 1 (count body)))]
        (check (or direct? (= 2 (count body))) "Expected assignment target and value" form)
        (let [lhs (if direct? (expression ctx env arg) (selection ctx env form))
              rhs (expression ctx env (last body))]
          (check (not (:readonly lhs)) "Cannot write through a read-only input" form)
          (check (not (:element (:type lhs))) "Cannot assign an entire array" form)
          (check (or (:index lhs) (and (= :native (:type lhs)) (or (:name lhs) (:field lhs) (= 'deref (:op lhs))))
                     (and direct? (contains? mutable arg) (not (:element (:type lhs)))))
                 "Cannot assign to immutable binding" arg)
          (check (or (= :native (:type lhs)) (compatible? (:type lhs) (:type rhs)))
                 "Assignment type mismatch" form)
          {:op :assign :lhs lhs :value rhs}))
      doseq
      (let [[x sep spec items & more] (when (vector? arg) arg)
            spec (expand-type spec)
            t (or (reference-type spec) (binding-type spec))]
        (check (and (:native? ctx) (simple-symbol? x) (not (tag x)) (= :- sep)
                    t (not= t 'void) items (zero? (mod (count arg) 4)) (seq body))
               "Expected [item :- type, collection] and a body" form)
        (check-fresh env x)
        {:op :doseq :name (vary-meta x assoc :tag t) :value (expression ctx env items)
         :body (analyze-block (assoc ctx :in-loop true) (assoc env x t)
                              (if (seq more)
                                [(with-meta (list* 'doseq (vec more) body) (meta form))]
                                body))})
      :counted-loop
      (let [{:keys [bindings body]} parsed
            [i & items] bindings
            typed? (= :- (first items))
            index-type (if typed? (second items) 'int)
            [bound & pairs] (if typed? (drop 2 items) items)]
        (check (and (simple-symbol? i) (even? (count bindings))
                    (#{'int 'unsigned 'size_t} index-type)
                    (or (and (pos-int? bound) (<= bound 2147483647))
                        (and (simple-symbol? bound) (= index-type (env bound)) (not (contains? mutable bound)))))
               "Expected a positive literal or immutable bound matching the dotimes index" form)
        (check-fresh env i)
        {:op :dotimes :name i :type index-type :bound (if (symbol? bound) (identifier bound) bound) :gnu89? (:gnu89? ctx)
         :body (analyze-block (assoc ctx :in-loop true) (assoc env i index-type)
                              (if (seq pairs)
                                [(with-meta (list* op (vec pairs) body) (meta form))]
                                body))})
      ;; Both branches are checked here. The native preprocessor selects one at build time.
      (pp/when pp/if)
      (let [two? (= op 'pp/if)]
        (check (and (:native? ctx) (if two? (= 2 (count body)) (seq body)))
               "Expected native build condition and branches" form)
        {:op :flag :test (flag-condition arg)
         :body (analyze-block ctx env (if two? [(first body)] body))
         :otherwise (when two? (analyze-block ctx env [(second body)]))})
      :conditional
      (let [test (expression ctx env (:expr parsed))]
        (check (compatible? 'bool (:type test)) "Expected condition and body" form)
        {:op (:op rule) :test test
         :body (analyze-block (assoc ctx :in-loop (or in-loop (:loop rule))) env (:body parsed))})
      :simple {:op (:op rule)}
      (break continue)
      (do (check (and in-loop (= 1 (count form))) "Expected loop control inside a loop" form)
          {:op (keyword op)})
      {:op :call :value (if (:shader? ctx) (expression ctx env form)
                            (analyze-call ctx env form true))})))

(defn array-init [ctx env {:keys [element length]} values form]
  (check (and (vector? values) (= length (count values))) "Expected one initializer per element" form)
  {:op :array-init
   :args (mapv (fn [v]
                 (if (:element element)
                   (array-init ctx env element v form)
                   (let [arg (expression ctx env v)]
                     (check (compatible? element (:type arg)) "Wrong array element type" form)
                     arg)))
               values)})

;; Only the function's final form produces a result. Child blocks inherit
;; the environment, but their declarations never escape the block.
(defn analyze-block [ctx env forms & [result-fn]]
  (loop [ctx ctx, env env, [form & more :as remaining] forms, nodes []]
    (let [op (when (seq? form) (first form))
          rule (dialects/lookup (:dialect ctx) :block form)
          spec (when (and rule (= :- (nth form 2 nil)))
                 (expand-type (nth form 3 nil)))
          returning (when-not more result-fn)]
      (cond
        (empty? remaining) nodes
        (#{'let 'do} op)
        (let [[items & body] (if (= 'do op) (cons [] (rest form)) (rest form))]
          (check (and (vector? items) (seq body)) "Invalid let" form)
          (let [[inner decls] (reduce (fn [[scope ds] [x init]]
                                        (let [[scope decl] (bind-local ctx scope x init)]
                                          [scope (conj ds decl)]))
                                      [env []] (bindings items form))
                block (into decls (analyze-block ctx inner body returning))]
            ;; A trailing let may still need its own declaration block in C89.
            (if (or more (and (:gnu89? ctx) (seq nodes) (seq decls)))
              (recur ctx env more (conj nodes {:op :scope :body block :source form}))
              (into nodes block))))
        ;; A naked adapter supplies its own return instruction or tail jump.
        (and returning (not (and (= op 'asm) (some #{'naked} (:attributes (meta returning))))))
        (let [result (analyze-result ctx env returning form)]
          (check (compatible? (tag returning) (:type result)) "Wrong return type" form)
          (conj nodes {:op :return :value result :source form}))
        (and (:array rule) (= 5 (count form)) (= :- (nth form 2))
             (vector? spec))
        (let [[_ x _ _ values] form
              t (array-type spec)]
          (check (and (or (:native? ctx) (= :metal (:target ctx))) (simple-symbol? x) (not (tag x))) "Expected native array" form)
          (check-fresh env x)
          (recur ctx (assoc env x t) more
                 (conj nodes {:op :declare :name (vary-meta x assoc :tag t)
                              :static? (:static rule) :value (array-init ctx env t values form) :source form})))
        (and (:storage rule) (= 4 (count form)) (= :- (nth form 2)))
        (let [[x spec] (storage-type (second form) spec)
              t (or (when (or (:shader? ctx) (:static rule) (string? spec) (:arc (meta x))) (binding-type spec))
                    (when (host-name? spec) spec) (struct-type spec) (array-type spec true))]
          (check (and (or (:native? ctx) (:shader? ctx)) (simple-symbol? x) (not= 'void t)
                      (not (:readonly t)) (not (tag x))) "Expected writable native storage" form)
          (check-fresh env x)
          (recur (update ctx :mutable (fnil conj #{}) x)
                 (assoc env x t) more (conj nodes {:op :storage :name (vary-meta x assoc :tag t)
                                                      :static? (:static rule) :source form})))
        (= :binding (:analyze rule))
        (let [[x init] (single-binding (rest form) form)
              static? (:static rule)
              _ (when static?
                  (check (and (:native? ctx) (literal-type init)
                              (#{'bool 'int 'unsigned 'float 'double :ull} (tag x)))
                         "Expected a native static scalar with a literal initializer" form))
              [scope decl] (bind-local ctx env x init)]
          (recur (cond-> ctx (:mutable rule) (update :mutable (fnil conj #{}) x))
                 scope more (conj nodes (assoc decl :static? static?))))
        :else (recur ctx env more (conj nodes (assoc (statement ctx env form) :source form)))))))

;; A callback signature has unnamed parameter types. The pointer stars
;; surround the declared name, separate from any stars in the return type.
(defn callback-type [t]
  (when (and (pointer-form? t) (seq? (second t)) (= 'fn (first (second t))))
    (let [[op spec] t
          [_ result params] spec
          native-type (fn [x]
                        (let [type (binding-type x)]
                          (check (and type (not (:element (:pointer type)))) "Invalid callback type" x)
                          type))]
      (check (and (= 3 (count spec)) (vector? params) (not-any? #{'void} params))
             "Expected (fn result [parameter-types]) with [] for no arguments" spec)
      {:callback (name op) :result (native-type result) :params (mapv native-type params)})))

(defn typed-names [form args & [static?]]
  (check (zero? (mod (count args) 3)) "Expected name :- type" form)
  (mapv (fn [[x sep t]]
          (check (and (simple-symbol? x) (not (tag x)) (= :- sep)) "Expected name :- type" x)
          (let [[x t] (storage-type x (expand-type t))
                type (or (callback-type t) (binding-type t)
                         (when (symbol? form) (reference-type t))
                         (when (and (seq? t) (= 'const (first t)) (= 2 (count t)) (value-name? (second t)))
                           {:qualified (second t) :readonly true})
                         (when (vector? t) (array-type t static?)))]
            (check type "Invalid parameter or field type" t)
            (vary-meta x assoc :tag type)))
        (partition 3 args)))

(defn callable-signature [f raw params]
  (let [result (binding-type (expand-type raw))]
    (check (and result (not (:element (:pointer result))) (not (tag f))) "Invalid return type" f)
    [(vary-meta f assoc :tag result)
     (typed-names f params)]))

(defn analyze-callable [{:keys [target scalar-only? native?] :as ctx} env f result params body form]
  (let [[f params] (callable-signature f result params)
        built-in (cond-> '#{double bool}
                 (not scalar-only?) (into '#{vec2 vec3})
                 (= target :c) (into '[int float])
                 (:native? ctx) (conj 'unsigned))
        valid? #(or (built-in %) (spelled-type? %) (and (:shader? ctx) (simple-symbol? %)) (and (:native? ctx) (or (:struct %) (:template %) (:pointer %) (:record %) (host-name? %))))
        ids (map identifier params)]
    (check (or (valid? (tag f))
               (and (or (= target :c) (:shader? ctx)) (= 'void (tag f)))) "Invalid return type" f)
    (doseq [p params]
      (check (or (valid? (tag p))
                 (and (:native? ctx) (or (:callback (tag p)) (:qualified (tag p)) (:reference (tag p)) (:element (tag p)))))
             "Invalid parameter type or missing array length" p)
      (check-fresh env p))
    (check (= (count ids) (count (set ids))) "Duplicate parameter" form)
    {:name f :params params :source form
     :body (analyze-block (cond-> (assoc ctx :return-type (tag f))
                            (:shader? ctx) (update :mutable into (filter #(:spelling (tag %)) params))
                            (and native? (= 'defn (first form))) (assoc-in [:functions f] (mapv tag (cons f params))))
                          (merge env (zipmap params (map tag params)))
                          body (when-not (= 'void (tag f)) f))}))

(defn analyze [{:keys [native? dialect] :as ctx} form]
  (let [rule (dialects/lookup dialect :module form)
        _ (check (= :function (:analyze rule)) "Expected defn" form)
        {f :name result :type :keys [params body options]} (dialects/parse rule form)]
    (when options
      (check (and (or native? (= :metal (:target ctx))) (= [:fn-prefix] (keys options)) (simple-symbol? (:fn-prefix options)))
             "Expected {:fn-prefix identifier} on a native or Metal function" form))
    (check (not (#{'call 'call-in} f)) "Reserved call form" f)
    (assoc (analyze-callable ctx (:globals ctx) f result params body form)
           :prefix (:fn-prefix options))))

;; Shared vector operations bind to the embedding C host. GLSL has built-ins.
(def ^:dynamic *vector-names* {})

(defn vector-name [op]
  (let [x (*vector-names* op)]
    (check x (str "Missing C :vector-names entry " op) op)
    (identifier x)))

(declare type-name)

(defn callback-declaration [target {:keys [result params callback]} id]
  (str (type-name target result) (when-not (or (:pointer result) (:record result)) " ")
       "(" callback id ")("
       (if (empty? params) "void" (str/join ", " (map #(type-name target %) params))) ")"))

(defn cpp-type-id [arg]
  (if (symbol? arg)
    (scoped-name arg)
    (if-let [callback (callback-type arg)]
      (callback-declaration :c callback "")
      (let [t (binding-type arg)]
        (check t "Expected a native C++ type" arg)
        (type-name :c t)))))

(defn template-argument [arg]
  (if (integer? arg) (str arg) (cpp-type-id arg)))

(defn type-name [target t]
  (case [target t]
    [:glsl double] (if *shared-types* "float" "double")
    [:c bool] "int"
    [:c :ull] "unsigned long long"
    [:c vec2] (vector-name :vec2)
    [:c vec3] (vector-name :vec3)
    (cond
      (:spelling t) (:spelling t)
      (:template t) (str (scoped-name (:template t)) "<"
                         (str/join ", " (map template-argument (:arguments t))) ">")
      (:reference t) (str (when (:readonly t) "const ") (type-name target (:reference t)) " &")
      (:qualified t) (str "const " (type-name target (:qualified t)))
      (:struct t) (str "struct " (identifier (:struct t)))
      (map? (:pointer t)) (str (type-name target (:pointer t)) (if (:template (:pointer t)) " *" "*"))
      (:pointer t) (str (when (:readonly t) "const ") (identifier (:pointer t))
                        (when-let [ownership (:ownership t)] (str " " ownership)) " *")
      (:record t) (str (when (:readonly t) "const ") "struct " (identifier (:record t)) " *")
      :else (identifier t))))

(defn c-name [op]
  (case op
    vec2 (vector-name :make2)
    vec3 (vector-name :make3)
    normalize (vector-name :normalize)
    abs "fabsf"
    nil))

(declare emit-block declaration)
(def ^:dynamic *block-indent* "")

(defn emit-expr [target {:keys [name value op args type field owner access index callee labels result params body]}]
  (cond
    index (str (emit-expr target owner) "[" (emit-expr target index) "]")
    field (str (emit-expr target owner) access (identifier field))
    name (identifier name)
    value (str value)
    :else
    (let [[a b t :as xs] (mapv #(emit-expr target %) args)
          call (fn [f] (str f "(" (str/join ", " xs) ")"))
          c? (= target :c)]
      (case op
        (objc/block cpp/lambda)
        (let [cpp? (= op 'cpp/lambda)]
          (str (if cpp? "[=]" (str "^" (type-name target result)))
               "(" (str/join ", " (map #(declaration target %) params)) ")"
               (when cpp? (str " -> " (type-name target result))) " {\n"
               (emit-block target nil (str *block-indent* "    ") body)
               *block-indent* "}"))
        :message (str "[" (emit-expr target owner) " "
                      (if (seq xs)
                        (str (str/join " " (map #(str %1 ":" %2) labels xs))
                             (apply str (map #(str ", " %) (drop (count labels) xs))))
                        (first labels)) "]")
        :aggregate (str (identifier result) "{" (str/join ", " xs) "}")
        :invoke (call (emit-expr target callee))
        objc/bridge (str "((__bridge " (type-name target type) ")" a ")")
        cast (str "((" (type-name target type) ")" a ")")
        addr (str "(&" a ")")
        deref (str "(*" a ")")
        not (str "(!" a ")")
        init (let [t (type-name target type)]
               (str (if (:template type) t (str "(" t ")")) "{" (str/join ", " xs) "}"))
        if (str "(" a " ? " b " : " t ")")
        unsigned (str "(unsigned)" a)
        bit-not (str "(~" a ")")
        (bit-and bit-or bit-xor bit-shift-left bit-shift-right)
        (str "(" a " " (bit-operators op) " " b ")")
        rem (str "(" a " % " b ")")
        quot (str "(" a " / " b ")")
        (and or) (str "(" (str/join (if (= op 'and) " && " " || ") xs) ")")
        = (str "(" a " == " b ")")
        not= (str "(" a " != " b ")")
        double (str "(double)" a)
        int (str "(int)" a)
        float (str "(float)" a)
        (min max) (if (= type 'int)
                    (str "(" a (if (= op 'min) " < " " > ") b " ? " a " : " b ")")
                    (call (if c? (str "f" op (when (= type 'float) "f")) (str op))))
        (+ * - / > < <= >=) (cond
                        (and c? (= type 'vec2)) (call (vector-name :scale2))
                        (nil? b) (str "(-" a ")")
                        :else (str "(" (str/join (str " " op " ") xs) ")"))
        mix (if c?
              (case type
                double (str "(" a " + " t " * (" b " - " a "))")
                vec2 (call (vector-name :mix2))
                vec3 (call (vector-name :mix3)))
              (call "mix"))
        sinh (if c? (call "sinh") (str "((exp(" a ") - exp(-(" a "))) * 0.5)"))
        atan2 (call (if c? "atan2" "atan"))
        (call (or (and c? (c-name op)) (identifier op)))))))

(defn emit-tail [indent {:keys [binding value body test yes no update return]}]
  (let [deeper (str indent "    ")]
    (cond
      binding (str indent (type-name :c (tag binding)) " " (identifier binding) " = " (emit-expr :c value) ";\n"
                   (emit-tail indent body))
      test (str indent "if (" (emit-expr :c test) ") {\n" (emit-tail deeper yes)
                indent "}\n" (emit-tail indent no))
      update (str indent (identifier update) " = " (emit-expr :c value) ";\n"
                  indent "continue;\n")
      :else (str indent "return " (emit-expr :c return) ";\n"))))

(defn line-directive [file form]
  (when-let [row (and file (:row (meta form)))]
    (str "#line " row " " (pr-str (str file)) "\n")))

(defn array-declaration [name t]
  (loop [item t, suffix ""]
    (if (:element item)
      (let [n (:length item)]
        (recur (:element item) (str suffix "[" (if (symbol? n) (identifier n) n) "]")))
      (let [pointer? (or (:pointer item) (:record item))]
        (str (when (and (:readonly t) (not pointer?)) "const ") (type-name :c item)
             (when (and (:readonly t) pointer?) "const ")
             (when-not pointer? " ") name suffix)))))

;; A declaration can use a brace initializer in both C and C++. Keep the
;; compound literal for an init expression passed as an argument.
(defn emit-initializer [target value]
  (case (:op value)
    :array-init (str "{" (str/join ", " (map #(emit-initializer target %) (:args value))) "}")
    init (str "{" (str/join ", " (map #(emit-expr target %) (:args value))) "}")
    (emit-expr target value)))

(defn attributes [target x]
  (when-let [names (:attributes (meta x))]
    (check (= target :c) "Attributes require native declarations" x)
    (str "__attribute__((" (str/join ", " (map identifier names)) ")) ")))

(defn plain-declaration [target x]
  (let [t (tag x)]
    (cond
      (:callback t) (callback-declaration target t (identifier x))
      (:element t) (array-declaration (identifier x) t)
      (:element (:pointer t)) (array-declaration (str "(*" (identifier x) ")") (:pointer t))
      :else (str (when-let [q (:arc (meta x))] (str q " ")) (type-name target t)
                 (when-not (or (:record t) (:pointer t) (:reference t)) " ") (identifier x)))))

(defn declaration [target x]
  (str (attributes target x) (plain-declaration target x)
       (when (contains? (meta x) :metal)
         (let [attr (:metal (meta x))]
           (check (and (= :metal target) (string? attr)
                       (re-matches #"[A-Za-z_]\w*(?:\(\d+\))?" attr))
                  "Expected a Metal binding such as texture(0)" x)
           (str " [[" attr "]]")))))

(defn emit-block [target file indent nodes]
  (let [expr #(binding [*block-indent* indent] (emit-expr target %))]
    (apply str
      (for [{:keys [op name type lhs value test body branches otherwise source bound gnu89? static? volatile?]} nodes]
        (str (line-directive file source) indent
             (case op
               :storage (str (when static? "static ") (declaration target name) ";")
               :declare (str (when static? "static ") (declaration target name) " = " (emit-initializer target value) ";")
               :asm (str "__asm__" (when volatile? " volatile") "(" (expr value) ");")
               :call (str (expr value) ";")
               :assign (str (expr lhs) " = " (expr value) ";")
               (:discard :break :continue) (str (clojure.core/name op) ";")
               (:pool :synchronized)
               (str (if (= op :pool) "@autoreleasepool" (str "@synchronized(" (expr value) ")"))
                    " {\n" (emit-block target file (str indent "    ") body) indent "}")
               :doseq (str "for (" (declaration target name) " : " (expr value) ") {\n"
                           (emit-block target file (str indent "    ") body) indent "}")
               :dotimes (let [i (identifier name)
                              decl (str (type-name target type) " ")
                              pad (if gnu89? (str indent "    ") indent)]
                          ;; GNU89 requires the index outside the initializer.
                          ;; A surrounding block preserves the loop's scope.
                          (str (when gnu89? (str "{\n" pad decl i ";\n" pad))
                               "for (" (when-not gnu89? decl) i " = 0; " i " < " bound "; ++" i ") {\n"
                               (emit-block target file (str pad "    ") body) pad "}"
                               (when gnu89? (str "\n" indent "}"))))
               :case
               (let [pad (str indent "    ")
                     branch (fn [label statements]
                              (str pad label ": {\n"
                                   (emit-block target file (str pad "    ") statements)
                                   pad "    break;\n" pad "}\n"))]
                 (str "switch (" (expr test) ") {\n"
                      (apply str (for [[label statements] branches]
                                   (branch (str "case " (expr label)) statements)))
                      (when otherwise (branch "default" otherwise)) indent "}"))
               :flag
               (let [block #(str indent "{\n" (emit-block target file (str indent "    ") %) indent "}\n")]
                 (str "#if " test "\n" (block body)
                      (when otherwise (str indent "#else\n" (block otherwise)))
                      indent "#endif"))
               (:while :when :scope)
               (str (when test
                      (let [condition (expr test)]
                        (str (if (= :while op) "while " "if ")
                             (if (#{'< '> '<= '>= '= 'not= 'and 'or 'if} (:op test)) condition (str "(" condition ")")) " ")))
                    "{\n" (emit-block target file (str indent "    ") body) indent "}"
                    (when otherwise
                      (str " else {\n" (emit-block target file (str indent "    ") otherwise) indent "}")))
               :return
               (cond
                 (nil? value) "return;"
                 (:binding value)
                 (let [x (:binding value)]
                   (str (type-name target (tag x)) " " (identifier x) " = " (expr (:value value)) ";\n"
                        indent "for (;;) {\n" (emit-tail (str indent "    ") (:body value)) indent "}"))
                 :else (str "return " (expr value) ";")))
             "\n")))))

(defn prototype [target name params]
  (let [decl #(declaration target %)]
    (str (decl name) "(" (if (and (= target :c) (empty? params)) "void" (str/join ", " (map decl params))) ")")))

(defn emit-function [target linkage file {:keys [name params source body prefix]}]
  (str (line-directive file source)
       (when (:constructor (meta name)) "__attribute__((constructor)) ")
       linkage (when prefix (str (identifier prefix) " "))
       (prototype target name params) " {\n"
       (emit-block target file "    " body) "}\n"))

(def formats (:formats dialects/spec))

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

(defn read-module [source]
  (let [[decl & forms] (read-forms source)
        opts (when (seq? decl) (nth decl 2 nil))
        outputs (:outputs opts)]
    (check (and (seq? decl) (= 'ns (first decl)) (simple-symbol? (second decl))
                (#{3 4} (count decl)) (map? opts) (every? #{:outputs :fn-prefix} (keys opts)))
           "Expected (ns name {:outputs [...]} ...) with an optional :globals clause" decl)
    (check (and (vector? outputs) (seq outputs) (every? formats outputs)
                (= (count outputs) (count (set outputs))))
           "Expected distinct supported outputs" outputs)
    (when (some #{:metal} outputs)
      (check (= [:metal] outputs) "Metal requires a standalone shader" decl))
    (when (= 4 (count decl)) (check-globals (last decl)))
    (doseq [form (cons decl (module-members (if-let [[_ yes no] (module-choice forms)] (concat yes no) forms)))
            :let [name (when (and (seq? form) (= 'defn (first form))) (second form))]
            x (tree-seq coll? seq form)
            :when (or (:dllimport (meta x)) (:export (meta x)) (:extern-c (meta x)) (:constructor (meta x)))]
      (cond
        (:dllimport (meta x))
        (check (and (seq? form) (= 'extern (first form)) (identical? x (second form))
                    (vector? (nth form 4 nil)) (not (some #{:glsl} outputs)))
               "Use ^:dllimport on an external native function" x)
        (:extern-c (meta x))
        (check (and (identical? x name) (every? #{:c-header :cpp :objcpp} outputs))
               "Use ^:extern-c on a function in a C++ translation unit" x)
        (:constructor (meta x))
        (check (and (identical? x name) (every? #{:c :cpp :objc :objcpp} outputs)
                    (= 'void (nth form 3 nil)) (= [] (nth form 4 nil)))
               "Use ^:constructor on a native source function with signature :- void []" x)
        (and (seq? form) (#{'thread_local '_Thread_local} (first form)))
        (check (and (identical? x (second form)) (not (some #{:glsl} outputs)))
               "Use ^:export on the thread-local variable name" x)
        :else
        (check (and (or (= [:c-header] outputs) (= 'static (:fn-prefix opts))) (identical? x name))
               "Use ^:export on a function name with static linkage" x)))
    (when (contains? opts :fn-prefix)
      (check (and (every? #{:c :cpp :objc :objcpp} outputs) (simple-symbol? (:fn-prefix opts)))
             "Expected one function prefix identifier on native source outputs" decl))
    (check (seq forms) "Empty module" decl)
    (assoc opts :namespace (second decl) :forms forms)))

(defn module-stem [{:keys [namespace outputs]} filename]
  (let [stem (fs/strip-ext (fs/file-name filename))
        suffix (when (= 1 (count outputs)) (second (formats (first outputs))))
        target-suffix (fn [s] (some (fn [[_ ext]] (when (str/ends-with? s ext) ext))
                                    (vals formats)))]
    (doseq [[label s] [["filename" stem] ["namespace" (str namespace)]]]
      (check (= suffix (target-suffix s))
             (if suffix
               (str "Expected " label " ending in " suffix (when (= label "filename") ".cjc"))
               (str "Omit the target extension from the " label " for multiple outputs"))
             s))
    (if suffix (fs/strip-ext stem) stem)))

(defn file-expression [target globals value]
  (let [ctx {:target target :native? (= target :c) :shader? (#{:metal :glsl} target) :functions builtins :declared #{}}]
    (emit-expr target (expression ctx globals value))))

(defn enum-entry [target globals entry]
  (if (vector? entry)
    (let [[x value] entry]
      (check (= 2 (count entry)) "Expected [name value]" entry)
      [x (str (identifier x) " = " (file-expression target globals value))])
    [entry (identifier entry)]))

;; A const scalar has an ordinary value type when read, but no writable slot.
(defn- static-constant-type [[op _ sep spec :as form]]
  (and (= op 'static) (= sep :-) (= 5 (count form))
       (seq? spec) (= 'const (first spec)) (= 2 (count spec))
       (#{'int 'unsigned 'float 'double 'bool} (second spec))))

;; The native compiler resolves includes and checks their declarations.
(defn emit-declarations [target globals forms include-paths]
  (reduce
    (fn [[globals lines] [op arg & more :as form]]
      (check (or (= :c target)
                 (and (= :metal target) (#{'pp/include 'pp/_include 'pp/define 'pp/undef 'using-namespace 'defstruct 'enum} op))
                 (and (= target :glsl) (#{'pp/version 'pp/extension 'precision 'pp/include 'pp/_include 'pp/when 'pp/if 'pp/define} op))
                 (and (= op 'var) (#{2 3} (count more)) (= :- (first more))))
             "Expected a shader variable" form)
      (case op
        (pp/undef using-namespace)
        (do (check (and (= :metal target) (simple-symbol? arg) (empty? more))
                   "Expected one Metal name" form)
            [globals (conj lines (if (= op 'pp/undef)
                                   (str "#undef " (identifier arg) "\n")
                                   (str "using namespace " (identifier arg) ";\n")))])
        pp/extension
        (do (check (and (= target :glsl) (simple-symbol? arg) (= 1 (count more))
                        (#{:enable :require :warn :disable} (first more)))
                   "Expected #(extension NAME :behavior)" form)
            [globals (conj lines (str "#extension " (identifier arg) " : " (name (first more)) "\n"))])
        pp/version
        (do (check (and (= :glsl target) (pos-int? arg) (or (empty? more) (= '[es] more)))
                   "Expected #(version number [es])" form)
            [globals (conj lines (str "#version " arg (when (seq more) " es") "\n"))])
        precision
        (do (check (and (= :glsl target) (#{'highp 'mediump 'lowp} arg)
                        (= 1 (count more)) (simple-symbol? (first more))) "Invalid precision" form)
            [globals (conj lines (str "precision " arg " " (identifier (first more)) ";\n"))])
        (typedef using)
        (do
          (check (and (simple-symbol? arg) (= 2 (count more)) (= :- (first more)))
                 (str "Expected (" op " Name :- type)") form)
          (if (= op 'typedef)
            (let [alias (first (typed-names form (rest form)))]
              [globals (conj lines (str "typedef " (declaration target alias) ";\n"))])
            [globals (conj lines (str "using " (identifier arg) " = " (cpp-type-id (expand-type (second more))) ";\n"))]))
        (extern declare)
        (let [[sep type params] more]
          (check (or (= op 'extern) (vector? params)) "Expected a function declaration" form)
          (check (and (simple-symbol? arg) (= :- sep)
                      (or (= 2 (count more)) (and (= 3 (count more)) (vector? params))))
                 "Expected (extern name :- type) or (extern name :- result [parameters])" form)
          (if params
            (let [[f params] (callable-signature arg type params)]
              (check (= (count params) (count (set (map identifier params)))) "Duplicate parameter" form)
              [globals (conj lines (str (cond (= op 'declare) "static "
                                             (:dllimport (meta arg)) "__declspec(dllimport) "
                                             :else "extern ")
                                        (prototype target f params) ";\n"))])
            [globals (conj lines (str "extern " (declaration target (first (typed-names form (rest form)))) ";\n"))]))
        (static_assert _Static_assert)
        (do
          (check (and (some? arg) (or (and (= op 'static_assert) (empty? more))
                                      (and (= 1 (count more)) (string? (first more)))))
                 "Expected an assertion condition and a diagnostic string for C11" form)
          [globals (conj lines (str op "(" (file-expression target globals arg)
                                    (when (seq more) (str ", " (file-expression target globals (first more))))
                                    ");\n"))])
        (static var inline constexpr thread_local _Thread_local)
        (let [initialized? (not= 2 (count more))
              constant-type (static-constant-type form)
              [x value] (cond
                          constant-type (single-binding [arg :- constant-type (last more)] form)
                          initialized? (single-binding (rest form) form)
                          :else [(first (typed-names form (rest form) true)) nil])
              t (tag x)]
          (when (= target :glsl)
            (check (and (or (spelled-type? t) (simple-symbol? t)) (not (:arc (meta x))))
                   "Expected a shader interface type" form))
          (check (and (= arg x) (not= t 'void) (or (:pointer t) (:record t) (not (:readonly t))))
                 "Expected a native storage declaration" form)
          (check-fresh globals arg)
          (when (= op 'constexpr) (check initialized? "Expected a constexpr initializer" form))
          (when (and initialized? (= target :c) (not= op 'constexpr) (not (and (= op 'static) (seq? value))))
            (check (or (and (:spelling t) (literal-type value)) (= t (literal-type value))) "Expected a matching literal initializer" form))
          [(assoc globals arg t)
           (conj lines (str (case op static "static " inline "inline " constexpr "static constexpr "
                                       (thread_local _Thread_local)
                                       (str (when-not (:export (meta x)) "static ") op " ")
                                       var "") (when constant-type "const ") (declaration target x)
                            (when initialized?
                              (str " = " (file-expression target globals value)))
                            ";\n"))])
        pp/define
        (let [value (first more)]
          (check (and (simple-symbol? arg) (<= (count more) 1))
                 "Expected #(define NAME) or #(define NAME token)" form)
          [globals (conj lines (str "#define " (identifier arg)
                                    (when (seq more)
                                      (str " " (cond
                                                 (reader/macro-integer? value) (:text value)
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
                       (first (second (emit-declarations target globals [directive] include-paths))))]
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
                        (re-matches #"[a-zA-Z0-9_-]+\.(?:glsl|metal)" arg))
                   "Expected #(_include \"shader.glsl\") or #(_include \"shader.metal\")" form)
            [globals (conj lines (str "#_include \"" arg "\"\n"))])
        (pp/include pp/import)
        (let [angled? (= arg :<>)
              [path & options] (if angled? more (rest form))
              [option names] options]
          (check (and (string? path)
                      (re-matches (case target
                                    :metal #"(?:metal_stdlib|[a-zA-Z0-9_-]+\.(?:metal|glsl))"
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
        (let [entries (mapv #(enum-entry target globals %) (rest form))
              names (map first entries)]
          (check (seq names) "Expected enum constants" form)
          [(reduce (fn [env x] (check-fresh env x) (assoc env x 'int)) globals names)
           (conj lines (str "enum { " (str/join ", " (map second entries)) " };\n"))])))
    [globals []] forms))

(defn emit-interface [ctx [_ class sep base fields :as form]]
  (check (and (:native? ctx) (= 5 (count form)) (simple-symbol? class)
              (= :- sep) (simple-symbol? base) (vector? fields) (seq fields))
         "Expected (objc/interface Name :- Base [public fields])" form)
  (let [members (typed-names form fields)]
    (check (apply distinct? (map identifier members)) "Duplicate instance variable" form)
    (str "@interface " (identifier class) " : " (identifier base) " {\n@public\n"
         (apply str (for [x members] (str "    " (declaration :c x) ";\n")))
         "}\n@end\n")))

(defn emit-method [ctx [label sep result args & body :as form]]
  (check (and (simple-symbol? label) (objc-label? (keyword label)) (= :- sep) (vector? args)
              (#{0 3} (count args)) (seq body))
         "Expected (selector :- result [optional argument] body ...)" form)
  (let [{:keys [name params body]} (analyze-callable ctx (:globals ctx) label result args body form)
        param (first params)]
    (str "- (" (type-name :c (tag name)) ")" (clojure.core/name label)
         (when param (str ":(" (type-name :c (tag param)) ")" (identifier param)))
         " {\n" (emit-block :c nil "    " body) "}\n")))

(defn- emit-forms [target forms {:keys [externs only linkage standalone debug-file shared? gnu89?] :as options}]
  (check (not (contains? options :native-types)) "Use Name* for a native pointer or (> Name struct *) for a struct tag" :native-types)
  (let [declarations #{'using-namespace 'pp/undef 'pp/extension 'pp/version 'precision 'pp/when 'pp/if 'pp/define 'pp/include 'pp/_include 'pp/import 'using 'typedef 'constexpr 'static_assert '_Static_assert
                       'enum 'defstruct 'declare 'extern 'var 'static 'inline 'thread_local '_Thread_local}
        declaration? #(and (seq? %) (declarations (first %)))
        decls (filter declaration? forms)
        _ (when shared?
            (doseq [decl decls]
              (check (not (#{'pp/version 'precision 'using 'typedef 'constexpr 'static_assert '_Static_assert 'pp/define} (first decl)))
                     "Expected a native-only module" decl)))
        storage (keep #(when (#{'var 'static 'inline 'thread_local '_Thread_local} (first %)) (second %)) decls)
        _ (check (or (empty? storage) (not shared?))
                 "File storage requires a target-specific module" (first storage))
        native? (and (= target :c) (not shared?))]
    (check (or (and (= target :glsl) (seq storage))
               (some (complement declaration?) forms)
               (and native? (some #(#{'using 'typedef 'extern 'enum 'defstruct 'declare 'inline
                                       'pp/include 'pp/import 'pp/define} (first %)) decls)))
           "Expected a function, declaration or header" forms)
    (loop [forms forms
           ctx (let [scalar-only? (and standalone (= :c target) (empty? *vector-names*))]
                 {:target target :globals {}
                  :dialect (if (and (= target :glsl) (not (:shader-module? options)))
                             :shared-glsl
                             (or (:dialect options) target))
                  :shader? (:shader-module? options)
                  :scalar-only? scalar-only? :gnu89? gnu89?
                  :native? native? :mutable (apply disj (set storage) (map second (filter static-constant-type decls)))
                  :declared (into #{} (keep #(when (and (seq? %) (= 'defn (first %)))
                                                (identifier (second %)))) forms)
                  :functions (cond-> (merge builtins externs)
                               (not native?) (assoc 'atan2 '[double double double])
                               scalar-only? (dissoc 'vec2 'vec3))})
           output []]
      (cond
        (empty? forms) (str/join "\n" output)

        (and (seq? (first forms)) (= 'objc/interface (ffirst forms)))
        (recur (next forms) ctx (conj output (emit-interface ctx (first forms))))

        (and (seq? (first forms)) (#{'objc/implementation 'objc/deftype} (ffirst forms)))
        (let [[op class & tail :as form] (first forms)
              combined? (= op 'objc/deftype)
              methods (if combined? (drop 3 tail) tail)]
          (check (and native? (simple-symbol? class) (seq methods) (every? seq? methods))
                 "Expected (objc/implementation Name methods ...)" form)
          (recur (next forms) ctx
                 (conj output (str (when combined? (emit-interface ctx (take 5 form)))
                                   "@implementation " (identifier class) "\n"
                                   (str/join "\n" (map #(emit-method ctx %) methods)) "@end\n"))))

        (and (seq? (first forms)) (= 'cpp/namespace (ffirst forms)))
        (let [[_ scope & members :as form] (first forms)]
          (check (and native? (simple-symbol? scope) (seq members))
                 "Expected (cpp/namespace name declarations...)" form)
          (recur (next forms) ctx
                 (conj output (str "namespace " (identifier scope) " {\n"
                                   (emit-forms target members options) "}\n"))))

        (and (= target :metal) (seq? (first forms)) (= 'do (ffirst forms)))
        (let [body (analyze-block ctx (:globals ctx) (rest (first forms)))]
          (recur (next forms) ctx (conj output (emit-block target nil "" body))))

        (declaration? (first forms))
        (let [[group more] (split-with declaration? forms)
              [globals lines] (emit-declarations target (:globals ctx) group (:include-paths options))]
          (recur more (assoc ctx :globals globals) (into output lines)))

        :else
        (let [form (first forms)
              _ (check (seq? form) "Expected defn" form)
              {:keys [name params] :as fn-node} (analyze ctx form)]
          (check-fresh (:globals ctx) name)
          (check (or (= :metal target)
                     (not (some #(= (identifier name) (identifier %)) (keys (:functions ctx))))) "Duplicate function" name)
          (recur (next forms) (assoc-in ctx [:functions name] (mapv tag (cons name params)))
                 (cond-> output
                   (or (nil? only) (only name))
                   (conj (emit-function target (cond
                                                 (:extern-c (meta name)) "extern \"C\" "
                                                 (and native? (:export (meta name))) nil
                                                 :else linkage)
                                        (when (= target :c) debug-file) fn-node)))))))))

(defn emit [target forms options]
  (binding [*vector-names* (or (:vector-names options) {})
            *shared-types* (:shared? options)]
    (if-let [[test yes no] (module-choice forms)]
      (do (check (and (= target :c) (not (:shared? options)))
                 "Module alternatives require a native-only target" (first forms))
          (str "#if " test "\n" (emit-forms target yes options)
               "\n#else\n" (emit-forms target no options) "\n#endif\n"))
      (emit-forms target forms options))))

(defn compile-module
  "Validate all requested outputs before the caller writes any files."
  [{:keys [outputs forms fn-prefix] :as module} filename options]
  (let [stem (if (:standalone options)
               (module-stem module filename)
               (fs/strip-ext (fs/file-name filename)))]
    (mapv (fn [kind]
            (let [[target suffix dialect] (formats kind)
                  linkage (cond
                            fn-prefix (str (identifier fn-prefix) " ")
                            (= kind :c-header)
                            (if (and (:standalone options) (:inline? options true)) "static inline " "static "))]
              {:kind kind :filename (str stem suffix)
               :code (try (emit target forms
                                (assoc options :linkage linkage :dialect dialect
                                       :shader-module? (contains? #{[:glsl] [:metal]} outputs)
                                       :shared? (and (> (count outputs) 1) (boolean (some #{:glsl} outputs)))))
                          (catch clojure.lang.ExceptionInfo e
                            (throw (ex-info (str kind " " (ex-message e))
                                            (assoc (ex-data e) :output kind) e))))}))
          outputs)))
