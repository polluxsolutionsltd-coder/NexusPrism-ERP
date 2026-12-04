# Phase 5: engineering and advanced finance

Phase 5 covers product engineering, device events from the product platforms, IFRS 15
revenue deferral, group consolidation, and what is needed to sell the ERP to other firms.
This page grows as each part lands.

## Part 1: products, bills of materials, change orders and firmware

New section **Engineering** (permission `engineering.read`), with three tabs.

**Products and BOMs.** A product is something the company designs: hardware, firmware,
software or a whole system (for example KOIP-WL = controller board + load cells + firmware).
It can be linked to the stock item it is sold and installed as. Its bill of materials is
kept by revision (A, B, C …):

- A line is a part (a stock item) or another product (a sub-assembly), giving a BOM of any
  depth. A firmware line can be pinned to one firmware version. Lines carry a reference
  (e.g. "R1, R4") and notes.
- A product can never end up inside itself, directly or through its sub-assemblies.
- **Cost of one unit** rolls up from the parts: a part costs its average cost in the
  company's stores, or its last receipt price when none is in stock; a sub-assembly costs
  what its released BOM rolls up to. Parts never bought are flagged rather than counted as
  free.
- **All levels and parts needed:** the BOM exploded to every level, and for N units to
  build, each part's total need against stock on hand, with shortages.
- *Used in* lists the products whose BOMs use this one.

**Releasing.** Only one revision is released at a time. A product's first revision is
released directly by someone who approves engineering changes. After that, every change
goes through a change order, so the people affected see and approve it.

**Change orders (ECOs).** Raised from a product page: say what changes and why, the
priority, and what happens to units already built (from the next build, rework stock, or
retrofit units at customers). A new draft revision is started from the released one;
edit its BOM, then submit. The impact view shows each line added, removed or changed,
cost per unit before and after, stock of affected parts, the products that use this one,
and units installed at customers (from the installed base). Someone with approval rights
who did not raise the change approves or rejects it (a reason is needed to reject);
implementing it releases the new revision and supersedes the old one. If another revision
was released in the meantime, implementing is refused and the change must be raised again.

**Firmware releases.** Versions of firmware products, with the Git tag, commit and the
image's SHA-256 checksum. A version needs the commit and checksum before it can be
released, so every unit's firmware traces to its source. A bad version is withdrawn with a
reason; BOMs that pin it are listed and warned.

**Roles.** New permissions `engineering.read`, `engineering.manage` and
`engineering.approve`, and two department roles: **Engineer** (everything but approving)
and **Engineering manager** (also approves changes and releases firmware). Administrators
get all three; the read-only viewer gets read. Products, change orders and firmware
releases take attachments (drawings, Gerbers, test reports).

API: `/api/v1/engineering/products`, `/api/v1/engineering/changes`,
`/api/v1/engineering/firmware`. Database: `V26__engineering.sql`, and `V27` adds the new
roles to existing organisations.

## Part 2: device health and usage from the product platforms

New tab **Service → Device health**. The product platforms (JETTEX, KOIP, ECTS and others)
already collect data from the units in the field; they now send the ERP what it needs.

**Integration keys.** An administrator (permission `integrations.manage`) makes a key for
each platform, for one company, at the foot of the Device health tab. The whole key
(`npk_<10 characters>_<32 characters>`) is shown once; only its SHA-256 hash is kept. A
lost key is revoked and replaced. The list shows when each key was last used and how many
events it sent in the last 7 days.

**Sending events.** `POST /api/v1/ingest/events` with the key in the `X-Api-Key` header and
up to 500 events:

```json
{"events": [
  {"externalId": "jtx-881234", "deviceId": "JTX-00412", "kind": "FAULT", "severity": "CRITICAL",
   "code": "LC3-DRIFT", "message": "Load cell 3 drifting beyond 0.5%", "occurredAt": "2026-12-04T09:12:00+03:00"},
  {"externalId": "jtx-881235", "deviceId": "JTX-00412", "kind": "USAGE", "metric": "weighings", "value": 42,
   "occurredAt": "2026-12-04T10:00:00+03:00"}
]}
```

Kinds are `HEARTBEAT`, `HEALTH`, `FAULT`, `RECOVERY` and `USAGE`; severity is `INFO`
(the default), `WARNING` or `CRITICAL`. `externalId` is the platform's own id for the
event, so an event sent twice is kept once; send it whenever you can. Events from up to 90
days ago are taken. The reply gives each event's outcome: `ACCEPTED`, `DUPLICATE`,
`UNKNOWN_DEVICE` (kept, but no asset has that device id yet) or `REJECTED` with the reason.

**What happens.** Each event is matched to an installed asset by its device id:

- The asset's *last heard from* time and health (healthy, warning or fault) are updated. A
  late event never overwrites a newer health report.
- A `WARNING` or `CRITICAL` fault opens a helpdesk ticket through the channel *Monitoring
  alert*, at critical or normal priority, against the asset's customer and contract, timed
  from when the fault happened. While that ticket is open, further faults are added to it
  (the same fault code within an hour is not repeated) and a recovery is noted on it. A
  person still closes the ticket: a recovery is not a fix.
- A device that has said nothing for 24 hours shows as **silent**.

**Device ids.** Give an asset the id its platform knows it by from the Device health tab
(permission `service.manage`). Devices that have reported but are not on any asset are
listed there; linking one moves its history onto the asset.

**Metered contracts.** A service contract can now name a usage metric (for example
`weighings`), how much the fee includes each period and the price of each unit above that.
Usage from the contract's covered assets is billed after each period ends, in the same
periods as the fee: **Bill ended periods** (permission `sales.manage`) makes one draft
invoice per contract. A period within the allowance is recorded with nothing to bill.
Periods count from the first usage received, and each period is billed once; if its draft
invoice is cancelled, the next run bills it again. Usage that arrives after its period was
billed is not added later.

API: `/api/v1/integrations/keys`, `/api/v1/ingest/events`, `/api/v1/service/devices`
(with `/unknown`, `/events` and `/link`) and `/api/v1/service/usage` (with `/run`).
Database: `V30__device_events.sql`.
