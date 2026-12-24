(ns clothe.shader
  (:require [babashka.fs :as fs]
            [clothe.c :as c]
            [clothe.common :as common]
            [clothe.compile :refer [*form*]]
            [clothe.syntax :refer [check]]))

;;——————————————————————————————————————————————————————————————————————————————
;; Shader declarations
;;——————————————————————————————————————————————————————————————————————————————

(defn shader-include [path]
  (check (and (string? path) (re-matches #"[a-zA-Z0-9_-]+\.[a-z]+" path)
              (= (fs/extension path) (name (c/target))))
         "Expected a shader include for the current output" *form*)
  (str "#_include \"" path "\"\n"))

(defn shader-variable [arg & more]
  (check (and (#{2 3} (count more)) (= :clothe/type (first more))) "Expected a shader variable" *form*)
  (apply c/global-variable arg more))

;;——————————————————————————————————————————————————————————————————————————————
;; Shared handlers
;;——————————————————————————————————————————————————————————————————————————————

(defn base [id callee]
  (merge c/module-base
         {:id id :target id
          :float-type 'float
          :identifier c/variable
          :expressions c/expressions
          :statements (select-keys c/statements
                        '[set! set-in! if cond when while clothe/do-while dotimes break continue return])
          :module {'defn c/function 'def shader-variable 'pp/include c/include-file
                   'pp/_include shader-include 'pp/define c/define 'pp/undef c/undefine}
          :readers {"(" common/read-do "##(" common/read-directive}
          :call (fn [op args]
                  (check (simple-symbol? op) "Expected a shader operation" *form*)
                  (c/invoke (callee op) args))}))
