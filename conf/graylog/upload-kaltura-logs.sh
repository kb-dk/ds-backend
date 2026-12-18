#!/usr/bin/env bash
#================================================================
# HEADER
#================================================================
#% SYNOPSIS
#+    ${SCRIPT_NAME} --graylog-url URL --graylog-stream TITLE [--date DATE] [--files PATTERN] [options]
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
#%    The files in --logs-dir are picked with --date, --files or both (at least one is required):
#%      1. --date keeps the files modified on that day (local time), not by the date in their
#%         name. A file is written early in the morning with the lines of the day before, so
#%         --date 2026-12-15 sends the files written on 15 December.
#%      2. --files then keeps the files whose name matches one of the patterns.
#%    Empty files are skipped. Graylog does not recognise lines it already has, so sending the
#%    same file twice stores its lines twice.
#%
#% OPTIONS
#%    --graylog-url URL             Required: Graylog's GELF HTTP input, e.g.
#%                                  http://graylog.example.org:12201 (/gelf is added)
#%    --graylog-stream TITLE        Required: the stream the lines go to, e.g. kaltura. It must be
#%                                  the --kaltura-stream given to init-graylog.sh.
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
#%    --dry-run                     Print the files, their first messages and their number of
#%                                  lines, but send nothing
#%    -h, --help                    Print this help
#%    -v, --version                 Print script information
#%
#% EXAMPLES
#%    ${SCRIPT_NAME} --graylog-url http://graylog.example.org:12201 --graylog-stream kaltura \
#%        --date 2026-12-15 --logs-dir ~/kaltura-logs
#%
#%    One server's files written on a day, and two given files:
#%    ${SCRIPT_NAME} --graylog-url http://graylog.example.org:12201 --graylog-stream kaltura \
#%        --date 2026-12-15 --files 'se-cache-02-*' --logs-dir ~/kaltura-logs
#%    ${SCRIPT_NAME} --graylog-url http://graylog.example.org:12201 --graylog-stream kaltura \
#%        --logs-dir ~/kaltura-logs --files se-cache-01-https-access-20261214.log.gz \
#%        --files se-cache-02-https-access-20261214.log.gz
#%
#%    Several days, one after the other:
#%    for d in 2026-12-10 2026-12-11 2026-12-12; do
#%      ${SCRIPT_NAME} --graylog-url http://graylog.example.org:12201 --graylog-stream kaltura \
#%          --date "$d" --logs-dir ~/kaltura-logs || break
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

GRAYLOG_URL=""
GRAYLOG_STREAM=""
DATE=""
# Patterns for the file names, from --files and arguments without an option
FILE_PATTERNS=()
LOGS_DIR="."
BATCH_SIZE=5000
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

while [[ ${#} -gt 0 ]]; do
  case "${1}" in
    # --option=value: split into --option value and look at it again
    --*=*)
      option="${1}"
      shift
      set -- "${option%%=*}" "${option#*=}" "${@}"
      ;;
    --graylog-url | --graylog-stream | --date | --files | --logs-dir | --batch-size)
      [[ ${#} -ge 2 ]] || usage_error "${1} needs a value."
      case "${1}" in
        --graylog-url) GRAYLOG_URL="${2}" ;;
        --graylog-stream) GRAYLOG_STREAM="${2}" ;;
        --date) DATE="${2}" ;;
        --files) FILE_PATTERNS+=("${2}") ;;
        --logs-dir) LOGS_DIR="${2}" ;;
        --batch-size) BATCH_SIZE="${2}" ;;
      esac
      shift 2
      ;;
    --dry-run) DRY_RUN=true; shift ;;
    -h | --help) usagefull; exit 0 ;;
    -v | --version) scriptinfo; exit 0 ;;
    -*) usage_error "Unknown option ${1}." ;;
    # A file name, e.g. from a wildcard after --files that the shell expanded
    *) FILE_PATTERNS+=("${1}"); shift ;;
  esac
done

for required in "--graylog-url:${GRAYLOG_URL}" "--graylog-stream:${GRAYLOG_STREAM}"; do
  [[ -n "${required#*:}" ]] || usage_error "${required%%:*} is required."
done
# Not all the files by accident: they can be many gigabytes. --files '*' picks them all.
[[ -n "${DATE}" || ${#FILE_PATTERNS[@]} -gt 0 ]] || usage_error "Give --date, --files or both."

if [[ -n "${DATE}" ]]; then
  # 2026-12-15 or 20261215 -> 20261215
  DATE="${DATE//-/}"
  [[ "${DATE}" =~ ^[0-9]{8}$ ]] || usage_error "--date must be YYYY-MM-DD or YYYYMMDD, not '${DATE}'."
fi
[[ "${BATCH_SIZE}" =~ ^[1-9][0-9]*$ ]] || usage_error "--batch-size must be a positive number."
[[ -d "${LOGS_DIR}" ]] || die "No directory ${LOGS_DIR}."
for tool in awk curl gzip jq; do
  command -v "${tool}" >/dev/null || die "${tool} is not installed."
done

GRAYLOG_URL="${GRAYLOG_URL%/}"
case "${GRAYLOG_URL}" in
  */gelf) ;;
  *) GRAYLOG_URL="${GRAYLOG_URL}/gelf" ;;
esac
export GELF_URL="${GRAYLOG_URL}"
# Created by a failed batch (see BATCH_AWK); the name is free, the file does not exist yet
GELF_FAILED="$(mktemp -u "${TMPDIR:-/tmp}/upload-kaltura-logs.XXXXXX")"
export GELF_FAILED
trap 'rm -f "${GELF_FAILED}"' EXIT

shopt -s nullglob
files=()
for file in "${LOGS_DIR%/}"/*.gz; do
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
  die "No .gz file in ${LOGS_DIR} ${selection}."
fi

if [[ "${DRY_RUN}" == true ]]; then
  echo "Dry run: nothing is sent."
else
  echo "Sending the lines of ${#files[@]} files to ${GELF_URL} (stream '${GRAYLOG_STREAM}') ..."
fi

sent_files=0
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
  echo "Dry run done: ${sent_files} files."
else
  echo "Done: sent the lines of ${sent_files} files."
fi
