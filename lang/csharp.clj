(ns clothe.csharp
  (:require [clothe.common :as common]
            [clothe.compile :refer [*form* expr statement definition]]
            [clothe.reader :as reader]
            [clothe.syntax :as syntax :refer [check identifier]]
            [clojure.string :as str]))

;;——————————————————————————————————————————————————————————————————————————————
;; Attributes and numbers
;;——————————————————————————————————————————————————————————————————————————————

(defn attach-attributes [items]
  (loop [xs (seq items), groups [], out []]
    (let [x (first xs)]
      (cond
        (not xs) (do (check (empty? groups) "Missing attribute target" groups) out)
        (::group x) (recur (next xs) (conj groups (reader/inherit-spacing (::group x) x)) out)
        (or (empty? groups) (keyword? x)) (recur (next xs) groups (conj out x))
        :else
        (do (check (or (seq? x) (symbol? x)) "Invalid attribute target" x)
            (recur (next xs) [] (conj out (vary-meta (reader/inherit-spacing x (first groups)) assoc ::attrs groups))))))))

(defn read-number [_ text loc]
  (or (reader/number-value text loc)
      (when (re-matches #"(?i)[+-]?(?:(?:\d+(?:\.\d+)?|\.\d+)(?:e[+-]?\d+)?[fdm]?|(?:0x[\da-f]+|\d+)(?:ul?|lu?))" text)
        (reader/->NumericLiteral text "" nil))))

(defn read-vector [_ items _]
  (let [comma? #{::reader/comma}
        values (vec (remove comma? items))]
    (if (and (= 1 (count values)) (next items) (not (comma? (first items))))
      (with-meta values {::rank (count items)})
      values)))

(def readers
  {:generic common/read-generic
   "[" read-vector :group-commas {"[" ::reader/comma}
   "#[" (fn [_ items loc]
          (when (empty? items) (reader/fail loc "Empty attribute group"))
          {::group items})
   "##(" (fn [_ items _] (cons 'cs/directive items))
   :items attach-attributes
   :number read-number})

(defn path [x]
  (check (and (simple-symbol? x) (re-matches #"[a-zA-Z_]\w*(?:\.[a-zA-Z_]\w*)*" (name x)))
         "Expected C# name" x)
  (str x))

(defn comma [xs] (str/join ", " xs))

;; C# writes the outermost array rank first, including in new T[n][,].
(defn type-name
  ([t] (type-name t ""))
  ([t suffix]
   (if (and (vector? t) (= 1 (count t)))
     (let [commas (repeat (dec (::rank (meta t) 1)) ",")]
       (recur (first t) (str suffix "[" (apply str commas) "]")))
     (str (if (common/generic? t)
            (str (path (:base t)) "<" (comma (map type-name (:args t))) ">")
            (path t))
          suffix))))

(defn args-text [args] (str "(" (comma (map expr args)) ")"))

(defn attributes [x separator]
  (apply str
    (for [group (::attrs (meta x))]
      (str "[" (comma (for [a group]
                        (if (seq? a) (str (path (first a)) (args-text (rest a))) (path a))))
           "]" separator))))

;;——————————————————————————————————————————————————————————————————————————————
;; Fields and parameters
;;——————————————————————————————————————————————————————————————————————————————

(defn modifiers [xs]
  (doseq [x xs]
    (check (#{:public :private :protected :internal :abstract :async :const
              :extern :new :override :partial :readonly :sealed :static
              :unsafe :virtual :volatile :this :scoped :params} x)
           "Unknown C# modifier" x))
  (apply str (map #(str (name %) " ") xs)))

(defn parameter-type [t]
  (if (seq? t)
    (let [[mode inner] t]
      (check (and (= 2 (count t)) ('#{out in ref ref-readonly} mode))
             "Expected one C# parameter mode" t)
      (str (if (= mode 'ref-readonly) "ref readonly" mode) " " (type-name inner)))
    (type-name t)))

(defn bindings-text [items field?]
  (loop [xs (seq items), result []]
    (if-not xs
      (str/join (if field? "\n" ", ") result)
      (let [[mods tail] (split-with keyword? xs)
            [names [marker t & more]] (split-with symbol? tail)
            init? (= '= (first more))
            prefix (modifiers mods)]
        (check (and (seq names) (= marker :clothe/type) t) "Expected name: Type" xs)
        (if field?
          (check (not-any? #{:this :scoped :params} mods) "Invalid field modifier" mods)
          (check (every? #{:this :scoped :params} mods) "Invalid parameter modifier" mods))
        (when (or init? (some #(::attrs (meta %)) names))
          (check (= 1 (count names)) "Use one name with attributes or initializer" names))
        (when init? (check (next more) "Missing initializer" more))
        (let [suffix (when init? (str " = " (expr (second more))))
              text (if field?
                     (str (syntax/field-spacing items xs (first names))
                          (attributes (first names) "\n") prefix (type-name t) " "
                          (comma (map identifier names)) suffix ";")
                     (comma (for [n names]
                              (str (attributes n " ") prefix (parameter-type t) " "
                                   (identifier n) suffix))))]
          (recur (seq (if init? (drop 2 more) more)) (conj result text)))))))

;;——————————————————————————————————————————————————————————————————————————————
;; LINQ queries
;;——————————————————————————————————————————————————————————————————————————————

(defn take-binding [items]
  (let [size (if (= :clothe/type (second items)) 4 2)]
    (check (and (simple-symbol? (first items)) (>= (count items) size))
           "Expected name, optional type and value" *form*)
    (split-at size items)))

(defn query [bindings result]
  (check (and (vector? bindings) (seq bindings) (not= :when (first bindings)))
         "Expected a query binding vector" *form*)
  (loop [items bindings, clauses []]
    (cond
      (empty? items)
      (str "(" (str/join " " clauses) " select " (expr result) ")")

      (= :when (first items))
      (do (check (next items) "Expected a condition after :when" *form*)
          (recur (nnext items) (conj clauses (str "where " (expr (second items))))))

      :else
      (let [[binding more] (take-binding items)
            [n marker t] binding]
        (recur more (conj clauses (str "from " (when (= :clothe/type marker) (str (type-name t) " "))
                                       (identifier n) " in " (expr (last binding)))))))))

;;——————————————————————————————————————————————————————————————————————————————
;; Expressions
;;——————————————————————————————————————————————————————————————————————————————

(defn literal [x]
  (cond
    (nil? x) "null"
    (string? x) (pr-str x)
    (vector? x) (str "{ " (comma (map expr x)) " }")
    :else (throw (ex-info "Invalid C# literal" {:form x}))))

(defn value-path [x]
  (check (and (simple-symbol? x) (re-matches #"[a-zA-Z_]\w*(?:\??\.[a-zA-Z_]\w*)*" (name x)))
         "Expected a C# name or member chain" x)
  (str x))

(defn member [field]
  (check (and (symbol? field) (str/starts-with? (name field) ".")) "Expected .member" field)
  (str "." (value-path (symbol (subs (name field) 1)))))

(defn access [x steps]
  (common/access-path x steps member #{'?} false))

(defn construct [t & args]
  (let [[params init] (split-with #(not= :init %) args)]
    (when (seq init) (check (and (= 2 (count init)) (vector? (second init))) "Expected :init vector" init))
    (str "new " (type-name t) (when (or (seq params) (empty? init)) (args-text params))
         (when (seq init) (str " " (expr (second init)))))))

(defn infix [op a b] (str (expr a) " " op " " (expr b)))
(defn binary [op a b] (str "(" (infix op a b) ")"))

(def expressions
  (merge
    (into {} (for [[op token] '{* "*" / "/" rem "%" = "==" not= "!="
                               < "<" > ">" <= "<=" >= ">=" and "&&" or "||"
                               bit-or "|" bit-and "&" bit-shift-left "<<"}]
               [op (partial binary token)]))
    (into {} (for [[op token] '{set! "=" += "+=" -= "-=" *= "*=" div! "/=" bit-and! "&="}]
               [op (partial infix token)]))
    {'for query
     '-> (common/expressions '->)
     '+ (fn [a b & more]
          (reduce (fn [left x] (str "(" left " + " (expr x) ")"))
                  (binary "+" a b) more))
     '- (fn ([x] (str "(-" (expr x) ")")) ([a b] (binary "-" a b)))
     'not #(str "(!" (expr %) ")")
     'bit-not #(str "(~" (expr %) ")")
     'cs/inc #(str (expr %) "++")
     'cs/pre-inc #(str "++" (expr %))
     'if #(str "(" (expr %1) " ? " (expr %2) " : " (expr %3) ")")
     '?? (common/binary "??")
     'get #(access %1 [%2])
     'get-in access
     'call (fn [x step & args] (str (access x [step]) (args-text args)))
     'call-in (fn [x steps & args] (str (access x steps) (args-text args)))
     'new construct
     'cs/array #(str "new " (type-name %1 (str "[" (expr %2) "]")))
     'cs/array-of (fn ([xs] (str "new[] " (expr xs)))
                    ([t xs] (str "new " (type-name t "[]") " " (expr xs))))
     'cast (fn [x marker t]
             (check (= marker :clothe/type) "Expected cast value : Type" *form*)
             (str "((" (type-name t) ")" (expr x) ")"))
     'typeof #(str "typeof(" (type-name %) ")")
     'as #(str "(" (expr %1) " as " (type-name %2) ")")
     'is (fn [x t & names]
           (str "(" (expr x) " is " (type-name t) (when (seq names) (str " " (identifier (first names)))) ")"))
     'fn (fn [params x] (str "(" (comma (map identifier params)) ") => " (expr x)))
     'await #(str "await " (expr %))
     'out #(str "out " (expr %))
     'in #(str "in " (expr %))
     'ref #(str "ref " (expr %))}))

;;——————————————————————————————————————————————————————————————————————————————
;; Statements
;;——————————————————————————————————————————————————————————————————————————————

(defn block [emit forms]
  (if (seq forms) (common/braces (syntax/lines emit forms)) "{\n}"))

(defn body [forms] (block statement forms))
(defn branch [x] (if (and (seq? x) (= 'do (first x))) (body (rest x)) (body [x])))

(defn local [items sep]
  (let [[mods [n & args]] (split-with keyword? items)
        typed? (= :clothe/type (first args))
        init (if typed? (drop 2 args) args)]
    (check (or (= 1 (count init)) (and typed? (empty? init))) "Expected one local binding" items)
    (str (modifiers mods) (if typed? (type-name (second args)) "var")
         " " (identifier n) (when (seq init) (str sep (expr (first init)))))))

(defn iteration [items & forms]
  (check (vector? items) "Expected doseq bindings" *form*)
  (let [[binding more] (take-binding items)]
    (str "foreach (" (local binding " in ") ") "
         (body (common/iteration-body more forms)))))

(defn directive [op & args]
  (check (case op (if elif) (= 1 (count args)) (else endif) (empty? args) false)
         "Invalid conditional directive" *form*)
  (str "#" op (when (seq args) (str " " (expr (first args))))))

(defn try-body [& forms]
  (let [[main clauses] (split-with #(not (#{'catch 'finally} (first %))) forms)]
    (check (seq clauses) "Expected catch or finally" *form*)
    (str "try " (body main)
         (apply str (for [[op & args] clauses]
                      (case op
                        catch (let [[t n & forms] args]
                                (str " catch (" (type-name t) " " (identifier n) ") " (body forms)))
                        finally (str " finally " (body args))))))))

(def statements
  {'const (fn [x sep t value]
            (check (= :clothe/type sep) "Expected name: type value" *form*)
            (str "const " (local [x sep t value] " = ") ";"))
   'var (fn [& xs] (str (local xs " = ") ";"))
   'return (fn ([] "return;") ([x] (str "return " (expr x) ";")))
   'throw #(str "throw " (expr %) ";")
   'yield (fn [mode & xs]
            (cond
              (and (= mode :break) (empty? xs)) "yield break;"
              (and (= mode :return) (= 1 (count xs))) (str "yield return " (expr (first xs)) ";")
              :else (throw (ex-info "Expected yield :break or yield :return value" {:form *form*}))))
   'continue (fn [] "continue;")
   'break (fn [] "break;")
   'do (fn [& xs] (body xs))
   'when (fn [x & xs] (str "if (" (expr x) ") " (body xs)))
   'if #(str "if (" (expr %1) ") " (branch %2) " else " (branch %3))
   'while (fn [x & xs] (str "while (" (expr x) ") " (body xs)))
   'clothe/do-while (common/do-while body)
   'dotimes (common/counted-loop
              (fn [i t bound]
                (str "for (" t " " i " = 0; (" i " < " bound "); " i "++)")))
   'cs/for (fn [[init test step] & xs]
             (str "for (" (statement init) " " (expr test) "; " (expr step) ") " (body xs)))
   'doseq iteration
   'with-open (fn [binding & xs] (str "using (" (local binding " = ") ") " (body xs)))
   'try try-body
   'cs/directive directive})

;;——————————————————————————————————————————————————————————————————————————————
;; Properties and methods
;;——————————————————————————————————————————————————————————————————————————————

(defn signature [xs]
  (let [[mods [n marker t & more]] (split-with #(and (keyword? %) (not= :clothe/type %)) xs)]
    (check (= marker :clothe/type) "Expected name: Type" xs)
    [(str (modifiers mods) (type-name t) " " (identifier n)) more mods]))

(defn property [xs]
  (let [[head args] (signature xs)
        clauses (if (= 1 (count args)) [:get (first args)] args)]
    (check (and (seq clauses) (even? (count clauses))) "Expected property accessors" xs)
    (str head " { "
         (apply str (for [[op x] (partition 2 clauses)]
                      (case op
                        :get (str "get { return " (expr x) "; } ")
                        :set (str "set { " (statement x) " } "))))
         "}")))

(defn method-text [form]
  (let [explicit? (= 'declare (first form))
        [head [params & stmts] mods] (signature (if explicit? (rest form) form))
        decl? (or explicit? (some #{:abstract :extern} mods))]
    (check (or (not explicit?) (some #{:partial} mods)) "Use declare only for partial methods" form)
    (check (vector? params) "Expected parameter vector" form)
    (check (or (not decl?) (empty? stmts)) "Unexpected declaration body" form)
    (str head "(" (bindings-text params false) ")" (if decl? ";" (str " " (body stmts))))))

(defn member-text [x]
  (if (vector? x)
    (bindings-text x true)
    (do (check (seq? x) "Expected class member" x)
        (case (first x)
          (defclass defstruct cs/directive) (definition x)
          prop (str (attributes x "\n") (property (rest x)))
          (str (attributes x "\n") (method-text x))))))

;;——————————————————————————————————————————————————————————————————————————————
;; Modules
;;——————————————————————————————————————————————————————————————————————————————

(defn aggregate [kind & xs]
  (let [[mods [n & tail]] (split-with keyword? xs)
        base? (= :clothe/type (first tail))]
    (str (attributes *form* "\n") (modifiers mods) kind " " (identifier n)
         (when base? (str " : " (type-name (second tail)))) " "
         (block member-text (if base? (drop 2 tail) tail)))))

{:id :cs
 :typed? true
 :readers (assoc readers "(" common/read-do)
 :reader-errors {'cs/directive "Write a C# conditional directive as ##(...)"}
 :reader-head-errors {'cs/maybe-get "Use (get receiver ?.field)"
                      'cs/do-while "Use (do ... :while test)"}
 :identifier value-path
 :literal literal
 :end ";"
 :call (fn [op args] (str (if (symbol? op) (value-path op) (type-name op)) (args-text args)))
 :expressions expressions
 :statements statements
 :module {'using (fn ([n] (str "using " (path n) ";"))
                   ([alias n] (str "using " (identifier alias) " = " (path n) ";")))
          'cs/namespace (fn [n & xs] (str "namespace " (path n) " " (block definition xs)))
          'cs/directive directive
          'defclass (partial aggregate "class")
          'defstruct (partial aggregate "struct")}
 :prepare (fn [forms _] forms)
 :valid-module? seq
 :definition (fn [_ form] (str (definition form) "\n"))}
