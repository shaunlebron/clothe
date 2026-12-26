(ns clothe.cpp
  (:require [clothe.c :as c]
            [clothe.common :as common]
            [clothe.reader :as reader]
            [clojure.string :as str]
            [clothe.compile :refer [*dialect* *form* expr]]
            [clothe.c-types :as types]
            [clothe.syntax :as s :refer [check identifier]]))

;;——————————————————————————————————————————————————————————————————————————————
;; Namespaces
;;——————————————————————————————————————————————————————————————————————————————

(defn cpp-namespace [scope & members]
  (check (and (simple-symbol? scope) (seq members))
         "Expected (cpp/namespace name declarations...)" *form*)
  (str "namespace " (identifier scope) " {\n"
       (s/emit-forms *dialect* members (:options c/*ctx*)) "}\n"))

;;——————————————————————————————————————————————————————————————————————————————
;; Scoped names and templates
;;——————————————————————————————————————————————————————————————————————————————

(defn scoped-name [x]
  (check (simple-symbol? x) "Use :: between C++ scope names" x)
  (str/join "::" (map #(identifier (symbol %)) (str/split (name x) #"::" -1))))

;; A scoped type can carry a pointer or reference suffix. A scoped value
;; can continue into a pointer member path.
(def scoped-token #"(?:\*+|&)?(?:[A-Za-z_][\w-]*::)+[A-Za-z_][\w.>-]*(?:\*+|&)?")

(defn cpp-type-id [arg]
  (if (symbol? arg)
    (scoped-name arg)
    (if-let [callback (types/callback-type arg)]
      (types/callback-declaration callback "")
      (let [t (types/binding-type arg)]
        (check t "Expected a native C++ type" arg)
        (types/type-name t)))))

(defn template-argument [arg]
  (if (reader/integer-literal? arg) (:text arg) (cpp-type-id arg)))

(defn template-type [[op & args :as form]]
  (check (and (not= "objc" (namespace op)) (not= 'id op))
         "Expected a C++ template name" form)
  (common/generic-text (scoped-name op) template-argument args))

(defn generic-argument [arg]
  (template-argument (types/expand-type arg)))

(defn generic-type [{:keys [base args]}]
  (template-type (cons base (map types/expand-type args))))

(defn with-generics [dialect]
  (-> dialect
      (assoc-in [:readers :generic] common/read-generic)
      (assoc :generic-type generic-type :scoped-name scoped-name
             :call (fn [op args]
                     (if (common/generic? op)
                       (let [callee (c/variable (:base op))]
                         (c/invoke (common/generic-text callee generic-argument (:args op)) args))
                       ((:call dialect) op args))))))

;;——————————————————————————————————————————————————————————————————————————————
;; References
;;——————————————————————————————————————————————————————————————————————————————

(defn reference-type [t]
  (when (and (seq? t) (= '& (first t)) (= 2 (count t)))
    (let [base (types/binding-type (second t))]
      (check (and base (not= 'void (types/type-symbol base))
                  (not (:element (:pointer base)))) "Expected a reference target" t)
      {:spelling (str (types/type-name base) " &") :tight? true})))

;;——————————————————————————————————————————————————————————————————————————————
;; Type aliases
;;——————————————————————————————————————————————————————————————————————————————

(defn using-type [id sep raw]
  (check (and (simple-symbol? id) (= :clothe/type sep)) "Expected (using Name: type)" *form*)
  (str "using " (identifier id) " = " (cpp-type-id (types/expand-type raw)) ";\n"))

(defn members [form]
  (if (and (seq? form) (= 'cpp/namespace (first form)))
    (mapcat members (drop 2 form))
    [form]))

;;——————————————————————————————————————————————————————————————————————————————
;; Coroutines
;;——————————————————————————————————————————————————————————————————————————————

(defn coroutine-returns [forms]
  (letfn [(suspends? [x]
            (cond
              (vector? x) (some suspends? x)
              (seq? x) (case (first x)
                         (yield await) true
                         (fn objc/block) false
                         (some suspends? (rest x)))))]
    (when (some suspends? forms)
      {:keyword "co_return" :tail-statements '#{yield return}})))

(defn suspend [op]
  (fn [value] (str op " " (expr value) ";")))

;;——————————————————————————————————————————————————————————————————————————————
;; Allocation, lambdas and ranges
;;——————————————————————————————————————————————————————————————————————————————

(def dialect
  (-> c/dialect
      with-generics
      (assoc-in [:readers :symbol-pattern] scoped-token)
      (assoc :check-call (fn [[op :as form]] (when-not (common/generic? op) (c/check-call form))))
      (assoc :id :cpp :members members :returns coroutine-returns
             :type-application template-type
             :binding-ops {'& reference-type})
      (assoc-in [:module 'using] using-type)
      (assoc-in [:module 'cpp/namespace] cpp-namespace)
      (update :statements merge {'doseq c/iteration
                                 'yield (suspend "co_yield")
                                 'await (suspend "co_await")})
      (update :expressions merge
              {'await (fn [x] (str "(co_await " (expr x) ")"))
               'fn (c/closure (fn [result args] (str "[=](" args ") -> " result)))
               'cpp/new (fn [t & args] (c/invoke (str "new " (cpp-type-id t)) args))})))

dialect
