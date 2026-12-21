#!/usr/bin/env bash
#================================================================
# HEADER
#================================================================
#% SYNOPSIS
#+    ${SCRIPT_NAME} --graylog-url URL --graylog-stream TITLE (--graylog-user USER[:PASSWORD] | --graylog-netrc FILE) [--date DATE] [--files PATTERN] [options]
#+    ${SCRIPT_NAME} [-hv]
#%
#% DESCRIPTION
#%    Unzips Kaltura cache access logs (se-cache-NN-http[s]-access-YYYYMMDD.log.gz) and sends their
#%    lines to Graylog's GELF HTTP input, in batches of newline-separated GELF messages (bulk
#%    receiving). Each line is sent as it is, as the message, with the fields log_stream
#%    (--graylog-stream), log_file and url_scheme (http or https, from the file name).
#%
#%    Graylog does the parsing. init-graylog.sh --kaltura-stream creates the GELF HTTP input, a
#%    stream whose rule matches log_stream, and the pipeline "Kaltura" connected to that stream.
#%    Its rules (conf/graylog/rules/kaltura) parse each line into fields (client_address,
#%    http_request_method, url_path, http_response_status_code, cache_status, kaltura_entry_id,
#%    ...), take the timestamp from the line and set the level from the status. A line in another
#%    format keeps Graylog's receive time.
#%
#%    The .log.gz files in --logs-dir are picked with --date, --files or both (at least one is
#%    required):
#%      1. --date keeps the files modified on that day (local time), not by the date in their
#%         name. A file is written early in the morning with the lines of the day before, so
#%         --date 2026-12-15 sends the files written on 15 December.
#%      2. --files then keeps the files whose name matches one of the patterns.
#%    Empty files are skipped.
#%
#%    Graylog does not recognise lines it already has: sending a file twice stores its lines
#%    twice. So before sending a file, the script asks Graylog's API (--graylog-port-api) how many
#%    messages the stream has from it (by the fields log_stream and log_file), and skips it if
#%    there are any:
#%      - all its lines: the file is in Graylog already
#%      - fewer: an earlier upload stopped partway. The file is skipped and reported, and the
#%        script exits with 1; --force sends all its lines again, so the ones already there twice.
#%    Graylog only finds messages it has processed, so wait for an upload to finish before
#%    sending the same files again.
#%
#% OPTIONS
#%    --graylog-url URL             Required: Graylog's base URL, without a port, e.g.
#%                                  http://graylog.example.org. The lines go to its GELF HTTP
#%                                  input (--graylog-port-log), the questions to its API
#%                                  (--graylog-port-api), both with the URL's scheme.
#%    --graylog-port-log PORT       Port of the GELF HTTP input (default: 12201)
#%    --graylog-port-api PORT       Port of Graylog's API (default: 9000)
#%    --graylog-stream TITLE        Required: the stream the lines go to, e.g. kaltura. It must be
#%                                  the --kaltura-stream given to init-graylog.sh.
#%    --graylog-user USER[:PASSWORD]
#%                                  The Graylog API user; this or --graylog-netrc is required
#%                                  without --force. Without :PASSWORD the script asks for the
#%                                  password, which keeps it out of the shell history.
#%    --graylog-netrc FILE          Instead of --graylog-user, e.g. for runs without a terminal:
#%                                  a netrc file with the API user, one line per Graylog host:
#%                                    machine graylog.example.org login USER password PASSWORD
#%                                  Make it readable only by you (chmod 600). For an access
#%                                  token, the login is the token and the password is: token
#%    Either way, curl gets the user and password on its standard input or from the file, not
#%    on its command line, which anyone on the server can see in the process list.
#%    --date DATE                   The day the files were written (their modification time),
#%                                  YYYY-MM-DD or YYYYMMDD
#%    --files PATTERN               A file name or a shell wildcard for the file names, e.g.
#%                                  'se-cache-02-https-*'. Quote a wildcard, or the shell expands
#%                                  it first; arguments without an option count as patterns too,
#%                                  so an expanded wildcard still works. Only the file name is
#%                                  matched, a directory in the pattern is ignored. Can be given
#%                                  more than once.
#%    --logs-dir DIR                Directory with the .log.gz files (default: current directory)
#%    --batch-size N                Lines per request (default: 5000)
#%    --force                       Send the files without asking Graylog whether it has them
#%    --dry-run                     Print the files, their first messages and their number of
#%                                  lines, but send nothing (the files Graylog has are skipped)
#%    -h, --help                    Print this help
#%    -v, --version                 Print script information
#%
#% EXAMPLES
#%    ${SCRIPT_NAME} --graylog-url http://graylog.example.org --graylog-stream kaltura \
#%        --graylog-user admin --date 2026-12-15 --logs-dir ~/kaltura-logs
#%
#%    The files written today, so the same command works every day once they are written in the
#%    morning (they hold yesterday's lines). For the files written yesterday, use
#%    "$(date -d yesterday +%F)" with GNU date or "$(date -v-1d +%F)" with BSD date (macOS):
#%    ${SCRIPT_NAME} --graylog-url http://graylog.example.org --graylog-stream kaltura \
#%        --graylog-user admin --date "$(date +%F)" --logs-dir ~/kaltura-logs
#%
#%    One server's files written on a day, and two given files, without asking Graylog:
#%    ${SCRIPT_NAME} --graylog-url http://graylog.example.org --graylog-stream kaltura \
#%        --graylog-user admin --date 2026-12-15 --files 'se-cache-02-*' --logs-dir ~/kaltura-logs
#%    ${SCRIPT_NAME} --graylog-url http://graylog.example.org --graylog-stream kaltura \
#%        --force --logs-dir ~/kaltura-logs --files se-cache-01-https-access-20261214.log.gz \
#%        --files se-cache-02-https-access-20261214.log.gz
#%
#%    The local Graylog in docker-graylog.yml, with its default ports:
#%    ${SCRIPT_NAME} --graylog-url http://localhost --graylog-stream kaltura \
#%        --graylog-user admin:admin --date 2026-12-15 --logs-dir ~/kaltura-logs
#%
#%    Several days, one after the other, with the API user in a netrc file (with --graylog-user
#%    the script would ask for the password on every run):
#%    for d in 2026-12-10 2026-12-11 2026-12-12; do
#%      ${SCRIPT_NAME} --graylog-url http://graylog.example.org --graylog-stream kaltura \
#%          --graylog-netrc ~/.graylog-netrc --date "$d" --logs-dir ~/kaltura-logs || break
#%    done
#%
#================================================================
#- IMPLEMENTATION
#-    version         ${SCRIPT_NAME} 1.0.0
#-    author          Martin Løbger
#-    license         Apache License 2.0
#-
#================================================================
#  HISTORY
#     2026/12/17 : Martin Løbger : Script creation
#
#================================================================
#  DEBUG OPTION
#    set -n  # Uncomment to check your syntax, without execution.
#    set -x  # Uncomment to debug this shell script
#
#================================================================
# END_OF_HEADER
#================================================================

