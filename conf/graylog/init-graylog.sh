#!/bin/sh
# Sets up Graylog for the local stack, creating only what does not exist yet:
#   - an OpenTelemetry (gRPC) input on port 4317 (plaintext, no TLS)
#   - one stream per service, routed on the OpenTelemetry service.name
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
# The JSON is split into one key per line (at "," and "{"); awk remembers the last "id" it saw
# and prints it when it reaches "default":true, since "id" comes before "default" in each index set.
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

wait_for_api
create_otel_input

if [ "${#}" -eq 0 ]; then
  echo "ERROR: No services given, no streams created." >&2
  exit 2
fi

for service in "${@}"; do
  create_service_stream "${service}"
done
