#!/bin/sh
set -eu

root=$(cd "$(dirname "$0")/.." && pwd)

[ "$(git -C "$root" branch --show-current)" = main ] || { echo "switch to main first" >&2; exit 1; }
git -C "$root" diff --quiet HEAD || { echo "commit or stash your changes first" >&2; exit 1; }
git -C "$root" pull --ff-only
git -C "$root" fetch --tags --force

platforms=""
while [ $# -gt 0 ]; do
  case $1 in
    ios|macos|android|all) platforms="$platforms $1"; shift ;;
    *) break ;;
  esac
done

bump_arg=${1:-}

if [ -z "$platforms" ]; then
  echo "Publish which apps? Pick one or more, like 1 3."
  echo "  1) iOS"
  echo "  2) macOS"
  echo "  3) Android"
  echo "  4) all"
  printf "> "
  read -r platforms
fi

selected=""
for platform in $(echo "$platforms" | tr ',' ' '); do
  case $platform in
    1|ios) selected="$selected ios" ;;
    2|macos) selected="$selected macos" ;;
    3|android) selected="$selected android" ;;
    4|all) selected="$selected ios macos android" ;;
    *) echo "choose any of ios, macos, android, or all" >&2; exit 1 ;;
  esac
done

platforms=""
for platform in ios macos android; do
  case "$selected " in *" $platform "*) platforms="$platforms $platform" ;; esac
done
platforms=${platforms# }
[ -n "$platforms" ] || { echo "choose any of ios, macos, android, or all" >&2; exit 1; }

last_version() {
  last=$(git -C "$root" tag --list "$1-v*.*.*" --sort=-v:refname | head -n 1)
  echo "${last#"$1"-v}"
}

bump_version() {
  IFS=. read -r major minor patch <<EOF
$1
EOF
  case $2 in
    patch) echo "$major.$minor.$((patch + 1))" ;;
    minor) echo "$major.$((minor + 1)).0" ;;
    major) echo "$((major + 1)).0.0" ;;
    same) echo "$1" ;;
    *.*.*) echo "$2" ;;
    *) echo "unknown bump: $2" >&2; exit 1 ;;
  esac
}

tags=""
for platform in $platforms; do
  current=$("$root/scripts/version.sh" "$platform")
  last=$(last_version "$platform")

  if [ -z "$last" ]; then
    next=$current
    echo "$platform: first release $next"
  else
    bump=$bump_arg
    if [ -z "$bump" ]; then
      printf "%s (last %s) bump [patch/minor/major/same/X.Y.Z]: " "$platform" "$last"
      read -r bump
      bump=${bump:-patch}
    fi
    next=$(bump_version "$last" "$bump")
    "$root/scripts/version.sh" "$platform" "$next"
  fi

  if [ "$platform" = android ] && [ -n "$last" ]; then
    code=$(sed -n 's/^versionCode=//p' "$root/android/version.properties" | head -n 1)
    next_code=$((code + 1))
    sed "s/^versionCode=.*/versionCode=$next_code/" "$root/android/version.properties" > "$root/android/version.properties.tmp"
    mv "$root/android/version.properties.tmp" "$root/android/version.properties"
  fi

  tags="$tags $platform-v$next"
done

if ! git -C "$root" diff --quiet; then
  git -C "$root" add ios/StandardWorksCorpus.xcodeproj/project.xcproj android/version.properties
  git -C "$root" commit -m "chore: bump versions for$tags"
fi

for tag in $tags; do
  git -C "$root" tag -f "$tag"
done

git -C "$root" push origin main
for tag in $tags; do
  git -C "$root" push -f origin "refs/tags/$tag"
done

echo "Released:$tags"
