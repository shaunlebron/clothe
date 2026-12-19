(ns clothe.toc
  "Generate links for language headings outside code fences."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clothe.spec :as spec]))

(defn headings [lines]
  (loop [[line & more] lines, i 0, fence nil, result []]
    (if-not line
      result
      (let [[_ marker info] (re-matches #" {0,3}(`{3,}|~{3,})(.*)" line)
            [_ hashes title] (when-not fence (re-matches #"(#{1,6})[ \t]+(.+)" (str/trimr line)))]
        (cond
          (and marker (nil? fence)) (recur more (inc i) marker result)
          (and marker (str/starts-with? marker fence) (str/blank? info)) (recur more (inc i) nil result)
          title (recur more (inc i) nil (conj result {:index i :level (count hashes) :title title}))
          :else (recur more (inc i) fence result))))))

(defn anchors [headings]
  (loop [[{:keys [level title] :as heading} & more] headings
         used #{"table-of-contents"} entries []]
    (if-not heading
      entries
      (let [base (-> title str/lower-case (str/replace #"(?U)[^\w -]" "") (str/replace " " "-"))
            anchor (first (remove used (cons base (map #(str base "-" %) (iterate inc 1)))))
            link (str (when (= level 3) "  ") "- [" title "](#" anchor ")")]
        (recur more (conj used anchor) (cond-> entries (#{2 3} level) (conj link)))))))

(defn refresh [text]
  (let [lines (str/split text #"\n" -1)
        sections (headings lines)
        first-section (first (filter #(#{2 3} (:level %)) sections))
        start (:index first-section (count lines))
        existing? (= "Table of Contents" (:title first-section))
        entries (anchors (if existing? (remove #{first-section} sections) sections))
        end (if existing?
              (+ start 1 (count (take-while #(or (str/blank? %) (re-matches #" *- \[.+\]\(#[^)]+\)\s*" %))
                                            (drop (inc start) lines))))
              start)]
    (if-not first-section
      text
      (str (str/join "\n" (take start lines)) (when (pos? start) "\n")
           (when (seq entries) (str "## Table of Contents\n\n" (str/join "\n" entries) "\n\n"))
           (str/join "\n" (drop end lines))))))

(defn main []
  (doseq [path (sort (fs/glob spec/root "languages/*.md"))
          :let [file (fs/file path) text (slurp file) updated (refresh text)]
          :when (not= text updated)]
    (spit file updated)
    (println "Updated" (fs/file-name path))))
