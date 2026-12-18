#!/usr/bin/env bash
#================================================================
# HEADER
#================================================================
#% SYNOPSIS
#+    ${SCRIPT_NAME} --graylog-url URL --graylog-user USER[:PASSWORD] --graylog-stream TITLE [--rules-dir DIR] [--kaltura-stream TITLE] service [service ...]
#+    ${SCRIPT_NAME} [-hv]
#%
#% DESCRIPTION
#%    Sets up a Graylog server for ds-backend's logs, creating only what does not exist yet:
#%      - an OpenTelemetry (gRPC) input on port 4317 (plaintext, no TLS)
#%      - one stream (--graylog-stream), shared by all the services: a stream
#%        rule per service matches its OpenTelemetry service.name (any rule matches), so each
#%        service keeps its own name
#%      - a pipeline rule per *.rule file in the rules directory (--rules-dir), all in the pipeline
#%        "OpenTelemetry" (built from pipeline.template in that directory, in the stage given by
#%        the rule's "// stage: N" line, or stage 0), which is connected to the stream. Unlike
#%        inputs and streams, rules and the pipeline are updated on every run, so changes to the
#%        rule files take effect.
#%      - only with --kaltura-stream: a GELF HTTP input on port 12201 (bulk receiving, no TLS),
#%        a stream for the Kaltura cache logs that upload-kaltura-logs.sh sends, and the pipeline
#%        "Kaltura" connected to it. The stream's rule matches the field log_stream, which
#%        upload-kaltura-logs.sh sets to the stream's title. The pipeline's rules (kaltura/ in
#%        the rules directory) parse the lines into fields and take the timestamp from them;
#%        like the other rules, they are updated on every run.
#%    Inputs and streams are stored in MongoDB, so they are only created on the first run.
#%    A service added to the list gets its stream rule on the next run; a removed service keeps
#%    its rule.
#%
#% ARGUMENTS
#%    service                       A service name (its OpenTelemetry service.name), which gets a
#%                                  rule in the shared stream. At least one is required.
#%
#% OPTIONS
#%    --graylog-url URL             Required: Graylog's base URL, e.g. https://graylog.example.org
#%                                  (http://graylog:9000 for the Graylog in docker-graylog.yml)
#%    --graylog-user USER[:PASSWORD]
#%                                  Required: the Graylog API user. Without :PASSWORD the script
#%                                  asks for the password, which keeps it out of the shell
#%                                  history and the process list.
#%    --graylog-stream TITLE        Required: title of the stream shared by the services,
#%                                  e.g. ds-backend
#%    --rules-dir DIR               Directory with the pipeline rules (*.rule files) and
#%                                  pipeline.template (default: rules/ next to this script).
#%                                  Its subdirectory kaltura/ has the Kaltura pipeline's rules;
#%                                  both pipelines use the one template.
#%    --kaltura-stream TITLE        Also create the GELF HTTP input, a stream with this title and
#%                                  the Kaltura pipeline, for the Kaltura logs, e.g. kaltura.
#%                                  Without it, none of these are created.
#%    -h, --help                    Print this help
#%    -v, --version                 Print script information
#%
#% EXAMPLES
#%    Run once per `docker compose up` by the graylog-init service in docker-graylog.yml, which
#%    passes the service names in its command. It also runs from a terminal (it needs curl and
#%    jq), e.g. for the Graylog in docker, from the repository root:
#%    conf/graylog/${SCRIPT_NAME} --graylog-url http://localhost:9000 --graylog-user admin:admin \
#%        --graylog-stream ds-backend bff
#%
#%    For a remote Graylog (asks for the password):
#%    conf/graylog/${SCRIPT_NAME} --graylog-url https://graylog.example.org --graylog-user admin \
#%        --graylog-stream ds-backend bff
#%
#%    With a stream for the Kaltura logs as well:
#%    conf/graylog/${SCRIPT_NAME} --graylog-url https://graylog.example.org --graylog-user admin \
#%        --graylog-stream ds-backend --kaltura-stream kaltura bff
#%
#================================================================
#- IMPLEMENTATION
#-    version         ${SCRIPT_NAME} 1.0.0
#-    author          Martin Løbger
#-    license         Apache License 2.0
#-
#================================================================
#  HISTORY
#     2026/12/02 : Martin Løbger : Script creation
#
#================================================================
#  DEBUG OPTION
#    set -n  # Uncomment to check your syntax, without execution.
#    set -x  # Uncomment to debug this shell script
#
#================================================================
# END_OF_HEADER
#================================================================

