# Clothe

_What if all languages looked like Clojure instead of C and XML?_

I'm designing and using a personal clojure-like syntax sugar for several languages I'm using, because:

1. beauty encourages me to read code produced by LLMs
2. it helps me loosely unify my understanding of different languages
3. it's my sense that the beauty of generated architecture is intangibly important

My philosophy is to:

1. embrace a language's own expression patterns but under a common or similar clothing
2. use a small core set of built-in names from clojure.core (but with no core lib included)
3. reserve `:keywords` for syntax
4. extend the reader for individual languages when needed

I expect to make frequent adjustments to rules and syntax as I balance the
goals of the project with real use. Jonathan Blow said something like "Art is
the right designing of things", and this is a difficult job.

Concerning markup languages like CSS and Info.plist: I created custom formats
for those prior to starting on programming languages here, but I folded them
into this project after realizing they were the early seeds of this larger
effort.

Historically, I started this as a loose syntax spec for Swift since I found its
syntax of embedded "lets" so strange and was just mapping it to how I might
represent it in a Clojure-like syntax as a stable reference for what the AST
might've been doing.  Then in another project I was trying to share projection
functions between shaders and C, so I started this project with Codex to see
what would happen.

