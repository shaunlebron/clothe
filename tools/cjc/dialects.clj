(ns cjc.dialects
  "Resolve the subset of CJC forms described in dialects.edn."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]))

(def spec (edn/read-string (slurp (fs/file (fs/parent (fs/canonicalize *file*)) "dialects.edn"))))

(defn compose [groups includes]
  (reduce (fn [forms group]
            (let [entries (groups group)]
              (when-not entries
                (throw (ex-info "Unknown form group" {:group group})))
              (when-let [head (some (set (keys forms)) (keys entries))]
                (throw (ex-info "Duplicate form" {:group group :head head})))
              (merge forms entries)))
          {} includes))

(def dialects
  (update-vals (:dialects spec) #(compose (:groups spec) %)))

(def heads (into #{} (mapcat keys) (vals (:groups spec))))

(defn lookup [dialect context form]
  (let [head (when (seq? form) (first form))]
    (when (heads head)
      (let [rule (get-in dialects [dialect head])]
        (when-not rule
          (throw (ex-info (str head " is unavailable in " (name dialect))
                          {:form form :dialect dialect})))
        (when (= context (:context rule)) rule)))))

;; Capture positional arguments by role. Leave types and expressions intact
;; until the analyzer has the right lexical environment.
(defn parse [{:keys [grammar options-before]} form]
  (let [fail #(throw (ex-info (str "Expected " (first form) " " grammar " in " (pr-str form))
                              {:form form}))]
    (loop [[slot & slots] grammar, args (next form), result {}]
      (let [arg (first args)]
        (cond
          (nil? slot) (if args (fail) result)
          (nil? args) (fail)
          (= slot :body+) (assoc result :body args)
          (and (= slot options-before) (map? arg) (not (:options result)))
          (recur (cons slot slots) (next args) (assoc result :options arg))
          :else
          (do (when-not (case slot
                          :name (simple-symbol? arg)
                          :- (= :- arg)
                          (:params :bindings) (vector? arg)
                          (:type :expr) true)
                (fail))
              (recur slots (next args) (assoc result slot arg))))))))

;; Show only migrated forms. The compiler still handles other forms directly.
(when (= *file* (System/getProperty "babashka.file"))
  (let [names (sort (keys dialects))
        row (fn [label cell]
              (println (str/trimr (apply str (format "%-12s" label)
                                         (map #(format "%-10s" (cell %)) names)))))]
    (println "Form support in dialects.edn")
    (row "Form" name)
    (doseq [head (sort heads)]
      (row head #(if (get-in dialects [% head]) "yes" "-")))))
