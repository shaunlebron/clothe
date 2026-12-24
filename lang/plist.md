# Apple property lists

Use `:plist` for an XML property list or `:mobileconfig` for a configuration
profile. Both outputs use the same XML grammar. The app or profile determines
which keys belong in the dictionary.

For a standalone file, put `(ns Info.plist {:outputs [:plist]})` at the top
of `Info.plist.clo`, or `(ns policy.mobileconfig {:outputs [:mobileconfig]})`
at the top of `policy.mobileconfig.clo`.

## Table of Contents

- [Document](#document)
- [Values](#values)
- [Standalone output](#standalone-output)

## Document

Use symbols for the XML declaration, Apple public DOCTYPE and versioned
root. Keep attribute names as keywords.
Clothe checks these against the form emitted by `plutil -convert xml1`.
The root holds one value.

```clojure input
;; input
[?xml {:version "1.0" :encoding "UTF-8"}]
[!DOCTYPE plist PUBLIC
 "-//Apple//DTD PLIST 1.0//EN"
 "http://www.apple.com/DTDs/PropertyList-1.0.dtd"]
[plist {:version "1.0"}
 {:CFBundleName "Pen & Paper"
  :LSUIElement true}]
```

```xml output
<!-- output -->
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
  <dict>
    <key>CFBundleName</key>
    <string>Pen &amp; Paper</string>
    <key>LSUIElement</key>
    <true/>
  </dict>
</plist>
```

## Values

Maps become dictionaries in source order. Use keywords or strings for keys.
Vectors become arrays. Strings, decimal integers, reals and booleans keep
their types. For example, use `"1"` for a string version and `1` for an
integer. Dates and binary data have no literal syntax yet.

## Standalone output

Keep the XML declaration first. Place the generated file marker immediately
after it so a rebuild can recognize its own output.
