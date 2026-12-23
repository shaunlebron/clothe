# Clothe syntax highlighting

Vim and Quick Look share [words.txt](words.txt). Both scan the source directly,
so incomplete forms work and previewing a file never runs it.

## Vim

From the repository root, install the package once and restart Vim.

```sh
mkdir -p ~/.vim/pack/clothe/start
ln -s "$PWD/highlight" ~/.vim/pack/clothe/start/clothe
```

Enable `syntax on` and `filetype plugin indent on` in Vim. The plugin sets two-space
indentation and `;;` comments. On Enter or `=`, steps in a multiline `->`
align with the first expression after the arrow.

Vim also uses `.clo` for LaTeX class options.
For single-extension files starting with a TeX comment or command, keep the
TeX filetype. Use `:setlocal filetype=clothe` to override detection.

Run `vim -Nu NONE -i NONE -n -es -V1 -S highlight/test.vim` to test.
To uninstall, unlink the package symlink.

## macOS Quick Look

With Babashka and Xcode installed, run these commands from the repository root.

```sh
quicklook/test.sh
quicklook/install.sh
```

The test script builds and locally signs the app, then checks the preview
controller and syntax colors. Use `quicklook/build.sh` to build alone.
Repeat the build and installation after changing the extension or vocabulary.

Select a `.clo` file in Finder and press Space. The extension uses the suffix
before `.clo` for the language label. macOS registers the final extension
system-wide for this user, so Quick Look also handles LaTeX `.clo` files.
Previews show up to 256 KiB of UTF-8 source and indicate truncation.

To uninstall, move `~/Applications/Clothe.app` to the Trash.
