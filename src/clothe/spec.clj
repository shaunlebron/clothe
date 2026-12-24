(ns clothe.spec
  "Read input and output examples from Markdown."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]))

(def root (-> *file* fs/canonicalize fs/parent fs/parent fs/parent))

(defn blocks [file]
  (loop [[line & more :as lines] (seq (str/split-lines (slurp file))), n 1, found []]
    (if-not lines
      found
      (if-let [[_ fence info] (re-matches #"(`{3,})([^`]*)" line)]
        (let [[body end] (split-with #(not= fence (str/trimr %)) more)
              [_ role context & extra] (str/split (str/trim info) #"\s+")
              block {:line n :end (+ n 1 (count body))
                     :role role :context context :text (str/join "\n" body)}]
          (when-not (and (seq end) (empty? extra)
                         (case role
                           nil true
                           "input" (contains? #{nil "expression" "statement"} context)
                           "output" (nil? context)
                           false))
            (throw (ex-info (str file ":" n " Invalid fence " line) block)))
          (recur (next end) (inc (:end block)) (cond-> found role (conj block))))
        (recur (next lines) (inc n) found)))))
