# OpenTelemetry for the Tomcat services in Docker (Dockerfile stage tomcat-otel). Sourced by their
# entrypoint.sh before Tomcat starts, so the exported variables reach Tomcat and its Java agent:
#   - service.name: the webapp's Maven artifactId (e.g. ds-storage), unless OTEL_SERVICE_NAME is set
#   - service.version: the webapp's Maven version, unless OTEL_RESOURCE_ATTRIBUTES has one
#   - starts the OpenTelemetry Collector that sends Tomcat's access log to Graylog
# The values come from the webapp's pom.properties, which its Dockerfile stage copies to /opt/otel.

otel_pom=/opt/otel/pom.properties

if [ -z "${OTEL_SERVICE_NAME:-}" ]; then
    OTEL_SERVICE_NAME="$(sed -n 's/^artifactId=//p' "${otel_pom}")"
    export OTEL_SERVICE_NAME
fi

case "${OTEL_RESOURCE_ATTRIBUTES:-}" in
    *service.version=*) ;;
    *)
        otel_version="$(sed -n 's/^version=//p' "${otel_pom}")"
        export OTEL_RESOURCE_ATTRIBUTES="${OTEL_RESOURCE_ATTRIBUTES:+${OTEL_RESOURCE_ATTRIBUTES},}service.version=${otel_version}"
        ;;
esac

/opt/otelcol/otel-collector.sh start --home /opt/otelcol
