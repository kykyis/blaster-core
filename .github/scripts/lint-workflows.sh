#!/usr/bin/env bash
set -euo pipefail

summary() {
    if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
        printf '\n- Workflow lint %s\n' "$1" >> "$GITHUB_STEP_SUMMARY"
    fi
}

if [[ -n "${1:-}" ]]; then
    base=$1
    if [[ ! "$base" =~ ^[0-9a-f]{40}$ ]]; then
        echo "Expected a full base commit SHA" >&2
        exit 2
    fi
    # A new branch or unavailable base must lint all workflow files.
    if git cat-file -e "$base^{commit}" 2>/dev/null && git diff --quiet "$base" HEAD -- \
        .github/workflows .github/actionlint.yaml .github/actionlint.yml .github/scripts/lint-workflows.sh; then
        echo 'Workflow lint is not applicable because the workflow files and lint configuration are unchanged.'
        summary 'not applicable (workflow files and lint configuration unchanged).'
        exit 0
    fi
fi

case "$(uname -s):$(uname -m)" in
    Linux:x86_64) platform=linux_amd64; digest=8aca8db96f1b94770f1b0d72b6dddcb1ebb8123cb3712530b08cc387b349a3d8 ;;
    Darwin:arm64) platform=darwin_arm64; digest=aba9ced2dee8d27fecca3dc7feb1a7f9a52caefa1eb46f3271ea66b6e0e6953f ;;
    Darwin:x86_64) platform=darwin_amd64; digest=5b44c3bc2255115c9b69e30efc0fecdf498fdb63c5d58e17084fd5f16324c644 ;;
    *) echo 'Run workflow lint on Linux x64 or macOS.' >&2; exit 2 ;;
esac
version=1.7.12
scratch=$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/blaster-actionlint.XXXXXX")
trap 'rm -rf -- "$scratch"' EXIT
archive="$scratch/actionlint.tar.gz"
curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' --retry 2 \
    "https://github.com/rhysd/actionlint/releases/download/v${version}/actionlint_${version}_${platform}.tar.gz" \
    --output "$archive"
printf '%s  %s\n' "$digest" "$archive" | shasum -a 256 -c -
tar -xzf "$archive" -C "$scratch" actionlint
if "$scratch/actionlint" -shellcheck= -pyflakes=; then
    summary "passed (actionlint ${version})."
else
    summary "failed (actionlint ${version}; see the lint step for locations)."
    exit 1
fi