set -o errexit -o nounset

  #== needed variables ==#
SCRIPT_HEADSIZE=$(head -200 "${0}" | grep -n "^# END_OF_HEADER" | cut -f1 -d:)
SCRIPT_NAME="$(basename "${0}")"
SCRIPT_DIR="$(cd "$(dirname "${0}")" && pwd)"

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

usage_error() {
  local message="${1}"
  echo "ERROR: ${message}" >&2
  usage >&2
  exit 2
}

# Set with --graylog-url (required)
GRAYLOG_URL=""
# user[:password], set with --graylog-user (required)
GRAYLOG_AUTH=""
# Title of the stream that holds the logs of all the services, set with --graylog-stream (required)
GRAYLOG_STREAM=""
# Title of the stream for the Kaltura logs, set with --kaltura-stream (optional)
KALTURA_STREAM=""
# Directory with pipeline rules (*.rule files in Graylog's rule language); can be overridden with
# --rules-dir. Default: rules/ next to this script, which is conf/graylog/rules in the repository
# and /rules in the graylog-init container.
GRAYLOG_RULES_DIR="${SCRIPT_DIR%/}/rules"
# Configuration of the OpenTelemetry (gRPC) input for the services' logs
OTEL_INPUT_CONFIGURATION='{
  "bind_address": "0.0.0.0",
  "port": 4317,
  "insecure": true,
  "max_inbound_msg_size": 4194304
}'
# Configuration of the GELF HTTP input for the Kaltura logs (only with --kaltura-stream). Bulk
# receiving takes many messages, one per line, in one request; Graylog's default limits (64 KiB
# request body, 8 MiB decompressed) are too small for the batches of upload-kaltura-logs.sh.
GELF_HTTP_INPUT_CONFIGURATION='{
  "bind_address": "0.0.0.0",
  "port": 12201,
  "enable_bulk_receiving": true,
  "max_chunk_size": 16777216,
  "decompress_size_limit": 134217728,
  "idle_writer_timeout": 60,
  "recv_buffer_size": 1048576,
  "number_worker_threads": 4,
  "tls_enable": false,
  "tcp_keepalive": false,
  "enable_cors": false,
  "charset_name": "UTF-8"
}'
# A newline character, for building multi-line strings. POSIX sh has no escape for it in
# strings ("\n" stays a backslash and an n), so it is written as a literal line break here once.
NL='
'

# The functions below run in the main shell and return results in variables (stream_id,
# pipeline_id, object_id), not on stdout: in a command substitution, bash ignores errexit, and an
# exit would only leave the substitution.

api() {
  curl --silent --show-error --user "${GRAYLOG_AUTH}" --header 'Accept: application/json' --header 'X-Requested-By: graylog-init' "${@}"
}

# Sends JSON to the Graylog API and prints the response. On an HTTP error, stops the script with
# Graylog's error response.
#   method: POST or PUT; url; data: the JSON; what: what the request does, for the error message
api_send() {
  local method="${1}"
  local url="${2}"
  local data="${3}"
  local what="${4}"
  local response
  if ! response="$(api --fail-with-body --request "${method}" --header 'Content-Type: application/json' "${url}" --data "${data}")"; then
    echo "ERROR: ${what} failed: ${response}" >&2
    exit 1
  fi
  printf '%s' "${response}"
}

wait_for_api() {
  local i=0
  local status
  echo "Waiting for the Graylog API at ${GRAYLOG_URL} ..."
  while :; do
    # The HTTP status, or 000 if Graylog cannot be reached (yet)
    status="$(api --output /dev/null --write-out '%{http_code}' "${GRAYLOG_URL}/api/system/inputs" 2>/dev/null || true)"
    case "${status}" in
      2??) break ;;
      # A wrong user or password does not get better by waiting
      401 | 403)
        echo "ERROR: The Graylog API at ${GRAYLOG_URL} refused the user '${GRAYLOG_AUTH%%:*}' (HTTP ${status})." >&2
        exit 1
        ;;
    esac
    i=$((i + 1))
    if [ "${i}" -ge 120 ]; then
      echo "ERROR: Graylog API not ready after 10 minutes, giving up." >&2
      exit 1
    fi
    sleep 5
  done
}

