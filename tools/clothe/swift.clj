(ns clothe.swift
  (:require [clothe.common :as common :refer [block]]
            [clothe.compile :refer [expr]]))

{:id :swift
 :identifier common/variable
 :call common/call
 :end ""
 :scope "do "
 :types '{void "Void" int "Int" double "Double" float "Float" bool "Bool"}
 :module {'defn common/function}
 :signature (fn [f result args] (str "func " f "(" args ") -> " result))
 :parameter (fn [x t] (str "_ " x ": " t))
 :local (fn [kind x t value] (str (name kind) " " x ": " t (when value (str " = " value))))

 :expressions common/expressions
 :statements
 (merge common/statements
        {'if (fn [test yes no]
               (str "if " (expr test) " " (block [yes]) " else " (block [no])))
         'when (fn [test & forms] (str "if " (expr test) " " (block forms)))
         'while (fn [test & forms] (str "while " (expr test) " " (block forms)))
         'dotimes (common/counted-loop
                    (fn [i _ n] (str "for " i " in Swift.stride(from: 0, to: " n ", by: 1)")))})}
