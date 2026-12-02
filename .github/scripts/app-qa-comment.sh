#!/usr/bin/env bash
# Posts or updates the one app QA comment on a pull request, found by its marker, so the comment
# moves from "running" to the final report without notifying anyone again.
#
# usage: app-qa-comment.sh <pr-number> <body-file>
set -euo pipefail

pr="$1"
body_file="$2"
marker='<!-- jetwhale-app-qa -->'
content="$(cat "$body_file")"
# GitHub refuses a comment over 65,536 characters; the run's artifact keeps the whole report.
[ "${#content}" -le 60000 ] || content="${content:0:60000}"$'\n\n… cut at GitHub\'s comment limit; the artifact has the whole report.'
body="$(printf '%s\n%s' "$marker" "$content")"

comment_id="$(gh api "repos/$GITHUB_REPOSITORY/issues/$pr/comments" --paginate \
  --jq ".[] | select(.user.login == \"github-actions[bot]\" and (.body | startswith(\"$marker\"))) | .id" | head -n 1)"

if [ -n "$comment_id" ]; then
  gh api --method PATCH "repos/$GITHUB_REPOSITORY/issues/comments/$comment_id" -f body="$body" > /dev/null
else
  gh api --method POST "repos/$GITHUB_REPOSITORY/issues/$pr/comments" -f body="$body" > /dev/null
fi