# Creates a global input, unless an input of its type exists.
#   title; type: Graylog's input type; configuration: the input's configuration (JSON)
create_input() {
  local title="${1}"
  local type="${2}"
  local configuration="${3}"
  local inputs data
  inputs="$(api --fail "${GRAYLOG_URL}/api/system/inputs")"
  if printf '%s' "${inputs}" | jq --exit-status --arg type "${type}" '.inputs[] | select(.type == $type)' >/dev/null; then
    echo "${title} input already exists."
    return
  fi
  echo "Creating ${title} input ..."
  data="$(jq --null-input --arg title "${title}" --arg type "${type}" --argjson configuration "${configuration}" \
    '{ title: $title, type: $type, global: true, configuration: $configuration }')"
  api_send POST "${GRAYLOG_URL}/api/system/inputs" "${data}" "Creating ${title} input" >/dev/null
  echo "Input created."
}

# Sets stream_id to the stream with the given title, creating it (started, without rules) if
# there is none. A message matches the stream when any of its rules matches (OR: with Graylog's
# default, AND, a stream with one rule per service would stay empty), and is then removed from
# the Default Stream.
#   title; description: used if the stream is created
ensure_stream() {
  local title="${1}"
  local description="${2}"
  local index_set_id data response
  stream_id="$(api --fail "${GRAYLOG_URL}/api/streams" \
    | jq --raw-output --arg title "${title}" 'first(.streams[] | select(.title == $title) | .id) // empty')"
  if [ -n "${stream_id}" ]; then
    echo "Stream '${title}' already exists (${stream_id})."
    return
  fi

  echo "Creating stream '${title}' ..."
  # New streams store their messages in Graylog's default index set
  index_set_id="$(api --fail "${GRAYLOG_URL}/api/system/indices/index_sets" | jq --raw-output '.index_sets[] | select(.default) | .id')"
  if [ -z "${index_set_id}" ]; then
    echo "ERROR: Could not find the default index set, cannot create stream '${title}'." >&2
    exit 1
  fi
  data="$(jq --null-input --arg title "${title}" --arg description "${description}" --arg index_set_id "${index_set_id}" \
    '{ title: $title, description: $description, matching_type: "OR", remove_matches_from_default_stream: true, index_set_id: $index_set_id }')"
  # Newer Graylog versions want the stream wrapped in a CreateEntityRequest, {"entity": {...}}, and
  # reject the plain stream (6.3 rejects the wrapped one), so retry wrapped only when asked to.
  if ! response="$(api --fail-with-body --request POST --header 'Content-Type: application/json' "${GRAYLOG_URL}/api/streams" --data "${data}" 2>/dev/null)"; then
    case "${response}" in
      *CreateEntityRequest*) response="$(api_send POST "${GRAYLOG_URL}/api/streams" "{ \"entity\": ${data} }" "Creating stream '${title}'")" ;;
      *)
        echo "ERROR: Creating stream '${title}' failed: ${response}" >&2
        exit 1
        ;;
    esac
  fi
  stream_id="$(printf '%s' "${response}" | jq --raw-output '.stream_id // empty')"
  if [ -z "${stream_id}" ]; then
    echo "ERROR: Creating stream '${title}' failed: no stream_id in response: ${response}" >&2
    exit 1
  fi
  # New streams are created paused; start it so it receives messages.
  api_send POST "${GRAYLOG_URL}/api/streams/${stream_id}/resume" "" "Starting stream '${title}'" >/dev/null
}

# Adds the rule "field = value" (exact match) to the stream stream_id, unless it has it.
#   title: the stream's title, for the messages; field; value
add_field_rule() {
  local title="${1}"
  local field="${2}"
  local value="${3}"
  local rules_url rule_id data
  rules_url="${GRAYLOG_URL}/api/streams/${stream_id}/rules"
  rule_id="$(api --fail "${rules_url}" | jq --raw-output --arg field "${field}" --arg value "${value}" \
    'first(.stream_rules[] | select(.field == $field and .type == 1 and .value == $value and (.inverted | not)) | .id) // empty')"
  if [ -n "${rule_id}" ]; then
    echo "Stream '${title}' already has the rule ${field} = ${value} (${rule_id})."
    return
  fi
  echo "Adding the rule ${field} = ${value} to the stream '${title}' ..."
  data="$(jq --null-input --arg field "${field}" --arg value "${value}" \
    '{ field: $field, type: 1, value: $value, inverted: false, description: "Managed by graylog-init (init-graylog.sh)" }')"
  api_send POST "${rules_url}" "${data}" "Adding the rule ${field} = ${value} to the stream '${title}'" >/dev/null
}

