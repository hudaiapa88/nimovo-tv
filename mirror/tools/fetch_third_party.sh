#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (c) 2026 Apadev
#
# Fetches the pinned sources listed in third_party/VERSIONS (shallow, one commit each) into
# third_party/<name>. Idempotent: a checkout already at its pin is left alone. In a git clone
# of this repository use `git -c core.autocrlf=false submodule update --init --depth 1` instead
# (same pins); this
# script is for a source archive without git metadata.
#   mirror/tools/fetch_third_party.sh
set -euo pipefail
MODULE="$(cd "$(dirname "$0")/.." && pwd)"
cd "$MODULE/third_party"
grep -v '^\s*#' VERSIONS | while read -r name url ref _; do
  [[ -n "${name:-}" ]] || continue
  if [[ -e "$name/.git" ]]; then
    have="$(git -C "$name" rev-parse HEAD)"
    want="$(git -C "$name" rev-parse -q --verify "$ref^{commit}" 2>/dev/null || echo "$ref")"
    if [[ "$have" == "$want" ]]; then echo "$name: at $ref"; continue; fi
  else
    git init -q "$name"
    git -C "$name" config core.autocrlf false
    git -C "$name" remote add origin "$url"
  fi
  echo "$name: fetching $ref"
  if [[ "$ref" =~ ^[0-9a-f]{40}$ ]]; then
    git -C "$name" fetch -q --depth 1 origin "$ref"
  else
    git -C "$name" fetch -q --depth 1 origin "refs/tags/$ref:refs/tags/$ref"
  fi
  git -C "$name" -c advice.detachedHead=false checkout -q FETCH_HEAD
  echo "$name: $(git -C "$name" rev-parse HEAD)"
done
