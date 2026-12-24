# Markup

A dialect checks the document structure and chooses which tags to accept.
These helpers print the checked forms. Symbols in a DOCTYPE are bare names
and strings are quoted identifiers.

```clojure implementation
;; implementation
(ns clothe.markup
  (:require [clojure.string :as str]))

(defn escape-text [text]
  (str/escape text {\& "&amp;" \< "&lt;" \> "&gt;" \" "&quot;" \return "&#13;"}))

(defn attribute [[k v]]
  (str " " (name k) "=\"" (escape-text v) "\""))

(defn opening
  ([form] (opening form attribute))
  ([[tag attrs] render-attribute]
   (str "<" (name tag) (apply str (map render-attribute attrs))
        (when (= tag '?xml) "?") ">")))

(defn doctype [[_ & parts]]
  (str "<!DOCTYPE "
       (str/join " " (map #(if (string? %) (str "\"" % "\"") (name %)) parts))
       ">"))
```
