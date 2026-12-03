# Phase 2: stock and projects

Phase 2 adds stock control and project delivery on top of the Phase 1 ledger. It ships as a
series of pull requests; this page grows with each one.

## Inventory

**Items** are shared by every company in the group. A stock item is tracked one of three ways:

| Tracking | Used for | How quantities move |
| --- | --- | --- |
| None | Plugs, faceplates, consumables | By quantity |
| Serial | Switches, access points, UPS units, phones | One unit per serial; MAC address and IMEI are optional |
| Reel | Copper and fibre cable | All of the item's metres sit on numbered reels; issues cut from a reel |

Service items are never held in stock; they exist so bills and invoices can name them.

**Warehouses** belong to one company and are a store, a project site or a service van. A van
names its driver or technician, so stock in vans is accounted for by person.

**Costing** is moving average per item per warehouse. Every movement is a row in `stock_moves`
with a signed quantity and value, and the balance table is locked while it changes, so the
value on hand always equals the inventory account (1300).

### Documents and their postings

| Document | Debit | Credit |
| --- | --- | --- |
| Goods received (GRN) | Inventory 1300 | Goods received not invoiced 2310 |
| Supplier bill for stock items | Goods received not invoiced 2310 | Payables |
| Issue to a project or job | Cost of sales 5000, or the chosen account | Inventory 1300 |
| Return from a project | Inventory 1300 | The account the stock was issued to |
| Transfer | No journal (value moves at cost) | |
| Adjustment up | Inventory 1300 | Stock adjustments 5030, or the chosen account (e.g. 3100 for opening stock) |
| Adjustment down | Stock adjustments 5030, or the chosen account | Inventory 1300 |

A bill line whose item code matches a stock item, with no account chosen, debits goods
received not invoiced instead of an expense. The **Received not billed** report shows what that
account holds by supplier and purchase order.

A return comes back at the project's average issue cost, and cannot return more than the
project was issued. Reels transfer whole. Journal lines carry the project's business line, or
the item's when there is no project.

### Permissions

| Permission | Allows |
| --- | --- |
| `inventory.read` | Stock on hand, movements, serials, reels, reports |
| `inventory.manage` | Items, warehouses, goods received, issues, returns, transfers |
| `inventory.adjust` | Stock count adjustments, which change stock value outright |

Administrators get all three; viewers get read.

## Project delivery

Each project now has tabs for its **bill of quantities**, **requisitions**, **timesheets** and
**job costing**. The Tenders & Projects section also lists requisitions and timesheets across
all projects, and keeps the **staff and rates** list.

**Bill of quantities.** Lines are grouped under sections and are materials, labour,
subcontract, equipment hire or other. Each has a quantity, a unit cost and a unit price, so the
BOQ is both the budget and the selling price. Material lines can name a stock item, which lets
requisitions and job costing follow them. A line with stock issued or hours booked against it
cannot be removed.

**Requisitions.** A site asks a store or van for materials for a project, optionally against
BOQ lines ("Fill from BOQ" requests whatever is still outstanding). A manager with
`projects.approve` approves or rejects it with a reason. The store (`inventory.manage`) then
issues against it, in one go or in parts. Each issue is an ordinary stock issue to the project
with the requisition number as its reference. A part-issued requisition can be closed short.

**Staff and timesheets.** Staff belong to a company and carry an hourly cost rate and charge
rate. A staff record can be tied to a sign-in, so that person can record their own hours with
`timesheets.record`. Project managers can record anyone's hours. A person cannot book more
than 24 hours on one day. Hours are submitted, then approved or rejected (with a reason) by
someone with `projects.approve`. Approved hours are costed at the cost rate in force when they
were recorded. Timesheets do not post to the ledger: salaries are posted by payroll, and
timesheets share that cost across projects for job costing.

**Job costing.** A project's cost is now:

