(ns clothe.metal
  (:require [clothe.c :as c]
            [clothe.compile :refer [*form*]]
            [clothe.syntax :refer [check identifier scoped-name]]))

(defn aggregate [sep type & fields]
  (check (and (= :- sep) (simple-symbol? type) (seq fields))
         "Expected (init :- Type fields...) in Metal" *form*)
  (str (identifier type) "{" (c/arguments fields) "}"))

(defn using-namespace [[_ id :as form]]
  (check (= 2 (count form)) "Expected one namespace" form)
  (str "using namespace " (identifier id) ";\n"))

(-> (c/shader :metal c/variable '#{pp/include pp/_include pp/define pp/undef defstruct enum})
    (assoc :directives {'using-namespace using-namespace}
           :identifier #(if (qualified-symbol? %) (scoped-name %) (c/variable %)))
    (assoc-in [:module 'do] (fn [& forms] (c/body forms nil)))
    (update :expressions assoc 'init aggregate 'call-in c/indirect))
