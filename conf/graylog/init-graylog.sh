#!/bin/sh
# Sets up Graylog for the local stack, creating only what does not exist yet:
#   - an OpenTelemetry (gRPC) input on port 4317 (plaintext, no TLS)
#   - one stream per service, routed on the OpenTelemetry service.name
#   - a pipeline rule per *.rule file in GRAYLOG_RULES_DIR, all in the pipeline "OpenTelemetry",
#     which is connected to the service streams. Unlike inputs and streams, rules and the
#     pipeline are updated on every run, so changes to the rule files take effect.
#
# Usage: init-graylog.sh service [service ...]
#   Each argument is a service name (its OpenTelemetry service.name) that gets its own stream,
#   e.g. init-graylog.sh bff ds-storage. At least one service is required: without arguments,
#   the input is still created, but the script then exits with code 2.
#
# Run once per `docker compose up` by the graylog-init service in docker-graylog.yml, which
# passes the service names in its command.
# Inputs and streams are stored in MongoDB, so they are only created on the first run.
set -o errexit -o nounset

GRAYLOG_URL="${GRAYLOG_URL:-http://graylog:9000}"
GRAYLOG_AUTH="${GRAYLOG_AUTH:-admin:admin}"
OTEL_INPUT_TYPE="org.graylog.inputs.otel.OTelGrpcInput"
# Field the OpenTelemetry input stores the resource attribute service.name in
SERVICE_NAME_FIELD="otel_resource_attributes_service_name"
# Directory with pipeline rules (*.rule files in Graylog's rule language)
GRAYLOG_RULES_DIR="${GRAYLOG_RULES_DIR:-/rules}"
PIPELINE_TITLE="OpenTelemetry"

api() {
  curl --silent --show-error --user "${GRAYLOG_AUTH}" --header 'Accept: application/json' --header 'X-Requested-By: graylog-init' "${@}"
}

wait_for_api() {
  echo "Waiting for the Graylog API at ${GRAYLOG_URL} ..."
  i=0
  until api --output /dev/null --fail "${GRAYLOG_URL}/api/system/inputs" 2>/dev/null; do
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

# Prints the id of Graylog's default index set, where new streams store their messages.
default_index_set_id() {
  api --fail "${GRAYLOG_URL}/api/system/indices/index_sets" \
    | jq --raw-output '.index_sets[] | select(.default) | .id'
}

# Creates a stream named after the service, holding the messages whose service.name matches.
# Matches are removed from the Default Stream, so each service's logs are kept apart.
create_service_stream() {
  service="${1}"
  streams="$(api --fail "${GRAYLOG_URL}/api/streams")"
  if printf '%s' "${streams}" | jq --exit-status --arg title "${service}" '.streams[] | select(.title == $title)' >/dev/null; then
    echo "Stream '${service}' already exists."
    return
  fi
  index_set_id="$(default_index_set_id)"
  if [ -z "${index_set_id}" ]; then
    echo "Could not find the default index set, cannot create stream '${service}'." >&2
    exit 1
  fi
  echo "Creating stream '${service}' (${SERVICE_NAME_FIELD} = ${service}) ..."
  stream_data='{
    "title": "'"${service}"'",
    "description": "Logs from the '"${service}"' service (OpenTelemetry service.name = '"${service}"')",
    "matching_type": "AND",
    "remove_matches_from_default_stream": true,
    "index_set_id": "'"${index_set_id}"'",
    "rules": [
      { "field": "'"${SERVICE_NAME_FIELD}"'", "type": 1, "value": "'"${service}"'", "inverted": false }
    ]
  }'
  # --fail-with-body: fail on HTTP errors but keep Graylog's error response for the message below.
  if ! stream_new="$(api --fail-with-body --request POST --header 'Content-Type: application/json' "${GRAYLOG_URL}/api/streams" --data "${stream_data}")"; then
    echo "ERROR: Creating stream '${service}' failed: ${stream_new}" >&2
    exit 1
  fi
  stream_id="$(printf '%s' "${stream_new}" | jq --raw-output '.stream_id // empty')"
  if [ -z "${stream_id}" ]; then
    echo "ERROR: Creating stream '${service}' failed: no stream_id in response: ${stream_new}" >&2
    exit 1
  fi
  # New streams are created paused; start it so it receives messages.
  if ! stream_resume="$(api --fail-with-body --request POST "${GRAYLOG_URL}/api/streams/${stream_id}/resume")"; then
    echo "ERROR: Starting stream '${service}' failed: ${stream_resume}" >&2
    exit 1
  fi
  echo "Stream '${service}' created and started."
}

