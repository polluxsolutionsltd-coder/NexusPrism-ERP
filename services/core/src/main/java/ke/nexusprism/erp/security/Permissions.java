package ke.nexusprism.erp.security;

import java.util.List;

/**
 * Permission codes carried in the JWT and checked with {@code hasAuthority(...)}.
 *
 * <p>Built-in roles are seeded from {@link #ALL} and {@link #READ_ONLY} for new tenants.
 * When a permission is added here, a migration must also grant it to the existing
 * built-in roles (see {@code migration_grant_role_permissions} in V2).
 */
public final class Permissions {

    public static final String USERS_READ = "users.read";
    public static final String USERS_MANAGE = "users.manage";
    public static final String ENTITIES_READ = "entities.read";
    public static final String ENTITIES_MANAGE = "entities.manage";
    public static final String ROLES_READ = "roles.read";
    /** Create roles and change what each role may do. */
    public static final String ROLES_MANAGE = "roles.manage";
    public static final String AUDIT_READ = "audit.read";
    /** Make and revoke the keys product platforms use to send device events. */
    public static final String INTEGRATIONS_MANAGE = "integrations.manage";
    /** Choose the workspace's plan and see its subscription invoices. */
    public static final String BILLING_MANAGE = "billing.manage";

    /** View the chart of accounts, journals and financial reports. */
    public static final String ACCOUNTING_READ = "accounting.read";
    /** Post and reverse manual journal entries. */
    public static final String ACCOUNTING_POST = "accounting.post";
    /** Maintain the chart of accounts, business lines and lock dates. */
    public static final String ACCOUNTING_MANAGE = "accounting.manage";

    /** View customers, quotations, invoices and receipts. */
    public static final String SALES_READ = "sales.read";
    /** Maintain customers, quotations and draft invoices. */
    public static final String SALES_MANAGE = "sales.manage";
    /** Post invoices and credit notes, and record receipts. */
    public static final String SALES_POST = "sales.post";

    /** View suppliers, purchase orders, bills and payments. */
    public static final String PURCHASING_READ = "purchasing.read";
    /** Maintain suppliers, draft purchase orders and draft bills. */
    public static final String PURCHASING_MANAGE = "purchasing.manage";
    /** Approve purchase orders. */
    public static final String PURCHASING_APPROVE = "purchasing.approve";
    /** Post bills and record supplier payments. */
    public static final String PURCHASING_POST = "purchasing.post";

    /** View commission agents, agreements and the commission they have earned. */
    public static final String COMMISSIONS_READ = "commissions.read";
    /** Maintain agents and agreements, and put commission due on a bill. */
    public static final String COMMISSIONS_MANAGE = "commissions.manage";

    /** View tenders and projects, their history and the documents linked to them. */
    public static final String PROJECTS_READ = "projects.read";
    /** Record tenders and projects, move them through their stages and link documents. */
    public static final String PROJECTS_MANAGE = "projects.manage";
    /** Approve material requisitions and timesheets. */
    public static final String PROJECTS_APPROVE = "projects.approve";
    /** Record hours worked on projects. */
    public static final String TIMESHEETS_RECORD = "timesheets.record";

    /** Configure the KRA eTIMS connection. */
    public static final String ETIMS_MANAGE = "etims.manage";

    /** See stock, items, warehouses, serials and reels. */
    public static final String INVENTORY_READ = "inventory.read";
    /** Maintain items and warehouses; receive, issue, return and transfer stock. */
    public static final String INVENTORY_MANAGE = "inventory.manage";
    /** Adjust stock: opening balances, count differences and write-offs. */
    public static final String INVENTORY_ADJUST = "inventory.adjust";

    /** See employee records, leave and certifications (not pay). */
    public static final String HR_READ = "hr.read";
    /** Maintain employee records, leave types, holidays, balances and certifications; approve change requests. */
    public static final String HR_MANAGE = "hr.manage";
    /** Ask HR to change an employee record. The change is made only when HR approves it. */
    public static final String HR_REQUEST = "hr.request";
    /** Approve or reject other people's leave requests. */
    public static final String LEAVE_APPROVE = "leave.approve";

    /** See pay terms, payroll runs and payslips. */
    public static final String PAYROLL_READ = "payroll.read";
    /** Set pay terms and statutory rates; prepare payroll runs. */
    public static final String PAYROLL_MANAGE = "payroll.manage";
    /** Approve payroll runs (posting them to the ledger) and record salary payments. */
    public static final String PAYROLL_APPROVE = "payroll.approve";

    /** See the installed base, service contracts and the helpdesk. */
    public static final String SERVICE_READ = "service.read";
    /** Maintain assets and service contracts; log and work helpdesk tickets. */
    public static final String SERVICE_MANAGE = "service.manage";
    /** See the tickets and maintenance visits assigned to them, and work them from the field app. */
    public static final String SERVICE_FIELD = "service.field";

    /** See products, bills of materials, change orders and firmware releases. */
    public static final String ENGINEERING_READ = "engineering.read";
    /** Create products, draft BOM revisions, raise change orders and draft firmware releases. */
    public static final String ENGINEERING_MANAGE = "engineering.manage";
    /** Approve change orders and release or withdraw firmware. */
    public static final String ENGINEERING_APPROVE = "engineering.approve";

    public static final List<String> ALL = List.of(
            USERS_READ, USERS_MANAGE, ENTITIES_READ, ENTITIES_MANAGE, ROLES_READ, ROLES_MANAGE, AUDIT_READ,
            INTEGRATIONS_MANAGE, BILLING_MANAGE,
            ACCOUNTING_READ, ACCOUNTING_POST, ACCOUNTING_MANAGE,
            SALES_READ, SALES_MANAGE, SALES_POST,
            PURCHASING_READ, PURCHASING_MANAGE, PURCHASING_APPROVE, PURCHASING_POST,
            COMMISSIONS_READ, COMMISSIONS_MANAGE,
            PROJECTS_READ, PROJECTS_MANAGE, PROJECTS_APPROVE, TIMESHEETS_RECORD,
            INVENTORY_READ, INVENTORY_MANAGE, INVENTORY_ADJUST,
            HR_READ, HR_MANAGE, HR_REQUEST, LEAVE_APPROVE, PAYROLL_READ, PAYROLL_MANAGE, PAYROLL_APPROVE,
            SERVICE_READ, SERVICE_MANAGE, SERVICE_FIELD,
            ENGINEERING_READ, ENGINEERING_MANAGE, ENGINEERING_APPROVE,
            ETIMS_MANAGE);

    public static final List<String> READ_ONLY = List.of(
            USERS_READ, ENTITIES_READ, ROLES_READ, ACCOUNTING_READ, SALES_READ, PURCHASING_READ,
            PROJECTS_READ, INVENTORY_READ, SERVICE_READ, ENGINEERING_READ);

    private Permissions() {
    }
}
