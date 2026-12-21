#!/usr/bin/env bash
#================================================================
# HEADER
#================================================================
#% SYNOPSIS
#+    ${SCRIPT_NAME} install --graylog-url URL --tomcat-logs DIR [options]
#+    ${SCRIPT_NAME} start | stop | restart | status [--home DIR]
#+    ${SCRIPT_NAME} [-hv]
#%
#% DESCRIPTION
#%    Install and run the OpenTelemetry Collector (contrib) that ships Tomcat's access log
#%    to a Graylog OpenTelemetry (OTLP gRPC) input, with the config tomcat-access-log.yaml
#%    next to this script. Needs no root, no systemd and no package manager: works on any
#%    Linux server and in the Tomcat containers (Dockerfile stage tomcat-otel).
#%
#% COMMANDS
#%    install                       Download otelcol-contrib (skipped if that version is
#%                                  installed), check its SHA-256 checksum, write the config
#%                                  and its settings to the install directory, validate them
#%    start                         Run the collector in the background (pid file and log
#%                                  file in the install directory)
#%    stop                          Stop the collector
#%    restart                       stop, then start
#%    status                        Exit 0 if the collector is running, 1 if not
#%
#% OPTIONS
#%    --graylog-url URL             install: Graylog OpenTelemetry gRPC input, e.g.
#%                                  http://graylog:4317 (http:// = plain text, https:// = TLS,
#%                                  no scheme = plain text; the port defaults to 4317)
#%    --tomcat-logs DIR             install: Tomcat's log directory. A glob covers several
#%                                  Tomcats, but quote it: '/opt/services/*/tomcat/logs'
#%    --otelcol-version VERSION     install: otelcol-contrib version (default: 0.167.0)
#%    --from-beginning              install: ship existing access log lines too, not only new ones
#%    --dry-run                     install: download and validate, print the settings,
#%                                  install nothing
#%    --home DIR                    Install directory (default: ~/otelcol)
#%    -h, --help                    Print this help
#%    -v, --version                 Print script information
#%
#% EXAMPLES
#%    ${SCRIPT_NAME} install --graylog-url http://graylog:4317 --tomcat-logs /usr/local/tomcat/logs
#%    ~/otelcol/${SCRIPT_NAME} start
#%
#%    Without systemd, start it after a reboot with e.g. crontab -e:
#%    @reboot $HOME/otelcol/${SCRIPT_NAME} start
#%
#================================================================
#- IMPLEMENTATION
#-    version         ${SCRIPT_NAME} 1.0.0
#-    author          Martin Løbger
#-    license         Apache License 2.0
#-
#================================================================
#  HISTORY
#     2026/12/14 : Martin Løbger : Script creation
#
#================================================================
#  DEBUG OPTION
#    set -n  # Uncomment to check your syntax, without execution.
#    set -x  # Uncomment to debug this shell script
#
#================================================================
# END_OF_HEADER
#================================================================

set -euo pipefail

  #== needed variables ==#
SCRIPT_HEADSIZE=$(head -200 "${0}" | grep -n "^# END_OF_HEADER" | cut -f1 -d:)
SCRIPT_NAME="$(basename "${0}")"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"

  #== usage functions ==#
usage() {
  printf "Usage: "; head -"${SCRIPT_HEADSIZE:-99}" "${0}" | grep -e "^#+" | sed -e "s/^#+[ ]*//g" -e "s/\${SCRIPT_NAME}/${SCRIPT_NAME}/g"
}

usagefull() {
  head -"${SCRIPT_HEADSIZE:-99}" "${0}" | grep -e "^#[%+-]" | sed -e "s/^#[%+-]//g" -e "s/\${SCRIPT_NAME}/${SCRIPT_NAME}/g"
}

scriptinfo() {
  head -"${SCRIPT_HEADSIZE:-99}" "${0}" | grep -e "^#-" | sed -e "s/^#-//g" -e "s/\${SCRIPT_NAME}/${SCRIPT_NAME}/g"
}

die() {
  local message="$1"
  echo "Error: $message" >&2
  exit 1
}

usage_error() {
  local message="$1"
  usage >&2
  die "$message"
}

OTELCOL_VERSION="0.167.0"
RELEASES="https://github.com/open-telemetry/opentelemetry-collector-releases/releases/download"
# Temporary directory of install, removed when the script exits. Global, because the EXIT trap
# runs after do_install has returned.
WORK_DIR=""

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
    # --option=value: split into --option value and look at it again
    --*=*)
      option="$1"
      shift
      set -- "${option%%=*}" "${option#*=}" "$@"
      ;;
    --graylog-url | --tomcat-logs | --otelcol-version | --home)
      [[ $# -ge 2 ]] || usage_error "$1 needs a value"
      case "$1" in
        --graylog-url)     GRAYLOG_URL="$2" ;;
        --tomcat-logs)     TOMCAT_LOGS="$2" ;;
        --otelcol-version) OTELCOL_VERSION="${2#v}" ;;
        --home)            HOME_DIR="$2" ;;
      esac
      shift 2
      ;;
    --from-beginning) START_AT="beginning"; shift ;;
    --dry-run)        DRY_RUN=true; shift ;;
    -h | --help)      usagefull; exit 0 ;;
    -v | --version)   scriptinfo; exit 0 ;;
    *) usage_error "unknown argument: $1" ;;
  esac
done

