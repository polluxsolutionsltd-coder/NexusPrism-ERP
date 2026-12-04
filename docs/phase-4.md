# Phase 4: after-sales

Phase 4 adds the work that follows a handover: the installed base, service contracts and
their recurring billing, the helpdesk, preventive maintenance and calibration, and returns.
Endpoints are under `/api/v1/service`. The screens are under **Service**.

Access: `service.read` sees everything here; `service.manage` maintains assets and
contracts. Raising invoices from contracts needs `sales.manage`, as on projects.

## Installed base

An asset is something a company installed at a customer's site and supports: cabling,
network gear, servers, racks, power, cooling, security systems, weighing systems,
instruments and software. Each has a number (`AST-000001`), the customer, the site and the
spot on the site, make, model and serial, install date, warranty end date and a status
(in service, under repair, retired). Photos, manuals and configuration backups can be
attached.

**From a handover.** On a signed project handover, "Add to installed base" adds:

- each rack, and each piece of equipment in it (switches, servers, PDUs, UPSs, patch panels),
  with its position, serial number and category;
- serial-numbered units issued to the project that are not in a rack;
- one entry for the project's cabling, with the number of links and how many passed testing.

Each gets the handover date as its install date and the handover's warranty end date. Running
it again adds only what is new, so it can be repeated after a second handover.

An asset on a contract cannot move to another customer or be deleted; one with service
history should be marked retired rather than deleted.

## Service contracts

A contract (`SC-000001`) is one of: annual maintenance (AMC), support, software as a service,
hardware as a service, or extended warranty. It has:

- the customer, business line and, optionally, the project it came from;
- start date and, unless it runs until cancelled, an end date;
- the fee per period before VAT, the VAT code and how often it is billed: monthly,
  quarterly, half-yearly or annually;
- support hours (business hours, Monday to Friday 08:00 to 17:00 except public holidays, or
  24/7) and, for each ticket priority, the hours to respond and to resolve:

  | Priority | Respond | Resolve |
  |---|---|---|
  | Critical | 2 | 8 |
  | High | 4 | 24 |
  | Normal | 8 | 72 |
  | Low | 24 | 168 |

  (the defaults, which each contract can change);
- the number of preventive maintenance visits a year;
- the assets it covers, which must belong to the same customer and company.

A contract is active, suspended or cancelled. The list also shows "not started" and "ended"
from the dates, and flags contracts ending within 60 days that have not been renewed.

**Renewing** makes a new contract with the same terms and assets, starting the day after the
old one ends and running for the same length (dates and fee can be given instead). The two
are linked, and a contract can be renewed once.

**Editing.** Anyone with `service.manage` can change any term. Once a period has been invoiced
the customer, start date and billing frequency stay as they are; a new fee applies to periods
not yet invoiced.

### Billing

Contracts are billed in advance: a period is due once it has started. Periods run in whole
months from the start date; the last one stops at the end date and is charged pro rata by
days.

- **Invoice this period now** on a contract makes a draft invoice for its next period.
- **Bill contracts due** lists every active contract with a period started by a date, and
  makes one draft invoice per contract with a line for each period due (so a contract that
  fell behind catches up on one invoice).

Invoices are drafts in the company's base currency, tagged with the contract's business
line, for Sales to check and post (and send to eTIMS) as usual. Cancelling a draft frees its
periods to be invoiced again. Suspended and cancelled contracts are not billed, nor are
contracts with no fee (such as a free warranty).

## Helpdesk

A ticket (`TKT-000001`) is a fault, service request, question or change from a customer,
usually about one of its assets. It records how it came in (phone, email, WhatsApp, on site,
a monitoring alert), who reported it, what they said, its priority and who is working on it.
Photos, logs and job cards can be attached.

**Which targets apply.** If the asset is on a live service contract (active, started and not
ended), that contract's support hours and its response and resolution hours for the
ticket's priority apply. Otherwise the default targets apply, in business hours, and the
ticket shows as chargeable unless the asset is under warranty. The targets are fixed when the
ticket is logged; changing the priority, asset or contract later works them out again from
when the ticket was logged.

**The clock.** With 24/7 cover every hour counts. With business-hours cover only Monday to
Friday, 08:00 to 17:00 Nairobi time, counts, and the public holidays kept under People do
not: a ticket logged on Friday at 16:00 with four hours to respond is due on Monday at 11:00.
A ticket can be logged after the fact by giving the time it was reported.

**Working a ticket.** Each update can carry a note, hours worked, a new status and a new
assignee. The first note or status change counts as the response. Statuses:

- New, In progress, Waiting on customer: open. While a ticket waits on the customer the
  resolution clock stops, and the covered time spent waiting is added to the deadline.
