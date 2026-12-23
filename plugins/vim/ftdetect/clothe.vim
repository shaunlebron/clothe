" Vim normally assigns .clo to LaTeX class options.
function! s:DetectClothe() abort
  if &l:filetype !=# '' && &l:filetype !=# 'tex' && &l:filetype !=# 'plaintex'
    return
  endif
  if expand('%:t') !~# '\.\w\+\.clo$'
    for line in getline(1, 40)
      if line =~# '^\s*[%\\]'
        return
      elseif line =~# '\S'
        break
      endif
    endfor
  endif
  setlocal filetype=clothe
endfunction

autocmd BufRead,BufNewFile *.clo call s:DetectClothe()
