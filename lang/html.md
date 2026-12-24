# HTML

Use `:html` for HTML documents and fragments. To generate `index.html`,
start `index.html.clo` with `(ns index.html {:outputs [:html]})`. Write
`[:!DOCTYPE html]` first for a document. Fragments can omit it.

Bryan Maas’s [Huff2](https://github.com/escherize/huff/blob/a5dd251f0d29414927950091f7cd216103fa060f/src/huff2/core.clj)
inspired the tag shorthand and attribute handling.

## Table of Contents

- [Elements and attributes](#elements-and-attributes)
- [Inline styles and attribute lists](#inline-styles-and-attribute-lists)
- [Tag shorthand](#tag-shorthand)
- [Embedded styles and scripts](#embedded-styles-and-scripts)
- [Fragments and raw HTML](#fragments-and-raw-html)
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
            [clothe.css :as css]
            [clothe.markup :as markup]
            [clothe.reader :as reader]
            [clothe.syntax :refer [check]]
            [clojure.string :as str]))

(def void-tags
  #{:area :base :br :col :embed :hr :img :input :link :meta :source :track :wbr})

(defn attributes? [x]
  (and (map? x) (not (record? x))))

(defn scalar [x]
  (cond
    (string? x) x
    (simple-keyword? x) (name x)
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
```

## Inline styles and attribute lists

Use a [CSS](css.md) declaration map or a literal string for `:style`.
Use vectors for space-separated attributes. Empty vectors, empty maps,
nil and false omit the attribute. Empty strings stay explicit.

```clojure input
;; input
[:a {:rel [:noopener :noreferrer]
     :style {:display :flex :gap "8px" :--accent :blue}} "Details"]
[:img {:alt "" :style "width: 2em"}]
```

```html output
<!-- output -->
<a rel="noopener noreferrer" style="display: flex; gap: 8px; --accent: blue;">Details</a>
<img alt="" style="width: 2em">
```

## Tag shorthand

Use dots for classes and a hash for an ID. An omitted tag means `div`.
Join nested tags with `>`. The attribute map and children belong to the
last tag. An explicit ID wins. Explicit classes come first.

```clojure input
;; input
[:#main.page>ul>li.item>a#more.active
 {:id "details" :class ["large" "rounded"]} "More"]
[:.notice "Saved"]
```

```html output
<!-- output -->
<div id="main" class="page"><ul><li class="item"><a id="details" class="large rounded active">More</a></li></ul></div>
<div class="notice">Saved</div>
```

```clojure implementation
;; implementation
;; Keep an attached ID in the tag token. Leave #? and #?@ for the reader.
(def tokens (reader/token-pattern (str #":[\w.>\-]*(?:#[\w.>\-]+)+|" reader/normal-atom)))

(defn read-token [text loc]
  (cond
    (= text ":hiccup/raw-html") :hiccup/raw-html
    (re-matches #":[\w.#>\-]+" text) (keyword (subs text 1))
    :else (markup/read-token text loc)))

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
    (when (simple-keyword? (first items))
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
```

## Fragments and raw HTML

Use `:<>` to group siblings without a wrapper. Strings,
keywords, numbers and booleans become text. Nil emits nothing.
Use `:hiccup/raw-html` only for a trusted literal string. It bypasses escaping.

```clojure input
;; input
[:<> [:b "A & B"] " " [:hiccup/raw-html "<i>ready</i>"]]
```

```html output
<!-- output -->
<b>A &amp; B</b> <i>ready</i>
```

## Rendering

Void elements have no children or end tag. A title or textarea holds
text. Other elements can mix text and child elements.

```clojure implementation
;; implementation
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
    :<> (apply str (map child body))
    :hiccup/raw-html
    (do (check (and (= 1 (count body)) (string? (first body))) "Expected one raw HTML string" form)
        (first body))

    (do
      (check (simple-keyword? tag) "Expected an HTML tag" form)
      (let [parts (mapv #(tag-info % form) (str/split (name tag) #">" -1))
            attrs (when (attributes? (first body)) (first body))]
        (tags parts attrs (if attrs (rest body) body) form)))))

(defn child [x]
  (cond
    (nil? x) ""
    (vector? x) (element x)
    :else (markup/escape-text (scalar x))))

(defn render [forms]
  (let [doctype? (and (vector? (first forms)) (= :!DOCTYPE (ffirst forms)))]
    (when doctype?
      (check (= [:!DOCTYPE 'html] (first forms)) "Expected <!DOCTYPE html>" (first forms)))
    (str (when doctype? (str (markup/doctype (first forms)) "\n"))
         (str/join "\n" (map child (if doctype? (rest forms) forms))) "\n")))

{:id :html
 :comment "<!--" :comment-end "-->"
 :readers {:tokens tokens :token read-token :child-language child-language}
 :fragment render
 :prepare (fn [forms _] [forms])
 :valid-module? seq
 :definition (fn [_ forms] (render forms))}
```
