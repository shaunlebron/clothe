(ns clothe.spec
  "Read tagged fences in trusted Clothe dialect files."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]))

(def root (-> *file* fs/canonicalize fs/parent fs/parent fs/parent))

(defn blocks [file]
  (loop [[line & more :as lines] (seq (str/split-lines (slurp file))), n 1, found []]
    (if-not lines
      found
      (if-let [[_ fence info] (re-matches #"(`{3,})([^`]*)" line)]
        (let [[body end] (split-with #(not= fence (str/trimr %)) more)
              [language role context & extra] (str/split (str/trim info) #"\s+")
              block {:line n :end (+ n 1 (count body))
                     :role role :context context :text (str/join "\n" body)}]
          (when-not (and (seq end) (empty? extra)
                         (case role
                           nil true
                           "implementation" (and (= language "clojure") (nil? context))
                           "input" (contains? #{nil "expression" "statement"} context)
                           "output" (nil? context)
                           false))
            (throw (ex-info (str file ":" n " Invalid fence " line) block)))
          (recur (next end) (inc (:end block)) (cond-> found role (conj block))))
        (recur (next lines) (inc n) found)))))

(defn load-spec [file]
  ;; Blank out prose and examples so Babashka reports the Markdown line numbers.
  (let [parts (filter #(= "implementation" (:role %)) (blocks file))
        code (for [[prev block] (partition 2 1 (cons {:end 0} parts))]
               (str (apply str (repeat (- (:line block) (:end prev)) "\n")) (:text block) "\n"))]
    (when (empty? parts)
      (throw (ex-info (str file " Missing implementation") {})))
    (try (load-string (apply str code))
         (catch Exception e
           (throw (ex-info (str file " " (ex-message e)) (ex-data e) e))))))