# Creates a pipeline rule or pipeline, or updates the one with the same title, so it has the given
# source. Sets object_id to its id.
#   kind: rule or pipeline; title; source: in Graylog's rule language
apply_pipeline_object() {
  local kind="${1}"
  local title="${2}"
  local source="${3}"
  local url data response
  url="${GRAYLOG_URL}/api/system/pipelines/${kind}"
  object_id="$(api --fail "${url}" | jq --raw-output --arg title "${title}" 'first(.[] | select(.title == $title) | .id) // empty')"
  data="$(jq --null-input --arg title "${title}" --arg source "${source}" \
    '{ title: $title, description: "Managed by graylog-init (init-graylog.sh)", source: $source }')"
  if [ -n "${object_id}" ]; then
    api_send PUT "${url}/${object_id}" "${data}" "Updating ${kind} '${title}'" >/dev/null
  else
    response="$(api_send POST "${url}" "${data}" "Creating ${kind} '${title}'")"
    object_id="$(printf '%s' "${response}" | jq --raw-output '.id')"
  fi
}

# Applies every *.rule file in a rules directory, and a pipeline with those rules, built from
# PIPELINE_TEMPLATE: @TITLE@ becomes the pipeline's title and @STAGES@ the stages. A rule's stage
# is the number in its line "// stage: N" (stage 0 without one); a stage matches when any of its
# rules matches. Sets pipeline_id to the pipeline's id, or to nothing if there are no rules.
#   rules_dir; title: the pipeline's title
apply_pipeline_rules() {
  local rules_dir="${1}"
  local title="${2}"
  local stage_rules=""
  local rule_file rule_title stage stages source
  pipeline_id=""
  for rule_file in "${rules_dir}"/*.rule; do
    [ -e "${rule_file}" ] || continue
    # The rule's title is the name in its line: rule "<title>"
    rule_title="$(sed -n 's/^rule "\(.*\)".*$/\1/p' "${rule_file}" | head -n 1)"
    if [ -z "${rule_title}" ]; then
      echo "ERROR: No 'rule \"<title>\"' line in ${rule_file}." >&2
      exit 1
    fi
    stage="$(sed -n 's|^[[:space:]]*//[[:space:]]*stage:[[:space:]]*\([0-9][0-9]*\).*$|\1|p' "${rule_file}" | head -n 1)"
    apply_pipeline_object rule "${rule_title}" "$(cat "${rule_file}")"
    # One line "<stage> <title>" per rule
    stage_rules="${stage_rules}${stage:-0} ${rule_title}${NL}"
  done
  if [ -z "${stage_rules}" ]; then
    echo "No rules in ${rules_dir}, no pipeline created."
    return
  fi

  # "stage N match either" followed by its rules, for each stage in order. started: an unset
  # stage would compare equal to stage 0.
  stages="$(printf '%s' "${stage_rules}" | sort -n -k 1,1 | awk '
    !started || $1 != stage { started = 1; stage = $1; printf "stage %s match either\n", stage }
    { printf "  rule \"%s\"\n", substr($0, length($1) + 2) }')"
  # Fill in the template: the text before a placeholder, the value, then the text after it.
  # Each line replaces the first occurrence of its placeholder.
  source="$(cat "${PIPELINE_TEMPLATE}")"
  source="${source%%@TITLE@*}${title}${source#*@TITLE@}"
  source="${source%%@STAGES@*}${stages}${source#*@STAGES@}"
  apply_pipeline_object pipeline "${title}" "${source}"
  pipeline_id="${object_id}"
}

# Sets up a stream: creates it if needed, adds the rule "field = value" for each value, and
# connects the pipeline of a rules directory to it. The connection (to_stream) sets the stream's
# list of pipelines, so pipelines connected to this stream by hand are removed, and other streams
# keep theirs.
#   title, description: the stream's; rules_dir, pipeline_title: its pipeline's; field: the field
#   its rules match; the other arguments: the values
setup_stream() {
  local title="${1}"
  local description="${2}"
  local rules_dir="${3}"
  local pipeline_title="${4}"
  local field="${5}"
  local value data
  shift 5
  ensure_stream "${title}" "${description}"
  for value in "${@}"; do
    add_field_rule "${title}" "${field}" "${value}"
  done
  apply_pipeline_rules "${rules_dir}" "${pipeline_title}"
  [ -n "${pipeline_id}" ] || return 0
  echo "Connecting pipeline '${pipeline_title}' to the stream '${title}' ..."
  data="$(jq --null-input --arg stream_id "${stream_id}" --arg pipeline_id "${pipeline_id}" '{ stream_id: $stream_id, pipeline_ids: [$pipeline_id] }')"
  api_send POST "${GRAYLOG_URL}/api/system/pipelines/connections/to_stream" "${data}" \
    "Connecting pipeline '${pipeline_title}' to the stream '${title}'" >/dev/null
}

