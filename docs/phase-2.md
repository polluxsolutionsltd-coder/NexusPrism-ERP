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
