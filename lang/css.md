# CSS

Use `:css` for stylesheets. Compile a fragment with `bb compile css theme.clo`.
For a standalone `theme.css`, start `theme.css.clo` with
`(ns theme.css {:outputs [:css]})`.

The syntax builds on Shaun LeBron’s [original Clojure `->css` gist](https://gist.github.com/shaunlebron/2bc477fc8fb52a1b34923ff765a2b30a).

## Table of Contents

- [Selectors and declarations](#selectors-and-declarations)
- [Pseudo-classes and selector lists](#pseudo-classes-and-selector-lists)
- [Conditional rules](#conditional-rules)
- [At-rule statements and blocks](#at-rule-statements-and-blocks)
- [Nesting](#nesting)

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
            [clothe.output :as output]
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

## Conditional rules

Write one declaration test per pair of parentheses. Attach the colon to
the property and supply one string or number. A string can contain several
CSS tokens. Use `and`, `or` and `not` to combine tests. A map inside the
block emits declarations.

```clojure input
;; input
[@supports (and (display: "grid") (not (gap: "1rem")))
 [.cards {:display "grid"}]]
[@supports (selector article:(has > img))
 [article {:padding "1rem"}]]
```

```css output
/* output */
@supports (display: grid) and (not (gap: 1rem)) {
  .cards {
    display: grid;
  }
}
@supports selector(article:has(> img)) {
  article {
    padding: 1rem;
  }
}
```

After a media type, Clothe inserts `and` before a condition.
For media and container queries, use `(color)` to test a feature without
a value. Put the operator first in comparisons. A three-operand comparison
uses the same operator on both sides of the feature.

```clojure input
;; input
[@media print, screen (and (color) (orientation: "landscape"))
 [body {:margin 0}]]
[@container sidebar (<= "30rem" width "60rem")
 [nav {:display "flex"}]]
```

```css output
/* output */
@media print, screen and (color) and (orientation: landscape) {
  body {
    margin: 0;
  }
}
@container sidebar (30rem <= width <= 60rem) {
  nav {
    display: flex;
  }
}
```

```clojure implementation
;; implementation
(defn identifier? [x]
  (and (simple-symbol? x) (re-matches #"[a-zA-Z_-][\w-]*" (name x))))

(defn literal? [x]
  (or (reader/numeric-literal? x) (reader/native-string? x) (string? x)))

(defn comparison [op args form]
  (check (case (count args)
           2 (or (and (identifier? (first args)) (literal? (second args)))
                 (and (literal? (first args)) (identifier? (second args))))
           3 (and (not= op '=) (literal? (first args)) (identifier? (second args))
                  (literal? (last args)))
           false)
         "Expected a feature and value or a range around a feature" form)
  (str "(" (str/join (str " " op " ") (map selector-text args)) ")"))

(declare nested-condition)

(defn condition [form]
  (cond
    (or (string? form) (reader/native-string? form)) (selector-text form)
    (seq? form)
    (let [[op & args] form]
      (cond
        (#{'and 'or} op)
        (do
          (check (next args) "Expected at least two conditions" form)
          (str/join (str " " op " ") (map nested-condition args)))

        (= 'not op)
        (do
          (check (= 1 (count args)) "Expected one condition after not" form)
          (str "not " (nested-condition (first args))))

        (#{'< '<= '= '>= '>} op) (comparison op args form)

        (= 'selector op)
        (do
          (check (not-any? #{::reader/comma} args) "Expected one complex selector" form)
          (str "selector(" (selector args form) ")"))

        (and (simple-symbol? op) (str/ends-with? (name op) ":"))
        (do
          (check (and (= 1 (count args)) (literal? (first args)))
                 "Expected one value after the feature name" form)
          (str "(" op " " (selector-text (first args)) ")"))

        :else
        (do
          (check (and (identifier? op) (empty? args)) "Expected a CSS feature test" form)
          (str "(" op ")"))))

    :else (check false "Expected a CSS condition" form)))

(defn nested-condition [form]
  (let [text (condition form)]
    (if (and (seq? form) (#{'and 'or 'not} (first form))) (str "(" text ")") text)))
```

## At-rule statements and blocks

Use a list for a statement ending in a semicolon and a vector for a block.
The `@` is part of the name. Strings supply literal CSS, including any
quotes needed in the output. Use a string for a specialized query or
other prelude that has no structured form.

```clojure input
;; input
(@charset "\"UTF-8\"")
(@import "url(theme.css)")
(@layer reset, components)
[@layer components
 [@font-face {:font-family "Example" :src "url(example.woff2)"}]]
```

```css output
/* output */
@charset "UTF-8";
@import url(theme.css);
@layer reset, components;
@layer components {
  @font-face {
    font-family: Example;
    src: url(example.woff2);
  }
}
```

```clojure implementation
;; implementation
(defn at-rule? [form]
  (and (sequential? form) (simple-symbol? (first form))
       (str/starts-with? (name (first form)) "@")))

(defn prelude-part [x]
  (if (and (seq? x) (not (pseudo? x))) (condition x) (selector-text x)))

(defn query [at parts]
  (let [test (last parts)
        prefix (butlast parts)
        media? (and (= "@media" (str/lower-case (name at)))
                    (seq? test) (seq prefix) (every? identifier? prefix)
                    (not= 'and (last prefix)))]
    (check (not-any? #(every? seq? %) (partition 2 1 parts))
           "Combine adjacent CSS conditions with a logical operator" parts)
    (if media?
      (str (str/join " " prefix) " and "
           (if (= 'or (first test)) (nested-condition test) (condition test)))
      (str/join " " (map prelude-part parts)))))

(defn prelude [[at & parts :as form]]
  (let [groups (partition-by #{::reader/comma} parts)]
    (check (and (not= ::reader/comma (first parts)) (not= ::reader/comma (last parts))
                (every? #(= 1 (count %)) (take-nth 2 (rest groups))))
           "Empty item in at-rule prelude" form)
    (str at (when (seq parts)
              (str " " (str/join ", " (map #(query at %) (take-nth 2 groups))))))))
```

## Nesting

Keep nested rules in place. Use separate maps to repeat a property or
to put declarations after a nested rule. A map or nested
vector ends the selector. Use `{}` before a leading CSS comment in a block.

```clojure input
;; input
(@layer theme)
[.card {:display "block"}
       {:display "grid"}
 [&:(is :hover, :focus) {:opacity 0.5}]
 [@media (> width "40rem") {:gap "2rem"}]]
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
    (and (seq? form) (at-rule? form)) (str (prelude form) ";")
    :else
    (do
      (check (vector? form) "Expected a CSS rule or string" form)
      (let [at? (at-rule? form)
            [parts body] (if at?
                           (split-with #(or (selector-part? %) (reader/numeric-literal? %)
                                            (and (seq? %) (not (at-rule? %)))) form)
                           (split-with selector-part? form))
            lines (mapcat #(if (and (map? %) (not (record? %)))
                             (declarations %)
                             [(item %)]) (remove #{::reader/comma} body))]
        (str (if at? (prelude parts) (selector parts form)) " "
             (if (seq lines) (common/braces (str/join "\n" lines)) "{}"))))))

;; The encoding declaration must start at the first byte of the stylesheet.
(defn charset-line [code]
  (or (re-find #"^@charset \"[^\"\n]+\";\n" code) ""))

(defn standalone [code _]
  (let [charset (charset-line code)]
    (str charset output/header-banner (subs code (count charset)))))

(defn previous-output? [code _]
  (str/starts-with? (subs code (count (charset-line code))) output/header-banner))

{:id :css
 :standalone standalone :previous-output? previous-output?
 :comment "/*" :comment-end "*/"
 :prefixes {":" ::pseudo}
 :readers {:tokens tokens
           :symbol-pattern #"(?:@[a-zA-Z_-][\w-]*|[a-zA-Z_-][\w-]*:|[\w.&*-]*#[\w.#:-]+|~)"
           :group-atoms {"[" selector-atom "(" selector-atom}
           :group-commas {"[" ::reader/comma "(" ::reader/comma}}
 :fragment (fn [forms] (str (str/join "\n" (map item forms)) "\n"))
 :prepare (fn [forms _] forms)
 :valid-module? seq
 :compact? (constantly true)
 :definition (fn [_ form] (str (item form) "\n"))}
```
