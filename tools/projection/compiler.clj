(ns projection.compiler
  "A small, explicitly typed subset of Clojure for projection math."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [edamame.core :as reader]))

(defn check [ok message form]
  (when-not ok (throw (ex-info (str message " in " (pr-str form)) {:form form}))))

(defn identifier [x]
  (check (and (simple-symbol? x) (re-matches #"[a-zA-Z][a-zA-Z0-9_-]*" (name x)))
         "Invalid identifier" x)
  (str/replace (name x) "-" "_"))

(defn tag [x] (:tag (meta x)))

;; Signatures put the result first. Only earlier functions are callable.
(def builtins
  '{vec2 [vec2 double double] vec3 [vec3 double double double]
    .x [double vec2] .y [double vec2]
    sin [double double] cos [double double] tan [double double]
    atan2 [double double double]
    atan [double double] sinh [double double]
    normalize [vec3 vec3]})

(defn signature [{:keys [target functions]} op [a b c :as types]]
  (let [scalar? (#{'double 'float} a)
        integer? (and (= target :c) (= a 'int))]
    (case op
      (+ * - /) (cond
                  (and integer? (#{'+ '*} op)) '[int int int]
                  (and (= op '*) (= types '[vec2 double])) '[vec2 vec2 double]
                  (and (= op '-) scalar? (= 1 (count types))) [a a]
                  (and scalar? (<= 2 (count types)) (every? #{a} types)) (cons a types))
      quot (when integer? '[int int int])
      (< > <=) (cond
                 (and (= target :c) (#{'int 'float 'double} a) (#{'int 'float 'double} b))
                 ['bool a b]
                 scalar? ['bool a a])
      and (when (= target :c) '[bool bool bool])
      (min max) (when (or scalar? integer?) [a a a])
      float (when (and (= target :c) (#{'double 'int} a)) ['float a])
      mix (when (and (= a b) (#{'double 'vec2 'vec3} a)) [a a a 'double])
      if (when (and (#{'int 'bool} a) b (= b c)) [b a b b])
      (functions op))))

;; Expand only supported syntax. Never evaluate the input as Babashka code.
(defn expression [{:keys [target fields] :as ctx} locals form]
  (cond
    (and (seq? form) (= '-> (first form))) (expression ctx locals (macroexpand-1 form))
    (and (int? form) (= target :c)) {:type 'int :value form}
    (double? form) {:type 'double :value form}
    (symbol? form) (do (check (locals form) "Unknown variable" form)
                       {:type (locals form) :name form})
    (seq? form)
    (let [[op & args] form
          nodes (mapv #(expression ctx locals %) args)
          types (mapv :type nodes)
          field (get-in fields [(first types) op])
          [result & params] (if field [field (first types)] (signature ctx op types))]
      (check (and result (= types (vec params))) (str "Invalid call " op " " types) form)
      ;; The native integer conditional reads the selected operand twice.
      (when (and (= result 'int) (#{'min 'max} op))
        (check (every? #(or (:name %) (:value %)) nodes)
               "Bind integer min/max arguments to locals first" form))
      (if field
        {:type result :field (symbol (subs (str op) 1)) :owner (first nodes)}
        {:type result :op op :args nodes}))
    :else (check false "Expected a floating-point number, variable or call" form)))

(defn check-fresh [env x]
  (check (not (some #{(identifier x)} (map identifier (keys env)))) "Duplicate variable" x))

;; A native loop has one accumulator. Only a tail branch can jump back.
(defn loop-tail [ctx env x result form]
  (let [op (when (seq? form) (first form))]
    (case op
      let (let [[_ bindings body] form]
            (check (and (= 3 (count form)) (vector? bindings) (= 2 (count bindings)))
                   "Expected one loop-local binding" form)
            (let [[y init] bindings
                  value (expression ctx env init)]
              (check-fresh env y)
              {:binding y :value value
               :body (loop-tail ctx (assoc env y (:type value)) x result body)}))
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
    (let [[_ bindings body] form]
      (check (and (= :c (:target ctx)) (= 3 (count form))
                  (vector? bindings) (= 2 (count bindings))) "Expected a native loop with one binding" form)
      (let [[x init] bindings
            value (expression ctx env init)]
        (check-fresh env x)
        {:type (tag f) :binding x :value value
         :body (loop-tail ctx (assoc env x (:type value)) x (tag f) body)}))
    (expression ctx env form)))

(declare analyze-block)

(defn statement [{:keys [mutable in-loop] :as ctx} env form]
  (check (= :c (:target ctx)) "Native statements are unavailable in shaders" form)
  (check (seq? form) "Expected a statement" form)
  (let [[op arg & body] form]
    (case op
      set! (let [lhs (expression ctx env arg)]
             (check (or (:field lhs) (contains? mutable arg)) "Cannot assign to immutable binding" arg)
             (check (= 1 (count body)) "Expected (set! target value)" form)
             (let [rhs (expression ctx env (first body))]
               (check (= (:type lhs) (:type rhs)) "Assignment type mismatch" form)
               {:op :assign :lhs lhs :value rhs}))
      (when while)
      (let [test (expression ctx env arg)]
        (check (and (= 'bool (:type test)) (seq body)) "Expected condition and body" form)
        {:op (if (= op 'while) :while :when) :test test
         :body (analyze-block (assoc ctx :in-loop (or in-loop (= op 'while))) env body)})
      (break continue)
      (do (check (and in-loop (= 1 (count form))) "Expected loop control inside while" form)
          {:op (keyword op)})
      (check false "Unknown statement" form))))

(defn bind-local [ctx env x init]
  (check-fresh env x)
  (let [value (expression ctx env init)]
    (check (or (nil? (tag x)) (= (tag x) (:type value))) "Binding type mismatch" x)
    [(assoc env x (:type value)) {:op :declare :name x :value value :source x}]))

;; Only the function's final form produces a result. Child blocks inherit
;; the environment, but their declarations never escape the block.
(defn analyze-block [ctx env forms & [result-fn]]
  (loop [ctx ctx, env env, [form & more :as remaining] forms, nodes []]
    (let [op (when (seq? form) (first form))
          returning (when-not more result-fn)]
      (cond
        (empty? remaining) nodes
        (= 'let op)
        (let [[_ bindings & body] form]
          (check (and (vector? bindings) (even? (count bindings)) (seq body)) "Invalid let" form)
          (let [[inner decls] (reduce (fn [[scope ds] [x init]]
                                        (let [[scope decl] (bind-local ctx scope x init)]
                                          [scope (conj ds decl)]))
                                      [env []] (partition 2 bindings))
                block (into decls (analyze-block ctx inner body returning))]
            (if more
              (recur ctx env more (conj nodes {:op :scope :body block :source form}))
              (into nodes block))))
        returning
        (let [result (analyze-result ctx env returning form)]
          (check (= (tag returning) (:type result)) "Wrong return type" form)
          (conj nodes {:op :return :value result :source form}))
        (= 'var op)
        (let [[_ x init] form]
          (check (and (= :c (:target ctx)) (= 3 (count form))) "Expected native (var name value)" form)
          (let [[scope decl] (bind-local ctx env x init)]
            (recur (update ctx :mutable (fnil conj #{}) x) scope more (conj nodes decl))))
        :else (recur ctx env more (conj nodes (assoc (statement ctx env form) :source form)))))))

(defn analyze [{:keys [target fields scalar-only?] :as ctx} [op f params & body :as form]]
  (check (and (= op 'defn) (seq body) (vector? params)) "Expected defn" form)
  (let [valid? (cond-> '#{double bool}
                 (not scalar-only?) (into '#{vec2 vec3})
                 (= target :c) (into (concat '[int float] (keys fields))))
        ids (map identifier params)]
    (check (every? #(valid? (tag %)) (cons f params)) "Missing or invalid type" form)
    (check (= (count ids) (count (set ids))) "Duplicate parameter" form)
    {:name f :params params :source form
     :body (analyze-block ctx (zipmap params (map tag params)) body f)}))

(defn type-name [target t]
  (case [target t]
    [:glsl double] "float"
    [:c bool] "int"
    [:c vec2] "flex_vec2"
    [:c vec3] "flex_vec3"
    (if (str/ends-with? (name t) "*")
      (str "struct " (identifier (symbol (str/replace (name t) #"\*$" ""))) " *")
      (name t))))

(def c-names
  '{vec2 "flex_make2" vec3 "flex_make3" normalize "flex_normalize" abs "fabsf" copysign "copysignf"})

(defn emit-expr [target {:keys [name value op args type field owner]}]
  (cond
    field (str (emit-expr target owner) "->" (identifier field))
    name (identifier name)
    value (str value)
    :else
    (let [[a b t :as xs] (mapv #(emit-expr target %) args)
          call (fn [f] (str f "(" (str/join ", " xs) ")"))
          c? (= target :c)]
      (case op
        if (str "(" a " ? " b " : " t ")")
        quot (str "(" a " / " b ")")
        and (str "(" a " && " b ")")
        float (str "(float)" a)
        (min max) (if (= type 'int)
                    (str "(" a (if (= op 'min) " < " " > ") b " ? " a " : " b ")")
                    (call (if c? (str "f" op (when (= type 'float) "f")) (str op))))
        (+ * - / > < <=) (cond
                        (and c? (= type 'vec2)) (call "flex_scale2")
                        (nil? b) (str "(-" a ")")
                        :else (str "(" (str/join (str " " op " ") xs) ")"))
        (.x .y) (str a op)
        mix (if c?
              (case type
                double (str "(" a " + " t " * (" b " - " a "))")
                vec2 (call "flex_mix2")
                vec3 (call "flex_mix3"))
              (call "mix"))
        sinh (if c? (call "sinh") (str "((exp(" a ") - exp(-(" a "))) * 0.5)"))
        atan2 (call (if c? "atan2" "atan"))
        (call (or (and c? (c-names op)) (identifier op)))))))

(defn emit-tail [indent {:keys [binding value body test yes no update return]}]
  (let [deeper (str indent "    ")]
    (cond
      binding (str indent (type-name :c (:type value)) " " (identifier binding) " = " (emit-expr :c value) ";\n"
                   (emit-tail indent body))
      test (str indent "if (" (emit-expr :c test) ") {\n" (emit-tail deeper yes)
                indent "}\n" (emit-tail indent no))
      update (str indent (identifier update) " = " (emit-expr :c value) ";\n"
                  indent "continue;\n")
      :else (str indent "return " (emit-expr :c return) ";\n"))))

(defn line-directive [file form]
  (when-let [row (and file (:row (meta form)))]
    (str "#line " row " " (pr-str (str file)) "\n")))

(defn emit-block [target file indent nodes]
  (let [expr #(emit-expr target %)]
    (apply str
      (for [{:keys [op name lhs value test body source]} nodes]
        (str (line-directive file source) indent
             (case op
               :declare (str (type-name target (:type value)) " " (identifier name) " = " (expr value) ";")
               :assign (str (expr lhs) " = " (expr value) ";")
               (:break :continue) (str (clojure.core/name op) ";")
               (:while :when :scope)
               (str (when test
                      (let [condition (expr test)]
                        (str (if (= :while op) "while " "if ")
                             (if (#{'< '> '<= 'and 'if} (:op test)) condition (str "(" condition ")")) " ")))
                    "{\n" (emit-block target file (str indent "    ") body) indent "}")
               :return
               (if-let [x (:binding value)]
                 (str (type-name target (:type (:value value))) " " (identifier x) " = " (expr (:value value)) ";\n"
                      indent "for (;;) {\n" (emit-tail (str indent "    ") (:body value)) indent "}")
                 (str "return " (expr value) ";")))
             "\n")))))

(defn emit-function [target linkage file {:keys [name params source body]}]
  (let [decl (fn [x] (str (type-name target (tag x)) " " (identifier x)))]
    (str (line-directive file source) linkage (decl name)
         "(" (str/join ", " (map decl params)) ") {\n"
         (emit-block target file "    " body) "}\n")))

;; C++, Objective-C and Objective-C++ accept the same native subset.
(def formats
  {:c-header [:c ".h"]
   :c        [:c ".c"]
   :cpp      [:c ".cpp"]
   :objc     [:c ".m"]
   :objcpp   [:c ".mm"]
   :glsl     [:glsl ".glsl"]})

(defn read-module [source]
  (let [[decl & forms] (reader/parse-string-all source {:location? #(or (seq? %) (symbol? %))})
        outputs (when (seq? decl) (:outputs (nth decl 2 nil)))]
    (check (and (seq? decl) (= 'ns (first decl)) (simple-symbol? (second decl))
                (= 3 (count decl)) (map? (nth decl 2)) (= #{:outputs} (set (keys (nth decl 2)))))
           "Expected (ns name {:outputs [...]})" decl)
    (check (and (vector? outputs) (seq outputs) (every? formats outputs)
                (= (count outputs) (count (set outputs))))
           "Expected distinct supported outputs" outputs)
    (check (seq forms) "Empty module" decl)
    {:namespace (second decl) :outputs outputs :forms forms}))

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

(defn emit [target forms {:keys [externs fields only linkage standalone debug-file]}]
  (loop [forms forms
         ctx (let [scalar-only? (and standalone (= :c target))]
               {:target target :fields (when (= target :c) fields)
                :scalar-only? scalar-only?
                :functions (cond-> (merge builtins externs)
                             scalar-only? (dissoc 'vec2 'vec3))})
         output []]
    (if (seq forms)
      (let [form (first forms)
            _ (check (seq? form) "Expected defn" form)
            {:keys [name params] :as fn-node} (analyze ctx form)]
        (check (not (some #(= (identifier name) (identifier %))
                          (remove #{'.x '.y} (keys (:functions ctx))))) "Duplicate function" name)
        (recur (next forms) (assoc-in ctx [:functions name] (mapv tag (cons name params)))
               (cond-> output
                 (or (nil? only) (only name)) (conj (emit-function target linkage (when (= target :c) debug-file) fn-node)))))
      (str/join "\n" output))))

(defn compile-module
  "Validate all requested outputs before the caller writes any files."
  [{:keys [outputs forms] :as module} filename options]
  (let [stem (if (:standalone options)
               (module-stem module filename)
               (fs/strip-ext (fs/file-name filename)))]
    (mapv (fn [kind]
            (let [[target suffix] (formats kind)
                  linkage (when (= kind :c-header) (if (:standalone options) "static inline " "static "))]
              {:kind kind :filename (str stem suffix)
               :code (try (emit target forms (assoc options :linkage linkage))
                          (catch clojure.lang.ExceptionInfo e
                            (throw (ex-info (str (when-not (:standalone options) (str filename " "))
                                                 kind " " (ex-message e))
                                            (assoc (ex-data e) :output kind) e))))}))
          outputs)))
