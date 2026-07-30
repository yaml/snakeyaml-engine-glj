#!/usr/bin/env bash
# Copyright 2026 The snakeyaml-engine-clj Contributors
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
check=$root/util/release-check
state=$root/util/release-state
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT

current_version=$(
  sed -n \
    's/^(defproject org\.yamlstar\/snakeyaml-engine "\([^"]*\)".*/\1/p' \
    "$root/project.clj"
)
IFS=. read -r major minor patch <<<"$current_version"
release_version="$major.$minor.$((patch + 1))"

setup_repo() {
  local name=$1
  local bare=$tmp/$name.git
  local repo=$tmp/$name
  git init --quiet --bare "$bare"
  git init --quiet --initial-branch=main "$repo"
  git -C "$repo" config user.name 'Release Test'
  git -C "$repo" config user.email release-test@example.com
  cp "$root/project.clj" "$repo/project.clj"
  git -C "$repo" add project.clj
  git -C "$repo" commit --quiet -m Initial
  git -C "$repo" remote add origin "$bare"
  git -C "$repo" push --quiet --set-upstream origin main
  printf '%s\n' "$repo"
}

run_check() {
  local repo=$1
  local version=$release_version
  if (( $# > 1 )); then
    version=$2
  fi
  (
    cd "$repo"
    CLOJARS_USERNAME=test CLOJARS_PASSWORD=test \
      bash "$check" "$version"
  )
}

expect_failure() {
  local name=$1
  shift
  if "$@" >/dev/null 2>&1; then
    printf 'expected failure: %s\n' "$name" >&2
    exit 1
  fi
}

repo=$(setup_repo success)
run_check "$repo" >/dev/null

expect_failure malformed run_check "$repo" 0.1
expect_failure snapshot run_check "$repo" 0.1.1-SNAPSHOT
expect_failure missing-version run_check "$repo" ''
expect_failure missing-credentials \
  bash -c "cd '$repo' && bash '$check' 0.1.1"

repo=$(setup_repo no-name)
git -C "$repo" config --unset user.name
expect_failure missing-name run_check "$repo"

repo=$(setup_repo dirty)
touch "$repo/untracked"
expect_failure dirty run_check "$repo"

repo=$(setup_repo branch)
git -C "$repo" switch --quiet -c work
expect_failure wrong-branch run_check "$repo"

repo=$(setup_repo no-origin)
git -C "$repo" remote remove origin
expect_failure missing-origin run_check "$repo"

repo=$(setup_repo ahead)
printf 'ahead\n' >"$repo/ahead"
git -C "$repo" add ahead
git -C "$repo" commit --quiet -m Ahead
expect_failure unsynced-main run_check "$repo"

repo=$(setup_repo local-tag)
git -C "$repo" tag "v$release_version"
expect_failure local-tag run_check "$repo"

repo=$(setup_repo remote-tag)
git -C "$repo" tag "v$release_version"
git -C "$repo" push --quiet origin "v$release_version"
git -C "$repo" tag --delete "v$release_version" >/dev/null
expect_failure remote-tag run_check "$repo"

repo=$(setup_repo already-version)
sed -i \
  "1s/\"$current_version\"/\"$release_version\"/" \
  "$repo/project.clj"
git -C "$repo" add project.clj
git -C "$repo" commit --quiet -m "Already $release_version"
git -C "$repo" push --quiet origin main
expect_failure already-version run_check "$repo"

repo=$(setup_repo release-state)
sed -i \
  "1s/\"$current_version\"/\"$release_version\"/" \
  "$repo/project.clj"
git -C "$repo" add project.clj
git -C "$repo" commit --quiet -m "Release $release_version"
(cd "$repo" && bash "$state" "$release_version") >/dev/null
touch "$repo/dirty"
expect_failure dirty-release-state \
  bash -c "cd '$repo' && bash '$state' '$release_version'"

repo=$(setup_repo extra-release-file)
sed -i \
  "1s/\"$current_version\"/\"$release_version\"/" \
  "$repo/project.clj"
printf 'unexpected\n' >"$repo/extra"
git -C "$repo" add project.clj extra
git -C "$repo" commit --quiet -m "Release $release_version"
expect_failure extra-release-file \
  bash -c "cd '$repo' && bash '$state' '$release_version'"

printf 'release workflow tests passed\n'
