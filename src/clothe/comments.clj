(ns clothe.comments
  (:require [clojure.string :as str]))

;; Each emission owns its pending comments. Inner statements finish first,
;; leaving their enclosing declaration only the comments it still needs.
(def ^:dynamic *pending* nil)
(def ^:dynamic *prefix* nil)
(def ^:dynamic *marker* nil)
(def ^:dynamic *gaps* nil)

(defn start [{:keys [row col]}] [row col])
(defn end [{:keys [end-row end-col]}] [end-row end-col])

;; Anchor a trailing comment to the preceding token and a standalone
;; comment to the following one. Neither becomes a syntax item.
(defn collect [scan notes previous gaps]
  (fn [& [angle?]]
    (loop [leading [], trailing nil, row (:end-row @previous)]
      (let [[text loc :as token] (scan angle?)]
        (when (and loc row (> (:row loc) (inc row)))
          (vswap! gaps conj (start loc)))
        (if (and text (str/starts-with? text ";"))
          (let [note (assoc loc :text text)]
            (cond
              (= (:row loc) (:end-row @previous))
              (recur leading (assoc note :after (end @previous) :continuations []) (:row loc))

              (and trailing (empty? leading) (= (:col loc) (:col trailing))
                   (= (:row loc) (inc row)))
              (recur leading (update trailing :continuations conj text) (:row loc))

              :else (recur (conj leading note) trailing (:row loc))))
          (do
            (when trailing (vswap! notes assoc (:after trailing) [trailing]))
            (when (seq leading)
              (vswap! notes assoc (if loc (start loc) [Long/MAX_VALUE 0]) leading))
            (vreset! previous loc)
            token))))))

;; Include comments around #? and #?@ without changing diagnostic locations.
(defn selected [forms open close]
  (let [extend (fn [x k pos] (if (meta x) (vary-meta x assoc k pos) x))]
    (if (seq forms)
      (-> (vec forms)
          (update 0 extend ::from (start open))
          (update (dec (count forms)) extend ::to (end close)))
      forms)))

(defn line [text]
  (let [body (str/replace-first text #"^;+" "")]
    (str *prefix*
         (when (and (= "--" *prefix*) (str/starts-with? body "[")) " ")
         (str/replace body #"[\u2028\u2029\u0085]" " ")
         ;; A final backslash splices the next line in C.
         (when (and (= "//" *prefix*) (re-find #"\\\s*$" body)) " ."))))

(defn in-span [loc]
  (when (and *pending* (:row loc) (:end-row loc) (seq @*pending*))
    (seq (subseq @*pending* >= (::from loc (start loc)) <= (::to loc (end loc))))))

(defn take-span [loc]
  (when-let [entries (in-span loc)]
    (vswap! *pending* #(apply dissoc % (map key entries)))
    (mapcat val entries)))

(defn gap [loc]
  (when (contains? *gaps* (start loc)) (str *marker* "\n")))

(defn leading-lines [notes pad]
  (apply str (for [note notes]
               (str (gap note) pad (line (:text note)) "\n"
                    (apply str (for [s (:continuations note)] (str pad (line s) "\n")))))))

(defn decorate-loc [loc code pad]
  (if-not *pending*
    code
    (let [notes (take-span loc)
          tail (last notes)
          inline? (and (:after tail)
                       (some #{(:after tail)} [(end loc) (::to loc) (::key-end loc)]))
          [before inside] (split-with #(< (:row %) (:row loc)) (if inline? (butlast notes) notes))]
      (str (leading-lines before pad) (gap loc) (leading-lines inside pad)
           (if inline?
             (str (str/replace-first code #"\n\z" "") *marker* (:row tail) ":"
                  (when (str/ends-with? code "\n") "\n"))
             code)))))

(defn aligned-line [left {:keys [col text continuations]}]
  (let [width (max (inc (count left)) (dec col))
        spaces #(apply str (repeat % " "))]
    (str left (spaces (- width (count left))) (line text)
         (apply str (for [s continuations] (str "\n" (spaces width) (line s)))))))

;; Wait for enclosing blocks to finish indenting. A Python function and
;; its last statement can end on the same line, each with its own comment.
(defn align [code notes]
  (let [by-row (into {} (map (juxt :row identity)) (mapcat val notes))
        marker (re-pattern (str *marker* "(\\d+):"))
        marked-line (re-pattern (str "(?m)^[^\\n]*" *marker* "[^\\n]*$"))
        blank (re-pattern (str "(?m)^(?:[ \t]*\n)*[ \t]*" *marker* "\n"))]
    (-> code
        (str/replace blank "\n")
        (str/replace (str *marker* "\n") "")
        (str/replace marked-line
          (fn [s]
            (let [left (str/replace s marker "")
                  notes (map #(by-row (parse-long (second %))) (re-seq marker s))]
              (str/join "\n" (map aligned-line (cons left (repeat "")) notes))))))))

(defn decorate
  ([form code] (decorate form code ""))
  ([form code pad] (decorate-loc (meta form) code pad)))

(defn render [dialect forms emit]
  (if-let [notes (::notes (meta forms))]
    (binding [*prefix* (:comment dialect "//")
              *pending* (volatile! notes)
              *marker* (str (random-uuid))
              *gaps* (::gaps (meta forms))]
      (let [code (emit)
            ;; The namespace has no emitted form. Keep its comments up front.
            [before after] (split-with #(< (:row %) (or (:row (meta (first forms))) 1))
                                       (mapcat val @*pending*))]
        (align (str (leading-lines before "") code (leading-lines after "")) notes)))
    (emit)))
