#!/usr/bin/env bash
# Install and run the OpenTelemetry Collector (contrib) that ships Tomcat's access log to a Graylog
# OpenTelemetry (OTLP gRPC) input, with the config tomcat-access-log.yaml next to this script.
# Needs no root, no systemd and no package manager: works on any Linux server and in the bff container.
#
# Usage:
#   install-otelcol.sh install --graylog-url URL --tomcat-logs DIR [options]
#   install-otelcol.sh start | stop | restart | status [--home DIR]
#
# install: download otelcol-contrib (skipped if that version is installed), check its SHA-256
# checksum, write the config and its settings to the install directory and validate them.
#   --graylog-url URL     Graylog OpenTelemetry gRPC input, e.g. http://graylog:4317
#                         (http:// = plain text, https:// = TLS; no scheme = plain text;
#                         the port defaults to 4317)
#   --tomcat-logs DIR     Tomcat's log directory. A glob covers several Tomcats, but quote it:
#                         --tomcat-logs '/opt/services/*/tomcat/logs'
#   --version VERSION     otelcol-contrib version (default: 0.167.0)
#   --from-beginning      Ship existing access log lines too, not only new ones
#   --dry-run             Download and validate, print the settings, install nothing
#
# All commands:
#   --home DIR            Install directory (default: ~/otelcol)
#   -h, --help            Show this help
#
# start runs the collector in the background (pid file and log file in the install directory);
# without systemd, start it after a reboot with e.g. crontab -e:
#   @reboot $HOME/otelcol/install-otelcol.sh start
set -euo pipefail

OTELCOL_VERSION="0.167.0"
RELEASES="https://github.com/open-telemetry/opentelemetry-collector-releases/releases/download"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"

usage() { sed -n '2,/^set -euo/{/^set -euo/d;s/^# \{0,1\}//;p;}' "$0"; }
die() { echo "Error: $*" >&2; exit 1; }

[[ $# -gt 0 ]] || { usage >&2; exit 2; }
COMMAND="$1"
shift

HOME_DIR="$HOME/otelcol"
GRAYLOG_URL=""
TOMCAT_LOGS=""
START_AT="end"
DRY_RUN=false

while [[ $# -gt 0 ]]; do
  case "$1" in
    --graylog-url)    GRAYLOG_URL="${2:-}"; shift 2 ;;
    --tomcat-logs)    TOMCAT_LOGS="${2:-}"; shift 2 ;;
    --version)        OTELCOL_VERSION="${2#v}"; shift 2 ;;
    --from-beginning) START_AT="beginning"; shift ;;
    --dry-run)        DRY_RUN=true; shift ;;
    --home)           HOME_DIR="${2:-}"; shift 2 ;;
    -h|--help)        usage; exit 0 ;;
    *) usage >&2; die "unknown argument: $1" ;;
  esac
done

BIN="$HOME_DIR/bin/otelcol-contrib"
CONFIG="$HOME_DIR/tomcat-access-log.yaml"
SETTINGS="$HOME_DIR/otelcol.env"
PID_FILE="$HOME_DIR/otelcol.pid"
LOG_FILE="$HOME_DIR/otelcol.log"

# True if the process exists and is not a zombie. In a container, PID 1 (e.g. Tomcat) may never
# reap the stopped collector, which then stays as a zombie that kill -0 still finds.
is_alive() {
  kill -0 "$1" 2>/dev/null || return 1
  [[ -r "/proc/$1/stat" ]] || return 0
  [[ "$(awk '{print $3}' "/proc/$1/stat")" != "Z" ]]
}
is_running() { [[ -f "$PID_FILE" ]] && is_alive "$(cat "$PID_FILE")"; }

# The config reads its settings from environment variables; install stores them in $SETTINGS.
load_settings() {
  [[ -f "$SETTINGS" ]] || die "not installed in $HOME_DIR; run: $0 install ..."
  set -a; . "$SETTINGS"; set +a
}

