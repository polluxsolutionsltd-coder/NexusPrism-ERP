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
