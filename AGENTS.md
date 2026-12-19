# Clothe

Follow [Formatting](FORMATTING.md) when editing code. Run `bb toc` after
changing language headings and `bb check` to verify the compiler.
Keep the compiler and its tests independent of any consuming project.

When adding a language or feature, follow [Language boundaries](DESIGN.md#language-boundaries).
Each language explicitly opts into features that are specific to it or its
language family. Check which other languages inherit a handler before changing it.

Pair Markdown input and output only for translations emitted by the adjacent
implementation. Keep validation and composition checks in the compiler tests.
