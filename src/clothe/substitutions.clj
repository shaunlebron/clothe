(ns clothe.substitutions
  "Inline substitution tables for #clothe modules."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.walk :as walk]))

(defn check [ok message form]
  (when-not ok (throw (ex-info message {:form form}))))

(defn header [source]
  (when-let [prefix (re-find #"\A(?:[\s,]++|;[^\r\n]*+)*+#clothe(?=[\s{]|$)" source)]
    (let [input (java.io.PushbackReader. (java.io.StringReader. (subs source (count prefix))))
          config (try (edn/read input)
                      (catch Exception e
                        (throw (ex-info (str "Invalid #clothe header: " (ex-message e)) {} e))))
          body (slurp input)]
      (check (and (map? config) (every? #{:langs :subs :globals :opts} (keys config)))
             "Expected #clothe with :langs and optional :subs, :globals and :opts" config)
      ;; Keep source locations in the body relative to the original file.
      [config (str (str/replace (subs source 0 (- (count source) (count body))) #"[^\r\n]" " ") body)])))

(defn rule-name [pattern]
  (if (list? pattern) (first pattern) pattern))

(defn check-rule [pattern replacements langs]
  (check (and (vector? replacements) (= (count langs) (count replacements)))
         (str "Expected one substitution per language for " pattern) replacements)
  (cond
    (qualified-keyword? pattern)
    (check (every? #(or (nil? %) (simple-keyword? %)) replacements)
           "Expected a keyword or nil" pattern)

    (symbol? pattern)
    (check (every? symbol? replacements) "Expected a symbol replacement" pattern)

    (and (list? pattern) (qualified-symbol? (first pattern)))
    (let [args (rest pattern)]
      (check (and (every? simple-symbol? args) (= (count args) (count (set args))))
             "Expected distinct parameter names" pattern)
      (doseq [template replacements]
        (check (and (list? template) (symbol? (first template))
                    (= args (filter (set args) (tree-seq coll? seq template))))
               "Expected a call using each parameter once in order" template)))

    :else (check false "Expected a symbol, a qualified keyword or a call with a qualified head" pattern)))

(defn tables [langs rules]
  (check (map? rules) "Expected :subs to map names or calls to vectors" rules)
  (doseq [[pattern values] rules] (check-rule pattern values langs))
  (check (= (count rules) (count (set (map rule-name (keys rules)))))
         "Duplicate substitution name" rules)
  (into {} (for [[i lang] (map-indexed vector langs)]
             [lang (into {} (for [[pattern values] rules]
                              [(rule-name pattern) [pattern (nth values i)]]))])))

(defn aliases [rules]
  (into {} (for [[id [pattern value]] rules]
             [(str id) (if (keyword? pattern) value id)])))

(defn expand [rules forms]
  (letfn [(rewrite [x]
            (cond
              (seq? x)
              (let [[pattern template] (rules (first x))]
                (if (list? pattern)
                  (do (check (= (count x) (count pattern))
                             (str "Expected arguments for " pattern) x)
                      (with-meta (walk/postwalk-replace (zipmap (rest pattern) (rest x)) template)
                        (meta x)))
                  x))

              (symbol? x)
              (let [[pattern value] (rules x)]
                (if (symbol? pattern) (with-meta value (meta x)) x))

              :else x))]
    (walk/postwalk rewrite forms)))
