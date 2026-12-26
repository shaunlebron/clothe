# HTML

Use `:html` for HTML documents and fragments. To generate `index.html`,
start `index.html.clo` with `(ns index.html {:outputs [:html]})`. Write
`[!DOCTYPE html]` first for a document. Fragments can omit it.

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

Start each element with a lowercase tag symbol. Follow it with an optional
attribute map and children. Use keyword keys and string values for text.
Use true and false for the presence and absence of boolean attributes. Use strings for literal values such as `aria-pressed="false"`.
Text and attributes are escaped. Adjacent children get no extra whitespace.

```clojure input
;; input
[!DOCTYPE html]
[html {:lang "en"}
 [head [title "Salt & pepper"]]
 [body [p "Add " [em "both"] "."]
       [input {:type "checkbox" :checked true :disabled false}]]]
```

```html output
<!-- output -->
<!DOCTYPE html>
<html lang="en"><head><title>Salt &amp; pepper</title></head><body><p>Add <em>both</em>.</p><input type="checkbox" checked></body></html>
```

## Inline styles and attribute lists

Use a [CSS](css.md) declaration map or a literal string for `:style`.
Use vectors for space-separated attributes. Empty vectors, empty maps,
nil and false omit the attribute. Empty strings stay explicit.

```clojure input
;; input
[a {:rel ["noopener" "noreferrer"]
    :style {:display "flex" :gap "8px" :--accent "blue"}} "Details"]
[img {:alt "" :style "width: 2em"}]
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
[#main.page>ul>li.item>a#more.active
 {:id "details" :class ["large" "rounded"]} "More"]
[.notice "Saved"]
```

```html output
<!-- output -->
<div id="main" class="page"><ul><li class="item"><a id="details" class="large rounded active">More</a></li></ul></div>
<div class="notice">Saved</div>
```

## Embedded styles and scripts

The body of a `style` element uses [CSS](css.md). A classic or module
`script` uses [JavaScript](javascript.md). The reader switches languages
after the attributes, so CSS class selectors and JavaScript array holes
work just as they do in separate files.

```clojure input
;; input
[style
 [.count {:color "navy"}
  [&:hover {:color "blue"}]]]
[script {:type "module"}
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
[style "p > a { color: teal; }"]
[script "if (a < b) run();"]
[script {:type "application/json"} "{\"count\":0}"]
```

```html output
<!-- output -->
<style>p > a { color: teal; }</style>
<script>if (a < b) run();</script>
<script type="application/json">{"count":0}</script>
```

## Fragments and raw HTML

A symbol names a literal tag. A keyword at the head of a vector tells
Clothe how to render its contents. For example, `[fragment "Hi"]` emits
`<fragment>Hi</fragment>`, while `[:fragment "Hi"]` emits just `Hi`.

Use `:fragment` to group siblings without a wrapper. Strings, numbers
and booleans become text. Nil emits nothing.
Use `:raw-html` only for a trusted literal string. It bypasses escaping.

```clojure input
;; input
[:fragment [b "A & B"] " " [:raw-html "<i>ready</i>"]]
```

```html output
<!-- output -->
<b>A &amp; B</b> <i>ready</i>
```

## Rendering

Void elements have no children or end tag. A title or textarea holds
text. Other elements can mix text and child elements.
