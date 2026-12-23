if exists('b:did_indent')
  finish
endif
let b:did_indent = 1
setlocal autoindent indentkeys=o,O
let &l:indentexpr = expand('<SID>') . 'ThreadIndent()'
let b:undo_indent = 'setlocal autoindent< indentexpr< indentkeys<'

function! s:ThreadIndent() abort
  " Start before this line's first form, even when reindenting existing text.
  call cursor(v:lnum, 1)
  let skip = 'synIDattr(synID(line("."), col("."), 1), "name") =~# "^clothe\\%(String\\|Escape\\|Comment\\)$"'
  let [lnum, col] = searchpairpos('[[({]', '', '[])}]', 'bnW', skip, max([1, v:lnum - 200]))
  if !lnum
    return -1
  endif
  let parent = strpart(getline(lnum), col - 1)
  let offset = matchend(parent, '^(->\s\+\ze[^;[:space:]]')
  if offset < 0
    return -1
  endif
  return virtcol([lnum, col + offset]) - 1
endfunction
