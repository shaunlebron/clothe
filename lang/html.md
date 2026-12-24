# HTML

Use `:html` for HTML documents and fragments. To generate `index.html`,
start `index.html.clo` with `(ns index.html {:outputs [:html]})`. Write
`[:!DOCTYPE html]` first for a document. Fragments can omit it.

## Table of Contents

- [Elements and attributes](#elements-and-attributes)
- [Embedded styles and scripts](#embedded-styles-and-scripts)
- [Rendering](#rendering)

## Elements and attributes

Start each element with a lowercase tag keyword. Follow it with an optional
attribute map and children. Use true and false for the presence and absence
of boolean attributes. Use strings for literal values such as `aria-pressed="false"`.
Text and attributes are escaped. Adjacent children get no extra whitespace.

```clojure input
;; input
[:!DOCTYPE html]
[:html {:lang "en"}
 [:head [:title "Salt & pepper"]]
 [:body [:p "Add " [:em "both"] "."]
        [:input {:type "checkbox" :checked true :disabled false}]]]
```

```html output
<!-- output -->
<!DOCTYPE html>
<html lang="en"><head><title>Salt &amp; pepper</title></head><body><p>Add <em>both</em>.</p><input type="checkbox" checked></body></html>
```

```clojure implementation
;; implementation
(ns clothe.html
  (:require [clothe.compile :as compiler]
            [clothe.markup :as markup]
            [clothe.reader :as reader]
            [clothe.syntax :refer [check]]
            [clojure.string :as str]))

(def void-tags
  #{:area :base :br :col :embed :hr :img :input :link :meta :source :track :wbr})

(defn attributes? [x]
  (and (map? x) (not (record? x))))

(defn attribute [[k v]]
  (check (and (or (simple-keyword? k) (string? k))
              (re-matches #"[a-zA-Z_:][\w.:-]*" (name k)))
         "Invalid HTML attribute name" k)
  (cond
    (boolean? v) (when v (str " " (name k)))
    (reader/numeric-literal? v) (markup/attribute [k (:text v)])
    (simple-keyword? v) (markup/attribute [k (name v)])
    (string? v) (markup/attribute [k v])
    :else (check false "Expected an HTML attribute value" v)))
```

## Embedded styles and scripts

The body of a `style` element uses [CSS](css.md). A classic or module
`script` uses [JavaScript](javascript.md). The reader switches languages
after the attributes, so CSS class selectors and JavaScript array holes
work just as they do in separate files.

```clojure input
;; input
[:style
 [:.count {:color :navy}
  ["&:hover" {:color :blue}]]]
[:script {:type "module"}
 (def button (document.getElementById "counter"))
 (button.addEventListener "click" (fn [] (console.log "clicked")))]
```

```html output
<!-- output -->
<style>
.count {
  color: navy;
  &:hover {
    color: blue;
  }
}
</style>
<script type="module">
let button = document.getElementById("counter");
button.addEventListener("click", () => {
  return console.log("clicked");
});
</script>
```

Strings alone supply the literal body, including for data scripts such as
`application/json`. Supply trusted source here. HTML character references
do not escape these bodies. Avoid literal closing tags even inside strings.

```clojure input
;; input
[:style "p > a { color: teal; }"]
[:script "if (a < b) run();"]
[:script {:type "application/json"} "{\"count\":0}"]
```

```html output
<!-- output -->
<style>p > a { color: teal; }</style>
<script>if (a < b) run();</script>
<script type="application/json">{"count":0}</script>
```

```clojure implementation
;; implementation
(defn body-language [tag attrs]
  (when (#{:style :script} tag)
    (let [type (some (fn [[k v]]
                       (when (and (or (keyword? k) (string? k))
                                  (= "type" (str/lower-case (name k))))
                         (str/lower-case (str/trim (if (keyword? v) (name v) (str v))))))
                     (when (attributes? attrs) attrs))]
      (case tag
        :style (when (#{"" "text/css"} (or type "")) :css)
        :script (when (#{"" "module" "text/javascript" "application/javascript"} (or type "")) :js)))))

(defn child-language [open items token]
  (when (and (= open "[") (seq items)
             (not (and (= 1 (count items)) (= token "{"))))
    (body-language (first items) (second items))))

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
```

## Rendering

Void elements have no children or end tag. A title or textarea holds
text. Other elements can mix text and child elements.

```clojure implementation
;; implementation
(declare element)

(defn child [x]
  (cond
    (string? x) (markup/escape-text x)
    (reader/numeric-literal? x) (:text x)
    (vector? x) (element x)
    :else (check false "Expected HTML text or an element" x)))

(defn element [[tag & body :as form]]
  (check (and (simple-keyword? tag) (re-matches #"[a-z][a-z0-9-]*" (name tag)))
         "Expected an HTML tag" form)
  (let [[attrs children] (if (attributes? (first body)) [(first body) (rest body)] [nil body])
        start (markup/opening [tag attrs] attribute)]
    (check (= (count attrs) (count (distinct (map (comp str/lower-case name) (keys attrs)))))
           "Duplicate HTML attribute" form)
    (if (void-tags tag)
      (do (check (empty? children) "Void element cannot have children" form) start)
      (let [contents (if (#{:style :script} tag)
                       (raw-body tag attrs children form)
                       (do
                         (when (#{:title :textarea} tag)
                           (check (not-any? vector? children) "Expected text content" form))
                         (apply str (map child children))))]
        (str start contents "</" (name tag) ">")))))

(defn render [forms]
  (let [doctype? (and (vector? (first forms)) (= :!DOCTYPE (ffirst forms)))]
    (when doctype?
      (check (= [:!DOCTYPE 'html] (first forms)) "Expected <!DOCTYPE html>" (first forms)))
    (str (when doctype? (str (markup/doctype (first forms)) "\n"))
         (str/join "\n" (map child (if doctype? (rest forms) forms))) "\n")))

{:id :html
 :comment "<!--" :comment-end "-->"
 :readers {:token markup/read-token :child-language child-language}
 :fragment render
 :prepare (fn [forms _] [forms])
 :valid-module? seq
 :definition (fn [_ forms] (render forms))}
```
