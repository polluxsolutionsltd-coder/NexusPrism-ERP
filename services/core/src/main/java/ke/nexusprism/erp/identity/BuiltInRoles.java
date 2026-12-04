package ke.nexusprism.erp.identity;

import static ke.nexusprism.erp.security.Permissions.*;

import java.util.List;
import ke.nexusprism.erp.security.Permissions;

/**
 * The roles every organisation starts with, one per department. Administrators can change
 * what any of them may do (except the administrator role, which can always do everything)
 * and add roles of their own. A person can hold several roles; they get everything any of
 * their roles allows.
 *
 * <p>Seeded for new organisations by {@link RoleRepository#seedSystemRoles()} and for existing
 * ones by the V23, V25 and V27 Java migrations, both from this list.
 */
public final class BuiltInRoles {

    public record Definition(String code, String name, String description, List<String> permissions) {
    }

    public static final Definition ADMIN = new Definition(RoleRepository.ADMIN, "Group administrator",
            "Can see and change everything in every company, including users and roles", Permissions.ALL);

    public static final Definition VIEWER = new Definition(RoleRepository.VIEWER, "Read-only viewer",
            "Can look at sales, purchasing, projects, stock and service, but cannot change anything",
            Permissions.READ_ONLY);

    public static final List<Definition> DEPARTMENTS = List.of(
            new Definition("FINANCE_MANAGER", "Finance manager",
                    "Runs the books: posts invoices, bills, payments and journals, approves payroll."
                            + " Can view projects, stock and HR records but not change them",
                    List.of(ENTITIES_READ, USERS_READ, ROLES_READ, AUDIT_READ,
                            ACCOUNTING_READ, ACCOUNTING_POST, ACCOUNTING_MANAGE, ETIMS_MANAGE,
                            SALES_READ, SALES_MANAGE, SALES_POST,
                            PURCHASING_READ, PURCHASING_APPROVE, PURCHASING_POST,
                            COMMISSIONS_READ, COMMISSIONS_MANAGE,
                            PAYROLL_READ, PAYROLL_APPROVE,
                            PROJECTS_READ, INVENTORY_READ, SERVICE_READ)),
            new Definition("ACCOUNTANT", "Accountant",
                    "Day-to-day bookkeeping: drafts and posts invoices and bills, records receipts and payments,"
                            + " posts journals. Cannot change finance settings or approve payroll",
                    List.of(ENTITIES_READ, ACCOUNTING_READ, ACCOUNTING_POST,
                            SALES_READ, SALES_MANAGE, SALES_POST,
                            PURCHASING_READ, PURCHASING_MANAGE, PURCHASING_POST,
                            COMMISSIONS_READ, PROJECTS_READ, INVENTORY_READ)),
            new Definition("HR_MANAGER", "HR manager",
                    "Keeps employee records, leave and certifications, approves employee change requests"
                            + " and prepares payroll. Can view projects but not change them",
                    List.of(ENTITIES_READ, USERS_READ,
                            HR_READ, HR_MANAGE, LEAVE_APPROVE,
                            PAYROLL_READ, PAYROLL_MANAGE,
                            PROJECTS_READ, TIMESHEETS_RECORD)),
            new Definition("PROJECTS_DIRECTOR", "Projects director",
                    "Runs tenders and projects and approves requisitions and timesheets. Can view finance-facing"
                            + " sales and purchasing, and employee records; employee changes go to HR for approval."
                            + " Cannot change finance, payroll or employee records",
                    List.of(ENTITIES_READ,
                            PROJECTS_READ, PROJECTS_MANAGE, PROJECTS_APPROVE, TIMESHEETS_RECORD,
                            SALES_READ, PURCHASING_READ, INVENTORY_READ, SERVICE_READ,
                            HR_READ, HR_REQUEST, LEAVE_APPROVE)),
            new Definition("PROJECT_MANAGER", "Project manager",
                    "Works projects day to day: stages, builds, deliveries, requisitions and hours."
                            + " Cannot approve, and cannot change finance or employee records",
                    List.of(ENTITIES_READ, PROJECTS_READ, PROJECTS_MANAGE, TIMESHEETS_RECORD,
                            INVENTORY_READ, SALES_READ, SERVICE_READ, HR_REQUEST)),
            new Definition("SALES", "Sales",
                    "Customers, quotations and draft invoices; can view projects, stock and service."
                            + " Posting invoices is left to finance",
                    List.of(ENTITIES_READ, SALES_READ, SALES_MANAGE, COMMISSIONS_READ,
                            PROJECTS_READ, INVENTORY_READ, SERVICE_READ, TIMESHEETS_RECORD)),
            new Definition("PROCUREMENT", "Procurement and stores",
                    "Suppliers, purchase orders and draft bills; receives, issues and moves stock."
                            + " Approving orders and paying suppliers is left to finance",
                    List.of(ENTITIES_READ, PURCHASING_READ, PURCHASING_MANAGE,
                            INVENTORY_READ, INVENTORY_MANAGE, PROJECTS_READ, TIMESHEETS_RECORD)),
            new Definition("SERVICE_MANAGER", "Service manager",
                    "Installed base, service contracts, helpdesk, maintenance and returns;"
                            + " can view sales, projects and stock",
                    List.of(ENTITIES_READ, SERVICE_READ, SERVICE_MANAGE, SERVICE_FIELD,
                            SALES_READ, PROJECTS_READ, INVENTORY_READ, TIMESHEETS_RECORD)),
            new Definition("FIELD_TECHNICIAN", "Field technician",
                    "Works the tickets and maintenance visits assigned to them from the field app, also without"
                            + " signal: notes, hours, status, results and photos. Their own leave, pay and hours too",
                    List.of(ENTITIES_READ, SERVICE_FIELD, TIMESHEETS_RECORD)),
            new Definition("ENGINEER", "Engineer",
                    "Designs products: keeps bills of materials, drafts revisions, raises change orders and"
                            + " drafts firmware releases. Can view stock and service. Cannot approve changes",
                    List.of(ENTITIES_READ, ENGINEERING_READ, ENGINEERING_MANAGE, INVENTORY_READ, SERVICE_READ,
                            PROJECTS_READ, TIMESHEETS_RECORD)),
            new Definition("ENGINEERING_MANAGER", "Engineering manager",
                    "Everything an engineer does, and approves change orders and releases firmware."
                            + " Can view stock, service, sales and projects",
                    List.of(ENTITIES_READ, ENGINEERING_READ, ENGINEERING_MANAGE, ENGINEERING_APPROVE,
                            INVENTORY_READ, SERVICE_READ, SALES_READ, PROJECTS_READ, TIMESHEETS_RECORD)),
            new Definition("STAFF", "Staff (self-service)",
                    "Their own leave and payslips, and booking their own hours on projects. Nothing else",
                    List.of(ENTITIES_READ, TIMESHEETS_RECORD)));

    public static List<Definition> all() {
        var list = new java.util.ArrayList<Definition>();
        list.add(ADMIN);
        list.add(VIEWER);
        list.addAll(DEPARTMENTS);
        return list;
    }

    private BuiltInRoles() {
    }
}
