# NexusPrism ERP: Source Code Access and Backup

Where the source code of NexusPrism ERP lives, how to get it, where its backups are, and how to restore from them.
This covers the **source code**. Backing up **business data** (the database) is in the
[Installation Manual](installation-manual.md) (A4 for the hosted service, B6 for on-premise).

---

## 1. Where the code is

| What | Where |
|---|---|
| Master copy (Git repository) | GitHub: <https://github.com/polluxsolutionsltd-coder/nexusprism-erp> |
| Owner | GitHub account `polluxsolutionsltd-coder` (Pollux Solutions) |
| Main branch | `main`: every change arrives through a pull request with CI checks |
| Visibility | **Public** at the time of writing (5 December 2026): anyone on the internet can read and download it. See section 6 |
| Hosted app built from it | Render web service deployed from `main` via `render.yaml` |
| On-premise images (once released) | GitHub Container Registry: `ghcr.io/polluxsolutionsltd-coder/nexusprism-erp-onprem` |

## 2. How to access the code

### 2.1 In the browser

Open <https://github.com/polluxsolutionsltd-coder/nexusprism-erp>. Browse folders, read files, and see every change
under **Commits** and **Pull requests**. **Code → Download ZIP** downloads the current `main`.

### 2.2 With Git (developers)

```bash
git clone https://github.com/polluxsolutionsltd-coder/nexusprism-erp.git
cd nexusprism-erp
git log --oneline            # history
git checkout 7284e63           # the exact code of this backup (or backup-2026-12-05 once tagged)
```

If the repository is made private, sign in first: `gh auth login`, or use a personal access token as the password,
or SSH keys added to the GitHub account.

### 2.3 With GitHub Desktop (non-developers)

Install GitHub Desktop, sign in as the Pollux GitHub account, **File → Clone repository**, choose
`polluxsolutionsltd-coder/nexusprism-erp`.

### 2.4 Giving someone else access

GitHub → repository → **Settings → Collaborators and teams → Add people**. Give developers *Write*, auditors *Read*.
Remove access when someone leaves. Only the owner account can change visibility, delete the repository or manage
secrets.

## 3. Backups made on 5 December 2026

The code at `main` commit `7284e63a956132d4a2770515c53c6386cbe2854a` (all features up to PR 42) was packed into four
files:

| File | Contents | SHA-256 |
|---|---|---|
| `nexusprism-erp-source-2026-12-05.zip` | The code, ready to unzip | `2782dc9881b521b3ce5646d85c42c97ed40417c7f7bc9c909caf1f8520d8abba` |
| `nexusprism-erp-source-2026-12-05.tar.gz` | The same code as tar.gz | `e3db9b49ddd55b8d95cd72afc28364a03e218e9c7db9e8eff561e50c5d8462dc` |
| `nexusprism-erp-2026-12-05.bundle` | The whole Git history in one file | `fcb0845be08a46f5c29634e52e198cee4cc6ff385efa85d89c393e98b8bbf6ef` |
| `SHA256SUMS-2026-12-05.txt` | The checksums above | – |

Where they are:

| # | Location | Status |
|---|---|---|
| 1 | Claude project *POLLUX ERP DEV*, project files folder `code-backup/2026-12-05/` | Done (checksums verified after copying) |
| 2 | GitHub repository: tag `backup-2026-12-05` and release "Source code backup 2026-12-05" with the four files | **To do by the repository owner** (steps below). The session that prepared this backup is not allowed to create tags or releases on GitHub |
| 3 | Off-site copy (company cloud drive and an encrypted external drive) | **To do** (see below) |

**Creating the GitHub tag and release (owner, about 2 minutes):**

1. Download the four files from the project files folder `code-backup/2026-12-05/`.
2. On GitHub, open the repository → **Releases → Draft a new release**.
3. **Choose a tag** → type `backup-2026-12-05` → **Create new tag on publish**. Set **Target** to the commit
   `7284e63` (Recent commits → "Merge pull request #42").
4. Title: `Source code backup 2026-12-05`. Attach the four files. **Publish release**.

Do not name backup tags `v…`: a `v` tag starts the on-premise release workflow, which needs the licence public key
that is not set up yet.

