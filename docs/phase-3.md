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

## Permissions

| Permission | Allows |
|---|---|
| `hr.read` | See employee records, leave, balances and certifications |
| `hr.manage` | Change employee records, leave types, holidays, balances and certifications; ask for and cancel leave for others |
| `leave.approve` | Approve or turn down other people's leave |

Asking for your own leave needs no permission, only a linked employee record.
