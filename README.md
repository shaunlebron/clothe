# Clothe

_What if all languages looked like Clojure instead of C?_

This is what I think all languages should look like, or at least my
attempt to fluidly move between the ones I use.

This is not "write once, run everywhere".  All languages keep their distinct idioms
and approaches, but under something like a shared clothing.

- **Learn**: see `lang/<lang>.md` to see what supported languages look like
- **What it does**: compiles `<filename>.<lang>.clo` to the same file without `.clo`

## Purpose

My goal is to find beautiful shared clothing for expressing idioms across many
languages I use, so that I remain encouraged to grasp and retain how native
code works on domninant language platforms, especially so I can read and audit
code produced by LLMs.

My general approach:

1. map a core set of built-in names from clojure.core to the language's own constructs
2. prefer positional `:keywords` over `^:metadata`, by reserving keywords for syntax not runtime values
3. extend the Clojure reader for individual languages when I find no other solution (e.g. occasionally significant commas and colons)

## Implementation

I am adjusting rules and syntax as I balance a coherent language design against
real use.

I use an LLM to implement the compiler, to ask for ideas, and to learn about
consequences of different choices.

1. `lang/<lang>.md` - readable notes and examples that are executed as tests
2. `lang/<lang>.clj` - implementation for each language
3. `lang/_<shared>` - common constructs shared between languages
4. `src/` - the core compiler and build tools

## Usage

1. I am currently pointing my LLM to this project to write `.clo` files.
2. Each project uses a pinned checkout of this repo.
3. When syntax changes, I use an LLM to update my `.clo` files to match it.

## History & Philosophy

There were a lot of similar problems leading me to try this project:

1. I made a custom version of Garden to directly emit nested CSS selectors and to work with custom at-rules.
2. I unified the different Hiccup libraries we were using at work under a common implementation.
3. I generated Info.plist from an EDN file so I could better see the data through the noise.
4. I wrote a lot of Swift for a multi-year project but couldn't remember how it worked, so I started designing a lightweight dialect for it (like Squint-CLJS).
5. I have a project that spans multiple game engines, and an LLM generated lots of C, C++, C#, GLSL, and Metal, with no common core.
6. At work, we created simple shell apps for Android and iOS using Java and Swift.
7. I looked at ClojureDart, Fennel, Hy, and Squint to see what parts I liked, then extended these ideas to different languages I needed.

It requires a lot of work to design and think about, but I wonder if
idiosyncratic systems like this can become feasible for individuals to build
for themselves, as a way of staying connected to the complexity of our systems.

Maybe the underlying concepts of our languages can remain a communal thing,
while syntax becomes idiosyncratic and easily translateable. I see this as an
alternative version of "everyone should have their own virtual machine", a
paraphrase of what Devine from 100 Rabbits said when discussing the philosophy
of uxn.

## Authorship

My commits are tagged with the LLM I used to write it.  I write the README,
organize the directories, design the syntax, but I do not write the code here.

