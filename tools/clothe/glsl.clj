(ns clothe.glsl
  (:require [clothe.c :as c]
            [clothe.reader :as reader]
            [clothe.syntax :refer [check identifier]]))

(defn version [[_ number & profile :as form]]
  (check (and (reader/positive-integer? number) (or (empty? profile) (= '[es] profile)))
         "Expected #(version number [es])" form)
  (str "#version " (:text number) (when (seq profile) " es") "\n"))

(defn extension [[_ id behavior :as form]]
  (check (and (= 3 (count form)) (simple-symbol? id) (#{:enable :require :warn :disable} behavior))
         "Expected #(extension NAME :behavior)" form)
  (str "#extension " (identifier id) " : " (name behavior) "\n"))

(defn precision [[_ level type :as form]]
  (check (and (= 3 (count form)) (#{'highp 'mediump 'lowp} level) (simple-symbol? type))
         "Invalid precision" form)
  (str "precision " level " " (identifier type) ";\n"))

(-> (c/shader :glsl identifier '#{pp/include pp/_include pp/when pp/if pp/define pp/undef})
    (assoc :directives {'pp/version version 'pp/extension extension 'precision precision})
    (assoc-in [:statements 'discard] (fn [] "discard;")))
