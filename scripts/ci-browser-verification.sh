#!/usr/bin/env bash
set -euo pipefail

export CHUNKKEEL_ADMIN_PASSWORD="$(openssl rand -hex 24)"
export CHUNKKEEL_CLIENT_PASSWORD="$(openssl rand -hex 24)"
export CHUNKKEEL_PASSWORD="$CHUNKKEEL_ADMIN_PASSWORD"
export CHUNKKEEL_DATA="$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/chunkkeel-browser.XXXXXX")"
export CHUNKKEEL_PORT=8080

java -jar target/chunkkeel-0.1.0.jar > target/browser-server.log 2>&1 &
server_pid=$!
trap 'kill "$server_pid" 2>/dev/null || true' EXIT
for attempt in $(seq 1 30); do
    if curl -fsS http://127.0.0.1:8080/health >/dev/null; then
        break
    fi
    sleep 2
done
curl -fsS http://127.0.0.1:8080/health

export CHUNKKEEL_LIFECYCLE=true
export CHUNKKEEL_OPERATIONS=true
export CHUNKKEEL_BRANCH_COVERAGE=true
export CHUNKKEEL_SCREENSHOTS=test-results/browser-operator
npm run test:browser
sleep 60

export CHUNKKEEL_USER=client
export CHUNKKEEL_PASSWORD="$CHUNKKEEL_CLIENT_PASSWORD"
export CHUNKKEEL_OPERATIONS=false
export CHUNKKEEL_SCREENSHOTS=test-results/browser-client
npm run test:browser
