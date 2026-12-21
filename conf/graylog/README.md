# Graylog for ds-backend's logs

ds-backend's Tomcat services send their logs to Graylog with OpenTelemetry (OTLP over gRPC):

- **The services' own logs:** the OpenTelemetry Java agent in each Tomcat (`conf/otel/otel-javaagent.sh`). The service name is the webapp's name, e.g. `ds-storage`.
- **Tomcat's access log:** the OpenTelemetry Collector next to Tomcat (`conf/otel/otel-collector.sh`). The service name is the webapp's name with `-access`, e.g. `ds-storage-access`.

All of them go to one stream, `ds-backend`, where each message keeps its service name. This README describes what a Graylog server needs for that. For local development, `docker-graylog.yml` runs a Graylog that is set up this way.

## Files

| File | What it is |
|---|---|
| `init-graylog.sh` | Sets up the input, the stream and the pipeline through Graylog's API. `--help` describes it. |
| `rules/*.rule` | Pipeline rules for the stream, e.g. `otel-short-names.rule`, which copies the service name and version to the fields `service` and `version`. |
| `rules/pipeline.template` | The pipeline the rules are put in. |
| `Dockerfile.graylog-init` | The image that runs `init-graylog.sh` in local Docker. |

## What the server needs

1. **Graylog 6** with its Data Node (or OpenSearch) and MongoDB. The setup is tested with Graylog 6.3.
2. **Port 4317/tcp** open from the Tomcat servers to Graylog, for the OpenTelemetry (gRPC) input.
   - `init-graylog.sh` creates the input without TLS, so the logs travel unencrypted. For TLS, edit the input under **System → Inputs**: give it a TLS server certificate chain and private key, and turn off "Allow Insecure Connections". Then give the Tomcat servers `https://` in the otel scripts' `--graylog-url`.
3. **Graylog's API**, reachable from where `init-graylog.sh` runs, with an admin user.
4. **Message processors:** the Stream Rule Processor must run before the Pipeline Processor, because the pipeline is connected to the stream. That is Graylog's default order; check it under **System → Configurations → Message Processors**.

## Setup

Run `init-graylog.sh` with the stream title `ds-backend` and the service names, one for each webapp and one for its access log:

```bash
conf/graylog/init-graylog.sh --graylog-url https://graylog.example.org --graylog-user admin \
    --stream-title ds-backend \
    bff bff-access ds-datahandler ds-datahandler-access ds-discover ds-discover-access \
    ds-image ds-image-access ds-license ds-license-access ds-present ds-present-access \
    ds-storage ds-storage-access
```

The names must match the service names the Tomcat servers send: a service without a stream rule ends up in Graylog's Default Stream instead. The list in `docker-graylog.yml` is the one used locally.

Running the script again is safe: it only adds what is missing, and updates the pipeline rules. Run it again when a service is added, or when a rule in `rules/` changes.

## Setup by hand

The same setup in Graylog's web interface, step by step, as an admin. Use it where the script cannot run, or to check or repair what it set up.

### 1. The OpenTelemetry input

The input is where the logs arrive: it listens on port 4317 for OTLP over gRPC, which both the Java agent and the Collector send. It turns each log record into a Graylog message and stores the OpenTelemetry resource attributes as fields, e.g. `service.name` as `otel_resource_attributes_service_name`. One input serves all the services.

