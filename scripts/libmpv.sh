#!/usr/bin/env bash
# Wiedergabe-Bibliothek libmpv für die PC-App nach desktop/resources/<windows|macos> holen (braucht gh mit GH_TOKEN).
#   scripts/libmpv.sh windows|macos
set -euo pipefail
OUT="desktop/resources/$1"
TMP="${RUNNER_TEMP:-/tmp}/mpv"
mkdir -p "$OUT" "$TMP"
case "$1" in
  windows)
    NAME=$(gh release view -R shinchiro/mpv-winbuild-cmake --json assets -q '.assets[].name' \
      | grep -E '^mpv-dev-x86_64-[0-9]{8}-git-[0-9a-f]+\.7z$' | head -1)
    echo "libmpv: $NAME"
    test -n "$NAME"
    gh release download -R shinchiro/mpv-winbuild-cmake -p "$NAME" -D "$TMP"
    7z x "$TMP/$NAME" -o"$TMP/x" -y > /dev/null
    DLL=$(find "$TMP/x" -iname 'libmpv-2.dll' | head -1)
    test -n "$DLL"
    cp "$DLL" "$OUT/libmpv-2.dll"
    echo "$NAME" > "$OUT/libmpv-quelle.txt"
    ;;
  macos)
    TAG=$(gh api repos/media-kit/libmpv-darwin-build/releases/latest -q .tag_name)
    echo "libmpv-darwin-build $TAG"
    gh release download "$TAG" -R media-kit/libmpv-darwin-build -p "libmpv-libs_${TAG}_macos-universal-video-encodersgpl.tar.gz" -D "$TMP"
    tar -xzf "$TMP"/libmpv-libs_*.tar.gz -C "$TMP"
    find "$TMP" -name '*.dylib' ! -iname '*fftools*' -exec cp {} "$OUT/" \;
    echo "$TAG" > "$OUT/libmpv-quelle.txt"
    # Die Bibliotheken verweisen über @rpath aufeinander: Suchpfad = eigener Ordner, danach neu (ad hoc) signieren
    for f in "$OUT"/*.dylib; do
      install_name_tool -add_rpath @loader_path "$f" 2>/dev/null || true
      codesign --force -s - "$f"
    done
    ;;
  *) echo "windows oder macos?"; exit 1 ;;
esac
ls -la "$OUT"
