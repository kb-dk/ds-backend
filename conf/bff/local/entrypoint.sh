#!/bin/sh
# Use 'tr' to ensure no weird characters snuck in, though envsubst is usually clean
envsubst < /usr/local/tomcat/conf/bff-configs/bff-devel.template.yaml > /usr/local/tomcat/conf/bff-configs/bff-devel.yaml
rm /usr/local/tomcat/conf/bff-configs/bff-devel.template.yaml
chmod 644 /usr/local/tomcat/conf/bff-configs/bff-devel.yaml

# OpenTelemetry: send bff's Maven version as service.version, unless OTEL_RESOURCE_ATTRIBUTES already has one
version=$(sed -n 's/^version=//p' /opt/otel/bff-pom.properties)
case "${OTEL_RESOURCE_ATTRIBUTES}" in
    *service.version=*) ;;
    *) export OTEL_RESOURCE_ATTRIBUTES="${OTEL_RESOURCE_ATTRIBUTES:+${OTEL_RESOURCE_ATTRIBUTES},}service.version=${version}" ;;
esac

# Start the OpenTelemetry Collector that sends the access log to Graylog
/opt/otelcol/install-otel-collector.sh start --home /opt/otelcol

# Start Tomcat
exec "$@"