set -o errexit -o nounset -o pipefail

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
  local message="${1}"
  echo "ERROR: ${message}" >&2
  exit 1
}

usage_error() {
  local message="${1}"
  echo "ERROR: ${message}" >&2
  usage >&2
  exit 2
}

# Graylog's base URL, set with --graylog-url (required), and the ports of its GELF HTTP input and API
GRAYLOG_URL=""
GRAYLOG_PORT_LOG=12201
GRAYLOG_PORT_API=9000
GRAYLOG_STREAM=""
# The API user, to ask which files Graylog has: --graylog-user (user[:password]) or a netrc file
GRAYLOG_AUTH=""
GRAYLOG_NETRC=""
DATE=""
# Patterns for the file names, from --files and arguments without an option
FILE_PATTERNS=()
LOGS_DIR="."
BATCH_SIZE=5000
FORCE=false
DRY_RUN=false

# Wraps each line in a GELF message (one line of JSON). jq does the JSON escaping.
# Input variables: host, stream, file, scheme.
# shellcheck disable=SC2016
JQ_FILTER='
  rtrimstr(" ") | select(length > 0)
  | { version: "1.1", host: $host, short_message: ., _log_stream: $stream, _log_file: $file, _url_scheme: $scheme }
'

# Sends the GELF messages (one per line) to Graylog in batches of "batch" lines. The URL and the
# file that marks a failed batch are in the environment (GELF_URL, GELF_FAILED), so they are not
# quoted into a shell command. Input variables: batch, file.
# shellcheck disable=SC2016
BATCH_AWK='
function send() {
  if (pending == 0) return
  close(cmd)
  # close() does not return the exit status of the command in every awk (macOS awk returns 0),
  # so a failed curl leaves the file GELF_FAILED behind instead
  if (system("test -e \"$GELF_FAILED\"") == 0) {
    printf "ERROR: Graylog did not accept a batch from %s (lines %d to %d).\n", file, NR - pending + 1, NR > "/dev/stderr"
    failed = 1
    exit 1
  }
  pending = 0
}
BEGIN {
  # Graylog answers 202 with an empty body; on an error, curl prints the body to stderr
  cmd = "gzip -c | curl --silent --show-error --fail-with-body --header \"Content-Type: application/json\" --header \"Content-Encoding: gzip\" --data-binary @- \"$GELF_URL\" >&2 || touch \"$GELF_FAILED\""
}
{
  print | cmd
  if (++pending >= batch) send()
}
END {
  # exit in send() runs END too
  if (failed) exit 1
  send()
  printf "  %d lines sent\n", NR > "/dev/stderr"
}
'

