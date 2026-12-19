(ns clothe.checks.swift
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [clothe.compile :as compiler]
            [clothe.spec :as spec]))

;; The timing functions from Sqwift's examples/prayer.swift.
(def breathing
  "(import Foundation)
   (def inhale :- TimeInterval 4)
   (def hold :- TimeInterval 1)
   (def exhale :- TimeInterval 6)
   (def rest :- TimeInterval 1)
   (def breath (+ inhale hold exhale rest))
   (defn inCurve [_ x :- Double :-> Double]
     (/ (- 1 (cos (* x .pi))) 2))
   (defn outCurve [_ x :- Double :-> Double]
     (let [k 3.0] (/ (- 1 (exp (* (- k) x))) (- 1 (exp (- k))))))
   (defn lungs [:at time :- TimeInterval :-> Double]
     (let [t (- time (* breath (floor (/ time breath))))]
       (when (< t inhale) (return (inCurve (/ t inhale))))
       (when (< t (+ inhale hold)) (return 1))
       (when (< t (+ inhale hold exhale)) (return (- 1 (outCurve (/ (- t inhale hold) exhale)))))
       0))")

(def values
  "(deftypealias Words (:first String :last String))
   (def names :- [Words] ['(\"one\" \"two\") (tuple :first \"three\" :last \"four\")])
   (defn greeting [_ key :- String :-> String]
     (let [table :- {String Words} {\"pair\" (get names 0)}
           (a b) (get-in table [key ! .self])]
       (+ a b)))
   (defn change [:-> Int]
     (let ^:var [x 1 y :- Int 2]
       (set! x (+ x y))
       (set! y 4)
       (+ x y)))")

(def declarations
  "(defprotocol Named
     (prop name :- String :get)
     (describe [:-> String]))
   (defclass Base []
     (describe [:-> String] \"base\"))
   (defclass Child :- Base Named [name :- String]
     (init [name :- String] (set! self.name name))
     (^:override describe [:-> String] self.name))
   (extension Cross (doubledWidth [:-> CGFloat] (* width 2)))
   (defenum Reply [:case empty :case (message. :code Int :text String)])
   (def reply :- Reply (message. :code 200 :text \"OK\"))
   (defenum Line :- String CaseIterable [:case off \"Off\" :case text \"Text\"])
   (defn answer ([:-> Int] 42) ([_ text :- String :-> String] text))
   (def numbers [1 2 3])
   (def twice (numbers.map #(* % 2)))
   (def sorted (numbers.sorted :by #(> %1 %2)))
   (def addOne (fn [x :- Int :-> Int] (+ x 1)))
   (def upper (.map [\"a\" \"b\"] (fn [s] (.uppercased s))))")

(defn check! [dir]
  (let [path (compiler/language-file "swift.md")
        swift (spec/load-spec path)
        cross (some (fn [{:keys [role text]}]
                      (when (and (= role "input") (str/includes? text "(defstruct Cross ")) text))
                    (spec/blocks path))
        source (fs/file dir "cross.swift")
        exe (fs/file dir "cross")]
    (assert cross)
    (doseq [invalid ["(def f #(+ % #(* % 2)))" "(def f #(print %&))"
                     "(defenum Bad [:case invalid :other x])" "(defclass A [] (init [:-> Int] 1))"
                     "(def a '(x 1))" "(def a [1 :label])" "(def a :- [A B] [])"
                     "(def x (get-in t [key ?]))" "(defn f [] (let [a] (print a)))"
                     "(defstruct X [a :-])" "(defstruct X :- [])"
                     "(defstruct X [] (prop x :- Int))"
                     "(defn f [x :- Int :->] x)" "(defn f [:by x] x)"
                     "(defn f [] (draw :at))" "(defstruct X [^:static x :- Int])"]]
      (assert (try (compiler/compile-source swift invalid) false
                   (catch clojure.lang.ExceptionInfo _ true)) invalid))
    (spit source
          (str (compiler/compile-source swift breathing)
               (compiler/compile-source swift values)
               (compiler/compile-source swift
                 (str cross "\n"
                      "(defstruct Counter [^:var value :- Int])
                       (defn scaled [_ h :- CGFloat :by factor :- CGFloat :-> CGFloat]
                         (let [c :- Cross (Cross.at :height h)]
                           (c.scaledWidth :by factor)))"))
               (compiler/compile-source swift declarations)
               "precondition(Child(name: \"test\").describe() == \"test\")
                precondition(Cross.at(height: 8).doubledWidth() == 8)
                precondition(Line.allCases.count == 2 && Line.off.rawValue == \"Off\")
                precondition(answer() == 42 && answer(\"ok\") == \"ok\")
                precondition(twice == [2, 4, 6] && sorted == [3, 2, 1] && addOne(3) == 4)
                precondition(upper == [\"A\", \"B\"])
                precondition(lungs(at: -1) == 0 && lungs(at: 12) == 0)
                precondition(abs(lungs(at: 2) - 0.5) < 1e-12)
                precondition(lungs(at: 4) == 1 && lungs(at: 5) == 1 && lungs(at: 11) == 0)
                precondition(change() == 7 && greeting(\"pair\") == \"onetwo\")
                precondition(scaled(8, by: 3) == 12)
                var counter = Counter(value: 0)
                counter.value = 1
                precondition(counter.value == 1)"))
    (p/shell {:shutdown p/destroy} "swiftc" "-warnings-as-errors" "-module-cache-path"
             (str (fs/path dir "cache")) (str source) "-o" (str exe))
    (p/shell {:shutdown p/destroy} (str exe))))
