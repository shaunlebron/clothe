# Script forms

[Lua](lua.md), [Python](python.md) and [JavaScript](javascript.md) select
these helpers explicitly. Clothe emits native calls and collections. No
runtime library, macro expansion environment or package manager is required.

## Table of Contents

- [Running the example](#running-the-example)
- [Names and values](#names-and-values)
- [Scope and return values](#scope-and-return-values)
- [Iteration](#iteration)
- [Script entry points](#script-entry-points)

## Running the example

From the Clothe checkout, compile [one source](../test/scripts.clo) and
run the three outputs. Each prints `8`. The compiler checks the examples
even when a native interpreter is missing.

```sh
bb compile test/scripts.clo /tmp/clothe-demo
lua /tmp/clothe-demo/scripts.lua
python3 /tmp/clothe-demo/scripts.py
node /tmp/clothe-demo/scripts.js
```

Port Fennel, Hy or Squint source by translating forms to Clothe and checking
the native result. Macros and library calls need individual review. Native
truthiness, equality, index bases and module loading still apply.

## Names and values

Use dotted names for direct access and `get` for an index. In Python and
JavaScript, use `(call (source) .read)` for a computed receiver.
In Lua, use `(call (source) .read)` for a plain function and
`(call (source) :read)` to pass the receiver as `self`. A trailing `?` or `!` on an
identifier becomes `_QMARK_` or `_BANG_`.

## Scope and return values

The final expression in a function returns its value. A final statement
such as a loop or assignment stays a statement. Use the target's local
declarations inside the loop body.

## Iteration

The [shared loop rules](_common.md#assignments-and-loops) handle nesting,
`:when` and `:while`. Script loops take untyped name/value pairs.
Each target supplies its own iteration order and indexing.

## Script entry points

A script accepts definitions and executable statements in source order.
