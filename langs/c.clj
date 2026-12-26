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
(defn deeper [] (str *pad* common/indent-unit))
(defn arguments [args] (str/join ", " (map expr args)))
(defn invoke [callee args] (str callee "(" (arguments args) ")"))

;;——————————————————————————————————————————————————————————————————————————————
;; Reader forms
;;——————————————————————————————————————————————————————————————————————————————

(defn attach-attributes [items]
  (loop [xs (seq items), attrs [], out []]
    (let [x (first xs)]
      (cond
        (empty? xs)
        (do (check (empty? attrs) "Missing declaration after attribute" (first attrs)) out)
        (and (seq? x) (= 'clothe/native-attribute (first x)))
        (let [attr (second x)]
          (check (and (seq? attr) (#{'__attribute__ '__declspec} (first attr)) (next attr))
                 "Expected @(__attribute__ ...) or @(__declspec ...)" x)
          (recur (next xs) (conj attrs (reader/inherit-spacing attr x)) out))
        (empty? attrs) (recur (next xs) attrs (conj out x))
        :else
        (do (check (and (seq? x) (#{'defn 'declare 'def 'var 'const 'typedef} (first x)))
                   "Expected a native declaration after attribute" x)
            (let [target (reader/inherit-spacing x (first attrs))]
              (recur (next xs) [] (conj out (vary-meta target update :native-attributes #(into attrs %))))))))))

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

;;——————————————————————————————————————————————————————————————————————————————
;; Pointer shorthand
;;——————————————————————————————————————————————————————————————————————————————

(defn read-symbol [language x loc]
  (let [text (str x)
        prefix (re-find #"^(?:\*+|&)" text)
        n (count prefix)]
    (if (and prefix (< n (count text)))
      (let [operand (subs text n)
            op (if (= prefix "&") 'addr 'deref)]
        (when-not (and (or (re-matches #"[A-Za-z_][\w.>-]*" operand)
                           (and (:scoped-name language)
                                (re-matches #"(?:[A-Za-z_][\w-]*::)+[A-Za-z_][\w.>-]*" operand)))
                       (not (#{"nil" "true" "false"} operand)))
          (reader/fail loc "Expected a name or member path after * or &"))
        (reduce (fn [value offset]
                  (with-meta (list op value)
                    (assoc (update loc :col + offset) ::reader/prefix true)))
                (with-meta (symbol operand) (update loc :col + n))
                (range (dec n) -1 -1)))
      (with-meta x loc))))

;;——————————————————————————————————————————————————————————————————————————————
;; Numeric literals
;;——————————————————————————————————————————————————————————————————————————————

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

;;——————————————————————————————————————————————————————————————————————————————
;; Variables, literals and calls
;;——————————————————————————————————————————————————————————————————————————————

(defn variable [x]
  (let [[root & path] (str/split (str x) #"(?=->|\.)")
        id (symbol root)
        scoped (types/scoped-name id)]
    (when-not (or scoped (*env* id)) (check-fresh *env* id))
    (common/member-path (or scoped (identifier id)) path x)))

(defn literal [x]
  (check (native?) "Expected a shader expression" x)
  (if (reader/native-string? x)
    (str (:prefix x) (literal (:text x)))
    (do (check (and (string? x) (re-matches #"[ -~\n\t\r]*" x)) "Expected printable ASCII" x)
        (str/replace (pr-str x) "?" "\\?"))))

;; Keep obsolete spellings, expression-only forms and forward references out of host calls.
(defn external-call? [{:keys [declared]} op]
  (and (simple-symbol? op)
       (not (common/core-forms op))
       (not ('#{include import extern aget aset init addr deref __attribute__ __declspec} op))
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
  (if (re-find #"->|\.|::" (name op))
    (invoke (variable op) args)
    (do (check (valid-call? *ctx* op (count args))
               (str "Invalid call " op " with " (count args) " arguments") *form*)
        (invoke (identifier op) args))))

;;——————————————————————————————————————————————————————————————————————————————
;; Casts and aggregates
;;——————————————————————————————————————————————————————————————————————————————

(defn cast [prefix x sep raw]
  (let [t (types/binding-type (types/expand-type raw))]
    (check (and (= :clothe/type sep) t (not (:struct t)) (not (:element (:pointer t))))
           "Invalid cast type" *form*)
    (str "((" prefix (type-name t) ")" (expr x) ")")))

(defn aggregate-text [initializer? sep raw fields]
  (let [item (types/expand-type raw)
        t (or (types/struct-type item) (types/extended-type item) (when (types/host-name? item) item))]
    (check (and (= :clothe/type sep) t (seq fields)) "Expected (init : Type fields...)" *form*)
    (str (cond
           initializer? ""
           (not (:spelling t)) (str "(" (type-name t) ")")
           :else (type-name t))
         "{" (arguments fields) "}")))

;;——————————————————————————————————————————————————————————————————————————————
;; Callables and pointers
;;——————————————————————————————————————————————————————————————————————————————

(declare body)

(defn return-keyword []
  (get-in *ctx* [:returns :keyword] "return"))

(defn callable [f result params forms pad file]
  (let [[f params] (types/signature (native?) *env* f result params *form*)
        ctx (cond-> (assoc (dissoc *ctx* :in-loop) :return-type (tag f)
                           :returns (when-let [select (:returns *dialect*)] (select forms)))
              (and (native?) (= 'defn (first *form*))) (assoc-in [:functions f] (count params)))]
    (binding [*ctx* ctx *env* (into *env* params) *pad* pad *file-path* file]
      [f params (body forms (when-not (= 'void (tag f)) f))])))

(defn closure [signature]
  (fn [sep result params & forms]
    (check (and (= :clothe/type sep) (vector? params) (seq forms)) "Expected a closure signature and body" *form*)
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

;;——————————————————————————————————————————————————————————————————————————————
;; Local storage
;;——————————————————————————————————————————————————————————————————————————————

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
  (let [mutable? (= 'var (first source))
        source (if mutable? source (vary-meta source update :specifiers #(remove #{:const} %)))
        x (if mutable? x (vary-meta x update :tag types/immutable))]
    (str (specifiers source) (declaration x) " = " (initializer table value source) ";")))

(defn storage [form]
  (let [[_ x sep raw values] form
        spec (when (= :clothe/type sep) (types/expand-type raw))]
    (cond
      (and (= 5 (count form)) (vector? spec))
      (let [t (types/array-type spec)]
        (check (and (:array-initializers? *dialect*) (simple-symbol? x) (not (tag x))) "Expected native array" form)
        [x (local form (vary-meta x assoc :tag t) values t)])

      (and (= 4 (count form)) (= :clothe/type sep))
      (let [_ (check (not= 'const (first form)) "Expected a constant initializer" form)
            [x spec] (types/storage-type x spec)
            t (if (vector? spec) (types/array-type spec true)
                (or (types/callback-type spec) (types/binding-type spec)))]
        (check (and (simple-symbol? x) t (not= 'void t) (not (tag x))) "Expected a storage declaration" form)
        (check-fresh *env* x)
        [x (str (specifiers form) (declaration (vary-meta x assoc :tag t)) ";")])

      :else
      (let [[x value] (types/single-binding (rest form) form)]
        [x (local form x value nil)]))))

;;——————————————————————————————————————————————————————————————————————————————
;; Blocks and conditions
;;——————————————————————————————————————————————————————————————————————————————

(defn block [forms]
  (check (seq forms) "Expected a block body" *form*)
  (str "{\n" (binding [*pad* (deeper)] (body forms nil)) *pad* "}"))

(defn condition [test]
  (cond
    (and (seq? test) (= 'cond (first test))) (recur (s/expand-cond test true))
    (and (seq? test) (= '-> (first test))) (recur (macroexpand-1 test))
    (and (seq? test) (#{'< '> '<= '>= '= 'not= 'and 'or 'if} (first test))) (expr test)
    :else (str "(" (expr test) ")")))

;;——————————————————————————————————————————————————————————————————————————————
;; Iteration
;;——————————————————————————————————————————————————————————————————————————————

(defn iteration [items & forms]
  (let [op (first *form*)
        range? (= op 'doseq)
        _ (check (and (vector? items) (seq forms)) "Expected loop bindings and body" *form*)
        [x spec bound more] (if range?
                              (let [[x sep spec bound & more] items]
                                (check (and (native?) (= sep :clothe/type) bound)
                                       "Expected [item: type, collection]" *form*)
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
           (block (common/iteration-body more forms)))
         (when old? (str "\n" *pad* "}")))))

;;——————————————————————————————————————————————————————————————————————————————
;; Switches
;;——————————————————————————————————————————————————————————————————————————————

(defn switch [test & branches]
  (let [arms (common/switch-arms branches common/take-label)
        labels (mapcat first arms)
        branch (fn [group form]
                 (binding [*pad* (deeper)]
                   (str *pad* (if group
                                (str/join (str ":\n" *pad*) (map #(str "case " (expr %)) group))
                                "default")
                        ": {\n" (binding [*pad* (deeper)] (body [form] nil))
                        (deeper) "break;\n" *pad* "}\n")))]
    (check (and (native?) (seq labels) (apply distinct? labels)
                (every? #(or (simple-symbol? %) (reader/integer-literal? %)) labels))
           "Expected distinct integer or enum labels and statements" *form*)
    (str "switch (" (expr test) ") {\n"
         (apply str (s/spaced arms (map #(apply branch %) arms))) *pad* "}")))

;;——————————————————————————————————————————————————————————————————————————————
;; If as a statement
;;——————————————————————————————————————————————————————————————————————————————

(defn flag-condition [form]
  (common/build-condition
    (fn [x]
      (cond
        (simple-symbol? x) (identifier x)
        (and (seq? x) (= 'defined (first x)) (= 2 (count x)) (simple-symbol? (second x)))
        (str "defined(" (identifier (second x)) ")")
        :else (check false "Expected a build flag or an and/or/not expression" x)))
    form))

(defn directive [flag & forms]
  (check (native?) "Expected a native build condition" *form*)
  (let [[yes no] (common/build-branches forms)]
    (str "#if " (flag-condition flag) "\n" *pad* (block yes) "\n"
         (when no (str (s/spacing (first yes) (first no)) *pad* "#else\n" *pad* (block no) "\n")) *pad* "#endif")))

(defn loop-control []
  (check (:in-loop *ctx*) "Expected loop control inside a loop" *form*)
  (str (first *form*) ";"))

(defn assignment [& args]
  (let [op (first *form*)]
    (check (or (= 3 (count args)) (and (= op 'set!) (= 2 (count args))))
           "Expected assignment target and value" *form*)
    (apply (common/statements op) args)))

(def statements
  {'cond (fn [& _] (statement (s/expand-cond *form* false)))
   'set! assignment
   'set-in! assignment
   'if (fn [test yes no] (str "if " (condition test) " " (block [yes]) " else " (block [no])))
   'when (fn [test & forms] (str "if " (condition test) " " (block forms)))
   'while (fn [test & forms]
            (str "while " (condition test) " "
                 (binding [*ctx* (assoc *ctx* :in-loop true)] (block forms))))
   'clothe/do-while
   (common/post-test :while
     (fn [forms test]
       (str "do " (binding [*ctx* (assoc *ctx* :in-loop true)] (block forms))
            " while " (condition test) ";")))
   'case switch
   'pp/when directive
   'pp/if directive
   'dotimes iteration
   'break loop-control
   'continue loop-control
   'return (fn [& args]
             (check (if (:returns *ctx*) (<= (count args) 1)
                      (= (if (= 'void (:return-type *ctx*)) 0 1) (count args)))
                    "Invalid return" *form*)
             (str (return-keyword) (when (seq args) (str " " (expr (first args)))) ";"))
   '__asm__ (fn [& args]
              (let [volatile? (= :volatile (first args))
                    [text & extra] (if volatile? (rest args) args)]
                (check (and (native?) (string? text) (empty? extra))
                       "Expected one assembly string after optional :volatile" *form*)
                (str "__asm__" (when volatile? " volatile") "(" (expr text) ");")))
   'cast (fn [& _]
           (check (= 'void (last *form*)) "Only a cast to void can stand alone" *form*)
           (str (expr *form*) ";"))})

;;——————————————————————————————————————————————————————————————————————————————
;; Functions and scope
;;——————————————————————————————————————————————————————————————————————————————

(defn line-directive [file form]
  (when-let [row (and file (:row (meta form)))]
    (str "#line " row " " (pr-str (str file)) "\n")))

(defn line [source code]
  (str (line-directive *file-path* source) *pad* code "\n"))

(defn body [forms result-name]
  (loop [env *env*, [form & more :as remaining] (mapcat types/declaration-forms forms), lines [], previous nil]
    (if-not (seq remaining)
      (apply str lines)
      (let [op (when (seq? form) (first form))
            returning (when-not (or more (= '__asm__ op)
                                    (contains? (:tail-statements (:returns *ctx*)) op))
                        result-name)
            [x code]
            (binding [*env* env]
              (cond
                (= 'def op)
                (check false "Use var or const for local storage and def at module scope" form)

                (= 'do op)
                (do (check (next form) "Expected a do body" form)
                    [nil (if more (line form (block (rest form))) (body (rest form) returning))])

                returning
                [nil (line form (str (return-keyword) " " (expr form) ";"))]

                (#{'var 'const} op)
                (let [[x code] (storage form)] [x (line form code)])

                :else [nil (line form (statement form))]))]
        (recur (if x (conj env x) env) more (conj lines (when previous (s/spacing previous form)) code) form)))))

(defn function [f sep result params & forms]
  (check (and (simple-symbol? f) (= :clothe/type sep) (vector? params) (seq forms))
         "Expected defn name: type [parameters] body" *form*)
  (check (not (#{'call 'call-in} f)) "Reserved call form" f)
  (let [[id args code] (callable f result params forms common/indent-unit *file-path*)]
    {:function f :arity (count args)
     :code (str (line-directive *file-path* *form*)
                (when (:constructor (meta id)) "__attribute__((constructor)) ")
                (specifiers *form*) (types/prototype id args) " {\n" code "}\n")}))

(defn check-call [[op :as form]]
  (when (native?)
    (check (and (symbol? op)
                (not (#{'objc/block 'fn 'objc/bridge 'get 'get-in 'init} op))
                (or (namespace op) (re-find #"->|\.|::" (name op)) (#{'call 'call-in} op)
                    ((:functions *ctx*) op) (external-call? *ctx* op)))
           "Expected a function call" form)))

;;——————————————————————————————————————————————————————————————————————————————
;; Includes and macros
;;——————————————————————————————————————————————————————————————————————————————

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
         "Expected ##(define NAME) or ##(define NAME token)" *form*)
  (str "#define " (identifier arg)
       (when (seq values) (str " " ((:macro-value *dialect*) (first values)))) "\n"))

;;——————————————————————————————————————————————————————————————————————————————
;; Conditional compilation
;;——————————————————————————————————————————————————————————————————————————————

(defn header-condition [test & branches]
  (let [two? (= 'pp/if (first *form*))
        branch (fn [form]
                 (check (and (seq? form) ((:conditional-directives *dialect*) (first form)))
                        "Expected a conditional header directive" form)
                 (clothe/definition form))]
    (check (if two? (= 2 (count branches)) (seq branches)) "Expected conditional header branches" *form*)
    (str "#if " ((:flag-condition *dialect*) test) "\n"
         (if two?
           (str (branch (first branches)) (s/spacing (first branches) (second branches))
                "#else\n" (branch (second branches)))
           (apply str (s/spaced branches (map branch branches))))
         "#endif\n")))

(defn branch-forms [x]
  (if (and (seq? x) (= 'do (first x))) (rest x) [x]))

(defn module-if [test yes no]
  (if (:single? *ctx*)
    (let [emit #(s/emit-forms *dialect* (branch-forms %) (:options *ctx*))]
      (str "#if " (flag-condition test) "\n" (emit yes) (s/spacing yes no)
           "#else\n" (emit no) "#endif\n"))
    (header-condition test yes no)))

;;——————————————————————————————————————————————————————————————————————————————
;; Type aliases and prototypes
;;——————————————————————————————————————————————————————————————————————————————

(defn type-alias [id sep raw]
  (check (and (simple-symbol? id) (= :clothe/type sep)) "Expected (typedef Name: type)" *form*)
  (str (specifiers *form*) "typedef " (declaration (first (types/typed-names *form* [id sep raw]))) ";\n"))

(defn forward [arg sep type & args]
  (check (and (= :clothe/type sep) (or (empty? args) (and (= 1 (count args)) (vector? (first args)))))
         "Expected (declare name: type) with an optional parameter vector" *form*)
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

;;——————————————————————————————————————————————————————————————————————————————
;; Global variables
;;——————————————————————————————————————————————————————————————————————————————

(defn global-variable [arg & more]
  (let [initialized? (not= 2 (count more))
        table? (and (:array-initializers? *dialect*) (= 3 (count more)) (= :clothe/type (first more))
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

;;——————————————————————————————————————————————————————————————————————————————
;; Structures and enums
;;——————————————————————————————————————————————————————————————————————————————

(defn structure [arg fields]
  (let [spec (types/expand-type arg)
        alias (types/typedef-name spec)
        tag (or alias spec)]
    (check (and (simple-symbol? tag) (vector? fields) (seq fields))
           "Expected (defstruct name [field: type ...])" *form*)
    (let [members (types/typed-names *form* fields)]
      (check (apply distinct? (map identifier members)) "Duplicate struct field" *form*)
      (str (if alias "typedef struct" (str "struct " (identifier tag))) " {\n"
           (s/fragment #(str common/indent-unit (declaration %) ";") members)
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

;;——————————————————————————————————————————————————————————————————————————————
;; Module rules
;;——————————————————————————————————————————————————————————————————————————————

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
             "Use ^:constructor on a native source function with signature: void []" x))))

(defn check-module [language decl forms]
  (check-metadata language [decl])
  (if (and (:native? language) (= 1 (count forms)) (seq? (first forms)) (= 'pp/if (ffirst forms)))
    (let [[_ test yes no :as form] (first forms)]
      (check (= 4 (count form)) "Expected a single ##(if flag then else) around the module body" form)
      (flag-condition test)
      (check-metadata language (concat (branch-forms yes) (branch-forms no))))
    (check-metadata language forms)))

(defn prepare [forms options]
  (check (not (contains? options :native-types)) "Use Name* for a native pointer or (> Name struct *) for a struct tag" :native-types)
  (doseq [form forms :when (and (seq? form) (= 'var (first form)))]
    (check false "Use def for module storage and var for locals" form))
  (mapcat types/declaration-forms forms))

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

;;——————————————————————————————————————————————————————————————————————————————
;; Dialect
;;——————————————————————————————————————————————————————————————————————————————

(defn fragment [forms]
  (check-module *dialect* nil forms)
  (s/emit-forms *dialect* forms {}))

(def module-base
  {:typed? true
   :members vector
   :declared-name #(when (and (seq? %) (= 'defn (first %))) (identifier (second %)))
   :prepare prepare
   :check-module check-module
   :reader-errors {'clothe/do-while "Use (do ... :while test)"
                   "pp" "Write a preprocessor directive as ##(...)"}
   :fragment fragment
   :end ";"
   :definition definition})

(def dialect
  (merge module-base
      {:id :c
       :type-handlers (merge types/value-types types/pointer-types {:struct types/struct-type})
       :target :c
       :native? true
       :pointer-members? true
       :unsigned-type 'unsigned :float-type 'double
       :previous-section #(str (fs/strip-ext (fs/strip-ext %)) ".h.clo")
       :constructors? true
       :array-initializers? true
       :metadata metadata
       :valid-module? native-module?
       :include-pattern #"(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-]+(?:\.(?:h|inc))?"
       :conditional-directives '#{pp/include pp/import pp/when pp/if}
       :flag-condition flag-condition
       :macro-value macro-value
       :prefixes {"#*" 'deref "#&" 'addr "@" 'clothe/native-attribute}
       :reader-errors (assoc (:reader-errors module-base) 'clothe/native-attribute "Use @(...)")
       :reader-head-errors {'asm "Use (__asm__ \"...\") with one assembly string"
                            'deref "Use *p or #*(expression) to dereference a pointer"
                            'addr "Use &x or #&(expression) to take an address"}
       :readers {"(" common/read-case :group-commas {"(" ::reader/comma}
                 :symbol read-symbol :number read-number :items attach-attributes
                 "##(" common/read-directive
                 "L\"" (fn [_ text _] (reader/->NativeString "L" text))}
       :identifier variable
       :literal literal
       :call call
       :check-call check-call
       :module {'defn function 'declare forward 'typedef type-alias 'def global-variable
                'static_assert assertion '_Static_assert assertion 'enum enumeration 'defstruct structure
                'pp/include include-file 'pp/import include-file 'pp/define define 'pp/undef undefine
                'pp/when header-condition 'pp/if module-if}
       :expressions native-expressions
       :statements statements}))

dialect
