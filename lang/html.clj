(ns clothe.html
  (:require [clothe.compile :as compiler]
            [clothe.css :as css]
            [clothe.markup :as markup]
            [clothe.reader :as reader]
            [clothe.syntax :refer [check]]
            [clojure.string :as str]))

;;——————————————————————————————————————————————————————————————————————————————
;; Elements and attributes
;;——————————————————————————————————————————————————————————————————————————————

(def void-tags
  #{:area :base :br :col :embed :hr :img :input :link :meta :source :track :wbr})

(defn attributes? [x]
  (and (map? x) (not (record? x))))

(defn scalar [x]
  (cond
    (string? x) x
    (reader/numeric-literal? x) (:text x)
    (boolean? x) (str x)
    :else (check false "Expected an HTML scalar" x)))

(defn attr-name [k]
  (check (and (or (simple-keyword? k) (string? k))
              (re-matches #"[a-zA-Z_:][\w.:-]*" (name k)))
         "Invalid HTML attribute name" k)
  (str/lower-case (name k)))

(defn omitted? [v]
  (or (nil? v) (false? v) (and (coll? v) (empty? v))))

(defn attribute [[k v]]
  (when-not (omitted? v)
    (cond
      (= "style" (attr-name k))
      (do
        (check (or (string? v) (attributes? v)) "Expected a CSS map or string" v)
        (markup/attribute [k (if (string? v) v (str/join " " (css/declarations v)))]))

      (true? v) (str " " (name k))
      (vector? v) (markup/attribute [k (str/join " " (map scalar v))])
      :else (markup/attribute [k (scalar v)]))))

;;——————————————————————————————————————————————————————————————————————————————
;; Tag shorthand
;;——————————————————————————————————————————————————————————————————————————————

;; Keep an attached ID in the tag token. Leave #? and #?@ for the reader.
(def tokens (reader/token-pattern (str #"[\w.>\-]*(?:#[\w.>\-]+)+|" reader/normal-atom)))

(defn tag-info [part form]
  (let [[_ tag suffix] (re-matches #"([a-z][a-z0-9-]*)?((?:[.#][\w-]+)*)" part)
        names (re-seq #"([.#])([\w-]+)" (or suffix ""))
        ids (for [[_ prefix value] names :when (= prefix "#")] value)
        classes (for [[_ prefix value] names :when (= prefix ".")] value)]
    (check (and (seq part) suffix) "Expected an HTML tag" form)
    (check (not (next ids)) "Multiple IDs on one tag" form)
    [(keyword (or tag "div")) (first ids) classes]))

(defn tag-attrs [attrs id classes form]
  (let [keys' (map attr-name (keys attrs))
        values (zipmap keys' (vals attrs))
        explicit (values "class")
        merged (when (seq classes)
                 (into (cond
                         (omitted? explicit) []
                         (vector? explicit) explicit
                         :else [explicit])
                       classes))]
    (check (= (count attrs) (count values)) "Duplicate HTML attribute" form)
    (cond-> (mapv (fn [[k v]]
                    [k (case (attr-name k)
                         "class" (or merged v)
                         "id" (if (omitted? v) id v)
                         v)]) attrs)
      (and id (not (contains? values "id"))) (conj [:id id])
      (and merged (not (contains? values "class"))) (conj [:class merged]))))

;;——————————————————————————————————————————————————————————————————————————————
;; Embedded styles and scripts
;;——————————————————————————————————————————————————————————————————————————————

(defn body-language [tag attrs]
  (when (#{:style :script} tag)
    (let [type (some (fn [[k v]]
                       (when (and (or (keyword? k) (string? k))
                                  (= "type" (str/lower-case (name k))))
                         (str/lower-case (str/trim (str v)))))
                     (when (attributes? attrs) attrs))]
      (case tag
        :style (when (#{"" "text/css"} (or type "")) :css)
        :script (when (#{"" "module" "text/javascript" "application/javascript"} (or type "")) :js)))))

(defn child-language [open items token]
  (when (and (= open "[") (seq items)
             (not (and (= 1 (count items)) (= token "{"))))
    (when (simple-symbol? (first items))
      (when-let [[_ tag] (re-find #"(?:^|>)(script|style)(?:[.#][\w-]+)*$" (name (first items)))]
        (body-language (keyword tag) (second items))))))

(defn raw-body [tag attrs children form]
  (let [kind (body-language tag attrs)
        text (if (every? string? children)
               (apply str children)
               (do
                 (check kind "Expected literal text for this content type" form)
                 (check (or (= kind :css) (not-any? string? children))
                        "Use either JavaScript forms or literal script text" form)
                 (str "\n" (compiler/compile-forms (compiler/dialect kind) children))))
        unsafe (case tag
                 :script #"(?i)</script(?=[\s/>])|<!--"
                 :style #"(?i)</style(?=[\s/>])")]
    (check (not (re-find unsafe text)) "Unsafe HTML delimiter in raw text" form)
    text))

;;——————————————————————————————————————————————————————————————————————————————
;; Rendering
;;——————————————————————————————————————————————————————————————————————————————

(declare child)

(defn tags [[[tag id classes] & more] attrs children form]
  (let [pairs (tag-attrs (when-not more attrs) id classes form)
        start (markup/opening [tag pairs] attribute)]
    (cond
      (void-tags tag)
      (do (check (and (not more) (empty? children)) "Void element cannot have children" form)
          start)

      (#{:style :script} tag)
      (do (check (not more) "Expected a raw text body" form)
          (str start (raw-body tag attrs children form) "</" (name tag) ">"))

      :else
      (do
        (when (#{:title :textarea} tag)
          (check (and (not more) (not-any? vector? children)) "Expected text content" form))
        (str start (if more (tags more attrs children form) (apply str (map child children)))
             "</" (name tag) ">")))))

(defn element [[tag & body :as form]]
  (case tag
    :fragment (apply str (map child body))
    :raw-html
    (do (check (and (= 1 (count body)) (string? (first body))) "Expected one raw HTML string" form)
        (first body))

    (do
      (check (simple-symbol? tag) "Expected an HTML tag" form)
      (let [parts (mapv #(tag-info % form) (str/split (name tag) #">" -1))
            attrs (when (attributes? (first body)) (first body))]
        (tags parts attrs (if attrs (rest body) body) form)))))

(defn child [x]
  (cond
    (nil? x) ""
    (vector? x) (element x)
    :else (markup/escape-text (scalar x))))

(defn render [forms]
  (let [doctype? (and (vector? (first forms)) (= '!DOCTYPE (ffirst forms)))]
    (when doctype?
      (check (= '[!DOCTYPE html] (first forms)) "Expected <!DOCTYPE html>" (first forms)))
    (str (when doctype? (str (markup/doctype (first forms)) "\n"))
         (str/join "\n" (map child (if doctype? (rest forms) forms))) "\n")))

{:id :html
 :comment "<!--" :comment-end "-->"
 :readers {:tokens tokens :symbol-pattern #"[\w.#>\-]+"
           :child-language child-language}
 :fragment render
 :prepare (fn [forms _] [forms])
 :valid-module? seq
 :definition (fn [_ forms] (render forms))}
