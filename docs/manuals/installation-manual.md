# NexusPrism ERP: Installation Manual

How to install and run NexusPrism ERP in each of its two editions:

- **Part A: SaaS (hosted on Render)**: Pollux Solutions runs one installation that serves many customer
  workspaces, billed by subscription.
- **Part B: On-premise**: a customer runs NexusPrism on its own server, under a signed licence key from Pollux.
- **Part C: Developer installation**: running the code on a laptop for development and testing.

The same source code and the same Docker image recipe (`Dockerfile`) serve both editions. The on-premise image
is built with `EDITION=ON_PREMISE`, which cannot be switched back to SaaS by configuration.

Version covered: the release of 5 December 2026 (pull requests 1 to 42).

---

## Contents

- [What gets installed](#what-gets-installed)
- [Part A: SaaS on Render](#part-a-saas-on-render)
  - [A1. Free preview (demo)](#a1-free-preview-demo)
  - [A2. Production hosting](#a2-production-hosting)
  - [A3. Configuration reference](#a3-configuration-reference)
  - [A4. Updates, backups and monitoring](#a4-updates-backups-and-monitoring)
  - [A5. Custom domains](#a5-custom-domains)
- [Part B: On-premise](#part-b-on-premise)
  - [B1. Before you start](#b1-before-you-start)
  - [B2. Pollux: preparing a release](#b2-pollux-preparing-a-release)
  - [B3. Customer: installing](#b3-customer-installing)
  - [B4. Licence and first workspace](#b4-licence-and-first-workspace)
  - [B5. HTTPS](#b5-https)
  - [B6. Backups and restore](#b6-backups-and-restore)
  - [B7. Updates](#b7-updates)
  - [B8. Troubleshooting](#b8-troubleshooting)
- [Part C: Developer installation](#part-c-developer-installation)
- [Appendix: which edition to choose](#appendix-which-edition-to-choose)

---

## What gets installed

| Component | Technology | Notes |
|---|---|---|
| Core API + web portal | Java 21, Spring Boot 4.2, React 19 (built into the same jar) | One container, port 8080. Serves `/api/v1/…`, the web portal at `/` and the field app at `/field.html` |
| Database | PostgreSQL 16 | All data, including attachments, logos, photos and signatures (stored in the database) |
| Realtime gateway | Node.js 22 (`services/realtime`) | Optional today; not part of the hosted or on-premise deployment yet |
| HTTPS proxy | Caddy 2 (on-premise only, optional) | Free Let's Encrypt certificates |

Database migrations (Flyway) run automatically every time the app starts. The app connects to PostgreSQL as a
restricted role `erp_app` (no superuser, no `BYPASSRLS`), so row-level security keeps each workspace's data
separate. Migrations run as the schema owner (`erp_owner`, or the provider's owner user).

Health check: `GET /actuator/health` returns `{"status":"UP"}`.

---

# Part A: SaaS on Render

## A1. Free preview (demo)

The repository's `render.yaml` is a Render **Blueprint** that creates one free web service and one free
PostgreSQL 16 database.

1. Sign in at <https://dashboard.render.com> with GitHub and allow Render access to the
   `nexusprism-erp` repository.
2. **New → Blueprint**, pick the repository, branch `main`, **Apply**.
3. Render asks for `DEMO_ADMIN_PASSWORD` and `DEMO_VIEWER_PASSWORD` (12+ characters each). It generates
   `APP_DB_PASSWORD`, `JWT_SECRET` and `PLATFORM_ADMIN_KEY` itself.
4. Wait for the first deploy (the Docker build takes several minutes). Open the service URL.

On first start the app creates the demo workspace `pollux-group` with the POLLUX and MILLENIUM companies,
an administrator `admin@pollux.demo` and two read-only users (`finance@pollux.demo`,
`engineer@millenium.demo`).

**Free-tier limits:** the service sleeps after about 15 minutes idle (the next visit takes about a minute);
512 MB memory; **the free database expires 30 days after it is created and has no backups.** Do not keep real
business data on the free tier.

## A2. Production hosting

For real customers (including Pollux and Millenium's own live books), move to paid Render plans:

1. **Database**: in Render, create a **paid PostgreSQL 16** instance (paid instances have automatic backups and
   point-in-time recovery; check Render's current plan details). Or change `plan: free` under `databases` in
   `render.yaml`. If you move from the free database, take a dump first (see A4) and restore it into the new one.
2. **Web service**: upgrade to a paid instance type (at least 1 GB memory is recommended for production) so it
   never sleeps. Change `plan: free` under `services`, or change it in the dashboard.
3. **Environment** (web service → Environment). In addition to what the Blueprint sets:

   | Variable | Production value |
   |---|---|
   | `NEXUSPRISM_DEMO_ENABLED` | `false` once the live workspace exists (stops re-creating demo data) |
   | `NEXUSPRISM_SIGNUP_ENABLED` | `true` to let firms sign up for a free trial |
   | `NEXUSPRISM_PAYMENT_INSTRUCTIONS` | How customers pay: M-Pesa paybill and account, bank details |
   | `NEXUSPRISM_TRIAL_DAYS`, `NEXUSPRISM_TRIAL_PLAN` | Trial length (30) and plan (`BUSINESS`) |
   | `NEXUSPRISM_BILLING_DUE_DAYS`, `NEXUSPRISM_BILLING_GRACE_DAYS` | Invoice due days (7) and grace after a paid period (7) |
   | `NEXUSPRISM_LICENCE_SIGNING_KEY` | Pollux's licence private key, to issue on-premise licences (only after the public key is in the code; see B2) |
   | `JAVA_OPTS` | For a 1–2 GB instance, for example `-Xmx768m -XX:+UseG1GC` |
   | `DB_POOL_SIZE` | 10–15 on a paid database |

4. **Create the live workspace**: open `<service URL>/#/platform`, enter `PLATFORM_ADMIN_KEY` (Render →
   Environment, reveal), **Workspaces → New workspace**. See the Administrator Manual.
5. **Auto-deploy**: Render redeploys on every push to `main`. Leave it on, or switch to manual deploys for
   tighter release control.

## A3. Configuration reference

| Variable | Purpose | Default |
|---|---|---|
| `DATABASE_URL` | Owner connection string, `postgresql://user:pass@host:port/db[?sslmode=require]` (JDBC form also accepted). The entrypoint derives everything else from it | – |
| `APP_DB_PASSWORD` | Password the entrypoint gives the restricted `erp_app` role | – (required) |
| `JWT_SECRET` | Token signing secret, 32+ bytes | dev value (must override) |
| `JWT_ISSUER` | Token issuer | `nexusprism-core` |
| `PLATFORM_ADMIN_KEY` | Operator console key | dev value (must override) |
| `DB_URL`, `DB_APP_USER`, `DB_APP_PASSWORD`, `DB_OWNER_USER`, `DB_OWNER_PASSWORD` | Direct settings, if `DATABASE_URL` is not used | localhost dev values |
| `DB_POOL_SIZE` | Connections in the pool | 5 (hosted), 15 (on-premise) |
| `JAVA_OPTS` | JVM options | tuned for 512 MB |
| `NEXUSPRISM_DEMO_ENABLED`, `DEMO_ADMIN_PASSWORD`, `DEMO_VIEWER_PASSWORD` | Demo workspace | off |
| `NEXUSPRISM_SIGNUP_ENABLED`, `NEXUSPRISM_TRIAL_DAYS`, `NEXUSPRISM_TRIAL_PLAN`, `NEXUSPRISM_SIGNUP_RATE` | Self-service sign-up | off, 30, Business, 5 |
| `NEXUSPRISM_PAYMENT_INSTRUCTIONS`, `NEXUSPRISM_BILLING_DUE_DAYS`, `NEXUSPRISM_BILLING_GRACE_DAYS` | Subscription billing | –, 7, 7 |
| `NEXUSPRISM_LICENCE_SIGNING_KEY` | Issue on-premise licences (Pollux only) | – |
| `NEXUSPRISM_LICENCE`, `NEXUSPRISM_LICENCE_FILE` | On-premise licence until one is installed in the console | – |

Never commit real values of these to the repository. Render stores them encrypted.

The entrypoint accepts a pooler URL (Neon-style `-pooler`) but switches to the direct endpoint, because the
app keeps the current workspace in a per-connection setting that a transaction pooler would share.

## A4. Updates, backups and monitoring

- **Updating**: merge a pull request into `main`; Render builds and deploys it. Migrations run on start. If the
  new version fails its health check, Render keeps the previous one running.
- **Rolling back code**: Render dashboard → the service → **Events** → choose an earlier deploy → **Rollback**.
  Migrations are not undone; if a release changed the database, restore a backup taken before it.
- **Database backups**: paid Render Postgres has automatic daily backups and point-in-time recovery. In
  addition, take a logical dump before every major release and at least weekly, and keep it off Render:

      # from any machine with PostgreSQL 16 client tools; use the database's External URL from Render
      pg_dump -Fc "<external database URL>" > nexusprism-$(date +%F).dump

  Restore into an empty database with `pg_restore -d "<url>" --no-owner nexusprism-YYYY-MM-DD.dump`, then point
  `DATABASE_URL` at it.
- **Monitoring**: Render shows logs and metrics per service. The health check path is `/actuator/health`. Add an
  external uptime check (for example every 5 minutes) on the same path.

## A5. Custom domains

For a customer that wants `erp.theirfirm.co.ke`:

1. Render → web service → **Settings → Custom Domains → Add**.
2. The customer creates a CNAME record for that name pointing at the `onrender.com` address Render shows.
3. Operator console → Workspaces → **Domain**: enter the same name, so the sign-in page there shows the
   customer's branding.

---

# Part B: On-premise

The install kit is in `deploy/on-premise/` and is published with every on-premise release. Its own guide for the
customer's IT team is `deploy/on-premise/README.md`; this part summarises it and adds Pollux's side.

## B1. Before you start

**Server:**

- Linux, Ubuntu 22.04 or 24.04 recommended.
- 2 CPU cores, 4 GB memory, 40 GB disk for up to about 100 users. More disk for many attachments and photos
  (they are stored in the database).
- Docker Engine with the Compose v2 plugin.
- Internet access for KRA eTIMS and updates (the ERP itself works on a private network).

**From Pollux:**

- The **version** number (for example `1.0.0`).
- A **licence key** (`NPLIC1.…`).
- Either a **registry user name and read-only token** for `ghcr.io`, or the image file
  `nexusprism-erp-onprem-<version>.tar.gz` for servers without internet.
- The **install kit** `nexusprism-onprem-kit-<version>.zip` and `SHA256SUMS-<version>.txt`.

## B2. Pollux: preparing a release

Done once per version by Pollux, not by the customer.

1. **One-time: licence key pair.** Follow `tools/licence/README.md`: generate the key pair on a Pollux computer
   with `java LicenceTool.java keygen pollux-licence-keys`, store the private key offline, put the public key in
   `services/core/src/main/resources/licensing/licence-public-key.txt` (replacing the `NOT-SET-UP` line) and merge
   it. **This has not been done yet in this release**; until it is, the release workflow stops and the on-premise
   edition accepts no licence.
2. **Build the release**: GitHub → **Actions → Release (on-premise) → Run workflow**, give the version (for example
   `1.0.0`). Or push a tag `v1.0.0`. The workflow:
   - builds the image with `EDITION=ON_PREMISE` and pushes
     `ghcr.io/polluxsolutionsltd-coder/nexusprism-erp-onprem:<version>` and `:latest`;
   - creates GitHub release `v<version>` with the image file, the install kit zip and SHA-256 checksums.
3. **Registry access for the customer**: create a GitHub account or machine user for the customer and a
   *fine-grained or classic personal access token* with **read:packages** only, and give it access to the package.
   Or send the image file instead.
4. **Issue the licence** (operator console → Issue licences, or `LicenceTool.java issue …`) and send it with the
   version and the kit.

## B3. Customer: installing

```bash
# 1. Docker
curl -fsSL https://get.docker.com | sh
sudo usermod -aG docker $USER          # then sign out and in again

# 2. Unpack the kit
sudo mkdir -p /opt/nexusprism && sudo chown $USER /opt/nexusprism
unzip nexusprism-onprem-kit-1.0.0.zip -d /tmp && cp -r /tmp/nexusprism-1.0.0/. /opt/nexusprism/
cd /opt/nexusprism
sha256sum -c SHA256SUMS-1.0.0.txt      # if the checksum file was copied here

# 3a. With internet: sign in to Pollux's registry (paste the token as the password)
docker login ghcr.io -u <user name from Pollux>
# 3b. Without internet: copy nexusprism-erp-onprem-1.0.0.tar.gz into /opt/nexusprism instead

# 4. Install
./install.sh 1.0.0
```

`install.sh`:

1. creates `.env` from `.env.example` with fresh random passwords and keys (mode 600), and never replaces secrets
   that already exist, so it is safe to run again;
2. loads the image from the file, or pulls it from the registry;
3. starts PostgreSQL 16 and the app (and Caddy if `DOMAIN` is set);
4. waits for `/actuator/health` and prints the address and the **operator key**.

**Keep `.env` safe and backed up.** It holds the database passwords, the JWT secret and the operator key.

Settings in `.env`:

| Setting | Meaning |
|---|---|
| `NEXUSPRISM_VERSION` | Version to run |
| `NEXUSPRISM_IMAGE` | Image name (leave as is) |
| `HTTP_PORT` | Port on the server, default 8080 |
| `DOMAIN` | Internet domain for automatic HTTPS; blank on a private network |
| `TZ` | Time zone, default `Africa/Nairobi` |
| `POSTGRES_PASSWORD`, `DB_OWNER_PASSWORD`, `APP_DB_PASSWORD`, `JWT_SECRET`, `PLATFORM_ADMIN_KEY` | Generated secrets. Do not change after installing |
| `JAVA_OPTS` | App memory, default 1 GB heap |
| `BACKUP_KEEP` | Number of backups `backup.sh` keeps, default 14 |

## B4. Licence and first workspace

1. Open `http://<server>:8080/#/platform` and enter the operator key.
2. **Licence** tab: paste the key, **Check the key**, **Install this licence**. Until then everything is read-only.
   (Alternatively, put the key in `licence/licence.txt`; a key installed in the console wins.)
3. **Workspaces → New workspace**: organisation, first company (country and currency) and first administrator.
4. Sign in at `http://<server>:8080` with the workspace address, the administrator's email and password.
5. Continue with the Administrator Manual's *New workspace checklist*.

## B5. HTTPS

- **Internet-facing server with a domain** (for example `erp.yourfirm.co.ke` pointing at the server): set
  `DOMAIN=erp.yourfirm.co.ke` in `.env` and run `./install.sh` again. Caddy obtains and renews a Let's Encrypt
  certificate. Ports 80 and 443 must be open.
- **Private network**: use your own reverse proxy with your internal certificate in front of port 8080, or use
  plain `http://<server>:8080` inside the network. To listen only on localhost behind your proxy, set
  `HTTP_BIND=127.0.0.1` in `.env`.

## B6. Backups and restore

```bash
./backup.sh            # saves backups/nexusprism-<date-time>.dump, keeps the newest BACKUP_KEEP
```

Nightly with cron (`crontab -e`):

```
30 1 * * * /opt/nexusprism/backup.sh >> /opt/nexusprism/backups/backup.log 2>&1
```

The dump contains everything, including attachments. **Copy `backups/` and `.env` to another machine or cloud
storage regularly**; a backup on the same disk does not survive a disk failure.

Restore (replaces all current data; asks you to type `RESTORE`):

```bash
./restore.sh backups/nexusprism-2027-01-31-013000.dump
```

To move to a new server: install the same version with the **same `.env`**, then restore the latest dump.

## B7. Updates

```bash
./update.sh 1.1.0
```

Takes a backup, loads or pulls the new image, updates `NEXUSPRISM_VERSION`, restarts and waits for the health
check. The database is migrated automatically on start, so going back to an older version needs the backup
taken by `update.sh`.

## B8. Troubleshooting

| Symptom | Check |
|---|---|
| App does not start | `docker compose logs --tail 200 app` |
| Status | `docker compose ps`; `curl http://localhost:8080/actuator/health` |
| Restart | `docker compose restart app` |
| "Could not download the image" | `docker login ghcr.io` with Pollux's token, or use the image file |
| Everything read-only | No licence, an invalid one, or expired past its grace days: install a new key |
| Out of memory | Raise `JAVA_OPTS` `-Xmx` and the server's memory |

Send Pollux support the log and the version from `.env`, never the secrets.

**Responsibilities:** the customer's IT team runs the server, operating system updates, firewall, HTTPS and
backups. Pollux provides versions, fixes, licence keys and support within the support period on the licence.

---

# Part C: Developer installation

Prerequisites: Java 21, Node.js 22, Docker (or a local PostgreSQL 16), Git.

```bash
git clone https://github.com/polluxsolutionsltd-coder/nexusprism-erp.git
cd nexusprism-erp

docker compose up -d                                   # PostgreSQL 16 (+ init.sql roles) and Redis
(cd services/core && ./gradlew bootRun)                # core API on :8080, runs migrations
(cd services/realtime && npm install && npm run dev)   # optional realtime gateway on :8090
(cd web && npm install && npm run dev)                 # web portal on :5173
./scripts/seed-dev.sh                                  # creates the pollux-group workspace
```

Sign in at <http://localhost:5173> with organisation `pollux-group`, `admin@pollux.test`,
`change-me-dev-password`. Development defaults are for local use only.

Tests:

```bash
cd services/core && ./gradlew test      # needs PostgreSQL with infra/db/init.sql applied
cd services/realtime && npm test
cd web && npm run build
```

To build the production image locally:

```bash
docker build -t nexusprism-erp:local .                                         # SaaS edition
docker build --build-arg EDITION=ON_PREMISE --build-arg VERSION=1.0.0-local -t nexusprism-erp-onprem:local .
```

---

## Appendix: which edition to choose

| | SaaS (hosted by Pollux) | On-premise |
|---|---|---|
| Who runs the server | Pollux, on Render | The customer's IT team |
| How it is paid | Monthly or yearly plan per workspace | Licence key (users, companies, end date) |
| Updates | Automatic | Customer runs `update.sh` when Pollux sends a version |
| Backups | Pollux (Render backups + dumps) | Customer (`backup.sh`, off-site copies) |
| Internet needed | Yes, by users | Only for eTIMS and updates |
| Own domain and branding | Yes | Yes |
| Self-service sign-up | Optional | Off |
