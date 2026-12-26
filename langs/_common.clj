(ns clothe.common
  "Translations shared by the C and Swift examples."
  (:require [clothe.reader :as reader]
            [clothe.syntax :as syntax]
            [clothe.compile :refer [*dialect* *form* expr statement require-form]]
            [clojure.string :as str]))

;;——————————————————————————————————————————————————————————————————————————————
;; Core vocabulary
;;——————————————————————————————————————————————————————————————————————————————

(def core-forms
  '#{ns def defn let var const local do
     if when cond
     while dotimes break continue return
     yield await
     get get-in set! set-in!
     + - * / rem
     = not= < <= > >=
     and or not
     bit-and bit-or bit-shift-left bit-shift-right
     ->})

;;——————————————————————————————————————————————————————————————————————————————
;; Generic applications
;;——————————————————————————————————————————————————————————————————————————————

(defrecord Generic [base args])

(defn generic? [x] (instance? Generic x))

(defn read-generic [_ [base & args] loc]
  (when-not (and (symbol? base) (seq args))
    (reader/fail loc "Expected <Name argument ...>"))
  (->Generic base args))

(defn generic-text [base emit args]
  (str base "<" (str/join ", " (map emit args)) ">"))

;;——————————————————————————————————————————————————————————————————————————————
;; Grouped names
;;——————————————————————————————————————————————————————————————————————————————

(defn typed-group [items]
  (let [[names [marker t & tail]] (split-with simple-symbol? items)]
    (require-form (and (seq names) (= marker :clothe/type) t) "Expected name: type" items)
    (when (next names)
      (doseq [x names]
        (require-form (empty? (dissoc (meta x) :row :col :end-row :end-col ::reader/blank-lines ::reader/after))
                      "Annotate attributed names separately" x)))
    [names t tail]))

