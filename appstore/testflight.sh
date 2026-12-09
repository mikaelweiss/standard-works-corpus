#!/bin/sh
set -eu

usage="usage: appstore/testflight.sh ios|macos [VERSION]"
platform=${1:?$usage}
version=${2:-}
root=$(cd "$(dirname "$0")/.." && pwd)

: "${ASC_APP_ID:?Set ASC_APP_ID to the App Store Connect app ID}"

case $platform in
  ios)
    asc_platform=IOS
    workflow=${ASC_IOS_WORKFLOW_ID:?Set ASC_IOS_WORKFLOW_ID} ;;
  macos)
    asc_platform=MAC_OS
    workflow=${ASC_MACOS_WORKFLOW_ID:?Set ASC_MACOS_WORKFLOW_ID} ;;
  *) echo "$usage" >&2; exit 1 ;;
esac

editable='["PREPARE_FOR_SUBMISSION","DEVELOPER_REJECTED","REJECTED","METADATA_REJECTED","INVALID_BINARY"]'
in_review='["READY_FOR_REVIEW","WAITING_FOR_REVIEW","IN_REVIEW","WAITING_FOR_EXPORT_COMPLIANCE"]'

versions=$(asc versions list --platform "$asc_platform" --output json)

version_in() {
  echo "$versions" | jq -r --argjson states "$1" \
    'first(.data[] | select(.attributes.appVersionState as $s | $states | index($s)) | .attributes.versionString) // empty'
}

reviewing=$(version_in "$in_review")
if [ -n "$reviewing" ]; then
  echo "$platform $reviewing is submitted for review. TestFlight builds wait until Apple approves it." >&2
  exit 1
fi

open=$(version_in "$editable")
if [ -z "$open" ]; then
  [ -n "$version" ] || { echo "testflight: new"; exit; }
  asc versions create --version "$version" --platform "$asc_platform" >/dev/null
  open=$version
fi

if [ "$("$root/scripts/version.sh" "$platform")" != "$open" ]; then
  echo "testflight: version $open"
  exit
fi

asc xcode-cloud run --workflow-id "$workflow" --branch main --wait --poll-interval 30s --timeout 1h >/dev/null
echo "testflight: built $open"
