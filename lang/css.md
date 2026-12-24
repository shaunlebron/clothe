# CSS

Use `:css` for stylesheets. Compile a fragment with `bb compile css theme.clo`.
For a standalone `theme.css`, start `theme.css.clo` with
`(ns theme.css {:outputs [:css]})`.

The syntax builds on Shaun LeBron’s [original Clojure `->css` gist](https://gist.github.com/shaunlebron/2bc477fc8fb52a1b34923ff765a2b30a).

## Table of Contents

- [Selectors and declarations](#selectors-and-declarations)
- [Pseudo-classes and selector lists](#pseudo-classes-and-selector-lists)
- [Nesting and at-rules](#nesting-and-at-rules)

## Selectors and declarations

Write selectors as symbols. A leading colon denotes a pseudo-class, so
use `button` for an element and `:root` for the root pseudo-class.
Quote selectors that contain reader delimiters, such as `"input[type=text]"`.
Use keyword property names and string or numeric values. Commas in maps
are whitespace.

```clojure input
;; input
[nav > ul {:list-style "none", :padding 0}]
[article p {:margin "0 1rem"}]
[h1, h2 {:color "var(--heading)"}]
```

```css output
/* output */
nav > ul {
  list-style: none;
  padding: 0;
}
article p {
  margin: 0 1rem;
}
h1, h2 {
  color: var(--heading);
}
```

```clojure implementation
;; implementation
(ns clothe.css
  (:require [clothe.common :as common]
            [clothe.reader :as reader]
            [clothe.syntax :refer [check]]
            [clojure.string :as str]))

(defn declarations [properties]
  (for [[k v] properties]
    (do
      (check (or (simple-keyword? k) (and (string? k) (not (str/blank? k))))
             "Expected a CSS property key" properties)
      (check (or (string? v) (reader/numeric-literal? v))
             "Expected a CSS string or number" properties)
      (str (name k) ": " (if (reader/numeric-literal? v) (:text v) v) ";"))))
```

## Pseudo-classes and selector lists

Write a functional pseudo-class as `:(name arguments)`. Keep the colon
next to the opening parenthesis. A space **before** the colon selects a
descendant. The same rule applies after a closing parenthesis. Commas
separate alternatives both outside and inside a pseudo-class.

```clojure input
;; input
[button:(not :disabled) {:cursor "pointer"}]
[button :(not :disabled) {:color "inherit"}]
[article:(has > img, > video) p {:margin 0}]
```

```css output
/* output */
button:not(:disabled) {
  cursor: pointer;
}
button :not(:disabled) {
  color: inherit;
}
article:has(> img, > video) p {
  margin: 0;
}
```

```clojure implementation
;; implementation
;; Split off the colon in button:(not ...), keeping button:hover intact.
(def tokens
  (reader/token-pattern #"(?:[^\s,;\"()\[\]{}^#:]|:(?!\()|#(?=[\w-]))++|:"))

(defn selector-atom [text loc read-atom]
  (cond
    (str/starts-with? text "\"")
    (with-meta (reader/->NativeString "" (read-atom text loc)) loc)

    (re-matches #":{1,2}[a-zA-Z_-][\w.:-]*" text)
    (with-meta (symbol text) loc)

    :else (read-atom text loc)))

(defn adjacent? [a b]
  (let [{:keys [end-row end-col]} (meta a)
        {:keys [row col]} (meta b)]
    (and end-row (= end-row row) (= end-col col))))

(defn pseudo? [x]
  (and (seq? x) (= ::pseudo (first x))))

(defn selector-part? [x]
  (or (simple-symbol? x) (simple-keyword? x) (string? x)
      (reader/native-string? x) (pseudo? x) (= ::reader/comma x)))

(declare selector)

(defn selector-text [x]
  (cond
    (pseudo? x)
    (let [call (second x)
          {:keys [row col]} (meta x)]
      (check (and (seq? call) (= row (:row (meta call))) (= (inc col) (:col (meta call)))
                  (simple-symbol? (first call)) (re-matches #"[a-zA-Z_-][\w-]*" (name (first call)))
                  (next call))
             "Expected :(name arguments) with no space after the colon" x)
      (str ":" (first call) "(" (selector (rest call) call) ")"))

    (reader/native-string? x) (:text x)
    (reader/numeric-literal? x) (:text x)
    (or (string? x) (simple-symbol? x) (simple-keyword? x)) (str x)
    :else (check false "Expected a CSS selector part" x)))

(defn selector [parts form]
  (check (and (seq parts) (not= ::reader/comma (last parts)))
         "Expected a CSS selector" form)
  (apply str
    (map (fn [prev x]
           (if (= ::reader/comma x)
             (do (check (and prev (not= prev ::reader/comma)) "Empty CSS selector" form) ",")
             (let [text (selector-text x)]
               (check (not (str/blank? text)) "Empty CSS selector" form)
               (str (when (and prev (not (adjacent? prev x))) " ") text))))
         (cons nil parts) parts)))
```

## Nesting and at-rules

Keep nested rules in place. Use separate maps to repeat a property or
to put declarations after a nested rule. Write an at-rule as a string
for a statement or as the start of a vector for a block. A map or nested
vector ends the selector. Use `{}` before a leading CSS comment in a block.

```clojure input
;; input
"@layer theme;"
[.card {:display "block"}
       {:display "grid"}
 [&:(is :hover, :focus) {:opacity 0.5}]
 ["@media (width > 40rem)" {:gap "2rem"}]]
```

```css output
/* output */
@layer theme;
.card {
  display: block;
  display: grid;
  &:is(:hover, :focus) {
    opacity: 0.5;
  }
  @media (width > 40rem) {
    gap: 2rem;
  }
}
```

```clojure implementation
;; implementation
(defn item [form]
  (cond
    (string? form) form
    (reader/native-string? form) (:text form)
    :else
    (do
      (check (vector? form) "Expected a CSS rule or string" form)
      (let [[parts body] (split-with selector-part? form)
            lines (mapcat #(if (and (map? %) (not (record? %)))
                             (declarations %)
                             [(item %)]) (remove #{::reader/comma} body))]
        (str (selector parts form) " "
             (if (seq lines) (common/braces (str/join "\n" lines)) "{}"))))))

{:id :css
 :comment "/*" :comment-end "*/"
 :prefixes {":" ::pseudo}
 :readers {:tokens tokens
           :symbol-pattern #"(?:[\w.&*-]*#[\w.#:-]+|~)"
           :group-atoms {"[" selector-atom "(" selector-atom}
           :group-commas {"[" ::reader/comma "(" ::reader/comma}}
 :fragment (fn [forms] (str (str/join "\n" (map item forms)) "\n"))
 :prepare (fn [forms _] forms)
 :valid-module? seq
 :compact? (constantly true)
 :definition (fn [_ form] (str (item form) "\n"))}
```
