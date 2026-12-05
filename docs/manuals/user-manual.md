# NexusPrism ERP: User Manual

For everyone who uses NexusPrism ERP day to day at Pollux Solutions, Millenium Instrumentation and
other firms on the platform. Administrators have their own manual ([administrator-manual.md](administrator-manual.md)).

Version covered: the release of 5 December 2026 (pull requests 1 to 42; see [version-history.md](version-history.md)).

---

## Contents

1. [Getting started](#1-getting-started)
2. [Finding your way around](#2-finding-your-way-around)
3. [Working with documents](#3-working-with-documents)
4. [Sales](#4-sales)
5. [Purchasing](#5-purchasing)
6. [Tenders and projects](#6-tenders-and-projects)
7. [Inventory](#7-inventory)
8. [Service (after-sales)](#8-service-after-sales)
9. [The field app for technicians](#9-the-field-app-for-technicians)
10. [Engineering](#10-engineering)
11. [People: leave, pay and HR](#11-people-leave-pay-and-hr)
12. [Commissions](#12-commissions)
13. [Accounting](#13-accounting)
14. [Group (intercompany)](#14-group-intercompany)
15. [Attachments](#15-attachments)
16. [Troubleshooting and questions](#16-troubleshooting-and-questions)
17. [Glossary](#17-glossary)

---

## 1. Getting started

### 1.1 What you need

- A web browser (Chrome, Edge, Firefox or Safari, current versions).
- The web address of your ERP. For the hosted service this is the address your administrator gives you
  (for example `https://<service-name>.onrender.com` on the hosted service, or your firm's own address such as `https://erp.yourfirm.co.ke`).
- Your **organisation** (workspace address, such as `pollux-group`), your **email** and a **password**.
  Your administrator creates your account and gives you a temporary password.

### 1.2 Signing in

1. Open the ERP address.
2. Enter the **Organisation**, **Email** and **Password**, then **Sign in**.
   - If your firm sent you a branded link (`…/?workspace=<your-workspace>`), the organisation is already
     filled in and the page shows your firm's logo and colours. The browser remembers it next time.
   - **Not your organisation?** clears the remembered workspace.
3. You stay signed in for 8 hours. After that, sign in again.

If the ERP says *your access has changed, please sign in again*, your administrator has changed your
roles. Sign out and in again to pick up the new permissions.

### 1.3 Forgotten password

There is no self-service password reset yet. Ask your administrator to reset it (Overview → Users →
your name → **Reset password**). Passwords are at least 12 characters.

### 1.4 What you can see

Each person has one or more **roles** (for example *Accountant*, *Project manager*, *Storekeeper*,
*Field technician*). A section of the ERP only shows if one of your roles allows it, and buttons that
change things only show if you may use them. If you need more access, ask your department head or
administrator.

---

## 2. Finding your way around

### 2.1 The main sections

| Section | What it is for | Who usually uses it |
|---|---|---|
| **Overview** | Your personal summary, the companies in the group, and (for admins) users, roles and branding | Everyone |
| **Sales** | Customers, quotations, invoices, receipts, receivables ageing, KRA eTIMS | Sales, finance |
| **Purchasing** | Suppliers, purchase orders, bills, payments, payables ageing | Procurement, finance |
| **Tenders & Projects** | Tenders, projects, requisitions, timesheets, staff and rates | Projects, sales |
| **Service** | Helpdesk, service contracts, maintenance and calibration, returns, installed base, device health | Service team |
| **Engineering** | Products and bills of materials, change orders, firmware releases | Engineers |
| **Inventory** | Stock on hand, goods received, issues and transfers, serials, cable reels, items, warehouses | Stores, procurement |
| **People** | Your leave and payslips; HR records, leave, certifications and payroll for HR and payroll staff | Everyone / HR |
| **Commissions** | Commission due to agents, agreements, agents | Sales managers, finance |
| **Accounting** | Journals, reports, revenue recognition (IFRS 15), group consolidation, chart of accounts, settings | Finance |
| **Group** | Intercompany set-up and reconciliation between group companies | Finance |
| **Import** | Bringing customers, suppliers, items and opening balances in from spreadsheets | Admins, finance |
| **Billing** | Your firm's subscription to NexusPrism (hosted service only) | Group administrators |

### 2.2 Choosing the company

Pollux Group has more than one company (POLLUX and MILLENIUM). Most screens work for one company at a
time. Choose the company in the selector at the top of the page; the ERP remembers your choice.
Customers, suppliers and items are shared across the group; documents, stock, books and staff belong to
one company.

### 2.3 Your Overview

The Overview opens with **My profile**: your name, staff number, job title, department and manager, your
role(s) with their job descriptions and who they report to, and **Where I can work**: a tile for each part of
the ERP you can use, showing whether you can view, edit or approve there. Click a tile to go straight there.
Below that is the list of companies. Admins also see branding, users and roles here.

### 2.4 Banners

- **Trial / subscription banners** (hosted service): shown near the end of a trial or paid period, and
  while payment is overdue.
- **Read-only**: if the subscription has lapsed, or (on-premise) the licence has expired, you can still sign
  in, look at and export everything, but no changes are accepted. Tell your administrator.

---

## 3. Working with documents

Most business records in the ERP are **documents** that follow the same pattern.

### 3.1 Draft, posted, cancelled

- A new invoice, bill or journal starts as a **draft** (numbered `DRAFT-xxxx`). Drafts can be edited or
  cancelled.
- **Posting** gives it its real number (for example `INV-000123`) and writes it to the books. A posted
  document **cannot be changed or deleted**. To correct it, use the correcting document (a credit note for
  an invoice, a reversal for a manual journal).
- Some steps need someone else's approval: purchase orders, leave, timesheets, requisitions, certificates,
  change orders, payroll runs.

### 3.2 Document numbers

| Prefix | Document |
|---|---|
| `QUO-` | Quotation |
| `INV-` | Sales invoice |
| `CRN-` | Credit note |
| `RCT-` | Customer receipt |
| `PO-` | Purchase order |
| `BILL-` | Supplier bill |
| `PAY-` | Supplier payment |
| `JE-` | Journal entry |
| `TND-` | Tender |
| `PRJ-` | Project |
| `CERT-` | Test / calibration / commissioning certificate |
| `HO-` | Handover |
| `AST-` | Installed asset |
| `SC-` | Service contract |
| `TKT-` | Helpdesk ticket |
| `MV-` | Maintenance visit |
| `RMA-` | Return |

Numbers run per company.

### 3.3 Lines, tax codes and business lines

Document lines have a description, quantity, unit price, **tax code** and optionally a **business line**.

Tax codes are the same in every country; each company applies its own country's rate:

| Code | Meaning | Kenya | Uganda / Tanzania / Rwanda | Ethiopia | Djibouti | Somaliland |
|---|---|---|---|---|---|---|
| A | Exempt | 0% | 0% | 0% | 0% | 0% |
| B | Standard rate | 16% | 18% | 15% | 10% | 5% |
| C | Zero-rated | 0% | 0% | 0% | 0% | 0% |
| D | Outside the tax | – | – | – | – | – |
| E | Reduced rate | 8% | not used | not used | not used | not used |

The line editor only offers codes your company can use.

**Business lines** (structured cabling, data centre, weighing systems, software, support, hardware and
equipment supply, administration) say which part of the business a document belongs to. Lines without
their own business line take the document's. Profit and loss can be split by business line.

### 3.4 Foreign currency

Documents carry a currency and an exchange rate to the company's base currency. The ERP books exchange
gains and losses automatically when foreign invoices and bills are paid.

### 3.5 PDFs: view, download, print

Quotations, invoices, purchase orders and bills have **View PDF**, **Download** and **Print** buttons in
their detail panel. Receipts and supplier payments have them on each row. PDFs carry the company's logo,
tax number, address and payment details. Drafts and cancelled documents are watermarked.

---

## 4. Sales

Menu: **Sales** → Invoices · Quotations · Receipts · Customers · Receivables ageing · KRA eTIMS.

### 4.1 Customers

1. **Sales → Customers → New customer.**
2. Enter code, name, tax number (KRA PIN, TIN, etc.), email, phone, address, default currency and payment
   terms (days).
3. Attach KYC documents (certificate of incorporation, PIN certificate, ID copies) in the same form.
4. Save. Customers are shared by every company in the group.

### 4.2 Quotations

1. **Sales → Quotations → New quotation.** Choose the customer, currency, business line, project (optional)
   and enter the lines.
2. Save as draft, then mark **Sent** when it goes to the customer. You can still edit it while draft or sent.
3. Mark it **Accepted** or **Declined**.
4. On an accepted quotation, **Create draft invoice** creates a draft invoice with the same lines.

### 4.3 Invoices

1. **Sales → Invoices → New invoice** (or from a quotation, a project milestone, a retainer, or a service
   contract).
2. Fill in customer, dates, currency, business line, project and lines. To spread income over a service
   period (for example a year of support), use **Add service periods** under the lines.
3. Save the draft. Someone with posting rights (usually finance) then clicks **Post invoice**.
4. For a Kenyan company with eTIMS switched on, the posted invoice is sent to KRA. The KRA receipt number,
   signature and QR code appear on the invoice and its PDF.

**Credit notes:** open a posted invoice and choose **Credit**, for all or part of the unpaid balance.

### 4.4 Receipts (money from customers)

1. **Sales → Receipts → New receipt.**
2. Choose the customer, date, bank account, amount and currency.
3. Allocate the receipt to one or more open invoices.
4. If the customer withheld VAT or income tax, enter the withheld amounts; they settle the invoice too.
5. Save. The receipt is posted.

### 4.5 Receivables ageing

**Sales → Receivables ageing** shows what each customer owes by days past due. Filter by business line.

### 4.6 KRA eTIMS

**Sales → KRA eTIMS** lists every submission to KRA with its status. Failed submissions show KRA's error;
anyone who can post invoices can **Send again**. In *Simulator* mode, receipts are labelled "simulated" and
are not real KRA receipts.

---

## 5. Purchasing

Menu: **Purchasing** → Bills · Purchase orders · Payments · Suppliers · Payables ageing.

### 5.1 Suppliers

**Purchasing → Suppliers → New supplier.** Code, name, tax number, currency, payment terms, and bank or
M-PESA details. Attach the supplier's documents. Suppliers are shared by the group.

### 5.2 Purchase orders

1. **Purchasing → Purchase orders → New order.** Supplier, project (optional), business line and lines.
2. Save as draft and edit until ready.
3. Someone with approval rights **Approves** it. The approver and time are recorded.
4. Send the approved PDF to the supplier.
5. When the supplier's invoice arrives, **Create bill** from the order. An order closes by itself once its
   bills cover its total. An unbilled order can be cancelled.

### 5.3 Supplier bills

1. **Purchasing → Bills → New bill** (or from a purchase order).
2. Enter the supplier's own invoice number (duplicates are refused), dates, and lines with the expense or
   asset account. Lines for stock items with no account go to *Goods received not invoiced*.
3. Save the draft; finance clicks **Post bill**.

### 5.4 Payments to suppliers

1. **Purchasing → Payments → New payment.** Supplier, date, bank account, amount.
2. Allocate to open bills. Enter any VAT or income tax you withheld.
3. Save. Print the payment voucher from the row.

### 5.5 Payables ageing

**Purchasing → Payables ageing** shows what you owe each supplier by days past due.

---

## 6. Tenders and projects

Menu: **Tenders & Projects** → Tenders · Projects · Requisitions · Timesheets · Staff and rates.

### 6.1 Tenders

1. **Tenders → New tender.** Buyer (a customer, or the procuring entity's name), the buyer's tender number,
   closing and site-visit dates, estimated value, our bid, bid security and its expiry, business line, and
   optionally the pricing quotation. Attach the tender documents.
2. Move the tender through its stages by clicking the stage: Opportunity identified → Bid / no-bid →
   Documents obtained → Site visit → Bid preparation → Bid submitted → Opening → Evaluation → Award.
3. Record the **result**:
   - **Won**: creates the project (stage *Design*) with the contract value; the buyer must be a customer.
   - **Lost**: stage reached, reason, notes, winning bidder and price.
   - **Not bid** or **Cancelled**: stage reached, reason and notes.
4. A lost, not-bid or cancelled tender can be **reopened**.

The tender list shows the win rate and where and why tenders were lost.

### 6.2 Projects

A project starts from a company idea (*Internal*), a customer request (*Customer*) or a won tender
(*Tender*). Each has a stage path, for example: Design → Procurement → Implementation → Testing and
commissioning → Handover → Support.

**Project page tabs:**

| Tab | What you do there |
|---|---|
| Overview | Stage, status, manager, dates, values, money summary (quoted, invoiced, costs, on order, margin, budget left), notes, linked documents |
| Bill of quantities | Budget and selling price by section and line (materials, labour, subcontract, equipment hire, other) |
| Requisitions | Ask the store or a van for materials |
| Timesheets | Hours booked on the project |
| Job costing | Actual cost (materials, purchases, labour) against the BOQ budget |
| Billing | Milestones, retainers, time-and-materials invoicing |
| Sprints | For software projects: sprints, story points, velocity |
| Build | Zones, racks and rack elevations for data centre work |
| Port schedule | Every cable link from panel port to far end |
| Certificates | Cable test, calibration and commissioning certificates |
| Handover | Handover record with on-screen customer signature |
| Files | Documents attached by stage |

**Status:** Active, On hold, Completed or Stopped (stopping needs a reason).

### 6.3 Requisitions

1. On the project, **Requisitions → New requisition**: choose the store or van and the items (or **Fill from
   BOQ**).
2. A manager with approval rights approves or rejects it.
3. The storekeeper issues the stock, all at once or in parts. A part-issued requisition can be closed short.

### 6.4 Timesheets

1. **Tenders & Projects → Timesheets → Record hours**: project, date, hours, sprint (optional), billable or not.
   You can book no more than 24 hours on one day.
2. **Submit** the hours. A manager approves or rejects them (with a reason).
3. Approved hours are costed at your cost rate and can be billed on time-and-materials projects.

### 6.5 Billing a project

On the project's **Billing** tab:

- **Milestones**: mark a milestone delivered and accepted (with who signed it off), then **Invoice**.
- **Retainers**: **Invoice next period** bills the next month, quarter or year.
- **Time and materials**: invoice approved billable hours up to a date.

Each creates a **draft invoice** for finance to check and post. Cancelling the draft frees the milestone,
period or hours to be invoiced again.

### 6.6 Builds, certificates and handover (cabling and data centres)

1. **Build**: add zones (power and cooling capacity) and racks; click an empty U on a rack to place
   equipment. Load bars turn amber above 80% and red above 100%.
2. **Port schedule**: add links one by one or as a run (for example 2A-01 to 2A-48 on PP1 ports 1–48). Mark
   them installed.
3. **Certificates**: create a draft (cable test, calibration, commissioning, other), fill in the instrument
   and its calibration date and the results (**Add installed links** fills cable tests). An approver **Issues**
   it; this locks it and marks links passed or failed.
4. **Handover**: record scope, snags, warranty date, recipient and certificates. The customer **signs on
   screen**. The handover is then locked. Print the handover PDF for the customer.

---

## 7. Inventory

Menu: **Inventory** → Stock on hand · Goods received · Issues and transfers · Serial numbers · Cable reels ·
Items · Warehouses and vans · Received not billed.

- **Items** are shared by the group. Each is tracked by quantity, by **serial** (switches, UPS units) or by
  **reel** (cable in metres). Service items are never stocked.
- **Warehouses and vans**: a store, a project site or a service van (with its driver).
- **Goods received (GRN)**: record what arrived against a purchase order, with serial numbers or reel
  numbers and lengths.
- **Issues and transfers**: issue to a project or job, return from a project, transfer between warehouses,
  and (with adjust rights) stock count adjustments.
- **Serial numbers** and **Cable reels**: where each unit or reel is now and its history.
- **Received not billed**: goods received that the supplier has not billed yet.

Stock is valued at moving average cost per item per warehouse.

---

## 8. Service (after-sales)

Menu: **Service** → Helpdesk · Service contracts · Maintenance and calibration · Returns (RMA) ·
Installed base · Device health.

### 8.1 Installed base

Every asset installed at a customer site (`AST-`), with site, location, make, model, serial, install date,
warranty end and status. On a signed project handover, **Add to installed base** creates the assets
automatically.

### 8.2 Service contracts

Annual maintenance, support, software or hardware as a service, or extended warranty (`SC-`). A contract
has a fee per period, billing frequency, support hours (business hours or 24/7), response and resolution
targets per priority, maintenance visits per year, and the assets it covers.

- **Invoice this period now** makes a draft invoice for the next period.
- **Bill contracts due** makes drafts for every contract with a period due.
- **Renew** makes a linked contract for the next term.
- Contracts ending within 60 days that are not renewed are flagged.

### 8.3 Helpdesk

1. **Helpdesk → New ticket**: customer, asset, channel (phone, email, WhatsApp, on site, monitoring alert),
   who reported it, the problem, priority, and who is assigned.
2. The response and resolution deadlines come from the asset's contract (or the defaults). Business-hours
   cover counts Monday to Friday, 08:00–17:00 Nairobi time, excluding public holidays.
3. Work the ticket by adding updates: note, hours, status, assignee. The first update counts as the response.
4. **Waiting on customer** pauses the resolution clock.
5. **Resolve** with a note on how it was fixed, then **Close**. Either can be reopened.

Default targets (hours): Critical 2 / 8, High 4 / 24, Normal 8 / 72, Low 24 / 168 (respond / resolve).

### 8.4 Maintenance and calibration

- **Plans**: preventive maintenance, calibration, or Weights and Measures verification, every N months, with a
  checklist. **Plan maintenance visits for these assets** on a contract creates them.
- **Book visits for plans due** books visits for the next 30 days.
- **Doing a visit**: result (pass, adjusted, fail), findings, hours, checklist, and the certificate or
  sticker number for calibrations.

### 8.5 Returns (RMA)

Track a faulty unit: received → at the supplier (with RMA number and waybill) → repaired / replaced /
rejected → given back → closed. The asset is marked under repair while away.

### 8.6 Device health

Shows devices from the product platforms (JETTEX, KOIP, ECTS…): last heard from, health (healthy, warning,
fault, silent after 24 hours). Faults open helpdesk tickets automatically. Unknown devices can be linked to
an asset here.

---

## 9. The field app for technicians

Technicians use the field app on their phone at **`<ERP address>/field.html`** (or the branded link from
the office). It works **without signal**.

### 9.1 Installing it

1. Open the address in the phone's browser and sign in.
2. Choose **Add to Home screen** in the browser menu. It then opens like an app.

Your sign-in must be linked to your employee record, and jobs must be assigned to you, before they show.

### 9.2 Using it

- **Jobs**: your open tickets (most urgent first) and your maintenance visits for the next 60 days, with the
  customer's phone (tap to call), site, equipment details, warranty and SLA deadlines.
- **Tickets**: start work, add notes and hours, put on hold, resolve (say what you did), take photos.
- **Visits**: complete with pass / adjusted / fail, findings, certificate or sticker number, hours and the
  checklist; take photos.

### 9.3 Working offline

Everything you do is saved on the phone straight away and sent when there is signal (and every few minutes,
or tap **Sync now**). The header shows **Online** / **Offline** and how many items are waiting. The time you
did the work is kept, so SLA times stay correct. Items the office changed meanwhile appear under **Not
accepted** with the reason. Work older than 14 days is refused; give it to the office.

Your sign-in lasts 8 hours. If it expires, unsent work stays on the phone and is sent after you sign in again.

---

## 10. Engineering

Menu: **Engineering** → Products and BOMs · Change orders · Firmware releases.

- **Products**: hardware, firmware, software or systems your company designs, linked to the stock item.
- **BOM** by revision (A, B, C…): parts and sub-assemblies, with unit cost roll-up, an exploded view and a
  shortage check for N units.
- **Change orders (ECO)**: raise a change, edit a new draft revision, submit; another approver approves or
  rejects; **Implement** releases the new revision.
- **Firmware releases**: version, Git tag, commit and SHA-256 of the image. A bad version is withdrawn with a
  reason.

---

## 11. People: leave, pay and HR

Menu: **People**. What you see depends on your role.

### 11.1 Everyone: My leave and pay

- **Ask for leave**: choose the type and dates. Days exclude weekends and public holidays for working-day
  leave types. You can cancel until approved leave starts.
- **Balances**: entitlement, carried over, taken, pending and left, per leave type.
- **Payslips**: download your payslip PDF once the payroll run is approved.
- **Certifications**: yours, with expiry warnings.

This needs your sign-in to be linked to your employee record; ask HR if the tab is empty.

### 11.2 Managers

- **Leave requests**: approve or turn down (with a reason). Nobody approves their own leave.
- **My change requests**: department heads ask HR to change a team member's record; HR approves or rejects.

### 11.3 HR

- **Employees**: personal, employment and statutory details; attach contracts and IDs; set a leaving date.
- **Leave types and holidays**: leave rules, and **Add Kenya's holidays** for a year.
- **Certifications**: expiring within 60 days are flagged.
- **Change requests**: approve or reject changes asked for by others.

### 11.4 Payroll (payroll staff only)

1. **Pay**: each employee's monthly salary or hourly rate, payment method, and recurring allowances and
   deductions.
2. **Payroll → New run** for a month. Review the warnings (missing pay terms, no tax number, negative net
   pay, net under one third of gross). Add one-off lines. **Work out again** after changes.
3. **Approve** (payroll approver): posts to the books. Then **Record payment**.
4. Download the statutory files (PAYE P10, NSSF, SHIF, housing levy; or each country's equivalents) and the
   bank / M-PESA payment list.
5. **Statutory rates**: dated rates per country. Check them against official notices before a live run.

Supported countries: Kenya, Uganda, Tanzania, Rwanda, Ethiopia.

---

## 12. Commissions

Menu: **Commissions** → Commission · Agreements · Agents.

- **Agents** are people or firms who bring business, paid through a supplier record.
- **Agreements**: an agent, a customer, a company; percentage or fixed amount; one business line or all;
  recurring or one-off; due on invoice or on payment.
- **Commission** shows what is earned, due and paid. **Pay out** creates a draft supplier bill for finance.
- **Statement** (PDF, marked PRIVATE): earned, paid, owed and a 12-month projection.

Commission never appears on customer documents.

---

## 13. Accounting

Menu: **Accounting** → Journals · Reports · Revenue (IFRS 15) · Group consolidation · Chart of accounts ·
Settings.

- **Journals**: all postings; create manual journals (must balance); **Reverse** a manual journal once.
- **Reports**: trial balance, profit and loss (by business line), account ledger.
- **Revenue (IFRS 15)**: deferred revenue schedules, revenue arrangements with performance obligations,
  **Run recognition**.
- **Group consolidation**: consolidated P&L and balance sheet across companies, with translation rates and
  intercompany eliminations.
- **Chart of accounts**: add or deactivate accounts (never delete).
- **Settings**: business lines and the **lock date** (nothing can be posted on or before it).

---

## 14. Group (intercompany)

For trading between group companies (for example Pollux and Millenium):

- An invoice to a group company automatically creates a **matching draft bill** in the buyer's books.
- Credit notes credit the buyer's bill at the same time.
- **Reconciliation** shows, per company pair and currency, what each side says is owed and the documents
  behind any difference.

---

## 15. Attachments

Most records (customers, suppliers, tenders, projects by stage, employees, assets, tickets, visits, products,
change orders) have a **Files** area.

1. **Add a file**, choose one or several files (up to 25 MB each), the kind (for example KYC, contract,
   drawing, photo), the stage for projects, and notes.
2. Click a file to view or download it. Edit its details or remove it if you have the rights.

---

## 16. Troubleshooting and questions

| Problem | What to do |
|---|---|
| "Invalid credentials" | Check the organisation, email and password. Ask your administrator to reset the password. |
| A section or button is missing | Your role does not allow it. Ask your administrator. If roles were just changed, sign out and in. |
| "Read-only" or changes refused | The subscription or licence has lapsed. Tell your administrator. |
| The hosted demo is slow to open | The free hosting sleeps after 15 minutes idle; the first visit takes about a minute. |
| Cannot post an invoice dated last month | The books are locked to that date. Ask finance. |
| My leave or payslips tab is empty | Your sign-in is not linked to your employee record. Ask HR. |
| Field app shows no jobs | Your sign-in is not linked to your employee record, or no jobs are assigned to you. |
| An eTIMS submission failed | Open Sales → KRA eTIMS, read the error, fix the cause, **Send again**. |

---

## 17. Glossary

| Term | Meaning |
|---|---|
| Workspace / organisation / tenant | Your firm's own area in the ERP, with its own data |
| Company / legal entity | One company in your group, with its own books |
| Business line | A part of the business (cabling, data centre, software, support…) used to split profit and loss |
| Draft / post | A draft can change; posting makes it final and writes it to the books |
| Lock date | No posting is allowed on or before this date |
| BOQ | Bill of quantities: the project's budget and price list |
| GRN | Goods received note |
| SLA | Service level agreement: response and resolution targets |
| RMA | Return merchandise authorisation: a returned faulty unit |
| ECO | Engineering change order |
| eTIMS | KRA's electronic tax invoice management system |
| IFRS 15 | The accounting standard for recognising revenue |
