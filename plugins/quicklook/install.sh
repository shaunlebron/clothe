#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
dest="$HOME/Applications/Clothe.app"
mkdir -p "$HOME/Applications"
if [[ -L "$dest" ]] || { [[ -e "$dest" ]] &&
  [[ $(plutil -extract CFBundleIdentifier raw "$dest/Contents/Info.plist") != io.github.shaunlebron.clothe ]]; }; then
  echo "Refusing to replace an unrelated $dest" >&2
  exit 1
fi
codesign --verify --deep --strict build/Clothe.app
ditto build/Clothe.app "$dest"
codesign --verify --deep --strict "$dest"
/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -f "$dest"
pluginkit -a "$dest/Contents/PlugIns/ClotheQuickLook.appex"
pluginkit -e use -i io.github.shaunlebron.clothe.quicklook
pluginkit -m -v -i io.github.shaunlebron.clothe.quicklook