do_install() {
  [[ -n "$GRAYLOG_URL" ]] || { usage >&2; die "--graylog-url is required"; }
  [[ -n "$TOMCAT_LOGS" ]] || { usage >&2; die "--tomcat-logs is required"; }
  [[ "$TOMCAT_LOGS" == /* ]] || die "--tomcat-logs must be an absolute path: '$TOMCAT_LOGS'"
  [[ "$OTELCOL_VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "invalid version: $OTELCOL_VERSION"
  [[ -f "$SCRIPT_DIR/tomcat-access-log.yaml" ]] || die "tomcat-access-log.yaml not found next to $0"

  case "$GRAYLOG_URL" in
    https://*) endpoint="${GRAYLOG_URL#https://}"; insecure=false ;;
    http://*)  endpoint="${GRAYLOG_URL#http://}";  insecure=true ;;
    *://*)     die "Graylog URL must use http:// or https://: $GRAYLOG_URL" ;;
    *)         endpoint="$GRAYLOG_URL";            insecure=true ;;
  esac
  endpoint="${endpoint%%/*}"
  [[ "$endpoint" == *:* ]] || endpoint="$endpoint:4317"

  case "$(uname -m)" in
    x86_64|amd64)  arch=amd64 ;;
    aarch64|arm64) arch=arm64 ;;
    *) die "unsupported architecture: $(uname -m)" ;;
  esac

  work="$(mktemp -d)"
  trap 'rm -rf "$work"' EXIT

  bin="$BIN"
  if [[ "$("$BIN" --version 2>/dev/null | awk '{print $NF}' || true)" == "$OTELCOL_VERSION" ]]; then
    echo "==> otelcol-contrib $OTELCOL_VERSION is already installed, skipping download"
  else
    command -v curl >/dev/null || die "curl is required"
    tarball="otelcol-contrib_${OTELCOL_VERSION}_linux_${arch}.tar.gz"
    echo "==> Downloading $tarball"
    curl -fsSL -o "$work/$tarball" "$RELEASES/v$OTELCOL_VERSION/$tarball" \
      || die "download failed: $RELEASES/v$OTELCOL_VERSION/$tarball"
    curl -fsSL -o "$work/$tarball.sha256" "$RELEASES/v$OTELCOL_VERSION/$tarball.sha256" \
      || die "checksum download failed"
    echo "==> Verifying SHA-256 checksum"
    expected="$(awk '{print $1}' "$work/$tarball.sha256")"
    actual="$(sha256sum "$work/$tarball" | awk '{print $1}')"
    [[ -n "$expected" && "$expected" == "$actual" ]] || die "checksum mismatch, aborting"
    tar -xzf "$work/$tarball" -C "$work" otelcol-contrib
    bin="$work/otelcol-contrib"
  fi

  {
    echo "# Written by install-otelcol.sh on $(date -u +%FT%TZ). Re-run install to change it."
    printf 'TOMCAT_LOGS_DIR=%q\n' "$TOMCAT_LOGS"
    printf 'GRAYLOG_OTLP_ENDPOINT=%q\n' "$endpoint"
    printf 'GRAYLOG_OTLP_INSECURE=%q\n' "$insecure"
    printf 'OTELCOL_START_AT=%q\n' "$START_AT"
    printf 'OTELCOL_STORAGE_DIR=%q\n' "$HOME_DIR/storage"
  } > "$work/otelcol.env"

  echo "==> Validating config"
  (set -a; . "$work/otelcol.env"; set +a
   "$bin" validate --config="$SCRIPT_DIR/tomcat-access-log.yaml") || die "config is invalid"

  if [[ $DRY_RUN == true ]]; then
    echo "==> Dry run: settings that would be written to $SETTINGS"
    cat "$work/otelcol.env"
    return
  fi

  echo "==> Installing in $HOME_DIR"
  mkdir -p "$HOME_DIR/bin" "$HOME_DIR/storage"
  [[ "$bin" == "$BIN" ]] || install -m 0755 "$bin" "$BIN"
  install -m 0644 "$SCRIPT_DIR/tomcat-access-log.yaml" "$CONFIG"
  install -m 0644 "$work/otelcol.env" "$SETTINGS"
  # The installed copy runs start/stop/status, wherever the original came from.
  [[ "$SCRIPT_DIR" -ef "$HOME_DIR" ]] || install -m 0755 "$0" "$HOME_DIR/install-otelcol.sh"
  echo
  echo "Done. Start it with: $HOME_DIR/install-otelcol.sh start --home $HOME_DIR"
  if is_running; then echo "It is running now: restart it to use the new settings."; fi
}

do_start() {
  load_settings
  if is_running; then
    echo "otelcol-contrib is already running (pid $(cat "$PID_FILE"))."
    return
  fi
  nohup "$BIN" --config="$CONFIG" >>"$LOG_FILE" 2>&1 &
  echo "$!" > "$PID_FILE"
  sleep 2
  is_running || { tail -n 20 "$LOG_FILE" >&2; die "otelcol-contrib did not start, see $LOG_FILE"; }
  echo "otelcol-contrib started (pid $(cat "$PID_FILE")): $TOMCAT_LOGS_DIR -> $GRAYLOG_OTLP_ENDPOINT. Log: $LOG_FILE"
}

do_stop() {
  if ! is_running; then
    echo "otelcol-contrib is not running."
    rm -f "$PID_FILE"
    return
  fi
  pid="$(cat "$PID_FILE")"
  kill "$pid"
  for _ in $(seq 1 20); do
    is_alive "$pid" || break
    sleep 0.5
  done
  ! is_alive "$pid" || die "otelcol-contrib (pid $pid) did not stop"
  rm -f "$PID_FILE"
  echo "otelcol-contrib stopped."
}

case "$COMMAND" in
  install) do_install ;;
  start)   do_start ;;
  stop)    do_stop ;;
  restart) do_stop; do_start ;;
  status)
    if is_running; then echo "otelcol-contrib is running (pid $(cat "$PID_FILE"))."
    else echo "otelcol-contrib is not running."; exit 1; fi ;;
  -h|--help) usage ;;
  *) usage >&2; die "unknown command: $COMMAND" ;;
esac