| Source | What counts |
| --- | --- |
| Materials | Stock issued to the project, less returns, at average cost |
| Purchases | Posted supplier bills on the project, before VAT, leaving out stock-item lines (they count when issued) |
| Labour | Approved hours at each person's cost rate |

The job costing tab compares this with the BOQ budget by kind, item by item for materials and
person by person for labour. It also shows invoiced revenue, the margin so far and hours still
awaiting approval. The project list and the project overview use the same cost figure, which
used to be posted bills only.

| Permission | Allows |
| --- | --- |
| `projects.approve` | Approve or reject requisitions and timesheets |
| `timesheets.record` | Record one's own hours |

## Project billing and sprints

Each project has a **Billing** tab and a **Sprints** tab.

A project with a customer can be billed in three ways. Each one makes a **draft** sales
invoice on the project, in the company's base currency, with the project's business line, for
someone in sales to check and post. A project with no customer can't be billed.

- **Milestones.** Fixed amounts before VAT, in order, with a due date and what is delivered.
  A milestone is invoiced once it is marked delivered and accepted, with a note of who signed
  it off. It can be invoiced once only. Its amount is locked once it is invoiced.
- **Retainers.** A fee every month, quarter or year from a start date, optionally to an end
  date, with the support hours it includes. "Invoice next period" bills the first period not
  yet invoiced. A part period at the end is charged pro rata by days. A retainer can be paused.
- **Time and materials.** Approved, billable hours not yet invoiced, up to a chosen date, at
  each person's charge rate when the hours were recorded. There is one invoice line per person
  and rate.

Every invoice raised this way is listed under "Invoices raised". When a draft is cancelled in
Sales, its milestone, retainer period or hours become free to invoice again.

**Sprints** (for Millenium's software projects) have dates, a goal, a status, and story points
planned and completed. Average velocity is shown across completed sprints. Hours can be
recorded against a sprint, and each sprint shows its hours, billable hours and approved
labour cost.

## Builds, test certificates and handover

Four more project tabs cover structured cabling and data centre work.

**Build** holds the zones of the job (data halls, comms rooms, floors) with their power and
cooling capacity, and the racks in each zone with a height in U and a power budget. Each rack
has an elevation: click an empty U to put a patch panel, switch, server, UPS or other item
there, with its height, power draw and port count. Items cannot overlap or overhang the rack,
and a rack cannot be made shorter than the equipment in it. Load bars compare the racks' draw
with each rack's budget and each zone's power and cooling capacity, turning amber above 80%
and red over 100%.

**Port schedule** lists every link from a patch panel port to its far end, with media
(Cat6/6A/7, OM3/OM4/OS2 fibre, coax) and length. A run such as 2A-01 to 2A-48 on PP1 ports 1
to 48 is added in one step. Links are marked installed in bulk; they become passed or failed
only when a cable test certificate covering them is issued.

**Certificates** are numbered CERT-nnnnnn and come in four kinds: cable test, calibration,
commissioning and other. Each records the standard, the test instrument and its calibration
date, who tested and when, and a list of results:

- Cable tests take each link's length and worst-case margin; a link passes at 0 dB or more.
  "Add installed links" fills the list from the port schedule.
- Calibrations take reference, as-found and as-left readings with a tolerance; a point passes
  when the as-left reading is within the tolerance of the reference.
- Any result can be set to pass or fail by hand instead.

A draft can be edited. Issuing it (projects.approve) needs at least one result and an
instrument calibration that is still valid on the test date. It sets the overall result, marks
the links on the port schedule, and locks the certificate. Each has a PDF.

**Handover** (HO-nnnnnn) records the scope handed over, open snags, warranty date, the
recipient and the issued certificates in the pack. The customer signs on screen with a finger,
stylus or mouse; the signature is stored as a PNG, the signing user is recorded as witness, the
project log notes it, and the handover is locked (the database refuses any later change). The
handover PDF carries the certificates, scope, snags and the signature.
