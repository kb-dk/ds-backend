# Developer documentation

This project is a repository found at [github](https://github.com/kb-dk/ds-backend) from the Royal Danish Library.

The information in this document is aimed at developers who are going to work at the Digitale Samlinger project.

The repository is the "parent" project with several ds-xxx modules in subdirectories. The parent pom.xml serves two
purposes:

- Defines the shared configuration for all the ds-xxx modules
- Lists which modules belong to the project

# Local development

```shell
git clone git@github.com:kb-dk/ds-backend.git
```

If you want to use Docker to have all services up and running locally you need to clone `aegis` which contains the .env
file.

```shell
cd ds-backend
git clone git@github.com:kb-dk/aegis.git
```

You also need to clone the frontend `ds-web` repository. `ds-web` should not be cloned into the `ds-backend`
directory, but be beside it. Then clone `aegis` inside `ds-web`.

```shell
cd ..
git clone git@github.com:kb-dk/ds-web.git
cd ds-web
git clone git@github.com:kb-dk/aegis.git
docker compose up --detach --build
```

Your folder structure should now look like this:

```text
{folder_where_you_have_your_repositories}
├── {some_random_repository}
├── ds-web
│   └── aegis
└── ds-backend
    ├── aegis
    ├── ds-{xxx}
    └── ...
```

In some situations, Keycloak needs to use the same hostname both on your computer and inside the container. To set this
up, add the following line to your `/etc/hosts` file:

```text
127.0.0.1 keycloak.local
```

This tells your computer that the address `keycloak.local` points to your local machine `(127.0.0.1)`.

## Start the Docker services

**You can always check `docker-compose.yml` for what port different services uses.**

```shell
docker compose up --detach --build
```

### Service logs

Shows all containers logs:

```shell
docker compose logs --follow
```

To view logs from one container, run:
example:
`docker compose logs ds-discover`

## Load data

### Get a Keycloak token (valid for 1 hour)

```shell
export ACCESS_TOKEN=$(curl --request POST "http://keycloak.local:8087/realms/DS/protocol/openid-connect/token" \
--data "client_id=kb-ad" \
--data "client_secret=my-super-secure-dev-secret-12345" \
--data "username=testuser" \
--data "password=password123" \
--data "grant_type=password" \
| jq --raw-output .access_token)
```

**Note**
The Keycloak container may take a moment to start. If you get a connection error like the following
`curl: (56) Recv failure: Connection reset by peer`, wait a few seconds and try again.

### Fetch records from Preservica and save it in `ds_records` table:

```shell
curl --request GET "http://localhost:8084/ds-datahandler/v1/oai/import/delta?oaiTarget=stage_preservica_dr_arkiv" \
--header "Authorization: Bearer $ACCESS_TOKEN"
```

### Fetch rerun clusters from remote database (takes 3-10 minutes):

```shell
curl --request POST "http://localhost:8084/ds-datahandler/v1/rerun-clusters" \
--header "Authorization: Bearer $ACCESS_TOKEN"
```

### Fetch summaries from remote database:

```shell
curl --request POST "http://localhost:8084/ds-datahandler/v1/summaries" \
--header "Authorization: Bearer $ACCESS_TOKEN"
```

### Index records in Solr (we only have one collection (read and write in one))

tv

```shell
curl --request GET "http://localhost:8084/ds-datahandler/v1/solr/index?origin=ds.tv&type=full" \
--header "Authorization: Bearer $ACCESS_TOKEN"
```

radio

```shell
curl --request GET "http://localhost:8084/ds-datahandler/v1/solr/index?origin=ds.radio&type=full" \
--header "Authorization: Bearer $ACCESS_TOKEN"
```

When you have used the following commands you can see the data in Solr here: `http://localhost:8089`.

### Kaltura upload

```shell
curl --request POST "http://localhost:8084/ds-datahandler/v1/kaltura/deltaupload" \
--header "Authorization: Bearer $ACCESS_TOKEN"
```

### Kaltura validation

Checks that the kaltura_ids in ds-storage point to READY entries in Kaltura. Can not run while a Kaltura upload is
running. Use `dryRun=true` to only log what would be changed. A dry run creates no job and can run alongside a
Kaltura upload.

```shell
curl --request POST "http://localhost:8084/ds-datahandler/v1/kaltura/validate?dryRun=true" \
--header "Authorization: Bearer $ACCESS_TOKEN"
```

The call returns `204` with no body once the run is done. The dry run result is only in the log, which has the
summary and one line per affected record. All of them contain `DRY RUN`:

```shell
docker logs ds-datahandler 2>&1 | grep "DRY RUN"
```

### Reindex Solr

So kaltura_id can be found in Solr

tv

```shell
curl --request GET "http://localhost:8084/ds-datahandler/v1/solr/index?origin=ds.tv&type=full" \
--header "Authorization: Bearer $ACCESS_TOKEN"
```

radio

```shell
curl --request GET "http://localhost:8084/ds-datahandler/v1/solr/index?origin=ds.radio&type=full" \
--header "Authorization: Bearer $ACCESS_TOKEN"
```

### View the Frontend

Open your browser and go to `http://localhost:3000`. Search for `has_kaltura_id:true` and click on a record to play the
video.

# Deploy services

If you need to deploy the services, first run `mvn clean package` or `mvn clean install` in the root of "ds-backend"
folder. Look in aegis README.md for a guide.

## Update databases with Flyway

You need to have `Flyway` installed on your pc (go down to
`Installing on Linux`): https://www.red-gate.com/hub/product-learning/flyway/installing-and-upgrading-the-flyway-cli/

### Commands

#### Info

Replace everything in {curly brackets} with your own values.
Prints the details and status information about all the migrations.

```shell
flyway -url="jdbc:postgresql://{server}:{port}/{database}" \
-user="{username}" \
-schemas="{schema}" \
-password="{password}" \
-locations="filesystem:ds-{module}/src/main/resources/db/migration/ds-{module}" \
info
```

#### Migrate

Replace everything in {curly brackets} with your own values.
Migrates the schema to the latest version. Flyway will create the schema history table automatically if it doesn't
exist.

```shell
flyway -url="jdbc:postgresql://{server}:{port}/{database}" \
-user="{username}" \
-schemas="{schema}" \
-password="{password}" \
-locations="filesystem:ds-{module}/src/main/resources/db/migration/ds-{module}" \
migrate
```

### How Flyway SQL files are stored in a release

Each module release comes with a zip file that holds the database changes (the SQL files). The zip contains the
migrations and `ds-{module}.build.properties` which tells you how and when this release was built.

You can find this zip file (`ds-{module}-{version}-flyway.zip`) in two places:

- In `Nexus`, next to the `war` file.
    - This is useful because you can obtain the SQL for a module release without unpacking the war.
- Inside the release tarball (`tar.gz`), in the top folder.
    - This is useful because the tarball keeps the migrations bound to the war they were built alongside

You can copy the zip file using maven:

```shell
mvn dependency:copy -Dartifact=dk.kb.{module}:ds-{module}:{version}:zip:flyway
```

### Updating environments for each module using a database

When updating `dev` environment:

1. Stand in root of `ds-backend` directory.
2. Run `info` to see the current state of the database.
3. Run `migrate` to apply the new changes.
4. Run `info` again to check that the changes worked.

When updating `dev-release`, `stage`, and `prod` environment:

1. Fetch the zip from the release following the steps from `How Flyway SQL files are stored in a release`.
2. Stand beside the zip file.
3. Run `info` to see the current state of the database. Change the `locations` to match the path for the SQL files.
4. Run `migrate` to apply the new changes. Change the `locations` to match the path for the SQL files.
5. Run `info` again to check that the changes worked. Change the `locations` to match the path for the SQL files.

# Purpose

The purpose of a maven-multi-project is to consolidate all versions in the parent pom so that the submodules only depend
on dependencies noted in the parent pom file. If a version changes in the parent pom all submodules are updated at once.

If a submodule use a specific dependency only for that module it can be added in the submodule having the version
specified - hence it is not added to the parent pom.

We have chosen to define the build version in the parent pom which is inherited by all submodules. In that way the build
ensures that the dependencies between submodules are consistent. This choice implies that all modules should be released
when doing a hotfix or a new major release. In the future the dependencies between the submodules must be replaced by
loose coupling REST services.