1. Go to **System → Inputs**, select **OpenTelemetry (gRPC)** and click **Launch new input**.
2. Fill in:
   - **Global:** checked, so the input runs on all Graylog nodes
   - **Title:** `OpenTelemetry (gRPC)`
   - **Bind address:** `0.0.0.0`
   - **Port:** `4317`
   - **Allow Insecure Connections:** checked (no TLS; see [What the server needs](#what-the-server-needs) for TLS)
3. Click **Launch Input**. It starts at once.

### 2. The stream

A stream collects the messages that belong together, so they can be searched, shared and kept apart from everything else Graylog receives. Without it, the logs only land in the Default Stream, mixed with any other input's messages. Removing the matches from the Default Stream keeps each message stored once.

1. Go to **Streams** and click **Create stream**.
2. Fill in:
   - **Title:** `ds-backend`
   - **Description:** e.g. `Logs from the ds-backend services (one stream rule per OpenTelemetry service.name)`
   - **Index set:** `Default index set`
   - **Remove matches from 'Default Stream':** checked
3. Click **Create stream**. If the stream shows as paused in the list, start it with **More → Start Stream**.

### 3. A stream rule per service

The stream rules decide which messages go to the stream: one rule per service name. Matching exact names, rather than e.g. everything from the input, keeps out logs from anything else that sends to the same input, and makes the stream's content an explicit list. A service missing from the list ends up in the Default Stream, which is easy to spot.

1. On the stream `ds-backend`, click **More → Manage Rules**.
2. Under **Manage stream rules**, select **A message must match at least one of the following rules**. Each rule is one service, so any of them must be enough.
3. For each service name, click **Add stream rule** and fill in:
   - **Field:** `otel_resource_attributes_service_name` (the OpenTelemetry input's field for `service.name`)
   - **Type:** `match exactly`
   - **Value:** the service name, e.g. `ds-storage`
   - **Inverted:** not checked
   - **Description:** e.g. `Logs from the ds-storage service`

   Then click **Create Rule**. There are 14 names: each webapp and its access log, as in [Setup](#setup).
4. Click **I'm done!**.

### 4. The pipeline rules

Pipeline rules change messages as they are processed. The rules in `rules/` adjust the OpenTelemetry messages, e.g. `otel-short-names.rule` copies the long field names for the service name and version to `service` and `version`, which are easier to search on and to show as columns. A rule does nothing on its own: step 5 puts it in a pipeline.

For each `*.rule` file in `rules/`:

1. Go to **System → Pipelines → Manage rules** and click **Create Rule**.
2. Click **Use Source Code Editor** and paste the file's content. The rule's title comes from its `rule "..."` line.
3. Click **Create rule**.

When a rule file changes, edit the rule in the same place and paste the new content.

### 5. The pipeline

A pipeline runs its rules on the messages of the streams it is connected to. Connecting it to `ds-backend` only means the rules touch ds-backend's logs and nothing else. All the rules are in one stage, and each applies on its own wherever its condition is true. The stage setting decides whether a message goes on to a next stage, so with one stage it has no effect yet; "at least one matches" is what `pipeline.template` uses.

1. Go to **System → Pipelines → Manage pipelines** and click **Add new pipeline**.
2. **Title:** `OpenTelemetry`, and click **Create pipeline**.
3. Click **Edit** on **Stage 0** (if the pipeline has no stage yet, click **Add new stage** with **Stage** `0`):
   - **Continue processing on next stage when:** **At least one of the rules on this stage matches the message**
   - **Stage rules:** every rule from step 4, e.g. `otel short names`

   Then click **Update stage**.
4. Click **Edit connections**, select the stream `ds-backend` and save.

`rules/pipeline.template` is the same pipeline in Graylog's rule language: all the rules in stage 0, `match either`.

## After the setup

These are not done by `init-graylog.sh`; set them up by hand if needed:

- **Access:** only admins can see the stream at first. Give others access with **Streams → Share** on `ds-backend`, e.g. to a team as Viewer.
- **Retention:** the stream stores its messages in Graylog's default index set. For a retention of its own, create an index set (**System → Indices**) and select it when editing the stream.

## Checking

Search the `ds-backend` stream. Each message has the field `service`, e.g. `service:ds-storage` for a service's logs and `service:ds-storage-access` for its access log. Messages from a service that is missing in the setup are in the Default Stream, with the service name in `otel_resource_attributes_service_name`.