# Does the file name match one of FILE_PATTERNS (or are there none)?
#   name: the file name, without the directory
matches_files() {
  local name="${1}"
  local pattern
  [[ ${#FILE_PATTERNS[@]} -gt 0 ]] || return 0
  for pattern in "${FILE_PATTERNS[@]}"; do
    # Unquoted on the right: a wildcard match. Without the directory, if the pattern has one.
    # shellcheck disable=SC2053
    [[ "${name}" == ${pattern##*/} ]] && return 0
  done
  return 1
}

# Prints the lines of a .log.gz file as GELF messages, one per line (see JQ_FILTER)
#   file: the .log.gz file; host: the cache server, e.g. se-cache-02; scheme: http or https
to_gelf() {
  local file="${1}"
  local host="${2}"
  local scheme="${3}"
  gzip -cd "${file}" | jq -R -c --arg host "${host}" --arg stream "${GRAYLOG_STREAM}" \
    --arg file "$(basename "${file}")" --arg scheme "${scheme}" "${JQ_FILTER}"
}

# Sets graylog_count to the number of messages from a file in the stream, in Graylog. The legacy
# search API counts them without fetching them (limit=0); range=0 searches all time, as the
# messages have the time of their log line.
#   name: the file name (the field log_file)
count_in_graylog() {
  local name="${1}"
  local query response
  # Quotes and backslashes escaped for the quoted values in the query
  query="log_stream:\"$(quote_escape "${GRAYLOG_STREAM}")\" AND log_file:\"$(quote_escape "${name}")\""
  # The user on curl's standard input (CURL_AUTH_CONFIG), or from the netrc file (see CURL_AUTH)
  if ! response="$(printf '%s\n' "${CURL_AUTH_CONFIG}" | curl --silent --show-error --fail-with-body \
    "${CURL_AUTH[@]}" --header 'Accept: application/json' --get "${GRAYLOG_API_URL}/api/search/universal/relative" \
    --data range=0 --data limit=0 --data-urlencode "query=${query}" 2>&1)"; then
    die "Could not ask Graylog at ${GRAYLOG_API_URL} for ${name}: ${response}"
  fi
  graylog_count="$(printf '%s' "${response}" | jq --raw-output '.total_results // empty')"
  [[ "${graylog_count}" =~ ^[0-9]+$ ]] || die "Unexpected answer from Graylog for ${name}: ${response}"
}

# Prints a value with its backslashes and double quotes escaped, for a quoted value in a Graylog
# query or in curl's config
#   value
quote_escape() {
  local value="${1}"
  value="${value//\\/\\\\}"
  printf '%s' "${value//\"/\\\"}"
}

while [[ ${#} -gt 0 ]]; do
  case "${1}" in
    # --option=value: split into --option value and look at it again
    --*=*)
      option="${1}"
      shift
      set -- "${option%%=*}" "${option#*=}" "${@}"
      ;;
    --graylog-url | --graylog-port-log | --graylog-port-api | --graylog-stream | --graylog-user | --graylog-netrc | --date | --files | --logs-dir | --batch-size)
      [[ ${#} -ge 2 ]] || usage_error "${1} needs a value."
      case "${1}" in
        --graylog-url) GRAYLOG_URL="${2}" ;;
        --graylog-port-log) GRAYLOG_PORT_LOG="${2}" ;;
        --graylog-port-api) GRAYLOG_PORT_API="${2}" ;;
        --graylog-stream) GRAYLOG_STREAM="${2}" ;;
        --graylog-user) GRAYLOG_AUTH="${2}" ;;
        --graylog-netrc) GRAYLOG_NETRC="${2}" ;;
        --date) DATE="${2}" ;;
        --files) FILE_PATTERNS+=("${2}") ;;
        --logs-dir) LOGS_DIR="${2}" ;;
        --batch-size) BATCH_SIZE="${2}" ;;
      esac
      shift 2
      ;;
    --force) FORCE=true; shift ;;
    --dry-run) DRY_RUN=true; shift ;;
    -h | --help) usagefull; exit 0 ;;
    -v | --version) scriptinfo; exit 0 ;;
    -*) usage_error "Unknown option ${1}." ;;
    # A file name, e.g. from a wildcard after --files that the shell expanded
    *) FILE_PATTERNS+=("${1}"); shift ;;
  esac
