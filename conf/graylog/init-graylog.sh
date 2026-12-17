#!/usr/bin/env bash
#================================================================
# HEADER
#================================================================
#% SYNOPSIS
#+    ${SCRIPT_NAME} --graylog-url URL --graylog-user USER[:PASSWORD] --graylog-stream TITLE [--rules-dir DIR] service [service ...]
#+    ${SCRIPT_NAME} [-hv]
#%
#% DESCRIPTION
#%    Sets up a Graylog server for ds-backend's logs, creating only what does not exist yet:
#%      - an OpenTelemetry (gRPC) input on port 4317 (plaintext, no TLS)
#%      - one stream (--graylog-stream), shared by all the services: a stream
#%        rule per service matches its OpenTelemetry service.name (any rule matches), so each
#%        service keeps its own name
#%      - a pipeline rule per *.rule file in the rules directory (--rules-dir), all in the pipeline
#%        "OpenTelemetry" (built from pipeline.template in that directory), which is connected
#%        to the stream. Unlike inputs and streams, rules and the pipeline are updated on every
#%        run, so changes to the rule files take effect.
#%    Inputs and streams are stored in MongoDB, so they are only created on the first run.
#%    A service added to the list gets its stream rule on the next run; a removed service keeps
#%    its rule.
#%
#% ARGUMENTS
#%    service                       A service name (its OpenTelemetry service.name), which gets a
#%                                  rule in the shared stream. At least one is required: without
#%                                  services, the input is still created, but the script then
#%                                  exits with code 2.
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
#%                                  pipeline.template (default: rules/ next to this script)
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
usage() { printf "Usage: "; head -"${SCRIPT_HEADSIZE:-99}" "${0}" | grep -e "^#+" | sed -e "s/^#+[ ]*//g" -e "s/\${SCRIPT_NAME}/${SCRIPT_NAME}/g" ; }
usagefull() { head -"${SCRIPT_HEADSIZE:-99}" "${0}" | grep -e "^#[%+-]" | sed -e "s/^#[%+-]//g" -e "s/\${SCRIPT_NAME}/${SCRIPT_NAME}/g" ; }
scriptinfo() { head -"${SCRIPT_HEADSIZE:-99}" "${0}" | grep -e "^#-" | sed -e "s/^#-//g" -e "s/\${SCRIPT_NAME}/${SCRIPT_NAME}/g"; }

# Set with --graylog-url (required)
GRAYLOG_URL=""
# user[:password], set with --graylog-user (required)
GRAYLOG_AUTH=""
# Title of the stream that holds the logs of all the services, set with --graylog-stream (required)
GRAYLOG_STREAM=""
OTEL_INPUT_TYPE="org.graylog.inputs.otel.OTelGrpcInput"
# Field the OpenTelemetry input stores the resource attribute service.name in
SERVICE_NAME_FIELD="otel_resource_attributes_service_name"
# Directory with pipeline rules (*.rule files in Graylog's rule language); can be overridden with
# --rules-dir. Default: rules/ next to this script, which is conf/graylog/rules in the repository
# and /rules in the graylog-init container.
GRAYLOG_RULES_DIR="${SCRIPT_DIR%/}/rules"
PIPELINE_TITLE="OpenTelemetry"
# A newline character, for building multi-line strings. POSIX sh has no escape for it in
# strings ("\n" stays a backslash and an n), so it is written as a literal line break here once.
NL='
'

api() {
  curl --silent --show-error --user "${GRAYLOG_AUTH}" --header 'Accept: application/json' --header 'X-Requested-By: graylog-init' "${@}"
}

wait_for_api() {
  echo "Waiting for the Graylog API at ${GRAYLOG_URL} ..."
  i=0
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
      echo "Graylog API not ready after 10 minutes, giving up." >&2
      exit 1
    fi
    sleep 5
  done
}

