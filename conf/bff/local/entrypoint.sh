#!/bin/sh
# Use 'tr' to ensure no weird characters snuck in, though envsubst is usually clean
envsubst < /usr/local/tomcat/conf/bff-configs/bff-devel.template.yaml > /usr/local/tomcat/conf/bff-configs/bff-devel.yaml
rm /usr/local/tomcat/conf/bff-configs/bff-devel.template.yaml
chmod 644 /usr/local/tomcat/conf/bff-configs/bff-devel.yaml
# Start the OpenTelemetry Collector that sends the access log to Graylog
/opt/otelcol/install-otelcol.sh start --home /opt/otelcol
# Start Tomcat
exec "$@"