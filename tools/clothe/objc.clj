(ns clothe.objc
  (:require [clothe.c :as c :refer [block callable arguments]]
            [clothe.compile :refer [*form* expr]]
            [clothe.syntax :refer [check declaration identifier tag type-name typed-names]]
            [clojure.string :as str]))

(defn objc-label? [label]
  (and (simple-keyword? label) (re-matches #"[A-Za-z_]\w*" (name label))))

(defn check-method [[label sep result args & body :as form]]
  (check (and (simple-symbol? label) (objc-label? (keyword label)) (= :- sep) (vector? args)
              (#{0 3} (count args)) (seq body))
         "Expected (selector :- result [optional argument] body ...)" form))

(defn message-parts [[op & args :as form]]
  (let [selector? (= op 'objc/selector)
        operands (if selector? args (rest args))
        [parts tail] (split-with #(not= '& %) operands)
        unary? (= 1 (count parts))
        labels (take-nth 2 parts)
        values (take-nth 2 (rest parts))]
    (check (and (seq parts)
                (or unary? (even? (count parts)))
                (every? objc-label? labels)
                (if selector?
                  (and (empty? tail) (every? #{'_} values))
                  (or (empty? tail) (and (not unary?) (next tail) (not-any? #{'&} (rest tail))))))
           (if selector?
             "Expected #[:method] or #[:label _ ...]"
             "Expected #[receiver :method] or #[receiver :label value ...]") form)
    {:selector? selector? :unary? unary? :labels labels :values values :tail tail}))

(defn message [& args]
  (let [{:keys [selector? unary? labels values tail]} (message-parts *form*)
        names (map name labels)]
    (if selector?
      (str "@selector(" (if unary? (first names) (apply str (map #(str % ":") names))) ")")
      (str "[" (expr (first args)) " "
           (if unary? (first names) (str/join " " (map #(str %1 ":" (expr %2)) names values)))
           (when (seq tail) (str ", " (arguments (rest tail)))) "]"))))

(defn method [[label _ result args & forms :as form]]
  (check-method form)
  (binding [*form* form]
    (let [[f [param] code] (callable label result args forms "    " nil)]
      (str "- (" (type-name (tag f)) ")" (name label)
           (when param (str ":(" (type-name (tag param)) ")" (identifier param)))
           " {\n" code "}\n"))))

(defn interface [class sep base fields]
  (check (and (simple-symbol? class)
              (= :- sep) (simple-symbol? base) (vector? fields) (seq fields))
         "Expected (objc/interface Name :- Base [public fields])" *form*)
  (let [members (typed-names *form* fields)]
    (check (apply distinct? (map identifier members)) "Duplicate instance variable" *form*)
    (str "@interface " (identifier class) " : " (identifier base) " {\n@public\n"
         (apply str (for [x members] (str "    " (declaration :c x) ";\n")))
         "}\n@end\n")))

(defn implementation [class & methods]
  (check (and (simple-symbol? class) (seq methods) (every? seq? methods))
         "Expected (objc/implementation Name methods ...)" *form*)
  (str "@implementation " (identifier class) "\n" (str/join "\n" (map method methods)) "@end\n"))

(defn with-objc [dialect]
  (-> dialect
      (update :module merge
              {'objc/interface interface
               'objc/implementation implementation
               'objc/deftype (fn [class sep base fields & methods]
                               (str (interface class sep base fields)
                                    (apply implementation class methods)))})
      (update :expressions merge
              {'objc/bridge (partial c/cast "__bridge ")
               'objc/send message
               'objc/selector message
               'objc/block (c/closure (fn [result args] (str "^" result "(" args ")")))})
      (update :statements merge
              {'objc/autoreleasepool (fn [& forms] (str "@autoreleasepool " (block forms)))
               'objc/synchronized (fn [lock & forms]
                                    (str "@synchronized(" (expr lock) ") " (block forms)))})))

(assoc (with-objc c/dialect) :id :m)