# Options come before the service names; the loop stops at the first argument that is not one.
while [ "${#}" -gt 0 ]; do
  case "${1}" in
    # --option=value: split into --option value and look at it again
    --*=*)
      option="${1}"
      shift
      set -- "${option%%=*}" "${option#*=}" "${@}"
      ;;
    --graylog-url | --graylog-user | --graylog-stream | --rules-dir | --kaltura-stream)
      [ "${#}" -ge 2 ] || usage_error "${1} needs a value."
      case "${1}" in
        --graylog-url) GRAYLOG_URL="${2}" ;;
        --graylog-user) GRAYLOG_AUTH="${2}" ;;
        --graylog-stream) GRAYLOG_STREAM="${2}" ;;
        --rules-dir) GRAYLOG_RULES_DIR="${2}" ;;
        --kaltura-stream) KALTURA_STREAM="${2}" ;;
      esac
      shift 2
      ;;
    -h | --help)
      usagefull
      exit 0
      ;;
    -v | --version)
      scriptinfo
      exit 0
      ;;
    --)
      shift
      break
      ;;
    -*) usage_error "Unknown option ${1}." ;;
    *) break ;;
  esac
done

for required in "--graylog-url:${GRAYLOG_URL}" "--graylog-user:${GRAYLOG_AUTH}" "--graylog-stream:${GRAYLOG_STREAM}"; do
  [ -n "${required#*:}" ] || usage_error "${required%%:*} is required."
done
[ "${#}" -gt 0 ] || usage_error "No services given."

# Without a trailing slash, so "${GRAYLOG_URL}/api/..." has no double slash
GRAYLOG_URL="${GRAYLOG_URL%/}"
GRAYLOG_RULES_DIR="${GRAYLOG_RULES_DIR%/}"
# Template of both pipelines' source, with the placeholders @TITLE@ and @STAGES@
PIPELINE_TEMPLATE="${GRAYLOG_RULES_DIR}/pipeline.template"

# A user without ":password": ask for the password once (curl would ask on every API call).
case "${GRAYLOG_AUTH}" in
  *:*) ;;
  *)
    if [ ! -t 0 ]; then
      echo "ERROR: No password for the Graylog user '${GRAYLOG_AUTH}', and no terminal to ask for it." >&2
      exit 2
    fi
    printf 'Password for the Graylog user %s at %s: ' "${GRAYLOG_AUTH}" "${GRAYLOG_URL}" >&2
    stty -echo
    # Turn echo back on also if the script is interrupted while the password is typed
    trap 'stty echo' EXIT INT TERM
    read -r graylog_password
    stty echo
    trap - EXIT INT TERM
    printf '\n' >&2
    GRAYLOG_AUTH="${GRAYLOG_AUTH}:${graylog_password}"
    ;;
esac

wait_for_api

# The services' logs: one stream, with a rule per service on the OpenTelemetry service.name
create_input "OpenTelemetry (gRPC)" "org.graylog.inputs.otel.OTelGrpcInput" "${OTEL_INPUT_CONFIGURATION}"
setup_stream "${GRAYLOG_STREAM}" "Logs from the ${GRAYLOG_STREAM} services (one stream rule per OpenTelemetry service.name)" \
  "${GRAYLOG_RULES_DIR}" "OpenTelemetry" "otel_resource_attributes_service_name" "${@}"

# Only with --kaltura-stream: the Kaltura logs that upload-kaltura-logs.sh sends, routed by the
# field log_stream it sets
if [ -n "${KALTURA_STREAM}" ]; then
  create_input "GELF HTTP (Kaltura logs)" "org.graylog2.inputs.gelf.http.GELFHttpInput" "${GELF_HTTP_INPUT_CONFIGURATION}"
  setup_stream "${KALTURA_STREAM}" "Kaltura cache access logs, sent by upload-kaltura-logs.sh" \
    "${GRAYLOG_RULES_DIR}/kaltura" "Kaltura" "log_stream" "${KALTURA_STREAM}"
fi
