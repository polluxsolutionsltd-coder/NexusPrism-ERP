# Phase 3: people

Phase 3 adds HR and payroll. This page describes what each part does and the rules it
enforces. Endpoints are under `/api/v1/hr` and `/api/v1/payroll`.

## Employees

Employee records extend the staff records that project delivery already uses for
timesheets, so everyone who books time is an employee too. HR adds:

- employment type (permanent, fixed-term contract, casual, intern, consultant), job title,
  department, start date and who the person reports to;
- ID or passport number, KRA PIN (checked against the `A123456789Z` pattern), NSSF and
  SHA/SHIF numbers, date of birth, gender, contact details and next of kin;
- the sign-in the person uses, which lets them ask for their own leave;
- a leaving date with a reason. A person whose leaving date has passed is no longer active.

Staff numbers, ID numbers and KRA PINs are unique within a company. Contracts, ID copies
and other files can be attached to an employee.

Pay is not part of the employee record. HR access (`hr.read`, `hr.manage`) never shows
salaries or bank details; those need payroll access.

## Leave

**Leave types** are shared by the group. Each tenant starts with the Employment Act
defaults, which can be changed:

| Leave | Days a year | Counted in | Notes |
|---|---|---|---|
| Annual | 21 | working days | pro rata in the year someone joins or leaves; up to 5 days carry into the next year |
| Sick | 14 | working days | |
| Maternity | 90 | calendar days | women only |
| Paternity | 14 | calendar days | men only |
| Compassionate | 5 | working days | |
| Study and exam | 5 | working days | |
| Unpaid | no limit | working days | unpaid |

**Public holidays** are kept per tenant. "Add Kenya's holidays" fills in the fixed-date
holidays plus Good Friday and Easter Monday for a year, moving a holiday that falls on a
Sunday to the Monday. Eid al-Fitr and any holiday gazetted during the year are added by hand.

**Requests.** Anyone whose sign-in is linked to an employee record asks for leave under
People > My leave; HR can ask on someone's behalf. The days are worked out from the leave
type's counting rule, leaving out weekends and public holidays for working-day leave. A
request is refused if it overlaps another request, falls outside the person's employment,
crosses the new year, or asks for more days than are left. Requests are approved or turned
down (with a reason) by someone with `leave.approve`; nobody decides their own. People can
cancel their own requests until approved leave starts; after that HR can.

**Balances** are per leave type and year: the entitlement (pro-rated by months employed
where the type says so, rounded down to the half day), days carried over from last year's
unused balance up to the type's limit, adjustments (opening balances and corrections),
minus approved leave. "Left" also takes off requests still waiting for a decision.

The Leave requests tab shows requests waiting for a decision, all requests, and who is away
in a given month.

## Certifications

Each employee's certifications (working at heights, electrical licence, first aid, vendor
and cabling certifications...) are kept with issuer, number and dates. Ones that have
expired or expire within 60 days are flagged on the employee list and listed under
People > Certifications, which can look up to 180 days ahead. People see their own under
My leave.

## Payroll

Payroll is kept apart from HR: salaries, pay terms and payslips need the `payroll.*`
permissions, so `hr.read` never shows what anyone earns.

**Pay terms** (People > Pay). Each employee is paid either a monthly salary or an hourly
rate for their approved timesheet hours, by bank, M-PESA or cash. Recurring allowances and
deductions (house allowance, SACCO, loan repayments) run from a month, optionally until a
month; allowances can be marked not taxable. Consultants invoice and are paid as suppliers,
so they have no pay terms.

**A payroll run** (People > Payroll) is prepared for a month as a draft:

- Salaried staff get their salary, pro-rated by working days if they joined or left during
  the month, less any approved unpaid leave.
- Hourly staff get the approved timesheet hours dated in the month; hourly staff with no
  hours are left out.
- Recurring allowances and deductions in force are added. One-off lines (overtime, a
  bonus, an advance recovered) can be added to a payslip while the run is a draft.
- "Work out again" picks up changes to pay terms, leave and timesheets, keeping one-off lines.

The run lists what to check before approving: people with pay terms missing, no KRA PIN,
negative net pay, or net pay under a third of gross (Employment Act s.19(3)).

**Statutory deductions**, worked out on each payslip:

| | Employee | Employer |
|---|---|---|
| NSSF | 6% of pensionable pay, tier I up to the lower limit and tier II up to the upper limit | the same again |
| SHIF | 2.75% of gross pay, at least KES 300 | |
| Affordable housing levy | 1.5% of gross pay | 1.5% |
| PAYE | the monthly bands on taxable pay, less personal relief | |
| NITA | | KES 50 a head |

Taxable pay is taxable gross pay less NSSF, SHIF and the housing levy, which are allowable
deductions since December 2024. PAYE bands: 10% to 24,000, 25% to 32,333, 30% to 500,000,
32.5% to 800,000 and 35% above, with relief of 2,400 a month.

The rates live under People > Statutory rates, dated by when they take effect; each month
uses the rates in force on its last day. Two sets are seeded: from February 2025 (NSSF
limits 8,000 / 72,000) and from February 2026 (9,000 / 108,000). **Check these against
current KRA, NSSF and SHA notices before the first live run**, and add a new set from the
right date when the law changes.

**Approving** posts one journal, dated the last day of the month (source `PAYROLL`):

| Account | Dr | Cr |
|---|---|---|
| 6000 Salaries and wages | gross pay | |
| 6010 Employer contributions | employer NSSF, housing levy and NITA | |
| 2200 PAYE payable | | PAYE |
| 2210 NSSF payable | | employee and employer NSSF |
| 2220 SHIF payable | | SHIF |
| 2230 Housing levy payable | | employee and employer levy |
| 2240 NITA payable | | NITA |
| 2260 Other payroll deductions | | SACCO, loans and other deductions |
| 2250 Net salaries payable | | net pay |

An approved run can no longer be changed. "Record payment" then posts Dr Net salaries
payable / Cr the bank account the salaries were paid from, and marks the run paid. The
statutory payables are cleared when the returns are paid, through the usual payments.

**Files.** Each run downloads CSVs with the figures for the PAYE (P10), NSSF, SHIF and
housing levy returns, and a bank and M-PESA list for the bulk payment. They are due by the
9th of the following month.

**Payslips.** Each payslip has a PDF with earnings, deductions, the tax workings and the
employer's contributions. Employees see their own payslips under People > My leave and pay
once the run is approved.

## Permissions

| Permission | Allows |
|---|---|
| `hr.read` | See employee records, leave, balances and certifications |
| `hr.manage` | Change employee records, leave types, holidays, balances and certifications; ask for and cancel leave for others |
| `leave.approve` | Approve or turn down other people's leave |

| `payroll.read` | See pay terms, payroll runs, payslips and statutory rates |
| `payroll.manage` | Set pay terms and rates; prepare, change and delete draft runs |
| `payroll.approve` | Approve runs (posting them to the ledger) and record their payment |

Asking for your own leave and seeing your own payslips need no permission, only a linked
employee record.
