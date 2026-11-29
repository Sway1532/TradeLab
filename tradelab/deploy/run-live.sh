#!/usr/bin/env bash
# Keeps the live runner up on Mac or Linux: restarts it 15 seconds after any exit.
# Usage: copy deploy/live.env.example to deploy/live.env, fill it in, then: bash deploy/run-live.sh
set -u
cd "$(dirname "$0")/.."
set -a; . deploy/live.env; set +a
while true; do
  java -jar tradelab.jar live $TRADELAB_ARGS
  echo "$(date) runner exited; restarting in 15 seconds (Ctrl+C twice to stop)"
  sleep 15
done
