#!/bin/sh
# Builds the toolkit into dist/. Needs Rust, and Java 17 as JAVA_HOME or on PATH. On Windows, run it in Git Bash.
set -eu
cd "$(dirname "$0")"
(cd bridge && ./gradlew --quiet build)
target="${CARGO_TARGET_DIR:-$PWD/cli/target}"
CARGO_TARGET_DIR="$target" cargo build --quiet --locked --release --manifest-path cli/Cargo.toml
mkdir -p dist/bin
# Replace instead of overwriting: a running MCP host may still have the old file open.
case "$(uname -s)" in
	MINGW* | MSYS* | CYGWIN*)
		# Windows does not let go of a running program, but it can be renamed. The next build removes it.
		rm -f dist/bin/btadev.exe.old-* 2> /dev/null || true
		if [ -e dist/bin/btadev.exe ]; then mv dist/bin/btadev.exe "dist/bin/btadev.exe.old-$$"; fi
		install -m 755 "$target/release/btadev.exe" dist/bin/btadev.exe
		rm -f "dist/bin/btadev.exe.old-$$" 2> /dev/null || true ;;
	*) install -m 755 "$target/release/btadev" dist/bin/btadev ;;
esac
install -m 644 bridge/build/libs/btadev-bridge.jar dist/btadev-bridge.jar
rm -f dist/runtime/lwjgl-*.jar
mkdir -p dist/runtime
cp bridge/build/runtime/* dist/runtime/
install -m 644 dev.gradle prism.gradle GUIDE.md dist/
install -m 755 get-jbr.sh dist/get-jbr.sh
echo "Built $PWD/dist"
echo "export BTADEV_HOME=$PWD/dist PATH=$PWD/dist/bin:\$PATH"
