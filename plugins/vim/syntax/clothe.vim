if exists('b:current_syntax')
  finish
endif
syntax case match
syntax iskeyword @,48-57,_,45,33,63,47,58,42
for s:line in readfile(fnamemodify(resolve(expand('<sfile>:p')), ':h:h:h') . '/words.txt')
  let s:words = split(s:line)
  let s:group = remove(s:words, 0)
  execute 'syntax keyword clothe' . s:group join(s:words)
endfor
unlet s:line s:words s:group

syntax match clotheDelimiter /[()[\]{}]/
syntax match clotheCall /(\@<=[a-zA-Z_]\%([[:alnum:]_*]\|[!?]\.\@!\|->\@!\)*/
syntax match clotheOperator /[-+*/<>=!&|?]\+/
syntax match clotheControl /(\@<=->\ze\%([[:space:],(]\|$\)/
syntax match clotheMember /\%([?!]\?\.\|->\)\h\w*/
syntax match clotheMember /\w\@<=\.\ze\%([[:space:],)]\|$\)/
syntax match clotheMarker /\%([[:space:],[]\)\@<=[?!]\ze[[:space:],\]]/
syntax match clotheType /\<\u\w*\**\>/
syntax match clotheConstant /\<[A-Z][A-Z0-9_]*_[A-Z0-9_]*\>/
syntax match clotheBuiltin /\<not=/
syntax match clotheKeyword /:\h[[:alnum:]_-]*/
syntax match clotheMember /\w\@<=::\?\h[[:alnum:]_?!-]*/
syntax match clotheMarker /:<>/
syntax match clotheMarker /:\ze(/
syntax match clotheMarker /[[:alnum:]_?!]\@<=:\ze\%([[:space:]]\|$\)/
syntax match clotheMarker /\%([[:space:],[]\)\@<=\%(:\|=\|->\)\ze[[:space:],\]]/
syntax match clotheAnnotation /@\h[[:alnum:]_.]*/
syntax match clotheAnnotation /@(\h[[:alnum:]_.]*/
syntax match clotheReader /#\%([#?]\|?@\)\?(\|#\[\|#\*\*\?\|#&\|\^/
syntax match clotheDirective /##(\h\w*/
syntax match clotheNumber /\%(\k\)\@<![+-]\?\%(0[xX][a-fA-F0-9_]\+\|0[bB][01_]\+\|\%(\d[0-9_]*\%(\.[0-9_]*\)\?\|\.\d\+\)\%([eE][+-]\?\d\+\)\?\)[uUlLfFdD]*\>/
syntax match clotheEscape /\\./ contained
syntax region clotheString start=/[@L]\?"/ skip=/\\\\\|\\"/ end=/"/ contains=clotheEscape
syntax match clotheComment /;.*/ contains=@Spell

" Keep the pointer arrow inside a generic name. Parentheses restore ordinary
" comparisons and type threading until the matching close.
syntax region clotheGeneric matchgroup=clotheMarker start=/<\ze\h/ skip=/->/ end=/>/ contains=ALLBUT,clotheEscape
syntax region clotheList matchgroup=clotheDelimiter start=/(/ end=/)/ contained containedin=clotheGeneric,clotheList contains=ALLBUT,clotheEscape
syntax sync fromstart

highlight default link clotheComment Comment

" Neovim's default palette gives several groups the Normal foreground.
" Keep theme links wherever the active display already distinguishes them.
function! s:Color(group, link, dark, light, basic, style) abort
  let mode = has('gui_running') || (exists('+termguicolors') && &termguicolors) ? 'gui' : 'cterm'
  let fg = synIDattr(synIDtrans(hlID(a:link)), 'fg', mode)
  let normal = synIDattr(synIDtrans(hlID('Normal')), 'fg', mode)
  if fg !=# '' && fg !=? normal && fg !=? 'fg'
    execute 'highlight default link' a:group a:link
    return
  endif
  let [rgb, index] = &background ==# 'dark' ? a:dark : a:light
  let terminal = &t_Co >= 256 ? index : a:basic
  execute 'highlight default' a:group 'guifg=' . rgb 'ctermfg=' . terminal a:style
endfunction

let s:bold = 'term=bold cterm=bold gui=bold'
call s:Color('clotheDeclaration', 'Define', ['#e879f9', 207], ['#93269e', 90], 'Magenta', s:bold)
call s:Color('clotheModifier', 'StorageClass', ['#c4a1ff', 183], ['#7030aa', 91], 'Magenta', '')
call s:Color('clotheControl', 'Conditional', ['#c4a1ff', 183], ['#7030aa', 91], 'Magenta', s:bold)
call s:Color('clotheAnnotation', 'PreProc', ['#ffaf5f', 215], ['#a14600', 130], 'DarkYellow', '')
call s:Color('clotheType', 'Type', ['#67e8f9', 87], ['#006b77', 30], 'Cyan', '')
call s:Color('clotheConstant', 'Constant', ['#ff87af', 211], ['#af175e', 125], 'LightRed', '')
unlet s:bold

highlight default link clotheBuiltin Function
highlight default link clotheMarker Special
highlight default link clotheDirective PreProc
highlight default link clotheReader PreProc
highlight default link clotheNumber Number
highlight default link clotheString String
highlight default link clotheEscape SpecialChar
highlight default link clotheKeyword Keyword
highlight default link clotheMember Identifier
highlight default link clotheOperator Operator
highlight default link clotheCall Function
highlight default link clotheDelimiter Delimiter
let b:current_syntax = 'clothe'
