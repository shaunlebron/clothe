(ns clothe.common
  "Translations shared by the C and Swift examples."
  (:require [clothe.reader :as reader]
            [clothe.compile :refer [*dialect* expr statement require-form]]
            [clojure.string :as str]))

(defn identifier [x]
  (require-form (and (simple-symbol? x) (re-matches #"[a-zA-Z_]\w*(?:-\w+)*" (name x)))
                "Expected an identifier" x)
  (str/replace (name x) "-" "_"))

(defn member [owner token]
  (let [[_ access field] (re-matches #"(->|\.)(.+)" (str token))]
    (require-form field "Expected .field or ->field" token)
    (str owner access (identifier (symbol field)))))

(defn variable [x]
  (let [[root & steps] (str/split (str x) #"(?=->|\.)")]
    (reduce member (identifier (symbol root)) steps)))

(defn selector [owner step]
  (if (and (symbol? step) (re-find #"^(\.|->)" (str step)))
    (member owner step)
    (str owner "[" (expr step) "]")))

(defn call [f args]
  (require-form (symbol? f) "Expected a function name" f)
  (str (variable f) "(" (str/join ", " (map expr args)) ")"))

;; Both contexts can use ordinary if once the clauses are paired.
(defn branches [[test value & more :as clauses]]
  (require-form (and (seq clauses) (even? (count clauses))) "Expected cond pairs" clauses)
  (cond
    (= :else test) (do (require-form (empty? more) "Expected :else last" clauses) value)
    (seq more) (list 'if test value (branches more))
    :else (list 'when test value)))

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

(defn braces [lines]
  (str "{\n" (str/replace lines #"(?m)^" "    ") "\n}"))

(defn block [forms]
  (require-form (seq forms) "Expected a block body" forms)
  (braces (str/join "\n" (map statement forms))))

(defn type-name [t]
  (if (string? t) t (or (get (:types *dialect*) t) (identifier t))))

(defn literal-type [x]
  (cond
    (boolean? x) 'bool
    (reader/integer-literal? x) (case (:suffix x) nil 'int "u" 'unsigned nil)
    (reader/numeric-literal? x) (case (:suffix x) "" 'double "f" 'float nil)))

(defn local [kind x t value]
  ((:local *dialect*) kind (identifier x) (type-name t) (when (some? value) (expr value))))

(defn locals [items]
  (require-form (vector? items) "Expected bindings" items)
  (loop [[x sep t value & more :as xs] (seq items), lines []]
    (if-not xs
      (str/join "\n" lines)
      (if (= sep :-)
        (do (require-form (some? value) "Expected an initializer" x)
            (recur (seq more) (conj lines (local :let x t value))))
        (let [type (literal-type sep)]
          (require-form type "Expected a type or a literal" x)
          (recur (nnext xs) (conj lines (local :let x type sep))))))))

(defn var-statement
  ([x value]
   (let [t (literal-type value)]
     (require-form t "Expected a type or a literal" x)
     (local :var x t value)))
  ([x sep t] (var-statement x sep t nil))
  ([x sep t value]
   (require-form (= sep :-) "Expected name :- type" x)
   (local :var x t value)))

(defn body [forms result?]
  (require-form (seq forms) "Expected a function body" forms)
  (let [tail (last forms)]
    (str/join "\n"
      (concat (map statement (butlast forms))
              (cond
                (and (seq? tail) (= 'let (first tail)))
                (let [[_ pairs & inner] tail]
                  [(locals pairs) (body inner result?)])
                (and (seq? tail) (= 'do (first tail))) [(body (rest tail) result?)]
                result? [(str "return " (expr tail) (:end *dialect*))]
                :else [(statement tail)])))))

(defn function [f sep result params & forms]
  (require-form (and (= :- sep) (vector? params) (zero? (mod (count params) 3)))
                "Expected defn name :- type [parameters] body" f)
  (let [args (for [[x marker t] (partition 3 params)]
               (do (require-form (= marker :-) "Expected parameter :- type" x)
                   ((:parameter *dialect*) (identifier x) (type-name t))))]
    (str ((:signature *dialect*) (identifier f) (type-name result) (str/join ", " args))
         " " (braces (body forms (not= 'void result))))))

(defn assign [target value]
  (str (expr target) " = " (expr value) (:end *dialect*)))

(def statements
  {'var var-statement
   'cond (fn [& clauses] (statement (branches clauses)))
   'let (fn [pairs & forms]
          (str (:scope *dialect*) (braces (str (locals pairs) "\n" (body forms false)))))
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

(defn counted-loop [header]
  (fn [pairs & forms]
    (require-form (and (vector? pairs) (<= 2 (count pairs))) "Expected an index and bound" pairs)
    (let [[i marker t n] pairs
          typed? (= marker :-)
          more (vec (drop (if typed? 4 2) pairs))]
      (str (header (identifier i) (type-name (if typed? t 'int)) (expr (if typed? n marker)))
           " " (block (if (seq more) [(list* 'dotimes more forms)] forms))))))
