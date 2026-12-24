(ns clothe.glsl
  (:require [clothe.c :as c]
            [clothe.shader :as shader]
            [clothe.compile :refer [*form* expr]]
            [clothe.output :as output]
            [clothe.reader :as reader]
            [clothe.c-types :as types]
            [clothe.syntax :refer [check identifier]]))

;;——————————————————————————————————————————————————————————————————————————————
;; Shader preamble
;;——————————————————————————————————————————————————————————————————————————————

;; GLSL ES requires #version on the first line, ahead of the generated banner.
(defn version-line [code]
  (or (re-find #"^#version [^\n]*\n" code) ""))

(defn standalone [code _]
  (let [version (version-line code)]
    (str version output/banner (subs code (count version)))))

(defn previous-output? [code _]
  (output/generated? (subs code (count (version-line code)))))

(defn version [number & profile]
  (check (and (reader/positive-integer? number) (or (empty? profile) (= '[es] profile)))
         "Expected ##(version number [es])" *form*)
  (str "#version " (:text number) (when (seq profile) " es") "\n"))

(defn extension [id behavior]
  (check (and (simple-symbol? id) (#{:enable :require :warn :disable} behavior))
         "Expected ##(extension NAME :behavior)" *form*)
  (str "#extension " (identifier id) " : " (name behavior) "\n"))

(defn precision [level type]
  (check (and (#{'highp 'mediump 'lowp} level) (simple-symbol? type))
         "Invalid precision" *form*)
  (str "precision " level " " (identifier type) ";\n"))

;;——————————————————————————————————————————————————————————————————————————————
;; Interface variables and macros
;;——————————————————————————————————————————————————————————————————————————————

(defn type-spelling [t]
  (check (not (re-find #"[*&]" t)) "Expected a GLSL value type" *form*)
  (types/checked-spelling t))

(defn read-number [language text loc]
  (let [value (c/read-number language text loc)]
    (when (and value (not (contains? #{nil "" "u" "f"} (:suffix value))))
      (reader/fail loc (str "Unsupported GLSL numeric suffix in " text)))
    value))

(defn check-global [x]
  (let [t (types/tag x)]
    (check (or (types/spelled-type? t) (types/type-symbol t))
           "Expected a shader interface type" *form*)))

(defn flag-condition [test]
  (if (and (seq? test) (= '>= (first test))) (expr test) (c/flag-condition test)))

(defn preamble? [form]
  (not= 'defn (first form)))

;;——————————————————————————————————————————————————————————————————————————————
;; Discard
;;——————————————————————————————————————————————————————————————————————————————

(-> (shader/base :glsl identifier)
    (assoc-in [:readers :number] read-number)
    (assoc :valid-module? (fn [forms] (some #(and (seq? %) (#{'defn 'def} (first %))) forms))
           :compact? preamble?
           :standalone standalone :previous-output? previous-output?
           :unsigned-type 'uint
           :type-handlers (assoc types/value-types :spelling type-spelling)
           :check-global check-global
           :include-pattern #"(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-]+\.glsl"
           :macro-value expr
           :flag-condition flag-condition
           :conditional-directives '#{pp/include pp/_include pp/when pp/if pp/define glsl/precision})
    (update :module merge {'pp/version version 'pp/extension extension 'glsl/precision precision
                           'pp/if c/header-condition 'pp/when c/header-condition})
    (assoc-in [:statements 'discard] (fn [] "discard;")))
