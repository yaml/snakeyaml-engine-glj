#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail

java_bin=$1
clojure_bin=$2
input=$3
samples=${SAMPLES:-9}
warmups=${WARMUPS:-3}

run_one() {
  local engine=$1
  local binary=$2
  local phase=$3
  local sample=$4
  local start end elapsed

  start=$(perl -MTime::HiRes=time -e 'printf "%.9f", time')
  "$binary" --compile "$input" >/dev/null
  end=$(perl -MTime::HiRes=time -e 'printf "%.9f", time')
  elapsed=$(perl -e \
    'printf "%.3f", 1000 * ($ARGV[1] - $ARGV[0])' "$start" "$end")
  printf '%s\t%s\t%s\t%s\n' "$engine" "$phase" "$sample" "$elapsed"
}

printf 'engine\tphase\tsample\tmilliseconds\n'
for engine in java-snake clojure-port; do
  if [[ $engine == java-snake ]]; then
    binary=$java_bin
  else
    binary=$clojure_bin
  fi
  for sample in $(seq 1 "$warmups"); do
    run_one "$engine" "$binary" warmup "$sample"
  done
  for sample in $(seq 1 "$samples"); do
    run_one "$engine" "$binary" measured "$sample"
  done
done
