# Clothe

Follow [Formatting](FORMATTING.md) when editing code. Run `bb toc` after
changing language headings and `bb check` to verify the compiler.
Keep the compiler and its tests independent of any consuming project.

When adding a language or feature, follow [Language boundaries](DESIGN.md#language-boundaries).
Each language explicitly opts into features that are specific to it or its
language family. Check which other languages inherit a handler before changing it.

Let the target language guide the spelling of a feature. Prefer a familiar
native cue over uniform syntax across targets. Different languages can give
the same reader prefix different meanings. Test each meaning in its own
language and in reader conditional branches.

Prefer a dedicated, language-specific reader form for annotations. Have it
attach ordered metadata to the next target so the reader returns one form.
When a prefix would be ambiguous, put the annotation and its target in
one enclosing form. Keep modifiers inside the declaration. See
[Formatting](FORMATTING.md#attributes-and-modifiers).

Keep each implementation in `langs/<name>.clj` and its notes and translation
tests in `langs/<name>.md`. Pair input and output only for translations the
matching implementation emits. Keep validation and composition checks in
the compiler tests.

## README ownership

`README.md` is human-authored. Never edit, rewrite, format, stage, or
commit it unless the user explicitly requests that action for `README.md`.
Suggest changes in chat instead.

## Source migrations

For a behavior-preserving migration, save the baseline and compare generated
sources byte for byte with `cmp` for each affected build configuration. If
the text differs, compare the compiled artifacts built with the same inputs,
toolchain and flags. When all affected outputs match, skip repeat runtime
tests in the consuming project. Still run compiler checks and verify any
changed build integration. If equality cannot be established, investigate
and test the affected behavior.
