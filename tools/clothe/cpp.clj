(ns clothe.cpp
  (:require [clothe.c :as c]
            [clothe.compile :refer [*dialect* *form*]]
            [clothe.syntax :as s :refer [check identifier]]))

(defn cpp-namespace [scope & members]
  (check (and (simple-symbol? scope) (seq members))
         "Expected (cpp/namespace name declarations...)" *form*)
  (str "namespace " (identifier scope) " {\n"
       (s/emit-forms *dialect* members (:options c/*ctx*)) "}\n"))

(def dialect
  (-> c/dialect
      (assoc :id :cpp)
      (assoc-in [:module 'cpp/namespace] cpp-namespace)
      (assoc-in [:statements 'doseq] c/iteration)
      (update :expressions merge
              {'cpp/lambda (c/closure (fn [result args] (str "[=](" args ") -> " result)))
               'cpp/new (fn [t & args] (c/invoke (str "new " (identifier t)) args))})))

dialect