done

for option in "--graylog-url:${GRAYLOG_URL}" "--graylog-stream:${GRAYLOG_STREAM}"; do
  [[ -n "${option#*:}" ]] || usage_error "${option%%:*} is required."
done
[[ -z "${GRAYLOG_AUTH}" || -z "${GRAYLOG_NETRC}" ]] || usage_error "Give --graylog-user or --graylog-netrc, not both."
[[ "${FORCE}" == true || -n "${GRAYLOG_AUTH}${GRAYLOG_NETRC}" ]] \
  || usage_error "--graylog-user or --graylog-netrc is required (or --force)."
# Not all the files by accident: they can be many gigabytes. --files '*' picks them all.
[[ -n "${DATE}" || ${#FILE_PATTERNS[@]} -gt 0 ]] || usage_error "Give --date, --files or both."

if [[ -n "${DATE}" ]]; then
  # 2026-12-15 or 20261215 -> 20261215
  DATE="${DATE//-/}"
  [[ "${DATE}" =~ ^[0-9]{8}$ ]] || usage_error "--date must be YYYY-MM-DD or YYYYMMDD, not '${DATE}'."
fi
[[ "${BATCH_SIZE}" =~ ^[1-9][0-9]*$ ]] || usage_error "--batch-size must be a positive number."
for option in "--graylog-port-log:${GRAYLOG_PORT_LOG}" "--graylog-port-api:${GRAYLOG_PORT_API}"; do
  [[ "${option#*:}" =~ ^[1-9][0-9]*$ ]] || usage_error "${option%%:*} must be a port number, not '${option#*:}'."
done
# The base URL: a scheme (http:// without one) and a host, without a port or a path
GRAYLOG_URL="${GRAYLOG_URL%/}"
[[ "${GRAYLOG_URL}" == *://* ]] || GRAYLOG_URL="http://${GRAYLOG_URL}"
[[ "${GRAYLOG_URL#*://}" != *[:/]* ]] \
  || usage_error "--graylog-url must be a base URL without a port or a path, e.g. http://graylog.example.org, not '${GRAYLOG_URL}'."
[[ -d "${LOGS_DIR}" ]] || die "No directory ${LOGS_DIR}."
[[ -z "${GRAYLOG_NETRC}" || -r "${GRAYLOG_NETRC}" ]] || die "Cannot read the netrc file ${GRAYLOG_NETRC}."
for tool in awk curl gzip jq; do
  command -v "${tool}" >/dev/null || die "${tool} is not installed."
done

GRAYLOG_API_URL="${GRAYLOG_URL}:${GRAYLOG_PORT_API}"
# A user without ":password": ask for the password once (curl would ask for every file)
if [[ "${FORCE}" != true && -n "${GRAYLOG_AUTH}" && "${GRAYLOG_AUTH}" != *:* ]]; then
  [[ -t 0 ]] || die "No password for the Graylog user '${GRAYLOG_AUTH}', and no terminal to ask for it (use --graylog-netrc)."
  read -r -s -p "Password for the Graylog user ${GRAYLOG_AUTH} at ${GRAYLOG_API_URL}: " graylog_password
  echo >&2
  GRAYLOG_AUTH="${GRAYLOG_AUTH}:${graylog_password}"
fi
# How curl gets the API user: from the netrc file, or as config on its standard input. Not with
# --user, as anyone on the server can see curl's arguments in the process list.
if [[ -n "${GRAYLOG_NETRC}" ]]; then
  CURL_AUTH=(--netrc-file "${GRAYLOG_NETRC}")
else
  CURL_AUTH=(--config -)
fi
CURL_AUTH_CONFIG="user = \"$(quote_escape "${GRAYLOG_AUTH}")\""

export GELF_URL="${GRAYLOG_URL}:${GRAYLOG_PORT_LOG}/gelf"
# Created by a failed batch (see BATCH_AWK); the name is free, the file does not exist yet
GELF_FAILED="$(mktemp -u "${TMPDIR:-/tmp}/upload-kaltura-logs.XXXXXX")"
export GELF_FAILED
trap 'rm -f "${GELF_FAILED}"' EXIT

shopt -s nullglob
files=()
for file in "${LOGS_DIR%/}"/*.log.gz; do
  # 1. --date: the modification date; date -r FILE works with both GNU and BSD (macOS) date
  if [[ -n "${DATE}" && "$(date -r "${file}" +%Y%m%d)" != "${DATE}" ]]; then
    continue
  fi
  # 2. --files
  matches_files "$(basename "${file}")" && files+=("${file}")
done
if [[ ${#files[@]} -eq 0 ]]; then
  selection="${DATE:+written on ${DATE:0:4}-${DATE:4:2}-${DATE:6:2}}"
  [[ ${#FILE_PATTERNS[@]} -eq 0 ]] || selection="${selection:+${selection} and }matching ${FILE_PATTERNS[*]}"
  die "No .log.gz file in ${LOGS_DIR} ${selection}."
fi

if [[ "${DRY_RUN}" == true ]]; then
  echo "Dry run: nothing is sent."
else
  echo "Sending the lines of ${#files[@]} files to ${GELF_URL} (stream '${GRAYLOG_STREAM}') ..."
fi

sent_files=0
# Files Graylog has already (all lines), and files it has only some lines of
skipped_files=0
partial_files=()
for file in "${files[@]}"; do
  name="$(basename "${file}")"
  # se-cache-02-https-access-20261215.log.gz -> se-cache-02 and https
  source="${name%%-http*}"
  scheme="${name#"${source}"-}"
  scheme="${scheme%%-*}"
  if [[ -z "$({ gzip -cd "${file}" | head -c 1; } || true)" ]]; then
    echo "${name}: empty, skipped."
    continue
  fi
  echo "${name}:"
  if [[ "${FORCE}" != true ]]; then
    count_in_graylog "${name}"
    if [[ "${graylog_count}" -gt 0 ]]; then
      # The lines to_gelf sends: not empty after removing a trailing space (grep -c exits 1 for 0)
      lines="$(gzip -cd "${file}" | grep -c -v -E '^ ?$' || true)"
      if [[ "${graylog_count}" -ge "${lines}" ]]; then
        echo "  already in Graylog (${graylog_count} messages), skipped."
        skipped_files=$((skipped_files + 1))
      else
        echo "  only ${graylog_count} of its ${lines} lines are in Graylog, skipped: an earlier upload stopped partway."
        partial_files+=("${name}")
      fi
      continue
    fi
  fi
  if [[ "${DRY_RUN}" == true ]]; then
    # head closes the pipe early, hence || true
    { to_gelf "${file}" "${source}" "${scheme}" | head -n 2; } || true
    echo "  $(gzip -cd "${file}" | wc -l | tr -d ' ') lines"
  else
    to_gelf "${file}" "${source}" "${scheme}" | awk -v batch="${BATCH_SIZE}" -v file="${name}" "${BATCH_AWK}" \
      || die "Sending ${name} stopped. The lines before the failed batch are in Graylog."
  fi
  sent_files=$((sent_files + 1))
done

if [[ "${DRY_RUN}" == true ]]; then
  echo "Dry run done: ${sent_files} files to send, ${skipped_files} already in Graylog."
else
  echo "Done: sent the lines of ${sent_files} files, ${skipped_files} already in Graylog."
fi
if [[ ${#partial_files[@]} -gt 0 ]]; then
  die "Graylog has only some of the lines of ${partial_files[*]}. --force --files NAME sends all its lines again, so the ones Graylog has twice."
fi