BIN="$HOME_DIR/bin/otelcol-contrib"
CONFIG="$HOME_DIR/tomcat-access-log.yaml"
SETTINGS="$HOME_DIR/otelcol.env"
PID_FILE="$HOME_DIR/otelcol.pid"
LOG_FILE="$HOME_DIR/otelcol.log"

# True if the process exists and is not a zombie. In a container, PID 1 (e.g. Tomcat) may never
# reap the stopped collector, which then stays as a zombie that kill -0 still finds.
#   pid
is_alive() {
  local pid="$1"
  kill -0 "$pid" 2>/dev/null || return 1
  [[ -r "/proc/$pid/stat" ]] || return 0
  [[ "$(awk '{print $3}' "/proc/$pid/stat")" != "Z" ]]
}

is_running() {
  [[ -f "$PID_FILE" ]] && is_alive "$(cat "$PID_FILE")"
}

# The config reads its settings from environment variables; install stores them in $SETTINGS.
load_settings() {
  [[ -f "$SETTINGS" ]] || die "not installed in $HOME_DIR; run: $0 install ..."
  set -a; . "$SETTINGS"; set +a
}

do_install() {
  local endpoint insecure arch bin tarball expected actual
  [[ -n "$GRAYLOG_URL" ]] || usage_error "--graylog-url is required"
  [[ -n "$TOMCAT_LOGS" ]] || usage_error "--tomcat-logs is required"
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
    x86_64 | amd64)  arch=amd64 ;;
    aarch64 | arm64) arch=arm64 ;;
    *) die "unsupported architecture: $(uname -m)" ;;
  esac

  WORK_DIR="$(mktemp -d)"
  trap 'rm -rf "$WORK_DIR"' EXIT

  bin="$BIN"
  if [[ "$("$BIN" --version 2>/dev/null | awk '{print $NF}' || true)" == "$OTELCOL_VERSION" ]]; then
    echo "==> otelcol-contrib $OTELCOL_VERSION is already installed, skipping download"
  else
    command -v curl >/dev/null || die "curl is required"
    tarball="otelcol-contrib_${OTELCOL_VERSION}_linux_${arch}.tar.gz"
    echo "==> Downloading $tarball"
    curl -fsSL -o "$WORK_DIR/$tarball" "$RELEASES/v$OTELCOL_VERSION/$tarball" \
      || die "download failed: $RELEASES/v$OTELCOL_VERSION/$tarball"
    curl -fsSL -o "$WORK_DIR/$tarball.sha256" "$RELEASES/v$OTELCOL_VERSION/$tarball.sha256" \
      || die "checksum download failed"
    echo "==> Verifying SHA-256 checksum"
    expected="$(awk '{print $1}' "$WORK_DIR/$tarball.sha256")"
    actual="$(sha256sum "$WORK_DIR/$tarball" | awk '{print $1}')"
    [[ -n "$expected" && "$expected" == "$actual" ]] || die "checksum mismatch, aborting"
    tar -xzf "$WORK_DIR/$tarball" -C "$WORK_DIR" otelcol-contrib
    bin="$WORK_DIR/otelcol-contrib"
  fi

  {
    echo "# Written by ${SCRIPT_NAME} on $(date -u +%FT%TZ). Re-run install to change it."
    printf 'TOMCAT_LOGS_DIR=%q\n' "$TOMCAT_LOGS"
    printf 'GRAYLOG_OTLP_ENDPOINT=%q\n' "$endpoint"
    printf 'GRAYLOG_OTLP_INSECURE=%q\n' "$insecure"
    printf 'OTELCOL_START_AT=%q\n' "$START_AT"
    printf 'OTELCOL_STORAGE_DIR=%q\n' "$HOME_DIR/storage"
  } > "$WORK_DIR/otelcol.env"

  echo "==> Validating config"
  (set -a; . "$WORK_DIR/otelcol.env"; set +a
   "$bin" validate --config="$SCRIPT_DIR/tomcat-access-log.yaml") || die "config is invalid"

  if [[ $DRY_RUN == true ]]; then
    echo "==> Dry run: settings that would be written to $SETTINGS"
    cat "$WORK_DIR/otelcol.env"
    return
  fi

  echo "==> Installing in $HOME_DIR"
  mkdir -p "$HOME_DIR/bin" "$HOME_DIR/storage"
  [[ "$bin" == "$BIN" ]] || install -m 0755 "$bin" "$BIN"
  install -m 0644 "$SCRIPT_DIR/tomcat-access-log.yaml" "$CONFIG"
  install -m 0644 "$WORK_DIR/otelcol.env" "$SETTINGS"
  # The installed copy runs start/stop/status, wherever the original came from.
  [[ "$SCRIPT_DIR" -ef "$HOME_DIR" ]] || install -m 0755 "$0" "$HOME_DIR/${SCRIPT_NAME}"
  echo
  echo "Done. Start it with: $HOME_DIR/${SCRIPT_NAME} start --home $HOME_DIR"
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
  local pid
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

do_status() {
  if ! is_running; then
    echo "otelcol-contrib is not running."
    exit 1
  fi
  echo "otelcol-contrib is running (pid $(cat "$PID_FILE"))."
}

case "$COMMAND" in
  install)        do_install ;;
  start)          do_start ;;
  stop)           do_stop ;;
  restart)        do_stop; do_start ;;
  status)         do_status ;;
  -h | --help)    usagefull ;;
  -v | --version) scriptinfo ;;
  *) usage_error "unknown command: $COMMAND" ;;
esac