**Off-site copy (recommended, to do):** download the four files from the release and keep them in a place that does
not depend on GitHub, for example the company's Google Drive or OneDrive and an encrypted external drive kept in the
office safe. GitHub and the Claude project are both online services; a third, offline copy protects against losing
access to an account.

### 3.1 Checking a backup file

```bash
sha256sum -c SHA256SUMS-2026-12-05.txt       # Linux / macOS (shasum -a 256 -c on macOS)
git bundle verify nexusprism-erp-2026-12-05.bundle
```

On Windows: `certutil -hashfile nexusprism-erp-source-2026-12-05.zip SHA256` and compare with the text file.

## 4. Restoring the code from a backup

### 4.1 From the Git bundle (full history)

```bash
git clone nexusprism-erp-2026-12-05.bundle nexusprism-erp
cd nexusprism-erp
git log --oneline | head          # shows 7284e63 Merge pull request #42 ...
```

To put it into a new, empty GitHub repository:

```bash
git remote set-url origin https://github.com/<owner>/<new-repo>.git
git push origin --all && git push origin --tags
```

### 4.2 From the zip or tar.gz (code only, no history)

Unzip it. It builds and runs exactly as described in the Installation Manual, Part C.

### 4.3 Rebuilding the running system

1. Restore the code (4.1).
2. Deploy it: on Render, **New → Blueprint** with the restored repository (Installation Manual A1/A2); or build the
   on-premise image with the release workflow (B2).
3. Restore the **database** from its own backup (Installation Manual A4 / B6). The code backup holds no business data
   and no secrets.

## 5. What is not in the code backup

| Item | Where it is kept | Who backs it up |
|---|---|---|
| Business data (all companies, documents, attachments) | PostgreSQL database | Render backups + `pg_dump` (hosted); `backup.sh` (on-premise) |
| Production secrets (`JWT_SECRET`, `PLATFORM_ADMIN_KEY`, `APP_DB_PASSWORD`, demo passwords) | Render → service → Environment | Pollux: record them in a password manager |
| Licence **private** key | Offline on a Pollux computer (once created) | Pollux: password manager + encrypted USB in a safe |
| eTIMS communication keys | Stored in the database | With the database backup |
| On-premise customer `.env` files | Customer servers | Each customer |

Secrets are never committed to the repository (`.gitignore` excludes `.env` files). A scan of the repository at backup
time found no private keys or tokens.

## 6. Recommendations

1. **Decide on repository visibility.** The repository is currently **public**, while parts of the code and
   documentation assume it is private (for example the release workflow comment and the plan to sell licences). If
   the code should stay confidential, change it under GitHub → **Settings → General → Danger Zone → Change
   visibility → Private**. Render keeps deploying a private repository through its GitHub app. Anything already
   public may have been copied, so treat earlier exposure as permanent.
2. **Turn on branch protection** for `main` (Settings → Branches): require pull requests and passing CI.
3. **Make a new backup tag at each milestone**: `backup-YYYY-MM-DD` for code snapshots, and `v1.0.0` style tags for
   on-premise releases (once the licence key is set up). Each `v` release also stores the install kit and image.
4. **Keep two account owners or a recovery method** on the GitHub account (2FA with saved recovery codes), so losing
   one phone does not lock Pollux out of its code.
5. **Repeat the off-site copy** at least monthly, and after each release.

## 7. Making the next backup (procedure)

```bash
DATE=$(date +%F)
git fetch origin main && git checkout origin/main
git tag -a backup-$DATE -m "Source code backup $DATE" && git push origin backup-$DATE
git archive --format=zip    --prefix=nexusprism-erp/ -o nexusprism-erp-source-$DATE.zip    backup-$DATE
git archive --format=tar.gz --prefix=nexusprism-erp/ -o nexusprism-erp-source-$DATE.tar.gz backup-$DATE
git bundle create nexusprism-erp-$DATE.bundle --all
sha256sum nexusprism-erp-source-$DATE.* nexusprism-erp-$DATE.bundle > SHA256SUMS-$DATE.txt
gh release create backup-$DATE nexusprism-erp-source-$DATE.* nexusprism-erp-$DATE.bundle SHA256SUMS-$DATE.txt \
   --title "Source code backup $DATE" --notes "Snapshot of main for backup."
```

Pushing tags and creating releases needs the repository owner's GitHub access (or GitHub's web page, as in section
3). Then copy the files off-site.
