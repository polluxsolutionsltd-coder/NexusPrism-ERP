# Licence keys

On-premise installations need a licence key signed by Pollux. The app checks it with the public key
in `services/core/src/main/resources/licensing/licence-public-key.txt`. Only the matching **private
key** can make keys the app accepts, so keep it secret and backed up; if it is lost, a new key pair
means a new release, and every customer needs a new licence key.

## One-time setup: Pollux's key pair

The key pair is made on a Pollux computer, so the private key never passes through anyone else.

1. Install Java 21 (for example Temurin from adoptium.net).
2. Download `LicenceTool.java` from this folder and run:

       java LicenceTool.java keygen pollux-licence-keys

3. Back up `licence-private-key.txt` somewhere safe and offline (a password manager, or an encrypted
   USB stick in a safe). Do not email it or put it in a shared folder.
4. Put the contents of `licence-public-key.txt` (one line, safe to share) in
   `services/core/src/main/resources/licensing/licence-public-key.txt`, replacing the `NOT-SET-UP`
   line, and merge that change. Until then the on-premise edition accepts no licence, and the release
   workflow refuses to build.
5. After that change is live on Render, set `NEXUSPRISM_LICENCE_SIGNING_KEY` there to the contents of
   `licence-private-key.txt`. (Setting it earlier stops the service from starting.)

## Issuing from the operator console (recommended)

On Pollux's own hosted service, set the environment variable `NEXUSPRISM_LICENCE_SIGNING_KEY` to the
private key (one line, as in the key file). The operator console (`/#/platform`) then shows an
**Issue licences** tab: fill in the customer, edition, users, end date and support date, then copy or
download the key. Every key issued is kept in a register there, with a **Renew** shortcut.

## Issuing offline

`LicenceTool.java` does the same on any computer with Java 21, without the server:

    java LicenceTool.java issue --key licence-private-key.txt --customer "Acme Ltd" --plan Enterprise \
         --expires 2027-12-31 --users 50 --companies 5 --workspaces 1 --white-label \
         --grace 14 --support-until 2027-12-31 --out acme.licence

    java LicenceTool.java show acme.licence --public licence-public-key.txt

`keygen <folder>` makes a new key pair. Only use it to replace the key pair on purpose (see above).

## What a key holds

Customer, edition label, users and companies per workspace (blank for no limit), workspaces, whether
"Powered by NexusPrism ERP" may be hidden, issue and end dates, grace days after the end (then
read-only), and support-until date. A key cannot be changed without breaking its signature: to add
users or extend it, issue a new one.
