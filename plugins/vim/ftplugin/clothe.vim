if exists('b:did_ftplugin')
  finish
endif
let b:did_ftplugin = 1
setlocal commentstring=;;\ %s comments=:;;,:; shiftwidth=2 softtabstop=2 expandtab
setlocal iskeyword+=45,33,63,47
let b:undo_ftplugin = 'setlocal commentstring< comments< shiftwidth< softtabstop< expandtab< iskeyword<'
