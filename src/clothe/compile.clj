(ns clothe.compile
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clothe.comments :as comments]
            [clothe.output :as output]
            [clothe.reader :as reader]
            [clothe.spec :as spec]
            [clothe.syntax :as syntax]))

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
    (boolean? x) ((:boolean *dialect* str) x)
    (symbol? x) ((:identifier *dialect*) x)
    (seq? x)
    (let [head (first x)
          handler (get-in *dialect* [:expressions head])]
      (cond
        handler (emit-handler handler x)
        (or (get-in *dialect* [:statements head]) (get-in *dialect* [:module head]))
        (throw (ex-info (str head " cannot produce a value") {:form x}))
        (reserved head)
        (throw (ex-info (str head " is unavailable in " (name (:id *dialect*)))
                        {:form x :dialect (:id *dialect*)}))
        :else (binding [*form* x] ((:call *dialect*) head (rest x)))))
    (:literal *dialect*) ((:literal *dialect*) x)
    :else (throw (ex-info "Expected an expression" {:form x}))))

(defn statement-code [form]
  (require-form (seq? form) "Expected a statement" form)
  (if-let [handler (get-in *dialect* [:statements (first form)])]
    (emit-handler handler form)
    (let [value (expr form)]
      (when-let [validate (:check-call *dialect*)] (validate form))
      (str value (:end *dialect*)))))

(defn statement [form]
  (comments/decorate form (statement-code form)))

(defn definition [form]
  (let [handler (when (seq? form) (get-in *dialect* [:module (first form)]))]
    (require-form handler "Expected a definition" form)
    (let [result (emit-handler handler form)]
      (if (map? result)
        (update result :code #(comments/decorate form %))
        (comments/decorate form result)))))

(defn compile-forms [dialect forms]
  (require-form (seq forms) "Expected a definition" forms)
  (binding [*dialect* dialect]
    (comments/render dialect forms
      #(if-let [fragment (:fragment dialect)]
         (fragment forms)
         (str (str/join "\n\n" (map definition forms)) "\n")))))

;; Dialects are trusted compiler code. Only the source goes through the data reader.
(defn language-file [name] (fs/file spec/root "languages" name))
;; Load helpers before the language specs that require them.
(def spec-files ["_common.md" "_c_types.md" "c.md" "cpp.md" "objc.md"
                 "objcpp.md" "header.md" "_shader.md" "glsl.md" "metal.md" "csharp.md"
                 "java.md" "_scripts.md" "lua.md" "python.md" "javascript.md"])

(def dialects
  (into {} (for [file spec-files
                 :let [language (spec/load-spec (language-file file))]
                 :when (not (str/starts-with? file "_"))]
             [(:id language) language])))

(defn read-forms [source kind]
  (reader/read-forms dialects source kind))

(defn read-module [source]
  (syntax/read-module dialects read-forms source))

(defn compile-source [dialect text]
  (let [id (:id dialect)]
    (compile-forms dialect (reader/read-forms (assoc dialects id dialect) text id))))

;; Only qualified extensions reserve a name outside their own language.
(def reserved
  (into clothe.common/core-forms
        (for [d (vals dialects), context [:statements :module :expressions]
              op (keys (context d))
              :when (qualified-symbol? op)]
          op)))

(defn dialect [kind]
  (or (dialects kind) (throw (ex-info (str "Unknown output " kind) {}))))

(defn emit [kind forms options]
  (binding [*dialect* (dialect kind)]
    (comments/render *dialect* forms #(syntax/emit-forms *dialect* forms options))))

(defn compile-module [module filename options]
  (syntax/compile-module (keys dialects) emit module filename options))
(def standalone (partial output/standalone dialect read-module compile-module))
(def compile! (partial output/compile! standalone))

(defn fragment! [config source]
  (let [dialect (case (fs/extension config)
                  "md" (spec/load-spec config)
                  (dialect (keyword config)))
        text (slurp source)]
    (try (print (compile-source dialect text))
         (catch clojure.lang.ExceptionInfo e
           (throw (ex-info (output/diagnostic source text e) (ex-data e) e))))))

(defn main []
  (output/run-cli
    (fn []
      (let [[flags [input dest & extra]] (split-with #{"--debug" "--check"} *command-line-args*)]
        (require-form (and dest (not extra))
                      "Usage: bb compile DIALECT SOURCE | [--debug] [--check] MODULE DIR" nil)
        (if (= "clo" (fs/extension input))
          (compile! input dest (set flags))
          (do (require-form (empty? flags) "Flags require a module and output directory" input)
              (fragment! input dest)))))))
