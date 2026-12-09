#!/bin/sh
set -eu

usage="usage: scripts/version.sh ios|macos|android [VERSION]"
platform=${1:?$usage}
root=$(cd "$(dirname "$0")/.." && pwd)
proj="$root/ios/StandardWorksCorpus.xcodeproj"
properties="$root/android/version.properties"

case $platform in
  ios) target="StandardWorksCorpus" ;;
  macos) target="StandardWorksCorpusMac" ;;
  android)
    if [ $# -eq 1 ]; then
      sed -n 's/^versionName=//p' "$properties" | head -n 1
    else
      sed "s/^versionName=.*/versionName=$2/" "$properties" > "$properties.tmp"
      mv "$properties.tmp" "$properties"
    fi
    exit
    ;;
  *) echo "$usage" >&2; exit 1 ;;
esac

if [ $# -eq 1 ]; then
  if command -v xcrun >/dev/null 2>&1; then
    xcrun xcodeproj setting get -P "$proj" --target "$target" MARKETING_VERSION \
      | awk '/Release:/ { print $2; exit }' \
      | tr -d "'"
  else
    python3 -c '
import json, pathlib, re, sys
text = pathlib.Path(sys.argv[1]).read_text()
clean = re.sub(r",(\s*[}\]])", r"\1", text)
data = json.loads(clean)
for t in data.get("targets", []):
    if t.get("name") == sys.argv[2]:
        bs = t.get("build-settings", {})
        if "MARKETING_VERSION" in bs:
            print(bs["MARKETING_VERSION"])
            sys.exit(0)
        for cfg in t.get("configurations", {}).values():
            if "MARKETING_VERSION" in cfg.get("build-settings", {}):
                print(cfg["build-settings"]["MARKETING_VERSION"])
                sys.exit(0)
sys.exit(1)
' "$proj/project.xcproj" "$target"
  fi
else
  xcrun xcodeproj setting set -P "$proj" --target "$target" MARKETING_VERSION "$2" >/dev/null
fi
