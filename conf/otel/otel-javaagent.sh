#!/usr/bin/env bash
#================================================================
# HEADER
#================================================================
#% SYNOPSIS
#+    ${SCRIPT_NAME} install --catalina-base DIR --graylog-url URL --service-name NAME [options]
#+    ${SCRIPT_NAME} uninstall --catalina-base DIR
#+    ${SCRIPT_NAME} [-hv]
#%
#% DESCRIPTION
#%    Install the OpenTelemetry Java agent in a Tomcat, so the Tomcat's logs go to a Graylog
#%    OpenTelemetry (OTLP gRPC) input. Needs no root and no package manager: works on any
#%    Linux server and in the Tomcat containers (Dockerfile stage tomcat-otel).
#%    The agent is attached through Tomcat's bin/setenv.sh, which catalina.sh reads at startup:
#%    the script writes bin/setenv-otel.sh and adds one line to bin/setenv.sh that reads it
#%    (setenv.sh is created if it does not exist). Restart Tomcat afterwards.
#%    The settings are defaults: OTEL_* variables already set in Tomcat's environment win.
#%    One agent serves the whole JVM, so all webapps in one Tomcat share its service name.
#%
#% COMMANDS
#%    install                       Download the agent (skipped if that version is installed),
#%                                  check its SHA-256 checksum and attach it to the Tomcat
#%    uninstall                     Detach the agent from the Tomcat (the jar is kept)
#%
#% OPTIONS
#%    --catalina-base DIR           Required: the Tomcat's CATALINA_BASE (the directory with bin/,
#%                                  conf/ and logs/)
#%    --graylog-url URL             install, required: Graylog OpenTelemetry gRPC input, e.g.
#%                                  http://graylog:4317 (http:// = plain text, https:// = TLS;
#%                                  no scheme = plain text; the port defaults to 4317)
#%    --service-name NAME           install, required: service.name of the logs, e.g. bff
#%    --service-version VERSION     install: service.version of the logs
#%    --environment NAME            install: deployment.environment.name of the logs, e.g. devel
#%    --javaagent-version VERSION   install: agent version (default: 2.33.1)
#%    --home DIR                    install: directory for the agent jar (default: ~/otel)
#%    --dry-run                     install: download and check, print the settings, change
#%                                  nothing
#%    -h, --help                    Print this help
#%    -v, --version                 Print script information
#%
#% EXAMPLES
#%    ${SCRIPT_NAME} install --catalina-base ~/services/tomcat \
#%        --graylog-url http://graylog.example.org:4317 --service-name ds-devel01 --environment devel
#%
#================================================================
#- IMPLEMENTATION
#-    version         ${SCRIPT_NAME} 1.0.0
#-    author          Martin Løbger
#-    license         Apache License 2.0
#-
#================================================================
#  HISTORY
#     2026/12/15 : Martin Løbger : Script creation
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

JAVAAGENT_VERSION="2.33.1"
MAVEN_CENTRAL="https://repo1.maven.org/maven2/io/opentelemetry/javaagent/opentelemetry-javaagent"
# The line added to setenv.sh. install and uninstall find it by SETENV_MATCH, without the comment,
# so lines added by an earlier version of this script (named install-otel-javaagent.sh) count too.
SETENV_MATCH='. "$CATALINA_BASE/bin/setenv-otel.sh"'
SETENV_LINE="$SETENV_MATCH # OpenTelemetry Java agent, added by otel-javaagent.sh"
# Temporary directory of install, removed when the script exits. Global, because the EXIT trap
# runs after do_install has returned.
WORK_DIR=""

