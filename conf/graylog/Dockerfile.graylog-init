# Image for the graylog-init service in docker-graylog.yml: curl plus jq for reading the
# Graylog API's JSON responses in init-graylog.sh.
FROM curlimages/curl:8.23.0

USER root
RUN apk add --no-cache jq
USER curl_user