create_otel_input() {
  inputs="$(api --fail "${GRAYLOG_URL}/api/system/inputs")"
  if printf '%s' "${inputs}" | jq --exit-status --arg type "${OTEL_INPUT_TYPE}" '.inputs[] | select(.type == $type)' >/dev/null; then
    echo "OpenTelemetry (gRPC) input already exists."
    return
  fi
  echo "Creating OpenTelemetry (gRPC) input on port 4317 (plaintext, no TLS) ..."
  input_data='{
    "title": "OpenTelemetry (gRPC)",
    "type": "'"${OTEL_INPUT_TYPE}"'",
    "global": true,
    "configuration": {
      "bind_address": "0.0.0.0",
      "port": 4317,
      "insecure": true,
      "max_inbound_msg_size": 4194304
    }
  }'
  # --fail-with-body: fail on HTTP errors but keep Graylog's error response for the message below.
  if ! input_new="$(api --fail-with-body --request POST --header 'Content-Type: application/json' "${GRAYLOG_URL}/api/system/inputs" --data "${input_data}")"; then
    echo "ERROR: Creating OpenTelemetry (gRPC) input failed: ${input_new}" >&2
    exit 1
  fi
  echo "Input created."
}

# Prints the id of the stream with the given title (empty if there is none).
stream_id_by_title() {
  api --fail "${GRAYLOG_URL}/api/streams" \
    | jq --raw-output --arg title "${1}" 'first(.streams[] | select(.title == $title) | .id) // empty'
}

# Prints the id of Graylog's default index set, where new streams store their messages.
default_index_set_id() {
  api --fail "${GRAYLOG_URL}/api/system/indices/index_sets" \
    | jq --raw-output '.index_sets[] | select(.default) | .id'
}

# Creates a stream, without rules (add_service_rule adds them) and started.
# A message matches when any rule matches. Matches are removed from the Default Stream.
#   stream_title: the stream's title
# Prints the new stream's id.
create_stream() {
  stream_title="${1}"
  index_set_id="$(default_index_set_id)"
  if [ -z "${index_set_id}" ]; then
    echo "Could not find the default index set, cannot create stream '${stream_title}'." >&2
    exit 1
  fi

  # matching_type must be OR: the stream has one rule per service, and a message matches only its
  # own service's rule. With Graylog's default, AND, a message would have to match every rule, so
  # the stream would stay empty once it has two services.
  stream_data='{
    "title": "'"${stream_title}"'",
    "description": "Logs from the '"${stream_title}"' services (one stream rule per OpenTelemetry service.name)",
    "matching_type": "OR",
    "remove_matches_from_default_stream": true,
    "index_set_id": "'"${index_set_id}"'"
  }'
  # --fail-with-body: fail on HTTP errors but keep Graylog's error response for the message below.
  if ! stream_new="$(api --fail-with-body --request POST --header 'Content-Type: application/json' "${GRAYLOG_URL}/api/streams" --data "${stream_data}" 2>/dev/null)"; then
    # Newer Graylog versions want the stream wrapped in a CreateEntityRequest, {"entity": {...}},
    # and reject the plain stream (6.3 rejects the wrapped one), so retry wrapped only when asked to.
    case "${stream_new}" in
      *CreateEntityRequest*)
        stream_data='{ "entity": '"${stream_data}"' }'
        if ! stream_new="$(api --fail-with-body --request POST --header 'Content-Type: application/json' "${GRAYLOG_URL}/api/streams" --data "${stream_data}")"; then
          echo "ERROR: Creating stream '${stream_title}' failed: ${stream_new}" >&2
          exit 1
        fi
        ;;
      *)
        echo "ERROR: Creating stream '${stream_title}' failed: ${stream_new}" >&2
        exit 1
        ;;
    esac
  fi
  stream_id="$(printf '%s' "${stream_new}" | jq --raw-output '.stream_id // empty')"
  if [ -z "${stream_id}" ]; then
    echo "ERROR: Creating stream '${stream_title}' failed: no stream_id in response: ${stream_new}" >&2
    exit 1
  fi
  # New streams are created paused; start it so it receives messages.
  if ! stream_resume="$(api --fail-with-body --request POST "${GRAYLOG_URL}/api/streams/${stream_id}/resume")"; then
    echo "ERROR: Starting stream '${stream_title}' failed: ${stream_resume}" >&2
    exit 1
  fi
  printf '%s' "${stream_id}"
}

