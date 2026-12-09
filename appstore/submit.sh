#!/bin/sh
set -eu

usage="usage: appstore/submit.sh ios|macos VERSION"
platform=${1:?$usage}
version=${2:?$usage}
dir=$(cd "$(dirname "$0")" && pwd)
root=$(dirname "$dir")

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

[ "$("$root/scripts/version.sh" "$platform")" = "$version" ] || {
  echo "the $platform MARKETING_VERSION is not $version" >&2
  exit 1
}

commit=$(git -C "$root" rev-parse HEAD)

run_of_commit() {
  asc xcode-cloud build-runs --workflow-id "$workflow" --sort -number --limit 20 --output json 2>/dev/null |
    tr -d '\000-\037' |
    jq -c --arg c "$commit" 'first(.data[] | select(.attributes.sourceCommit.commitSha == $c)) // empty'
}

start_build() {
  for _ in $(seq 10); do
    asc xcode-cloud run --workflow-id "$workflow" --branch "$platform-v$version" >/dev/null && return
    sleep 30
  done
  echo "could not start an Xcode Cloud build of $platform-v$version" >&2
  return 1
}

case $(run_of_commit | jq -r '.attributes.completionStatus // "RUNNING"') in
  ""|FAILED|ERRORED|CANCELED|SKIPPED) start_build ;;
esac

build=""
for _ in $(seq 180); do
  run=$(run_of_commit)
  case $(echo "$run" | jq -r '.attributes.completionStatus // "RUNNING"') in
    SUCCEEDED)
      build=$(asc xcode-cloud build-runs builds --run-id "$(echo "$run" | jq -r .id)" --output json 2>/dev/null | jq -r '.data[0].id // empty')
      [ -n "$build" ] && break ;;
    FAILED|ERRORED|CANCELED|SKIPPED)
      echo "Xcode Cloud's run of $commit failed. Restart it in Xcode Cloud and this picks it up." ;;
  esac
  sleep 60
done

[ -n "$build" ] || { echo "no Xcode Cloud build of $commit" >&2; exit 1; }
asc builds wait --build-id "$build" --timeout 60m --fail-on-invalid

unreleased='["PREPARE_FOR_SUBMISSION","REJECTED","METADATA_REJECTED","INVALID_BINARY","DEVELOPER_REJECTED","READY_FOR_REVIEW","WAITING_FOR_REVIEW","IN_REVIEW","WAITING_FOR_EXPORT_COMPLIANCE"]'
versions=$(asc versions list --platform "$asc_platform" --output json)
pending=$(echo "$versions" | jq -c --argjson u "$unreleased" 'first(.data[] | select(.attributes.appVersionState as $s | $u | index($s))) // empty')

if [ -z "$pending" ]; then
  asc versions create --version "$version" --platform "$asc_platform" >/dev/null
  versions=$(asc versions list --platform "$asc_platform" --output json)
  pending=$(echo "$versions" | jq -c --argjson u "$unreleased" 'first(.data[] | select(.attributes.appVersionState as $s | $u | index($s))) // empty')
fi

version_id=$(echo "$pending" | jq -r .id)
asc versions attach-build --version-id "$version_id" --build "$build" >/dev/null
asc submit create --app "$ASC_APP_ID" --version "$version" --platform "$asc_platform" --build "$build" --confirm >/dev/null
echo "Submitted $platform $version (build $build)"
