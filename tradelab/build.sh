#!/usr/bin/env bash
# Compiles everything into build/ and packages tradelab.jar (runs on Java 17 or newer). Needs a JDK, nothing else.
set -euo pipefail
cd "$(dirname "$0")"
rm -rf build && mkdir -p build
javac --release 17 -d build $(find src -name '*.java')
jar --create --file tradelab.jar --main-class com.tradelab.Main -C build .
echo "Built tradelab.jar. Try: java -jar tradelab.jar help"
