#!/usr/bin/env bash
# P4·P5·P6·P7 부하 시험을 차례로 돌린다: 시나리오마다 1분 예열(결과 버림) → 본 시험 2회.
# 결과: perf/results/<id>_run<N>_summary.json, _console.txt, _monitor.csv
set -u
export PATH="$PATH:/c/Program Files/k6"
cd "$(dirname "$0")/k6"
R=../results
mkdir -p "$R"

run() { # run <id> <script> [k6 -e 옵션...]
  local id=$1 script=$2; shift 2
  echo "=== $(date +%T) $id 예열"
  k6 run -q -e WARMUP=1 "$@" "$script" > "$R/${id}_warmup_console.txt" 2>&1
  for n in 1 2; do
    echo "=== $(date +%T) $id 본 시험 $n"
    local stop="$R/.monitor_stop"
    rm -f "$stop"
    powershell -NoProfile -ExecutionPolicy Bypass -File ../monitor.ps1 -Out "$R/${id}_run${n}_monitor.csv" -Stop "$stop" &
    local mon=$!
    k6 run --summary-export "$R/${id}_run${n}_summary.json" "$@" "$script" > "$R/${id}_run${n}_console.txt" 2>&1
    echo "    k6 종료 코드 $?"
    touch "$stop"; wait $mon; rm -f "$stop"
  done
}

only=${1:-all}
[[ $only == all || $only == p4 ]] && run p4 p4_recommend.js
[[ $only == all || $only == p4one ]] && { echo "=== $(date +%T) p4 한 회의 집중 (1회)";
  k6 run --summary-export "$R/p4_one_meeting_summary.json" -e ONE_MEETING=1 p4_recommend.js > "$R/p4_one_meeting_console.txt" 2>&1; }
[[ $only == all || $only == p5 ]] && run p5 p5_context.js
[[ $only == all || $only == p6 ]] && run p6 p6_mixed.js
[[ $only == all || $only == p7 ]] && run p7 p7_search.js
echo "=== $(date +%T) 끝"