[[ $# -gt 0 ]] || { usage >&2; exit 2; }
COMMAND="$1"
shift

HOME_DIR="$HOME/otel"
CATALINA_BASE_DIR=""
GRAYLOG_URL=""
SERVICE_NAME=""
SERVICE_VERSION=""
ENVIRONMENT=""
DRY_RUN=false

while [[ $# -gt 0 ]]; do
  case "$1" in
    # --option=value: split into --option value and look at it again
    --*=*)
      option="$1"
      shift
      set -- "${option%%=*}" "${option#*=}" "$@"
      ;;
    --catalina-base | --graylog-url | --service-name | --service-version | --environment | --javaagent-version | --home)
      [[ $# -ge 2 ]] || usage_error "$1 needs a value"
      case "$1" in
        --catalina-base)     CATALINA_BASE_DIR="$2" ;;
        --graylog-url)       GRAYLOG_URL="$2" ;;
        --service-name)      SERVICE_NAME="$2" ;;
        --service-version)   SERVICE_VERSION="$2" ;;
        --environment)       ENVIRONMENT="$2" ;;
        --javaagent-version) JAVAAGENT_VERSION="${2#v}" ;;
        --home)              HOME_DIR="$2" ;;
      esac
      shift 2
      ;;
    --dry-run)      DRY_RUN=true; shift ;;
    -h | --help)    usagefull; exit 0 ;;
    -v | --version) scriptinfo; exit 0 ;;
    *) usage_error "unknown argument: $1" ;;
  esac
done

# Checks --catalina-base and sets SETENV and SETENV_OTEL, the Tomcat's setenv files
check_catalina_base() {
  [[ -n "$CATALINA_BASE_DIR" ]] || usage_error "--catalina-base is required"
  [[ -d "$CATALINA_BASE_DIR/bin" ]] || die "no bin/ directory in --catalina-base $CATALINA_BASE_DIR"
  CATALINA_BASE_DIR="$(cd "$CATALINA_BASE_DIR" && pwd)"
  SETENV="$CATALINA_BASE_DIR/bin/setenv.sh"
  SETENV_OTEL="$CATALINA_BASE_DIR/bin/setenv-otel.sh"
}