# Prints the id of the stream with the given title (empty if there is none).
stream_id_by_title() {
  api --fail "${GRAYLOG_URL}/api/streams" \
    | jq --raw-output --arg title "${1}" '.streams[] | select(.title == $title) | .id'
}

# Creates or updates (by title) a pipeline rule or pipeline, so Graylog matches the given source.
#   kind: rule or pipeline; title: its title; source: its source in Graylog's rule language
apply_pipeline_object() {
  kind="${1}"
  title="${2}"
  source="${3}"
  url="${GRAYLOG_URL}/api/system/pipelines/${kind}"
  existing="$(api --fail "${url}" | jq --compact-output --arg title "${title}" 'first(.[] | select(.title == $title)) // empty')"
  data="$(jq --null-input --arg title "${title}" --arg source "${source}" '{ title: $title, description: "Managed by graylog-init (init-graylog.sh)", source: $source }')"
  if [ -z "${existing}" ]; then
    echo "Creating ${kind} '${title}' ..."
    if ! response="$(api --fail-with-body --request POST --header 'Content-Type: application/json' "${url}" --data "${data}")"; then
      echo "ERROR: Creating ${kind} '${title}' failed: ${response}" >&2
      exit 1
    fi
  elif [ "$(printf '%s' "${existing}" | jq --raw-output '.source')" = "${source}" ]; then
    echo "The ${kind} '${title}' is up to date."
  else
    echo "Updating ${kind} '${title}' ..."
    id="$(printf '%s' "${existing}" | jq --raw-output '.id')"
    if ! response="$(api --fail-with-body --request PUT --header 'Content-Type: application/json' "${url}/${id}" --data "${data}")"; then
      echo "ERROR: Updating ${kind} '${title}' failed: ${response}" >&2
      exit 1
    fi
  fi
}

# Applies every *.rule file in GRAYLOG_RULES_DIR, puts the rules in one stage of the pipeline
# PIPELINE_TITLE, and connects that pipeline to the given service streams (and only those).
apply_pipeline() {
  pipeline_rules=""
  for rule_file in "${GRAYLOG_RULES_DIR}"/*.rule; do
    [ -e "${rule_file}" ] || continue
    # The title is the name in the rule's first line: rule "<title>"
    title="$(sed -n 's/^rule "\(.*\)".*$/\1/p' "${rule_file}" | head -n 1)"
    if [ -z "${title}" ]; then
      echo "ERROR: No 'rule \"<title>\"' line in ${rule_file}." >&2
      exit 1
    fi
    apply_pipeline_object rule "${title}" "$(cat "${rule_file}")"
    pipeline_rules="${pipeline_rules}  rule \"${title}\"
"
  done
  if [ -z "${pipeline_rules}" ]; then
    echo "No rules in ${GRAYLOG_RULES_DIR}, no pipeline created."
    return
  fi

  apply_pipeline_object pipeline "${PIPELINE_TITLE}" "pipeline \"${PIPELINE_TITLE}\"
stage 0 match either
${pipeline_rules}end"

  pipeline_id="$(api --fail "${GRAYLOG_URL}/api/system/pipelines/pipeline" \
    | jq --raw-output --arg title "${PIPELINE_TITLE}" 'first(.[] | select(.title == $title)) | .id')"
  stream_ids="[]"
  for service in "${@}"; do
    stream_ids="$(printf '%s' "${stream_ids}" | jq --compact-output --arg id "$(stream_id_by_title "${service}")" '. + [$id]')"
  done
  connection_data="$(jq --null-input --arg pipeline_id "${pipeline_id}" --argjson stream_ids "${stream_ids}" \
    '{ pipeline_id: $pipeline_id, stream_ids: $stream_ids }')"
  echo "Connecting pipeline '${PIPELINE_TITLE}' to the streams: ${*}"
  if ! response="$(api --fail-with-body --request POST --header 'Content-Type: application/json' "${GRAYLOG_URL}/api/system/pipelines/connections/to_pipeline" --data "${connection_data}")"; then
    echo "ERROR: Connecting pipeline '${PIPELINE_TITLE}' failed: ${response}" >&2
    exit 1
  fi
}

wait_for_api
create_otel_input

if [ "${#}" -eq 0 ]; then
  echo "ERROR: No services given, no streams created." >&2
  exit 2
fi

for service in "${@}"; do
  stream_id=$(stream_id_by_title "${service}")
  create_service_stream "${service}"
done

apply_pipeline "${@}"