# Adds a rule to the stream that matches the service's OpenTelemetry service.name, unless the
# stream already has it.
#   stream_id: the stream; service: the service name
add_service_rule() {
  stream_id="${1}"
  service="${2}"
  rules_url="${GRAYLOG_URL}/api/streams/${stream_id}/rules"
  rules="$(api --fail "${rules_url}")"
  # The id of the stream's rule "service.name = <service>" (empty if there is none)
  rule_id="$(printf '%s' "${rules}" | jq --raw-output --arg field "${SERVICE_NAME_FIELD}" --arg value "${service}" \
    'first(.stream_rules[] | select(.field == $field and .type == 1 and .value == $value and (.inverted | not)) | .id) // empty')"
  if [ -n "${rule_id}" ]; then
    echo "Stream '${GRAYLOG_STREAM}' already has a rule for '${service}' (${rule_id})."
    return
  fi

  echo "Adding a rule for '${service}' (${SERVICE_NAME_FIELD} = ${service}) to the stream '${GRAYLOG_STREAM}' ..."
  rule_data='{
    "field": "'"${SERVICE_NAME_FIELD}"'",
    "type": 1,
    "value": "'"${service}"'",
    "inverted": false,
    "description": "Logs from the '"${service}"' service"
  }'
  if ! response="$(api --fail-with-body --request POST --header 'Content-Type: application/json' "${rules_url}" --data "${rule_data}")"; then
    echo "ERROR: Adding the rule for '${service}' to the stream '${GRAYLOG_STREAM}' failed: ${response}" >&2
    exit 1
  fi
}

# Creates a pipeline rule or pipeline, or updates (PUT) the existing one with the same title, so
# Graylog matches the given source.
#   kind: rule or pipeline; title: its title; source: its source in Graylog's rule language
# Prints the id of the created or existing object; errors go to stderr, so stdout holds only the id.
apply_pipeline_object() {
  kind="${1}"
  title="${2}"
  source="${3}"
  url="${GRAYLOG_URL}/api/system/pipelines/${kind}"
  id="$(api --fail "${url}" | jq --raw-output --arg title "${title}" 'first(.[] | select(.title == $title) | .id) // empty')"
  data="$(jq --null-input --arg title "${title}" --arg source "${source}" '{ title: $title, description: "Managed by graylog-init (init-graylog.sh)", source: $source }')"
  if [ -n "${id}" ]; then
    # We update/override the pipeline object to match what is in the ${source}
    if ! response="$(api --fail-with-body --request PUT --header 'Content-Type: application/json' "${url}/${id}" --data "${data}")"; then
      echo "ERROR: Updating ${kind} '${title}' failed: ${response}" >&2
      exit 1
    fi
  else
    id="$(api --fail-with-body --request POST --header 'Content-Type: application/json' "${url}" --data "${data}" | jq --raw-output '.id? // empty')"
    if [ -z "${id}" ]; then
      echo "ERROR: Creating ${kind} '${title}' failed: no id in the response." >&2
      exit 1
    fi
  fi
  printf '%s\n' "${id}" # return the id of the rule or pipeline
}

