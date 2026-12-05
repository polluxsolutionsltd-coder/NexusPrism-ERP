# NexusPrism ERP: Administrator Manual

For the people who set up and look after NexusPrism ERP:

- **Workspace administrators**: the group administrator(s) of a firm such as Pollux Group, who manage
  companies, users, roles, branding, imports, billing and settings inside their workspace.
- **Platform operators**: Pollux Solutions staff who run the hosted service (or a customer's IT team on an
  on-premise installation), using the **operator console** to manage workspaces, plans, payments and licences.

Everyday use of each module is in the [User Manual](user-manual.md). Installing and running the servers is in
the [Installation Manual](installation-manual.md).

Version covered: the release of 5 December 2026 (pull requests 1 to 42).

---

## Contents

**Part A: Workspace administration**

1. [Your administrator account](#1-your-administrator-account)
2. [Companies and company profiles](#2-companies-and-company-profiles)
3. [Users](#3-users)
4. [Departments, roles and permissions](#4-departments-roles-and-permissions)
5. [Linking users to employees](#5-linking-users-to-employees)
6. [Branding (white-label)](#6-branding-white-label)
7. [Setting up finance](#7-setting-up-finance)
8. [KRA eTIMS connection](#8-kra-etims-connection)
9. [HR and payroll settings](#9-hr-and-payroll-settings)
10. [Integration keys for device platforms](#10-integration-keys-for-device-platforms)
11. [Importing data](#11-importing-data)
12. [Billing and subscription (hosted service)](#12-billing-and-subscription-hosted-service)
13. [Audit log](#13-audit-log)
14. [New workspace checklist](#14-new-workspace-checklist)

**Part B: Platform operation**

15. [The operator console](#15-the-operator-console)
16. [Workspaces](#16-workspaces)
17. [Plans, invoices and payments](#17-plans-invoices-and-payments)
18. [Custom domains](#18-custom-domains)
19. [Licences (on-premise)](#19-licences-on-premise)
20. [Security practices](#20-security-practices)

[Appendix: permission reference](#appendix-permission-reference)

---

# Part A: Workspace administration

## 1. Your administrator account

The first administrator of a workspace is created:

- by self-service sign-up ("Start a free trial", when enabled), or
- by the operator (operator console → Workspaces → **New workspace**), or
- for the hosted demo, automatically (`admin@pollux.demo`, password set in Render as `DEMO_ADMIN_PASSWORD`).

The **Administrator** (`ADMIN`) role has every permission. Keep at least two administrators so one can
reset the other's password. You cannot remove the Administrator role from yourself or disable your own account.

Administration screens live on the **Overview** page: Companies, Branding, Users, and Departments, roles
and permissions.

## 2. Companies and company profiles

A workspace (tenant) holds one or more **companies** (legal entities), each with its own books, document
numbering, stock and staff. Customers, suppliers, items and business lines are shared across the group.

### 2.1 Adding a company

1. **Overview → Add a company.**
2. Choose the **country**. This fills in the usual currency and sets the tax rules (country pack): Kenya,
   Uganda, Tanzania, Rwanda, Ethiopia, Djibouti or Somaliland.
3. Enter the **currency of its books** (3 letters), a short **code** (for example `PUG`), the **company name**
   and its tax number (KRA PIN, TIN, NIF…).
4. **Add company.** It gets the default chart of accounts (47 accounts) automatically.

The number of companies is limited by your plan (hosted) or licence (on-premise).

### 2.2 Company profile and logo

Click a company on the Overview to open its profile: logo (PNG or JPEG, up to 5 MB), tax number, address,
phone, email, website and **payment details**. These appear on every PDF the company issues (quotations,
invoices, POs, receipts, payment vouchers, payslips, certificates). Needs `entities.manage`.

## 3. Users

**Overview → Users.** Needs `users.read` to see and `users.manage` to change.

### 3.1 Adding a user

1. **Add user.**
2. **Full name** and **Email** (used to sign in; cannot be changed later).
3. **Temporary password**: at least 12 characters. Give it to the person securely.
4. Tick one or more **roles**. The form shows what the person will be able to do in each part of the ERP.
5. **Add user.**

The number of active users is limited by the plan or licence.

### 3.2 Changing a user

Open the user to change their name, roles or **Status** (*Active* / *Disabled (cannot sign in)*). Role
changes take effect at the person's next sign-in; the ERP asks them to sign in again when it notices.

### 3.3 Resetting a password

Open the user, enter a **New password** (12+ characters) and **Reset password**. Tell the person; they can
sign in with it straight away.

### 3.4 When someone leaves

Set the user to **Disabled**. Their history (documents, approvals, audit) is kept. In People, give the
employee a leaving date.

## 4. Departments, roles and permissions

**Overview → Departments, roles and permissions.** Two views:

- **By department**: an organisation chart of roles, with each department's head and the roles reporting to it.
- **Permissions table**: every role against every part of the ERP, showing *View only*, *View, ask HR*,
  *Limited edit*, *Full*, or nothing.

### 4.1 Built-in roles

| Department | Role | Reports to | What it can do |
|---|---|---|---|
| Management | Administrator | – | Everything |
| Management | Read-only viewer | – | Look at sales, purchasing, projects, stock and service; change nothing |
| Management | Staff (self-service) | Administrator | Own leave, payslips and hours only |
| Finance | Finance manager | – (head) | Books, posting, payments, payroll approval, eTIMS settings, commissions |
| Finance | Accountant | Finance manager | Drafts and posts invoices and bills, receipts, payments and journals |
| Finance | Accounts assistant | Accountant | Captures customers, suppliers, draft invoices and bills; cannot post |
| Human resources | HR manager | – (head) | Employee records, leave approval, change requests, prepares payroll |
| Human resources | HR officer | HR manager | Employee records, leave settings and certifications; no payroll |
| Projects | Projects director | – (head) | Tenders and projects, approves requisitions and timesheets |
| Projects | Project manager | Projects director | Works projects day to day; cannot approve |
| Projects | Site supervisor | Project manager | Views projects, books hours, asks HR for team changes |
| Sales | Sales manager | – (head) | Customers, quotations, draft invoices, commission agreements |
| Sales | Sales executive | Sales manager | Customers, quotations and draft invoices |
| Procurement and stores | Procurement manager | – (head) | Suppliers, POs, draft bills, stock movements |
| Procurement and stores | Storekeeper | Procurement manager | Receives, issues, returns and transfers stock |
| Service | Service manager | – (head) | Installed base, contracts, helpdesk, maintenance, returns, field work |
| Service | Field technician | Service manager | Field app only: own tickets and visits |
| Engineering | Engineering manager | – (head) | Products, BOMs, approves change orders, releases firmware |
| Engineering | Engineer | Engineering manager | Products and BOMs, raises change orders; cannot approve |

Every built-in role can be renamed, given a new job description, moved to another department or another
manager, and have its permissions changed.

### 4.2 Creating a role

1. **New role** (or open a role and **Copy as a new role**, or **+ add a role under** a role in the *By department* view).
2. Give it a name, department, the role it reports to, and a job description.
3. Tick its permissions module by module.
4. Save. Assign it to users under Users.

A role others still report to cannot be removed.

### 4.3 Separation of duties (recommended)

- Keep **drafting** and **posting** apart: Accounts assistant and Sales executive draft; Accountant or Finance
  manager posts.
- Keep **purchasing.manage** (raise POs) apart from **purchasing.approve** (approve them).
- Keep **payroll.manage** (prepare) apart from **payroll.approve** (approve and pay).
- Engineering change orders must be approved by someone other than the person who raised them (enforced).
- Nobody can approve their own leave (enforced).

### 4.4 HR approval of employee changes

Roles with `hr.request` (for example Projects director, Project manager, Site supervisor) can see employee
records and **ask for changes**; HR (`hr.manage`) approves or rejects them under **People → Change requests**.

## 5. Linking users to employees

Self-service features (my leave, my payslips, booking my own hours, the field app) need the user's sign-in
to be linked to their employee record:

1. **People → Employees →** open the employee.
2. In **Sign-in**, choose the user account.
3. Save.

For technicians, also make sure tickets and visits are **assigned to that employee**.

## 6. Branding (white-label)

**Overview → Branding** (`entities.manage`).

- **App name** (up to 40 characters): header, browser tab, sign-in page.
- **Main colour**: buttons, links, tabs and the field app header. Colours too light for white text are refused.
- **Logo** (PNG, JPEG or WebP): header, sign-in page and field app.
- **Hide "Powered by NexusPrism ERP"**: only on plans that include white-label (Enterprise by default).

Give staff the branded sign-in links:

- Web: `<ERP address>/?workspace=<your-workspace>`
- Field app: `<ERP address>/field.html?workspace=<your-workspace>`

For your own web address (for example `erp.yourfirm.co.ke`), see [section 18](#18-custom-domains).

## 7. Setting up finance

**Accounting → Settings** and **Accounting → Chart of accounts** (`accounting.manage`).

1. **Chart of accounts**: review the default chart; add accounts (code, name, type, bank account or not).
   Accounts with a *system key* (AR, AP, VAT, bank, intercompany, deferred revenue…) are used by automatic
   postings; do not deactivate them. Accounts are deactivated, never deleted.
2. **Business lines**: rename, add or switch off. A switched-off line cannot be chosen on new documents.
3. **Opening balances**: import the trial balance at your go-live date (see [section 11](#11-importing-data)).
4. **Lock date**: after each month or year is closed, set *books locked up to*. Nothing dated on or before it
   can be posted.
5. **Group consolidation → Translation rates**: for companies whose books are in another currency, enter
   closing and average rates per period end.
6. **Group → Link group companies**: set each group company up as a customer and supplier of the others so
   intercompany invoices create matching bills.

## 8. KRA eTIMS connection

Kenyan companies only. **Sales → KRA eTIMS → Connection settings** (`etims.manage`), per company:

| Mode | Use |
|---|---|
| Off | Nothing sent to KRA |
| Simulator | Training and demos; receipts are labelled "simulated" |
| Live (OSCU) | Real submissions to the company's Online Sales Control Unit |

For Live, enter the OSCU address, **branch ID** and the **communication key** issued by KRA when the device was
initialised. The key is stored but never shown again.

Before going live: the OSCU client has been tested against a local stub, not the KRA sandbox. Test in the KRA
sandbox first, and check the default item class, packaging and unit codes against KRA's code tables. Device
initialisation and item registration are done outside the ERP.

## 9. HR and payroll settings

- **People → Leave types and holidays** (`hr.manage`): leave types (seeded with Kenya Employment Act defaults),
  and public holidays (**Add Kenya's holidays** for a year; add Eid and gazetted holidays by hand). Holidays also
  drive helpdesk business-hours clocks.
- **People → Statutory rates** (`payroll.manage`): dated tax bands, reliefs and contributions per country.
  Kenya (from Feb 2025 and Feb 2026), Uganda, Tanzania, Rwanda and Ethiopia are seeded. **Have them checked
  against current official notices before the first live payroll run**, and add a new dated set when the law
  changes.
- **People → Pay** (`payroll.manage`): each employee's pay terms.
- **Tenders & Projects → Staff and rates**: hourly cost and charge rates used for job costing and billing.

## 10. Integration keys for device platforms

**Service → Device health**, at the foot of the tab (`integrations.manage`).

1. **Make a key**: choose the company and name the platform (JETTEX, KOIP, ECTS…).
2. Copy the full key (`npk_…`) **now**: it is shown once. Only its hash is stored.
3. Give it to the platform's developers. They send events to `POST /api/v1/ingest/events` with the header
   `X-Api-Key: <key>` (see `docs/phase-5.md`, part 2).
4. A lost or leaked key: **Revoke** it and make a new one.

The list shows when each key was last used and how many events it sent in the last 7 days.

## 11. Importing data

**Import** (`#/import`). Each kind needs the matching permission:

| Import | Permission | Per company | Required columns |
|---|---|---|---|
| Customers | `sales.manage` | no | code, name |
| Suppliers | `purchasing.manage` | no | code, name |
| Items | `inventory.manage` | no | code, name |
| Chart of accounts | `accounting.manage` | yes | code, name, type |
| Opening stock | `inventory.adjust` | yes, with a date | item_code, quantity, unit_cost |
| Opening balances | `accounting.post` | yes, with a date | account_code, and debit or credit |

1. Choose the kind and **Download the template**.
2. Fill it in, in Excel or similar, and save it as **CSV** (comma or semicolon; up to 5,000 rows).
3. Choose the company and date where asked, and the file.
4. **Check the file**. Every problem is listed by row; nothing is saved.
5. When the check is clean, **Import N rows**. It is all or nothing.

Recommended order: chart of accounts → customers → suppliers → items → opening stock → opening balances.
Existing records are reported, not overwritten. Importing the same trial balance twice posts nothing the second time.

## 12. Billing and subscription (hosted service)

**Billing** (`billing.manage`, given to group administrators). Not shown on-premise.

- See the plan, trial end or paid-until date, users and companies used against the limits, and invoices.
- **Choose a plan** (monthly or yearly) to get an invoice (`NP-2026-00001`) with payment instructions (M-Pesa
  paybill or bank). Use the invoice number as the payment reference.
- Pollux confirms the payment in the operator console; the plan then runs to the end of the paid period.

| Plan | Users | Companies | Monthly | Yearly |
|---|---|---|---|---|
| Starter | 5 | 1 | KES 7,500 | KES 75,000 |
| Business | 20 | 3 | KES 20,000 | KES 200,000 |
| Enterprise | no limit | no limit | KES 50,000 | KES 500,000 |

(Starting prices; the operator can change them.) When a trial ends, or 7 days after a paid period ends, the
workspace becomes **read-only** until paid. No data is deleted.

## 13. Audit log

Sign-ins (successful and failed), workspace provisioning, user creation and company creation are written to the
audit log, which cannot be edited or deleted. It is read through the API (`GET /api/v1/audit-log`,
permission `audit.read`). Posted documents keep who created, approved and posted them.

## 14. New workspace checklist

The Overview shows a **Getting started** checklist for new workspaces. In full:

1. Complete each **company profile** and upload the logo.
2. Set **branding** if wanted.
3. Review **roles**; adjust job descriptions and permissions.
4. Add **users** and give them roles.
5. Add **employees** and link them to users.
6. Set **leave types, holidays** and (for payroll) **statutory rates** and **pay terms**.
7. Review the **chart of accounts** and **business lines**.
8. **Import** customers, suppliers, items, opening stock and opening balances.
9. Set up **warehouses and vans**.
10. Connect **KRA eTIMS** (Kenya) in Simulator, then Live.
11. Link **group companies** if there is more than one.
12. Raise and post a test invoice, check the PDF, then set the **lock date** before go-live.

---

# Part B: Platform operation

## 15. The operator console

Open `<ERP address>/#/platform` and enter the **platform admin key** (`PLATFORM_ADMIN_KEY`: in Render's
environment for the hosted service; in `.env` on-premise). The key is kept only for the browser tab.
**Leave** forgets it.

Tabs:

| Tab | Hosted (SaaS) | On-premise |
|---|---|---|
| Workspaces | yes | yes |
| Payments to confirm | yes | – |
| All invoices | yes | – |
| Plans | yes | – |
| Licence | – | yes |
| Issue licences | only when `NEXUSPRISM_LICENCE_SIGNING_KEY` is set (Pollux's service) | – |

## 16. Workspaces

- **List**: every workspace with source (operator or self sign-up), plan, subscription, trial end, users,
  companies and last sign-in.
- **New workspace**: organisation name and address (slug), first company (country, currency) and first
  administrator. Workspaces you create are *complimentary* (Enterprise, never billed) unless you change that.
- **Subscription**: change by hand: extend a trial, give a free month, set paid-until, cancel.
- **Suspend / Reactivate**: a suspended workspace cannot sign in (tokens already issued work until they expire,
  up to 8 hours).
- **Domain**: see [section 18](#18-custom-domains).

Self-service sign-up is controlled by `NEXUSPRISM_SIGNUP_ENABLED` (off by default), with
`NEXUSPRISM_TRIAL_DAYS` (30), `NEXUSPRISM_TRIAL_PLAN` (Business) and `NEXUSPRISM_SIGNUP_RATE` (5 per IP per hour).

## 17. Plans, invoices and payments

- **Plans**: add a plan, change prices and limits, mark white-label, or stop offering it.
- **Payments to confirm**: invoices waiting for payment. When the money arrives, enter the M-Pesa code or bank
  reference and **Confirm payment**; the workspace moves to that plan, paid to the end of the invoice's period. **Cancel**
  (void) an invoice issued in error.
- **All invoices**: the full history.

Related settings: `NEXUSPRISM_PAYMENT_INSTRUCTIONS` (printed on every invoice), `NEXUSPRISM_BILLING_DUE_DAYS`
(7) and `NEXUSPRISM_BILLING_GRACE_DAYS` (7).

## 18. Custom domains

1. Operator console → Workspaces → **Domain**: enter the customer's domain, for example `erp.acme.co.ke`.
2. In the Render dashboard, add the same domain to the web service (**Settings → Custom Domains**).
3. The customer adds a **CNAME** record for that name pointing to the Render address Render shows.
4. Render issues the certificate. Sign-in pages on that domain then show the customer's branding.

## 19. Licences (on-premise)

### 19.1 Installing a licence (customer side)

Operator console → **Licence** → paste the key → **Check the key** → **Install this licence**. It takes effect at
once. Without a valid licence the installation is read-only.

A licence sets users and companies per workspace, the number of workspaces, white-label, end date, grace days
and support-until date. Everyone sees a reminder 30 days before the end; after the end and the grace days the
system turns read-only until a new key is installed. Data is never deleted.

### 19.2 Issuing licences (Pollux)

One-time setup of Pollux's signing key pair is described in `tools/licence/README.md`. **As of this release the
public key has not been set up yet** (`licence-public-key.txt` still says `NOT-SET-UP`), so the on-premise edition
accepts no licence and the release workflow refuses to build until it is done.

Once set up:

- **Operator console → Issue licences** (Pollux's hosted service with `NEXUSPRISM_LICENCE_SIGNING_KEY` set): fill
  in customer, edition, users, companies, workspaces, white-label, end date, grace days and support date; copy
  or download the key. Every key is kept in a register, with **Renew**.
- **Offline**: `java LicenceTool.java issue --key licence-private-key.txt --customer "Acme Ltd" ...` (see
  `tools/licence/README.md`).

Keep the **private key** offline and backed up. If it is lost, a new key pair means a new release and a new
licence for every customer.

## 20. Security practices

- Use long, unique passwords (12+ characters is enforced). Change temporary passwords after first sign-in.
- Disable accounts as soon as someone leaves.
- Keep the platform admin key, JWT secret, database passwords, eTIMS communication keys and the licence private
  key out of email and chat. Rotate the platform key if it may have leaked.
- Give people the narrowest role that lets them work. Review the Permissions table every quarter.
- On the free hosting tier the database expires after 30 days; use a paid database before real data goes in
  (see the Installation Manual).

---

## Appendix: permission reference

| Permission | Allows |
|---|---|
| `entities.read` / `entities.manage` | See companies / add companies, edit profiles, logos and branding |
| `users.read` / `users.manage` | See users / add, change, disable users and reset passwords |
| `roles.read` / `roles.manage` | See roles / create and change roles |
| `audit.read` | Read the audit log |
| `accounting.read` / `accounting.post` / `accounting.manage` | See the books / post journals, run revenue recognition, import opening balances / chart, business lines, lock date, translation rates |
| `sales.read` / `sales.manage` / `sales.post` | See sales / customers, quotations, draft invoices, bill contracts / post invoices, credit notes, receipts |
| `etims.manage` | KRA eTIMS connection settings |
| `purchasing.read` / `purchasing.manage` / `purchasing.approve` / `purchasing.post` | See / suppliers, POs, draft bills / approve POs / post bills and payments |
| `commissions.read` / `commissions.manage` | See commission and statements / agents, agreements, payouts |
| `projects.read` / `projects.manage` / `projects.approve` | See / tenders, projects, BOQs, builds / approve requisitions, timesheets, issue certificates |
| `timesheets.record` | Book one's own hours |
| `inventory.read` / `inventory.manage` / `inventory.adjust` | See stock / items, warehouses, GRNs, issues, transfers / stock adjustments |
| `hr.read` / `hr.manage` / `hr.request` | See employees / change employee records and leave settings / ask HR for changes |
| `leave.approve` | Approve other people's leave |
| `payroll.read` / `payroll.manage` / `payroll.approve` | See pay / pay terms, rates, draft runs / approve and pay runs |
| `service.read` / `service.manage` / `service.field` | See service / assets, contracts, tickets, plans, returns / use the field app |
| `engineering.read` / `engineering.manage` / `engineering.approve` | See / products, BOMs, change orders, firmware drafts / approve changes, release firmware |
| `integrations.manage` | Device platform integration keys |
| `billing.manage` | The workspace's own subscription and invoices |

Own leave, own payslips and own change-request status need no permission, only a linked employee record.
