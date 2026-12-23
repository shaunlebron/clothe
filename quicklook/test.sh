#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
quicklook/build.sh
mkdir -p build/ql/test
bb compile languages/swift.md quicklook/Test.swift.clo > build/ql/test/main.swift
cp highlight/words.txt build/ql/test/
swiftc -module-cache-path build/module-cache build/ql/{Highlight,Preview,test/main}.swift -o build/ql/test/check
build/ql/test/check