(defn storage-group [items]
  (when (and (simple-symbol? (second items)) (some #{:clothe/type} items))
    (let [[names t tail] (typed-group items)]
      (require-form (empty? tail) "Declare initialized variables separately" items)
      [names t])))

(defn typed-pairs [items]
  (loop [xs (seq items), pairs []]
    (if xs
      (let [[names t tail] (typed-group xs)]
        (recur tail (into pairs (map #(vector % t) names))))
      pairs)))

;;——————————————————————————————————————————————————————————————————————————————
;; Names and calls
;;——————————————————————————————————————————————————————————————————————————————

(defn identifier [x]
  (require-form (and (simple-symbol? x) (re-matches #"[a-zA-Z_]\w*(?:-\w+)*" (name x)))
                "Expected an identifier" x)
  (str/replace (name x) "-" "_"))

(defn member [owner token source]
  (let [[_ access field] (re-matches #"(->|\.)(.+)" (str token))]
    (require-form field "Expected a member name" source)
    (when (= access "->")
      (require-form (:pointer-members? *dialect*)
                    (str "Pointer member access is unavailable in " (:id *dialect*)) source))
    (str owner access (identifier (symbol field)))))

(defn member-path [root steps source]
  (reduce #(member %1 %2 source) root steps))

(defn variable [x]
  (let [[root & steps] (str/split (str x) #"(?=->|\.)")]
    (member-path (identifier (symbol root)) steps x)))

(defn selector [owner step]
  (if (and (symbol? step) (re-find #"^(\.|->)" (str step)))
    (member owner step step)
    (str owner "[" (expr step) "]")))

(defn access-path [root steps member markers trailing?]
  (require-form (and (vector? steps) (seq steps)) "Expected a nonempty path" steps)
  (loop [s (expr root), [x & more :as xs] (seq steps), marker? false]
    (cond
      (empty? xs) s
      (markers x)
      (do (require-form (and (not marker?) (or (seq more) (and trailing? (> (count steps) 1)))) "Misplaced optional marker" steps)
          (recur (str s x) more true))
      (and (symbol? x) (str/starts-with? (str x) "?."))
      (do (require-form (not marker?) "Repeated optional marker" steps)
          (recur (str s "?" (member (symbol (subs (str x) 1)))) more false))
      (and (symbol? x) (str/starts-with? (str x) "."))
      (recur (str s (member x)) more false)
      :else (recur (selector s x) more false))))

(defn call [f args]
  (require-form (symbol? f) "Expected a function name" f)
  (str (variable f) "(" (str/join ", " (map expr args)) ")"))

;;——————————————————————————————————————————————————————————————————————————————
;; Conditions and operators
;;——————————————————————————————————————————————————————————————————————————————

;; Both contexts can use ordinary if once the clauses are paired.
(defn branches [[test value & more :as clauses]]
  (require-form (and (seq clauses) (even? (count clauses))) "Expected cond pairs" clauses)
  (cond
    (= :else test) (do (require-form (empty? more) "Expected :else last" clauses) value)
    (seq more) (list 'if test value (branches more))
    :else (list 'when test value)))

(defn read-directive [{:keys [id module]} [head & args] loc]
  (let [op (when (simple-symbol? head) (symbol "pp" (name head)))]
    (when-not (contains? module op)
      (reader/fail loc (str "Unknown preprocessor directive " head " in " id)))
    (cons op args)))

(defn build-condition [leaf form]
  (cond
    (and (seq? form) (= 'not (first form)) (= 2 (count form)))
    (str "!" (build-condition leaf (second form)))
    (and (seq? form) (#{'and 'or} (first form)) (<= 3 (count form)))
    (str "(" (str/join (if (= 'and (first form)) " && " " || ")
                       (map #(build-condition leaf %) (rest form))) ")")
    :else (leaf form)))

(defn build-branches [forms]
  (let [two? (= 'pp/if (first *form*))]
    (require-form (if two? (= 2 (count forms)) (seq forms)) "Invalid build condition" *form*)
    (if two? [[(first forms)] [(second forms)]] [forms])))

(defn binary [op]
  (fn [a b] (str "(" (expr a) " " op " " (expr b) ")")))

(defn infix [op]
  (fn [a b & more]
    (str "(" (str/join (str " " op " ") (map expr (list* a b more))) ")")))

(def expressions
  {'+ (infix "+")  '* (infix "*")  '/ (infix "/")
   '- (fn
        ([x] (str "(-" (expr x) ")"))
        ([a b & more] (apply (infix "-") a b more)))
   'and (infix "&&")  'or (infix "||")  'not (fn [x] (str "(!" (expr x) ")"))
   '= (binary "==")  'not= (binary "!=")  'rem (binary "%")
   '< (binary "<")  '> (binary ">")  '<= (binary "<=")  '>= (binary ">=")
   'bit-and (binary "&")  'bit-or (binary "|")
   'bit-shift-left (binary "<<")  'bit-shift-right (binary ">>")
   'if (fn [test yes no] (str "(" (expr test) " ? " (expr yes) " : " (expr no) ")"))
   'cond (fn [& clauses] (expr (branches clauses)))
   'get (fn [x step] (selector (expr x) step))
   'get-in (fn [x path]
             (require-form (and (vector? path) (seq path)) "Expected a nonempty path" path)
             (reduce selector (expr x) path))
   '-> (fn [x & steps] (expr (macroexpand-1 (list* '-> x steps))))})

;;——————————————————————————————————————————————————————————————————————————————
;; Simple function bodies
;;——————————————————————————————————————————————————————————————————————————————

(def indent-unit "  ")

(defn braces [lines]
  (str "{\n" (str/replace lines #"(?m)^(?=.)" indent-unit) "\n}"))

(defn block [forms]
  (require-form (seq forms) "Expected a block body" forms)
  (braces (syntax/lines statement forms)))

(defn type-name [t]
  (cond
    (string? t) t
    (generic? t) ((:generic-type *dialect*) t)
    :else (or (get (:types *dialect*) t) (identifier t))))

(defn literal-type [x]
  (cond
    (boolean? x) 'bool
    (reader/integer-literal? x) 'int
    (reader/numeric-literal? x) 'double))

(defn local [kind x t value]
  ((:local *dialect*) kind (identifier x) (type-name t) (when (some? value) (expr value))))

(defn single-var
  ([x value]
   (let [t (literal-type value)]
     (require-form t "Expected a type or a literal" x)
     (local :var x t value)))
  ([x sep t] (single-var x sep t nil))
  ([x sep t value]
   (require-form (= sep :clothe/type) "Expected name: type" x)
   (local :var x t value)))

(defn var-statement [& items]
  (if-let [[names t] (storage-group items)]
    (str/join "\n" (map #(local :var % t nil) names))
    (apply single-var items)))

(defn body [forms result?]
  (require-form (seq forms) "Expected a function body" forms)
  (let [tail (last forms)]
    (str/join "\n"
      (syntax/spaced forms
        (concat (map statement (butlast forms))
                (cond
                  (and (seq? tail) (= 'do (first tail))) [(body (rest tail) result?)]
                  result? [(str "return " (expr tail) (:end *dialect*))]
                  :else [(statement tail)]))))))

(defn function [f sep result params & forms]
  (require-form (and (= :clothe/type sep) (vector? params))
                "Expected defn name: type [parameters] body" f)
  (let [args (for [[x t] (typed-pairs params)]
               ((:parameter *dialect*) (identifier x) (type-name t)))]
    (str ((:signature *dialect*) (identifier f) (type-name result) (str/join ", " args))
         " " (braces (body forms (not= 'void result))))))

;;——————————————————————————————————————————————————————————————————————————————
;; Assignments and loops
;;——————————————————————————————————————————————————————————————————————————————

;; Distinguish loops before branches and implicit returns unwrap ordinary do blocks.
(defn read-do [_ items _]
  (if (and (= 'do (first items)) (some #{:while} (rest items)))
    (apply list 'clothe/do-while (rest items))
    (apply list items)))

(defn read-case [language items loc]
  (if (= 'case (first items))
    (apply list items)
    (read-do language (remove #{::reader/comma} items) loc)))

(defn take-label [xs] [(first xs) (next xs)])

;; A comma after a label extends the arm. After the body it is whitespace.
;; Swift patterns can consume several forms for a single label.
(defn switch-arms [clauses take-one]
  (loop [xs (drop-while #{::reader/comma} clauses), labels [], arms []]
    (cond
      (empty? xs) arms
      (and (empty? labels) (not (next xs))) (conj arms (with-meta [nil (first xs)] (meta (first xs))))
      :else
      (let [[label tail] (take-one xs)
            group (conj (if (seq labels) labels (with-meta [] (meta (first xs)))) label)]
        (require-form (seq tail) "Expected a body after the case labels" *form*)
        (if (= ::reader/comma (first tail))
          (do (require-form (and (next tail) (not= ::reader/comma (second tail)))
                            "Expected another case label after the comma" *form*)
              (recur (next tail) group arms))
          (recur (drop-while #{::reader/comma} (next tail)) []
                 (conj arms (with-meta [group (first tail)] (meta group)))))))))

(defn post-test [marker emit]
  (fn [& forms]
    (let [[body tail] (split-with #(not= marker %) forms)]
      (require-form (and (seq body) (= 2 (count tail)) (not= marker (second tail)))
                    (str "Expected a loop body followed by " marker " and a condition") *form*)
      (emit body (second tail)))))

(defn do-while [block]
  (post-test :while (fn [forms test] (str "do " (block forms) " while (" (expr test) ");"))))

(defn assign [target value]
  (str (expr target) " = " (expr value) (:end *dialect*)))

(def statements
  {'var var-statement
   'cond (fn [& clauses] (statement (branches clauses)))
   'do (fn [& forms] (str (:scope *dialect*) (block forms)))
   'set! (fn
           ([x value] (assign x value))
           ([x step value] (assign (list 'get x step) value)))
   'set-in! (fn [x path value] (assign (list 'get-in x path) value))
   'return (fn
             ([] (str "return" (:end *dialect*)))
             ([x] (str "return " (expr x) (:end *dialect*))))
   'break (fn [] (str "break" (:end *dialect*)))
   'continue (fn [] (str "continue" (:end *dialect*)))})

;; Each target consumes one binding. Expand the rest inside its loop scope.
(defn iteration-body [tail forms]
  (require-form (seq forms) "Expected a loop body" *form*)
  (let [[op value & more] tail
        nested (fn [x] (with-meta x (meta *form*)))]
    (cond
      (empty? tail) forms
      (#{:when :while} op)
      (do (require-form (next tail) (str "Expected a value after " op) *form*)
          (let [body (iteration-body more forms)]
            (case op
              :when [(nested (list* 'when value body))]
              :while (cons (nested (list 'when (list 'not value) '(break))) body))))
      :else [(nested (list* (first *form*) (vec tail) forms))])))

(defn counted-loop [header]
  (fn [pairs & forms]
    (require-form (and (vector? pairs) (<= 2 (count pairs))) "Expected an index and bound" pairs)
    (let [[i marker t n] pairs
          typed? (= marker :clothe/type)
          bound (if typed? n marker)
          more (vec (drop (if typed? 4 2) pairs))]
      (require-form (some? bound) "Expected a loop bound" pairs)
      (str (header (identifier i) (type-name (if typed? t 'int)) (expr bound))
           " " (block (iteration-body more forms))))))
