# Clothe

_What if all languages looked like Clojure instead of C?_

I'm designing and using a personal clojure-like syntax sugar for several languages I'm using, because:

1. it encourages me to read code produced by LLMs
2. it helps me unify my understanding of different languages

My philosophy is to:

1. embrace a language's own expression patterns but under a common clothing
2. use a small core set of built-in names from clojure.core (but with no core lib included)
3. reserve `:keywords` for syntax
4. extend the reader for individual languages when needed

I expect to frequently adjust rules and syntax as I balance the goals of the project with real use.

