# NexusPrism ERP on your own server

This kit installs NexusPrism ERP on a server you run, with its database. It needs a licence key from
Pollux Solutions.

## What you need

- A Linux server: Ubuntu 22.04 or 24.04 recommended. 2 CPU cores, 4 GB memory and 40 GB disk suit
  up to about 100 users. Add disk for documents and photos.
- Docker Engine with the Compose plugin.
- From Pollux: the version number, a licence key, and either access to Pollux's image registry (a
  user name and token) or the image file `nexusprism-erp-onprem-<version>.tar.gz`.
- Internet access from the server for KRA eTIMS, email and updates. The ERP itself works on a
  private network.

## 1. Install Docker

    curl -fsSL https://get.docker.com | sh
    sudo usermod -aG docker $USER     # then sign out and in again

## 2. Install NexusPrism

Unpack the kit, for example into `/opt/nexusprism`, and run the installer with your version:

    cd /opt/nexusprism
    docker login ghcr.io -u <user name from Pollux>     # paste the token from Pollux as the password
    ./install.sh 1.0.0

Without internet, put `nexusprism-erp-onprem-1.0.0.tar.gz` in the same folder and skip `docker login`.

The installer makes `.env` with new random passwords and keys, starts the database and the app, and
prints the address and the **operator key**.

**Keep `.env` safe and backed up.** It holds the passwords to the database and the operator key.

## 3. Licence and first workspace

1. Open `http://<server>:8080/#/platform` and enter the operator key.
2. **Licence** tab: paste the licence key from Pollux, **Check the key**, then **Install this licence**.
   Until a licence is installed, everything is read-only.
3. **Workspaces** tab: **New workspace**, with your organisation, first company and administrator.
4. Sign in at `http://<server>:8080` with the workspace address and the administrator's email.

The administrator then sets up users, roles and branding from Overview, as on the hosted service.

## HTTPS

On a server reachable from the internet with a domain name (such as `erp.yourfirm.co.ke`) pointing
at it: set `DOMAIN=erp.yourfirm.co.ke` in `.env` and run `./install.sh` again. A free certificate is
obtained and renewed automatically; ports 80 and 443 must be open.

On a private network, put the app behind your own HTTPS proxy, or use `http://<server>:8080`.

## Backups

    ./backup.sh

saves the database to `backups/` and keeps the newest 14 (`BACKUP_KEEP` in `.env`). Run it every
night with cron (`crontab -e`):

    30 1 * * * /opt/nexusprism/backup.sh >> /opt/nexusprism/backups/backup.log 2>&1

**Copy `backups/` and `.env` to another machine or cloud storage regularly.** A backup on the same
disk does not survive a disk failure.

To put a backup back (this replaces all current data):

    ./restore.sh backups/nexusprism-2027-01-31-013000.dump

This also works on a new server: install with the same `.env` first, then restore.

## Updates

Pollux sends the new version number. Then:

    ./update.sh 1.1.0

It takes a backup, gets the new version, and restarts. The database is updated automatically when
the new version starts, so going back to an older version needs the backup taken before the update.

## Renewing the licence

Pollux sends a new licence key before the old one ends. Install it in the operator console's
**Licence** tab; it works straight away. Everyone sees a reminder 30 days before the end. After the
end date there are grace days (usually 14); then the ERP turns read-only until a new key is
installed. No data is ever deleted.

## Who does what

| You (the customer's IT team) | Pollux Solutions |
|---|---|
| The server, its operating system and security updates | New versions and fixes |
| Running and storing backups | Licence keys and renewals |
| HTTPS, firewall, user accounts | Support, within the support period on the licence |

## Help

- Logs: `docker compose logs --tail 200 app`
- Status: `docker compose ps`, and `curl http://localhost:8080/actuator/health`
- Restart: `docker compose restart app`

Send the log and the version (in `.env`) to Pollux support.
