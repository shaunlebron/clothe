(ns clothe.c
  (:require [clothe.common :as common :refer [block]]
            [clothe.compile :refer [expr]]))

{:id :c
 :identifier common/variable
 :call common/call
 :end ";"
 :module {'defn common/function}
 :signature (fn [f result args] (str result " " f "(" (if (empty? args) "void" args) ")"))
 :parameter (fn [x t] (str t " " x))
 :local (fn [_ x t value] (str t " " x (when value (str " = " value)) ";"))

 :expressions
 (assoc common/expressions
        'addr (fn [x] (str "(&" (expr x) ")"))
        'deref (fn [x] (str "(*" (expr x) ")")))

 :statements
 (merge common/statements
        {'if (fn [test yes no]
               (str "if (" (expr test) ") " (block [yes]) " else " (block [no])))
         'when (fn [test & forms] (str "if (" (expr test) ") " (block forms)))
         'while (fn [test & forms] (str "while (" (expr test) ") " (block forms)))
         'dotimes (common/counted-loop
                    (fn [i t n] (str "for (" t " " i " = 0; " i " < " n "; ++" i ")")))})}
