(ns clothe.metal
  (:require [clothe.c :as c]
            [clothe.shader :as shader]
            [clothe.c-types :as types]
            [clothe.compile :refer [*form*]]
            [clothe.cpp :as cpp]
            [clothe.common :as common]
            [clothe.reader :as reader]
            [clojure.string :as str]
            [clothe.syntax :refer [check identifier]]))

;;——————————————————————————————————————————————————————————————————————————————
;; Aggregates
;;——————————————————————————————————————————————————————————————————————————————

(defn aggregate [sep type & fields]
  (check (and (= :clothe/type sep) (or (simple-symbol? type) (common/generic? type)) (seq fields))
         "Expected (init : Type fields...) in Metal" *form*)
  (str (cpp/cpp-type-id type) "{" (c/arguments fields) "}"))

;;——————————————————————————————————————————————————————————————————————————————
;; Binding attributes
;;——————————————————————————————————————————————————————————————————————————————

(defn metadata [annotation loc]
  (if (and (map? annotation) (= #{:metal} (set (keys annotation))))
    annotation
    (c/metadata annotation loc)))

(defn read-attributes [_ items loc]
  (when (empty? items) (reader/fail loc "Expected a Metal attribute"))
  {::group items})

(defn attach-bindings [_ items _]
  (reduce
    (fn [out item]
      (if-let [group (::group item)]
        (let [i (- (count out) 3)
              target (get out i)]
          (when-not (and (simple-symbol? target) (= :clothe/type (get out (inc i))))
            (reader/fail (meta item) "Place Metal attributes after name: type"))
          (assoc out i (vary-meta target update ::bindings (fnil conj []) group)))
        (conj out item)))
    [] items))

(defn attribute-text [attr]
  (let [[id n] (if (seq? attr) attr [attr])]
    (check (and (simple-symbol? id) (re-matches #"[A-Za-z_]\w*" (name id)))
           "Expected a Metal attribute name" attr)
    (if (seq? attr)
      (do (check (and (= 2 (count attr)) (reader/integer-literal? n)
                      (re-matches #"\d+" (:text n))) "Expected a Metal binding index" attr)
          (str id "(" (:text n) ")"))
      (str id))))

(defn legacy-binding [x]
  (when (contains? (meta x) :metal)
    (let [attr (:metal (meta x))]
      (check (and (string? attr) (re-matches #"[A-Za-z_]\w*(?:\(\d+\))?" attr))
             "Expected a Metal binding such as texture(0)" x)
      (str " [[" attr "]]"))))

(defn binding-suffix [x]
  (apply str (legacy-binding x)
         (for [group (::bindings (meta x))]
           (str " [[" (str/join ", " (map attribute-text group)) "]]"))))

;;——————————————————————————————————————————————————————————————————————————————
;; Namespaces and calls
;;——————————————————————————————————————————————————————————————————————————————

(defn using-namespace [id]
  (str "using namespace " (identifier id) ";\n"))

(-> (shader/base :metal c/variable)
    cpp/with-generics
    (assoc-in [:readers :number] c/read-number)
    (assoc-in [:readers "#["] read-attributes)
    (assoc-in [:readers "["] attach-bindings)
    (assoc :overloads? true
           :type-handlers types/value-types
           :array-initializers? true
           :unsigned-type 'unsigned
           :macro-value c/macro-value
           :metadata metadata
           :binding-suffix binding-suffix
           :valid-module? (fn [forms] (some #(and (seq? %) (#{'defn 'do} (first %))) forms))
           :include-pattern #"(?:metal_stdlib|[a-zA-Z0-9_-]+\.metal)")
    (update :module merge {'using-namespace using-namespace 'defstruct c/structure 'enum c/enumeration
                           'do (fn [& forms] (c/body forms nil))})
    (update :expressions assoc 'init aggregate 'call-in c/indirect))
