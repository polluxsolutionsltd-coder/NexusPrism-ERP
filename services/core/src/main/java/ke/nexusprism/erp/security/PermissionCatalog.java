package ke.nexusprism.erp.security;

import static ke.nexusprism.erp.security.Permissions.*;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Every permission, grouped by the part of the ERP it opens and labelled in plain words, so
 * that administrators can see and set exactly what each role may do.
 *
 * <p>Each permission has a level: VIEW lets someone look, EDIT lets them create and change
 * records, and APPROVE lets them sign off, post or pay. Holding EDIT does not imply APPROVE.
 */
public final class PermissionCatalog {

    public enum Level { VIEW, EDIT, APPROVE }

    public record Permission(String code, Level level, String label, String description) {
    }

    public record Module(String key, String name, List<Permission> permissions) {
    }

    private static Permission p(String code, Level level, String label, String description) {
        return new Permission(code, level, label, description);
    }

    public static final List<Module> MODULES = List.of(
            new Module("sales", "Sales", List.of(
                    p(SALES_READ, Level.VIEW, "View sales", "See customers, quotations, invoices and receipts"),
                    p(SALES_MANAGE, Level.EDIT, "Edit sales", "Add and change customers, quotations and draft invoices"),
                    p(SALES_POST, Level.APPROVE, "Post invoices and receipts",
                            "Post invoices and credit notes to the books, and record money received"))),
            new Module("purchasing", "Purchasing", List.of(
                    p(PURCHASING_READ, Level.VIEW, "View purchasing", "See suppliers, purchase orders, bills and payments"),
                    p(PURCHASING_MANAGE, Level.EDIT, "Edit purchasing",
                            "Add and change suppliers, draft purchase orders and draft bills"),
                    p(PURCHASING_APPROVE, Level.APPROVE, "Approve purchase orders", "Sign off purchase orders"),
                    p(PURCHASING_POST, Level.APPROVE, "Post bills and pay suppliers",
                            "Post supplier bills to the books and record supplier payments"))),
            new Module("projects", "Tenders & Projects", List.of(
                    p(PROJECTS_READ, Level.VIEW, "View tenders and projects",
                            "See tenders, projects, their stages, costs and documents"),
                    p(TIMESHEETS_RECORD, Level.EDIT, "Record own hours", "Book their own time on projects"),
                    p(PROJECTS_MANAGE, Level.EDIT, "Edit tenders and projects",
                            "Create and change tenders and projects, move stages, plan builds and deliveries"),
                    p(PROJECTS_APPROVE, Level.APPROVE, "Approve requisitions and timesheets",
                            "Sign off material requisitions and other people's timesheets"))),
            new Module("service", "Service", List.of(
                    p(SERVICE_READ, Level.VIEW, "View service", "See the installed base, service contracts and helpdesk"),
                    p(SERVICE_FIELD, Level.EDIT, "Field work",
                            "See the tickets and maintenance visits assigned to them and work them from the field app,"
                                    + " also without signal"),
                    p(SERVICE_MANAGE, Level.EDIT, "Edit service",
                            "Change assets and contracts, log and work tickets, maintenance and returns"))),
            new Module("engineering", "Engineering", List.of(
                    p(ENGINEERING_READ, Level.VIEW, "View engineering",
                            "See products, bills of materials, change orders and firmware releases"),
                    p(ENGINEERING_MANAGE, Level.EDIT, "Edit engineering",
                            "Add products, draft BOM revisions, raise change orders and draft firmware releases"),
                    p(ENGINEERING_APPROVE, Level.APPROVE, "Approve engineering changes",
                            "Approve or reject change orders, and release or withdraw firmware"))),
            new Module("inventory", "Inventory", List.of(
                    p(INVENTORY_READ, Level.VIEW, "View stock", "See items, warehouses, stock levels, serials and reels"),
                    p(INVENTORY_MANAGE, Level.EDIT, "Move stock",
                            "Maintain items and warehouses; receive, issue, return and transfer stock"),
                    p(INVENTORY_ADJUST, Level.APPROVE, "Adjust stock",
                            "Opening balances, count differences and write-offs"))),
            new Module("people", "People (HR)", List.of(
                    p(HR_READ, Level.VIEW, "View employee records", "See employee records, leave and certifications (not pay)"),
                    p(HR_REQUEST, Level.EDIT, "Request employee changes",
                            "Propose a change to an employee record; it only takes effect when HR approves it"),
                    p(HR_MANAGE, Level.EDIT, "Edit employee records",
                            "Add and change employees, leave settings and certifications, and approve change requests"),
                    p(LEAVE_APPROVE, Level.APPROVE, "Approve leave", "Approve or reject other people's leave"))),
            new Module("payroll", "Payroll", List.of(
                    p(PAYROLL_READ, Level.VIEW, "View payroll", "See pay terms, payroll runs and payslips"),
                    p(PAYROLL_MANAGE, Level.EDIT, "Prepare payroll", "Set pay terms and statutory rates; prepare runs"),
                    p(PAYROLL_APPROVE, Level.APPROVE, "Approve and pay payroll",
                            "Approve payroll runs into the books and record salary payments"))),
            new Module("commissions", "Commissions", List.of(
                    p(COMMISSIONS_READ, Level.VIEW, "View commissions", "See agents, agreements and commission earned"),
                    p(COMMISSIONS_MANAGE, Level.EDIT, "Edit commissions",
                            "Maintain agents and agreements, and put commission due on a bill"))),
            new Module("accounting", "Accounting & Finance", List.of(
                    p(ACCOUNTING_READ, Level.VIEW, "View the books",
                            "See the chart of accounts, journals, financial reports and group figures"),
                    p(ACCOUNTING_POST, Level.EDIT, "Post journals", "Post and reverse manual journal entries"),
                    p(ACCOUNTING_MANAGE, Level.APPROVE, "Finance settings",
                            "Maintain the chart of accounts and business lines, and lock the books"),
                    p(ETIMS_MANAGE, Level.APPROVE, "KRA eTIMS settings", "Configure the KRA eTIMS connection"))),
            new Module("admin", "Administration", List.of(
                    p(ENTITIES_READ, Level.VIEW, "View companies", "See the group's companies and switch between them"),
                    p(USERS_READ, Level.VIEW, "View users", "See who has a sign-in and their roles"),
                    p(ROLES_READ, Level.VIEW, "View roles", "See the roles and what each may do"),
                    p(AUDIT_READ, Level.VIEW, "View audit log", "See who changed what"),
                    p(ENTITIES_MANAGE, Level.EDIT, "Edit companies", "Change company profiles and logos"),
                    p(USERS_MANAGE, Level.EDIT, "Manage users", "Add users, give them roles, disable and reset passwords"),
                    p(INTEGRATIONS_MANAGE, Level.APPROVE, "Manage integrations",
                            "Make and revoke the keys product platforms use to send device health and usage"),
                    p(ROLES_MANAGE, Level.EDIT, "Manage roles", "Create roles and change what each role may do"),
                    p(BILLING_MANAGE, Level.APPROVE, "Plan and billing",
                            "Choose the workspace's plan and see its subscription invoices"))));

    public static final Set<String> CODES = MODULES.stream()
            .flatMap(m -> m.permissions().stream())
            .map(Permission::code)
            .collect(Collectors.toUnmodifiableSet());

    private PermissionCatalog() {
    }
}
