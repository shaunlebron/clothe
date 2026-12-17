(ns clothe.compile
  "Each parent chooses how to print its children."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]))

(def here (fs/parent (fs/canonicalize *file*)))
(load-file (str (fs/path here "../cjc/reader.clj")))
(require '[cjc.reader :as reader])

(def ^:dynamic *dialect* nil)

(defn require-form [ok message form]
  (when-not ok (throw (ex-info message {:form form}))))

(defn emit [handler [head & args :as form]]
  (try (apply handler args)
       (catch clojure.lang.ArityException _
         (throw (ex-info (str "Invalid arguments to " head) {:form form})))))

(defn expr [x]
  (cond
    (reader/numeric-literal? x) (:text x)
    (boolean? x) (str x)
    (symbol? x) ((:identifier *dialect*) x)
    (seq? x)
    (let [head (first x)
          handler (get-in *dialect* [:expressions head])]
      (cond
        handler (emit handler x)
        (or (get-in *dialect* [:statements head]) (get-in *dialect* [:module head]))
        (throw (ex-info (str head " cannot produce a value") {:form x}))
        :else ((:call *dialect*) head (rest x))))
    :else (throw (ex-info "Expected an expression" {:form x}))))

(defn statement [form]
  (require-form (seq? form) "Expected a statement" form)
  (if-let [handler (get-in *dialect* [:statements (first form)])]
    (emit handler form)
    (str (expr form) (:end *dialect*))))

(defn definition [form]
  (let [handler (when (seq? form) (get-in *dialect* [:module (first form)]))]
    (require-form handler "Expected a definition" form)
    (emit handler form)))

(defn compile-forms [dialect forms]
  (require-form (seq forms) "Expected a definition" forms)
  (binding [*dialect* dialect]
    (str (str/join "\n\n" (map definition forms)) "\n")))

(defn compile-source [dialect text]
  (compile-forms dialect (reader/read-forms text (:id dialect))))

;; Dialects are trusted compiler code. Only the source goes through the data reader.
(load-file (str (fs/path here "common.clj")))

(when (= *file* (System/getProperty "babashka.file"))
  (let [[config source & more] *command-line-args*]
    (try
      (require-form (and source (not more) (= "clj" (fs/extension config)))
                    "Usage: bb tools/clothe/compile.clj DIALECT.clj SOURCE.clothe" nil)
      (print (compile-source (load-file config) (slurp source)))
      (catch Exception e
        (let [data (ex-data e)
              {:keys [row col]} (merge (meta (:form data)) data)]
          (binding [*out* *err*]
            (println (str source (when row (str ":" row ":" col)) ": " (ex-message e))))
          (System/exit 1))))))
