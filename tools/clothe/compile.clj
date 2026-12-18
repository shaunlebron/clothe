(ns clothe.compile
  "Each parent chooses how to print its children."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]))

(def here (fs/parent (fs/canonicalize *file*)))
(load-file (str (fs/path here "output.clj")))
(require '[clothe.reader :as reader]
         '[clothe.output :as output]
         '[clothe.syntax :as syntax])

(def ^:dynamic *dialect* nil)
(def ^:dynamic *form* nil)

(defn require-form [ok message form]
  (when-not ok (throw (ex-info message {:form form}))))

(defn emit-handler [handler [head & args :as form]]
  (try (binding [*form* form] (apply handler args))
       (catch Exception e
         ;; Babashka can report a plain Exception for a multi-arity handler.
         (if (or (instance? clojure.lang.ArityException e)
                 (re-matches #"Cannot call .* with \d+ arguments" (or (ex-message e) "")))
           (throw (ex-info (str "Invalid call " head " with " (count args) " arguments") {:form form} e))
           (throw e)))))

(declare reserved)

(defn expr [x]
  (cond
    (reader/numeric-literal? x) (:text x)
    (boolean? x) (str x)
    (symbol? x) ((:identifier *dialect*) x)
    (seq? x)
    (let [head (first x)
          handler (get-in *dialect* [:expressions head])]
      (cond
        handler (emit-handler handler x)
        (or (get-in *dialect* [:statements head]) (get-in *dialect* [:module head]))
        (throw (ex-info (str head " cannot produce a value") {:form x}))
        (and (:target *dialect*) (reserved head))
        (throw (ex-info (str head " is unavailable in " (name (:id *dialect*)))
                        {:form x :dialect (:id *dialect*)}))
        :else (binding [*form* x] ((:call *dialect*) head (rest x)))))
    (:literal *dialect*) ((:literal *dialect*) x)
    :else (throw (ex-info "Expected an expression" {:form x}))))

(defn statement [form]
  (require-form (seq? form) "Expected a statement" form)
  (if-let [handler (get-in *dialect* [:statements (first form)])]
    (emit-handler handler form)
    (let [value (expr form)]
      (when-let [validate (:check-call *dialect*)] (validate form))
      (str value (:end *dialect*)))))

(defn definition [form]
  (let [handler (when (seq? form) (get-in *dialect* [:module (first form)]))]
    (require-form handler "Expected a definition" form)
    (emit-handler handler form)))

(defn compile-forms [dialect forms]
  (require-form (seq forms) "Expected a definition" forms)
  (binding [*dialect* dialect]
    (if-let [fragment (:fragment dialect)]
      (fragment forms)
      (str (str/join "\n\n" (map definition forms)) "\n"))))

(defn compile-source [dialect text]
  (compile-forms dialect (reader/read-forms text (:id dialect))))

;; Dialects are trusted compiler code. Only the source goes through the data reader.
(load-file (str (fs/path here "common.clj")))

(def dialects
  (let [load-dialect (fn [file] (load-file (str (fs/path here file))))
        native (mapv load-dialect ["c.clj" "cpp.clj" "objc.clj" "objcpp.clj" "glsl.clj" "metal.clj"])
        by-id (into {} (map (juxt :id identity) native))]
    ;; Headers can be included from any native language.
    (assoc by-id :h (assoc (:mm by-id) :id :h))))

;; A form missing from this dialect must not silently turn into a native call.
(def reserved
  (into '#{var addr deref init call-in}
        (for [d (vals dialects), context [:statements :module :expressions]
              op (keys (context d))
              :when (or (not= context :expressions) (namespace op))]
          op)))

(defn dialect [kind]
  (or (dialects kind) (throw (ex-info (str "Unknown output " kind) {}))))

(defn emit [kind forms options]
  (binding [*dialect* (dialect kind)]
    (syntax/emit *dialect* forms options)))

(def compile-module (partial syntax/compile-module emit))
(def compile! (partial output/compile! compile-module))

(defn fragment! [config source]
  (let [dialect (if (= "clj" (fs/extension config))
                  (load-file config)
                  (dialect (keyword config)))
        text (slurp source)]
    (try (print (compile-source dialect text))
         (catch clojure.lang.ExceptionInfo e
           (throw (ex-info (output/diagnostic source text e) (ex-data e) e))))))

(when (= *file* (System/getProperty "babashka.file"))
  (output/run-cli
    (fn []
      (let [[flags [input dest & extra]] (split-with #{"--debug" "--check"} *command-line-args*)]
        (require-form (and dest (not extra))
                      "Usage: bb tools/clothe/compile.clj DIALECT SOURCE | [--debug] [--check] MODULE DIR" nil)
        (if (= "clo" (fs/extension input))
          (compile! input dest (set flags))
          (do (require-form (empty? flags) "Flags require a module and output directory" input)
              (fragment! input dest)))))))
