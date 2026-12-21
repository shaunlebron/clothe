(ns clothe.comments
  (:require [clojure.string :as str]))

;; Each emission owns its pending comments. Inner statements finish first,
;; leaving their enclosing declaration only the comments it still needs.
(def ^:dynamic *pending* nil)
(def ^:dynamic *prefix* nil)

(defn start [{:keys [row col]}] [row col])
(defn end [{:keys [end-row end-col]}] [end-row end-col])

;; Anchor a trailing comment to the preceding token and a standalone
;; comment to the following one. Neither becomes a syntax item.
(defn collect [scan notes previous]
  (fn [& [angle?]]
    (loop [leading []]
      (let [[text loc :as token] (scan angle?)]
        (if (and text (str/starts-with? text ";"))
          (let [note (assoc loc :text text)]
            (if (= (:row loc) (:end-row @previous))
              (let [pos (end @previous)]
                (vswap! notes update pos (fnil conj []) (assoc note :after pos))
                (recur leading))
              (recur (conj leading note))))
          (do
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

(defn decorate-loc [loc code pad]
  (if-let [notes (take-span loc)]
    (let [tail (last notes)
          inline? (and (:after tail) (or (= (:after tail) (end loc))
                                          (= (:after tail) (::to loc))))
          before (if inline? (butlast notes) notes)]
      (str (apply str (for [note before] (str pad (line (:text note)) "\n")))
           (if inline?
             (str (str/replace-first code #"\n\z" "") " " (line (:text tail))
                  (when (str/ends-with? code "\n") "\n"))
             code)))
    code))

(defn decorate
  ([form code] (decorate form code ""))
  ([form code pad] (decorate-loc (meta form) code pad)))

(defn render [dialect forms emit]
  (if-let [notes (::notes (meta forms))]
    (binding [*prefix* (:comment dialect "//")
              *pending* (volatile! notes)]
      (let [code (emit)
            ;; The namespace has no emitted form. Keep its comments up front.
            [before after] (split-with #(< (:row %) (or (:row (meta (first forms))) 1))
                                       (mapcat val @*pending*))
            lines #(apply str (for [note %] (str (line (:text note)) "\n")))]
        (str (lines before) code (lines after))))
    (emit)))
