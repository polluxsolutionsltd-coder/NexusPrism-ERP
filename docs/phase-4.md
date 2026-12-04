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
