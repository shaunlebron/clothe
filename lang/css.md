# CSS

Use `:css` for stylesheets. Compile a fragment with `bb compile css theme.clo`.
For a standalone `theme.css`, start `theme.css.clo` with
`(ns theme.css {:outputs [:css]})`.

The syntax builds on Shaun LeBron’s [original Clojure `->css` gist](https://gist.github.com/shaunlebron/2bc477fc8fb52a1b34923ff765a2b30a).

## Table of Contents

- [Selectors and declarations](#selectors-and-declarations)
- [Nesting and at-rules](#nesting-and-at-rules)

## Selectors and declarations

Start a vector with one or more selector parts. Spaces separate the parts.
Write a selector list as a string with commas. Strings supply literal CSS,
including units, function calls and any quotes needed in the output.

```clojure input
;; input
[:nav :> :ul {:list-style :none :padding 0}]
[:article :p {:margin "0 1rem"}]
["h1, h2" {:color "var(--heading)"}]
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

(defn part? [x]
  (or (simple-keyword? x) (simple-symbol? x)
      (and (string? x) (not (str/blank? x)))))

(defn declarations [properties]
  (for [[k v] properties]
    (do
      (check (part? k) "Expected a CSS property" properties)
      (check (or (part? v) (reader/numeric-literal? v)) "Expected a CSS value" properties)
      (str (name k) ": " (if (reader/numeric-literal? v) (:text v) (name v)) ";"))))
```

## Nesting and at-rules

Keep nested rules in place. Use separate maps to repeat a property or
to put declarations after a nested rule. Write an at-rule as a string
for a statement or as the start of a vector for a block. A map or nested
vector ends the selector. Use `{}` before a leading CSS comment in a block.

```clojure input
;; input
"@layer theme;"
[:.card {:display :block}
        {:display :grid}
 ["&:hover" {:opacity 0.5}]
 ["@media (width > 40rem)" {:gap "2rem"}]]
```

```css output
/* output */
@layer theme;
.card {
  display: block;
  display: grid;
  &:hover {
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
  (if (string? form)
    form
    (do
      (check (vector? form) "Expected a CSS rule or string" form)
      (let [[parts body] (split-with part? form)
            lines (mapcat #(if (and (map? %) (not (record? %)))
                             (declarations %)
                             [(item %)]) body)]
        (check (seq parts) "Expected a selector or at-rule" form)
        (str (str/join " " (map name parts)) " "
             (if (seq lines) (common/braces (str/join "\n" lines)) "{}"))))))

(defn read-token [text loc]
  (if (re-matches #":\.[\w.-]+" text)
    (keyword (subs text 1))
    (reader/fail loc (str "Unexpected token " text))))

{:id :css
 :comment "/*" :comment-end "*/"
 :readers {:token read-token}
 :fragment (fn [forms] (str (str/join "\n" (map item forms)) "\n"))
 :prepare (fn [forms _] forms)
 :valid-module? seq
 :compact? (constantly true)
 :definition (fn [_ form] (str (item form) "\n"))}
```
