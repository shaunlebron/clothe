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