# Applies every *.rule file in the rules directory and puts the rules in one stage of the pipeline
# PIPELINE_TITLE, built from PIPELINE_TEMPLATE.
# Prints the pipeline's id, or nothing if there are no rules; messages go to stderr.
apply_pipeline_rules() {
  pipeline_rules=""
  for rule_file in "${GRAYLOG_RULES_DIR}"/*.rule; do
    [ -e "${rule_file}" ] || continue
    # The title is the name in the rule's first line: rule "<title>"
    title="$(sed -n 's/^rule "\(.*\)".*$/\1/p' "${rule_file}" | head -n 1)"
    if [ -z "${title}" ]; then
      echo "ERROR: No 'rule \"<title>\"' line in ${rule_file}." >&2
      exit 1
    fi
    apply_pipeline_object rule "${title}" "$(cat "${rule_file}")" >/dev/null
    
    pipeline_rules="${pipeline_rules}  rule \"${title}\"${NL}"
  done

  if [ -z "${pipeline_rules}" ]; then
    echo "No rules in ${GRAYLOG_RULES_DIR}, no pipeline created." >&2
    return
  fi

  # Fill in the template: the text before a placeholder, the value, then the text after it.
  # Each line replaces the first occurrence of its placeholder.
  pipeline_source="$(cat "${PIPELINE_TEMPLATE}")"
  pipeline_source="${pipeline_source%%@TITLE@*}${PIPELINE_TITLE}${pipeline_source#*@TITLE@}"
  pipeline_source="${pipeline_source%%@RULES@*}${pipeline_rules}${pipeline_source#*@RULES@}"
  apply_pipeline_object pipeline "${PIPELINE_TITLE}" "${pipeline_source}"
}

# Connects the pipeline to the stream. to_stream sets the stream's list of pipelines,
# so other streams stay connected (to_pipeline would replace the pipeline's list of streams).
# Pipelines connected to this stream by hand are removed.
#   stream_id: the stream; pipeline_id: the pipeline to connect
connect_pipeline_to_stream() {
  stream_id="${1}"
  pipeline_id="${2}"
  connection_data='{
    "stream_id": "'"${stream_id}"'",
    "pipeline_ids": ["'"${pipeline_id}"'"]
  }'

  echo "Connecting pipeline '${PIPELINE_TITLE}' to the stream '${GRAYLOG_STREAM}' ..."
  if ! response="$(api --fail-with-body --request POST --header 'Content-Type: application/json' "${GRAYLOG_URL}/api/system/pipelines/connections/to_stream" --data "${connection_data}")"; then
    echo "ERROR: Connecting pipeline '${PIPELINE_TITLE}' to the stream '${GRAYLOG_STREAM}' failed: ${response}" >&2
    exit 1
  fi
}

# Options come before the service names; the loop stops at the first argument that is not one.
while [ "${#}" -gt 0 ]; do
  case "${1}" in
    --graylog-url | --graylog-user | --graylog-stream | --rules-dir)
      if [ "${#}" -lt 2 ]; then
        echo "ERROR: ${1} needs a value." >&2
        usage >&2
        exit 2
      fi
      case "${1}" in
        --graylog-url) GRAYLOG_URL="${2}" ;;
        --graylog-user) GRAYLOG_AUTH="${2}" ;;
        --graylog-stream) GRAYLOG_STREAM="${2}" ;;
        --rules-dir) GRAYLOG_RULES_DIR="${2}" ;;
      esac
      shift 2
      ;;
    --graylog-url=*)
      GRAYLOG_URL="${1#--graylog-url=}"
      shift
      ;;
    --graylog-user=*)
      GRAYLOG_AUTH="${1#--graylog-user=}"
      shift
      ;;
    --graylog-stream=*)
      GRAYLOG_STREAM="${1#--graylog-stream=}"
      shift
      ;;
    --rules-dir=*)
      GRAYLOG_RULES_DIR="${1#--rules-dir=}"
      shift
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
    -*)
      echo "ERROR: Unknown option ${1}." >&2
      usage >&2
      exit 2
      ;;
    *)
      break
      ;;
  esac
done

for required in "--graylog-url:${GRAYLOG_URL}" "--graylog-user:${GRAYLOG_AUTH}" "--graylog-stream:${GRAYLOG_STREAM}"; do
  if [ -z "${required#*:}" ]; then
    echo "ERROR: ${required%%:*} is required." >&2
    usage >&2
    exit 2
  fi
done

# Without a trailing slash, so "${GRAYLOG_URL}/api/..." has no double slash
GRAYLOG_URL="${GRAYLOG_URL%/}"
GRAYLOG_RULES_DIR="${GRAYLOG_RULES_DIR%/}"
# Template of the pipeline's source, with the placeholders @TITLE@ and @RULES@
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
create_otel_input

if [ "${#}" -eq 0 ]; then
  echo "ERROR: No services given, no stream created." >&2
  exit 2
fi

# The rules and the pipeline are applied first, so the stream gets the pipeline below.
pipeline_id="$(apply_pipeline_rules)"

stream_id="$(stream_id_by_title "${GRAYLOG_STREAM}")"
if [ -n "${stream_id}" ]; then
  echo "Stream '${GRAYLOG_STREAM}' already exists (${stream_id})."
else
  echo "Creating stream '${GRAYLOG_STREAM}' ..."
  stream_id="$(create_stream "${GRAYLOG_STREAM}")"
fi

for service in "${@}"; do
  add_service_rule "${stream_id}" "${service}"
done

if [ -n "${pipeline_id}" ]; then
  connect_pipeline_to_stream "${stream_id}" "${pipeline_id}"
fi
