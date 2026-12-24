(ns clothe.lua
  (:require [clothe.common :as common]
            [clothe.compile :refer [*form* expr statement]]
            [clothe.reader :as reader]
            [clothe.scripts :as s]
            [clothe.syntax :refer [check]]
            [clojure.string :as str]))

;;——————————————————————————————————————————————————————————————————————————————
;; Tables and methods
;;——————————————————————————————————————————————————————————————————————————————

(defn concat-text [& xs]
  (if (seq xs)
    (str "(" (str/join " .. " (map expr xs)) ")")
    "\"\""))

;; A false or nil true-branch must not evaluate the other branch.
(defn choice [test yes no]
  (str "(function() if " (expr test) " then return " (expr yes)
       " else return " (expr no) " end end)()"))

(defn scope [head text] (str head "\n" (s/indent text) "\nend"))

(defn function-text [name params forms]
  (scope (str name "(" (s/parameters params) ")") (s/function-body forms)))

(defn colon-call [receiver method args]
  (str (s/receiver receiver) ":" (s/id method) (s/args args)))

(defn call [op args]
  (check (not= op 'clothe/values) "Use multiple values in a return or multiple assignment" *form*)
  (if-let [[_ owner method] (and (simple-symbol? op) (re-matches #"([^:]+):([^:]+)" (name op)))]
    (colon-call (symbol owner) (symbol method) args)
    (s/call op args)))

(defn method-call [receiver step & args]
  (if (keyword? step)
    (colon-call receiver (symbol (name step)) args)
    (apply s/method-call receiver step args)))

(def expressions
  (merge s/expressions
    {'not= (common/binary "~=")
     'and (common/infix "and") 'or (common/infix "or")
     'not #(str "(not " (expr %) ")")
     'if choice
     'str concat-text
     'count #(str "(#" (expr %) ")")
     'call method-call
     'fn (fn [params & forms] (function-text "function" params forms))}))

;;——————————————————————————————————————————————————————————————————————————————
;; Functions and callbacks
;;——————————————————————————————————————————————————————————————————————————————

(defn read-parens [_ items loc]
  (cond
    (and (= 'return (first items)) (= ::reader/comma (get items 2)))
    (list 'return (s/read-results (rest items) loc))
    (= ::reader/comma (second items)) (s/read-results items loc)
    :else (apply list (remove #{::reader/comma} items))))

(defn bind [prefix constant? x value]
  (when (s/results? value)
    (check (vector? x) "Expected multiple binding names" *form*))
  (let [names (if (vector? x) x [x])]
    (check (seq names) "Expected binding names" *form*)
    (str prefix (s/comma (map #(str (s/id %) (when constant? " <const>")) names))
         " = " (s/result-text value))))

(defn local [& items]
  (if (= :const (first items))
    (apply bind "local " true (rest items))
    (apply bind "local " false items)))

(defn assign [target & args]
  (if (vector? target)
    (apply bind "" false target args)
    (apply s/assignment target args)))

(defn declaration [function? & xs]
  (let [global? (= :global (first xs))
        [x value & forms] (if global? (rest xs) xs)
        prefix (if global? "" "local ")]
    (if function?
      (function-text (str prefix "function " (s/id x)) value forms)
      (do (check (= (count xs) (if global? 3 2)) "Expected a name and value" *form*)
          (bind prefix false x value)))))

(defn conditional [test yes no]
  (scope (str "if " (expr test) " then\n" (s/indent (s/branch yes)) "\nelse")
         (s/branch no)))

;;——————————————————————————————————————————————————————————————————————————————
;; Iteration
;;——————————————————————————————————————————————————————————————————————————————

(defn each [x source text]
  (scope (str "for " (if (vector? x)
                       (str (s/names x) " in " source)
                       (str "_, " (s/id x) " in ipairs(" source ")")) " do") text))

(merge s/script
  {:id :lua
   :readers {"(" read-parens :group-commas {"(" ::reader/comma}}
   :reader-errors {'lua/values "Use (x, y) for multiple Lua values"
                   'clothe/values "Use commas between values"}
   :call call
   :comment "--"
   :binding s/names
   :literal (partial s/literal "nil" "{" "}" #(str "[" %1 "] = " %2))
   :expressions expressions
   :module {'def (partial declaration false) 'defn (partial declaration true)}
   :statements
   (merge s/statements
     {'local local
      'return s/return-results
      'set! assign
      'defn (partial declaration true)
      'if conditional
      'when (fn [test & xs] (scope (str "if " (expr test) " then") (s/body xs)))
      'repeat (common/post-test :until
                (fn [forms test]
                  (str "repeat\n" (s/indent (s/body forms)) "\nuntil " (expr test))))
      'while (fn [test & xs] (scope (str "while " (expr test) " do") (s/body xs)))
      'dotimes (s/iteration #(scope (str "for " (s/id %1) " = 0, " %2 " - 1 do") %3))
      'doseq (s/iteration each)})})
