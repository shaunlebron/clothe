(ns projection.compiler
  "A small, explicitly typed subset of Clojure for projection math."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]))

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
  (let [scalar? (#{'double 'float} a)]
    (case op
      (+ * - /) (cond
                  (and (= op '*) (= types '[vec2 double])) '[vec2 vec2 double]
                  (and (= op '-) scalar? (= 1 (count types))) [a a]
                  (and scalar? (<= 2 (count types)) (every? #{a} types)) (cons a types))
      (< >) (when scalar? ['bool a a])
      (min max) (when scalar? [a a a])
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
      (if field
        {:type result :field (symbol (subs (str op) 1)) :owner (first nodes)}
        {:type result :op op :args nodes}))
    :else (check false "Expected a floating-point number, variable or call" form)))

(defn assignment [ctx env [op lhs rhs :as form]]
  (check (and (= 'set! op) (= 3 (count form))) "Expected set!" form)
  (let [field (expression ctx env lhs)
        value (expression ctx env rhs)]
    (check (and (:field field) (= (:type field) (:type value))) "Invalid field assignment" form)
    [field value]))

(defn analyze [{:keys [target fields scalar-only?] :as ctx} [op f params body :as form]]
  (check (and (= op 'defn) (= 4 (count form)) (vector? params)) "Expected defn" form)
  (let [[bindings & statements] (if (and (seq? body) (= 'let (first body)))
                                 (rest body) [[] body])
        valid? (cond-> '#{double bool}
                 (not scalar-only?) (into '#{vec2 vec3})
                 (= target :c) (into (concat '[int float] (keys fields))))]
    (check (and (vector? bindings) (even? (count bindings)) (seq statements)) "Invalid let" body)
    (check (every? #(valid? (tag %)) (cons f params)) "Missing or invalid type" form)
    (let [ids (map identifier (concat params (take-nth 2 bindings)))]
      (check (= (count ids) (count (set ids))) "Duplicate variable" form))
    (loop [env (zipmap params (map tag params)), pairs (partition 2 bindings), decls []]
      (if-let [[x init] (first pairs)]
        (let [node (expression ctx env init)]
          (recur (assoc env x (:type node)) (next pairs) (conj decls [x node])))
        (let [result (expression ctx env (last statements))]
          (check (= (tag f) (:type result)) "Wrong return type" f)
          {:name f :params params :decls decls :result result
           :writes (mapv #(assignment ctx env %) (butlast statements))})))))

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
        float (str "(float)" a)
        (min max) (call (if c? (str "f" op (when (= type 'float) "f")) (str op)))
        (+ * - / > <) (cond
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

(defn emit-function [target linkage {:keys [name params decls writes result]}]
  (let [decl (fn [t x] (str (type-name target t) " " (identifier x)))]
    (str linkage (decl (:type result) name)
         "(" (str/join ", " (map #(decl (tag %) %) params)) ") {\n"
         (apply str (for [[x node] decls]
                      (str "    " (decl (:type node) x) " = " (emit-expr target node) ";\n")))
         (apply str (for [[field value] writes]
                      (str "    " (emit-expr target field) " = " (emit-expr target value) ";\n")))
         "    return " (emit-expr target result) ";\n}\n")))

;; C++, Objective-C and Objective-C++ accept the same native subset.
(def formats
  {:c-header [:c ".h"]
   :c        [:c ".c"]
   :cpp      [:c ".cpp"]
   :objc     [:c ".m"]
   :objcpp   [:c ".mm"]
   :glsl     [:glsl ".glsl"]})

(defn read-module [source]
  (let [reader (java.io.PushbackReader. (java.io.StringReader. source))
        eof (Object.)
        [decl & forms] (binding [*read-eval* false]
                         (vec (take-while #(not (identical? eof %))
                                          (repeatedly #(read {:eof eof} reader)))))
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

(defn emit [target forms {:keys [externs fields only linkage standalone]}]
  (loop [forms forms
         ctx (let [scalar-only? (and standalone (= :c target))]
               {:target target :fields (when (= target :c) fields)
                :scalar-only? scalar-only?
                :functions (cond-> (merge builtins externs)
                             scalar-only? (dissoc 'vec2 'vec3))})
         output []]
    (if (seq forms)
      (let [{:keys [name params] :as fn-node} (analyze ctx (first forms))]
        (check (not (some #(= (identifier name) (identifier %))
                          (remove #{'.x '.y} (keys (:functions ctx))))) "Duplicate function" name)
        (recur (next forms) (assoc-in ctx [:functions name] (mapv tag (cons name params)))
               (cond-> output
                 (or (nil? only) (only name)) (conj (emit-function target linkage fn-node)))))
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
                            (throw (ex-info (str filename " " kind " " (ex-message e))
                                            (assoc (ex-data e) :output kind) e))))}))
          outputs)))
