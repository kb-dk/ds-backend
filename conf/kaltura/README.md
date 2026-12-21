# Kaltura cache logs to Graylog

`upload-kaltura-logs.sh` sends the Kaltura cache access logs (`se-cache-NN-http[s]-access-YYYYMMDD.log.gz`) to a Graylog stream. Graylog parses the lines with the pipeline rules in `conf/graylog/rules/kaltura`. Run `./upload-kaltura-logs.sh --help` for all options.

Before it sends a file, the script asks Graylog's API whether the stream has the file's lines already, so a file is not sent twice. That needs an API user. This README describes how to set one up with an access token, and how to give the token to the script.

Graylog itself must be set up first: `init-graylog.sh --kaltura-stream kaltura` creates the GELF HTTP input, the `kaltura` stream and its pipeline.

## Why a token

A token belongs to a user with only the permissions the script needs, not to a person. It can expire, and it can be deleted without changing anyone's password.

The examples use `https://graylog.example.org` with Graylog's API on port 9000, the stream `kaltura` and the user `kaltura-upload`. Replace them with your own.

## 1. A role for the legacy search API

The script counts a file's messages with Graylog's legacy search API (`/api/search/universal/relative`). It needs the permission `searches:relative`, which only the built-in Admin role has. Graylog Open cannot create roles in its web interface, so create one with the API, as an admin (curl asks for the password):

```bash
curl -u admin -H 'X-Requested-By: cli' -H 'Content-Type: application/json' \
    -X POST https://graylog.example.org:9000/api/roles \
    -d '{"name": "Kaltura Upload", "description": "Search by relative time range (legacy search API), for upload-kaltura-logs.sh", "permissions": ["searches:relative"], "read_only": false}'
```

Do this once per Graylog server.

## 2. The user

In Graylog, go to **System → Users and Teams → Create user**:

- **Username:** `kaltura-upload`, with a name, an email and a password. The script does not use the password, so make it long and random.
- **Roles:** `Reader` and `Kaltura Upload`.

## 3. Access to the stream

Go to **Streams**, click **Share** on the `kaltura` stream, add the user `kaltura-upload` and give it **Viewer**.

Without it, Graylog does not count the stream's messages for the user. If the user can read no stream at all, Graylog refuses and the script stops. If it can read other streams but not this one, Graylog answers 0, and the script would send files that are in Graylog already.

## 4. The token

By default only admins can create tokens (**System → Configurations → Users**: "Allow users to create personal access tokens" is disabled), so create it as an admin:

1. Go to **System → Users and Teams**, and in the row of `kaltura-upload` click **More → Edit tokens**.
2. **Token Name:** e.g. `upload-kaltura-logs`, after where it is used.
3. **Token TTL:** how long the token is valid, e.g. `P365D` for a year. The default is 30 days ("Default TTL for new tokens" on the same configuration page). When the token expires, the script stops with error 401; create a new one and replace it in the netrc file.
4. Click **Create Token** and copy the token. Graylog shows it only once.

The token page lists the user's tokens with their expiry date and last access, and deletes a token that is no longer needed.

## 5. Use the token with the script

A token is used as the user name, with the password `token`.

### In a netrc file (recommended, also for cron)

Put the token in a netrc file that only you can read, e.g. `~/.graylog-netrc`:

```bash
touch ~/.graylog-netrc
chmod 600 ~/.graylog-netrc
```

Then add one line to it with an editor, with Graylog's host name (without `https://` and without a port) and the token:

```
machine graylog.example.org login <token> password token
```

The host must be the one in `--graylog-url`; otherwise curl sends no user and Graylog answers 401.

Then give the file to the script with `--graylog-netrc`:

```bash
upload-kaltura-logs.sh --graylog-url https://graylog.example.org --graylog-stream kaltura \
    --graylog-netrc ~/.graylog-netrc --date "$(date +%F)" --logs-dir /deic-kaltura-logs
```

`--date "$(date +%F)"` picks the files written today, which hold yesterday's lines, so the same command works every day. Add `--dry-run` to see which files it would send without sending anything.

### On the command line

For a single run by hand, `--graylog-user` also takes the token:

```bash
upload-kaltura-logs.sh --graylog-url https://graylog.example.org --graylog-stream kaltura \
    --graylog-user <token>:token --date "$(date +%F)" --logs-dir /deic-kaltura-logs
```

The token then ends up in the shell history. To avoid that, give only `--graylog-user <token>` and type `token` when the script asks for the password. The script never passes the token or password to curl on its command line, so neither shows up in the server's process list.

## Ports

The script adds a port to `--graylog-url`: the lines go to the GELF HTTP input on port 12201 (`--graylog-port-log`), the questions to the API on port 9000 (`--graylog-port-api`), both with the URL's scheme. If the API is behind a proxy on the normal HTTPS port, add `--graylog-port-api 443`.