- Resolved: needs a note saying how, which becomes the resolution. Closed follows Resolved.
  Both can be reopened.
- Cancelled: final.

A target is missed when the response or resolution came after its deadline, or the deadline
has passed with neither. The helpdesk shows open tickets, the ones assigned to you, late
ones and all; counts of open, critical and high, unassigned and late tickets; and the share of
tickets resolved on time over the last 30 days.

Assets and contracts with tickets cannot be deleted.

## Maintenance and calibration

A maintenance plan says an asset needs something done every so many months:

- **preventive maintenance** (cleaning, inspections, battery and cooling checks);
- **calibration** (weighing systems and instruments, with test weights or references);
- **Weights and Measures verification** (the legal verification of trade scales).

A plan has a title, the interval in months, the next due date and a checklist (one item per
line). On a service contract with maintenance visits included, **Plan maintenance visits for
these assets** gives every covered asset a preventive plan: four visits a year means every
three months, the first three months after the contract starts.

**Visits** (`MV-000001`) carry the work out. "Book visits for plans due" books one for every
active plan due in the next 30 days that has none, on its due date and on the contract that
covers the asset; a plan can also be booked on its own, and one-off visits can be booked for
any asset. A visit can be moved or given to another engineer until it is done.

**Doing a visit** records the date, the result (pass, adjusted to within tolerance, or fail),
findings, hours and the checklist with results. Calibration and verification need the
certificate or sticker number unless they failed. The plan's next due date then moves on
from the day the work was done. A failed visit is counted on the summary, and is followed up
with a ticket or a return.

The summary shows overdue plans of each kind, plans due in the next 30 days, visits booked
(and late), and visits failed in the last 90 days. An asset's page lists its plans, recent
visits, tickets and returns.

## Returns (RMA)

A return (`RMA-000001`) tracks a faulty unit taken back from a customer: the unit and its
serial number, the fault, the ticket it came from and whether it is under warranty. Booked
against an asset, the unit and serial default to the asset's, the warranty flag to the
asset's warranty, and the asset is marked under repair.

It then moves through:

- **Received**, then **at the supplier** (needs the supplier; records the supplier's RMA
  number, the courier waybill and the date sent), or straight to an outcome if handled
  in-house;
- **repaired**, **replaced** (needs the replacement serial) or **rejected** (no fault found
  or not covered);
- **given back** to the customer. The asset goes back in service and, if the unit was
  replaced, takes the replacement's serial, with a note of the old one;
- **closed**.

Every move is kept in the return's history with who made it, and the list shows how many
days each return has been open. Assets with maintenance plans, visits or returns cannot be
deleted.

## Field app (offline)

Technicians work their tickets and maintenance visits from a phone at `/field.html`, with or
without signal. It is a web app the phone can install to its home screen ("Add to Home
screen"); there is nothing to download from an app store.

**Who can use it.** People with the *Field work* permission (`service.field`): the new
**Field technician** role, service managers and administrators. A technician sees only the
jobs assigned to them, which means their sign-in must be linked to their employee record
(People > Employees > Sign-in) and jobs must be assigned to that employee. The field role
does not open the office service screens.

**What it shows.** Open tickets assigned to the technician, most urgent first, and their
maintenance visits for the next 60 days, with the customer's phone number (tap to call),
the site and location, make, model, serial, warranty, the ticket's SLA deadlines and its
history.

**What they can do.** Start work, add notes and hours, put a ticket on hold, resolve it
(saying what they did); complete a visit with pass, adjusted or fail, findings, the
certificate or sticker number, hours and an updated checklist; take photos for either.
Photos are shrunk on the phone (at most 1,600 px) to save data.

**Without signal.** The app itself and the last job list stay on the phone, so it opens
and works in a basement or a remote site. Work is saved on the phone at once and sent as
soon as there is signal (also every few minutes, and on *Sync now*). The header shows
Online or Offline and how many items are waiting to send.

**When it is sent.** The server applies queued work in the order it was done and keeps the
time it was done on the phone, so SLA response and resolution times are correct even if
the phone was offline for hours. Each item carries an id made on the phone, so an item
sent twice (a dropped connection) is applied once; photos sent twice are kept once. Work
older than 14 days is refused (enter it in the office). If the office changed a job in the
meantime (cancelled the visit, reassigned the ticket), that item is not applied and is
listed under *Not accepted* with the reason; the rest still goes through. In the office,
ticket updates that came from the field app say so.

**Sign-in.** A sign-in lasts 8 hours. When it has expired, saved work stays on the phone and
is sent after the technician signs in again; signing out also keeps unsent work.

API: `GET /api/v1/field/jobs?entityId=`, `POST /api/v1/field/sync` (see `FieldController`).
Photos use the normal attachments upload, which accepts technicians' own tickets and visits.
