#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
app="$PWD/build/Clothe.app"
ext="$app/Contents/PlugIns/ClotheQuickLook.appex"
mkdir -p build/ql build/module-cache "$app/Contents/MacOS" "$ext/Contents/"{MacOS,Resources}
for name in main Highlight Preview; do
  bb compile languages/swift.md "plugins/quicklook/$name.swift.clo" > "build/ql/$name.swift"
done
flags=(-O -module-cache-path build/module-cache -target "$(uname -m)-apple-macosx13.0")
swiftc "${flags[@]}" build/ql/main.swift -o "$app/Contents/MacOS/Clothe"
swiftc "${flags[@]}" -parse-as-library -application-extension -module-name ClotheQuickLook \
  build/ql/{Highlight,Preview}.swift -Xlinker -e -Xlinker _NSExtensionMain \
  -framework QuickLookUI -o "$ext/Contents/MacOS/ClotheQuickLook"
cp plugins/quicklook/Info.plist "$app/Contents/Info.plist"
cp plugins/quicklook/Extension.plist "$ext/Contents/Info.plist"
cp plugins/words.txt "$ext/Contents/Resources/"
codesign --force --sign - --entitlements plugins/quicklook/QuickLook.entitlements "$ext"
codesign --force --sign - "$app"
codesign --verify --deep --strict "$app"
echo "$app"