do_install() {
  local endpoint jar url expected actual
  local attributes=""
  check_catalina_base
  [[ -n "$GRAYLOG_URL" ]] || usage_error "--graylog-url is required"
  [[ -n "$SERVICE_NAME" ]] || usage_error "--service-name is required"
  [[ "$JAVAAGENT_VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "invalid version: $JAVAAGENT_VERSION"

  # The agent wants a URL with scheme and port
  case "$GRAYLOG_URL" in
    https://* | http://*) endpoint="$GRAYLOG_URL" ;;
    *://*) die "Graylog URL must use http:// or https://: $GRAYLOG_URL" ;;
    *) endpoint="http://$GRAYLOG_URL" ;;
  esac
  endpoint="${endpoint%/}"
  [[ "${endpoint#*://}" == *:* ]] || endpoint="$endpoint:4317"

  [[ -z "$ENVIRONMENT" ]] || attributes="deployment.environment.name=$ENVIRONMENT"
  [[ -z "$SERVICE_VERSION" ]] || attributes="${attributes:+$attributes,}service.version=$SERVICE_VERSION"

  jar="$HOME_DIR/opentelemetry-javaagent-$JAVAAGENT_VERSION.jar"
  WORK_DIR="$(mktemp -d)"
  trap 'rm -rf "$WORK_DIR"' EXIT

  if [[ -f "$jar" ]]; then
    echo "==> OpenTelemetry Java agent $JAVAAGENT_VERSION is already installed, skipping download"
  else
    command -v curl >/dev/null || die "curl is required"
    url="$MAVEN_CENTRAL/$JAVAAGENT_VERSION/opentelemetry-javaagent-$JAVAAGENT_VERSION.jar"
    echo "==> Downloading $url"
    curl -fsSL -o "$WORK_DIR/agent.jar" "$url" || die "download failed: $url"
    curl -fsSL -o "$WORK_DIR/agent.jar.sha256" "$url.sha256" || die "checksum download failed"
    echo "==> Verifying SHA-256 checksum"
    expected="$(awk '{print $1}' "$WORK_DIR/agent.jar.sha256")"
    actual="$(sha256sum "$WORK_DIR/agent.jar" | awk '{print $1}')"
    [[ -n "$expected" && "$expected" == "$actual" ]] || die "checksum mismatch, aborting"
  fi

  {
    echo "# Written by ${SCRIPT_NAME} on $(date -u +%FT%TZ). Re-run install to change it."
    echo "# Attaches the OpenTelemetry Java agent; OTEL_* variables already set in the environment win."
    printf 'CATALINA_OPTS="${CATALINA_OPTS:-} -javaagent:%s"\n' "$jar"
    printf 'export OTEL_SERVICE_NAME="${OTEL_SERVICE_NAME:-%s}"\n' "$SERVICE_NAME"
    [[ -z "$attributes" ]] || printf 'export OTEL_RESOURCE_ATTRIBUTES="${OTEL_RESOURCE_ATTRIBUTES:-%s}"\n' "$attributes"
    echo '# Graylog'"'"'s OpenTelemetry input accepts logs over gRPC only, so traces and metrics are off.'
    echo 'export OTEL_TRACES_EXPORTER="${OTEL_TRACES_EXPORTER:-none}"'
    echo 'export OTEL_METRICS_EXPORTER="${OTEL_METRICS_EXPORTER:-none}"'
    echo 'export OTEL_LOGS_EXPORTER="${OTEL_LOGS_EXPORTER:-otlp}"'
    echo 'export OTEL_EXPORTER_OTLP_LOGS_PROTOCOL="${OTEL_EXPORTER_OTLP_LOGS_PROTOCOL:-grpc}"'
    printf 'export OTEL_EXPORTER_OTLP_LOGS_ENDPOINT="${OTEL_EXPORTER_OTLP_LOGS_ENDPOINT:-%s}"\n' "$endpoint"
  } > "$WORK_DIR/setenv-otel.sh"
  sh -n "$WORK_DIR/setenv-otel.sh" || die "generated setenv-otel.sh is invalid"

  if [[ $DRY_RUN == true ]]; then
    echo "==> Dry run: $SETENV_OTEL would be:"
    cat "$WORK_DIR/setenv-otel.sh"
    return
  fi

  echo "==> Installing the agent in $HOME_DIR"
  mkdir -p "$HOME_DIR"
  [[ -f "$jar" ]] || install -m 0644 "$WORK_DIR/agent.jar" "$jar"

  echo "==> Attaching it to the Tomcat in $CATALINA_BASE_DIR"
  install -m 0644 "$WORK_DIR/setenv-otel.sh" "$SETENV_OTEL"
  if [[ ! -f "$SETENV" ]]; then
    printf '#!/bin/sh\n' > "$SETENV"
    chmod 0755 "$SETENV"
  fi
  grep -qF "$SETENV_MATCH" "$SETENV" || echo "$SETENV_LINE" >> "$SETENV"

  echo
  echo "Done. Restart Tomcat to attach the agent: service.name=$SERVICE_NAME, logs to $endpoint."
}

do_uninstall() {
  check_catalina_base
  if [[ -f "$SETENV" ]] && grep -qF "$SETENV_MATCH" "$SETENV"; then
    grep -vF "$SETENV_MATCH" "$SETENV" > "$SETENV.tmp" || true
    cat "$SETENV.tmp" > "$SETENV"
    rm -f "$SETENV.tmp"
  fi
  rm -f "$SETENV_OTEL"
  echo "Detached the OpenTelemetry Java agent from $CATALINA_BASE_DIR. Restart Tomcat to apply it."
}

case "$COMMAND" in
  install)        do_install ;;
  uninstall)      do_uninstall ;;
  -h | --help)    usagefull ;;
  -v | --version) scriptinfo ;;
  *) usage_error "unknown command: $COMMAND" ;;
esac
