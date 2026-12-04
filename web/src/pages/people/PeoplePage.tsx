import { Tabs } from '../../components/ui';
import { useRoute } from '../../hooks';
import { useSession } from '../../session';
import { MyLeave } from './MyLeave';
import { Employees } from './Employees';
import { LeaveRequests } from './LeaveRequests';
import { Certifications } from './Certifications';
import { LeaveSettings } from './LeaveSettings';
import { PayrollRuns } from './PayrollRuns';
import { PayTerms } from './PayTerms';
import { PayrollRates } from './PayrollRates';
import { ChangeRequests } from './ChangeRequests';

/** Employees, leave and certifications. Everyone sees their own leave; HR sees the rest. */
export function PeoplePage({ sub }: { sub?: string }) {
  const { entity, can } = useSession();
  const [route] = useRoute();
  const tabs: [string, string][] = [['me', 'My leave and pay']];
  if (can('hr.read')) tabs.push(['employees', 'Employees']);
  if (can('hr.read') || can('leave.approve')) tabs.push(['leave', 'Leave requests']);
  if (can('hr.manage') || can('hr.request')) tabs.push(['changes', can('hr.manage') ? 'Change requests' : 'My change requests']);
  if (can('hr.read')) tabs.push(['certifications', 'Certifications']);
  if (can('hr.read')) tabs.push(['settings', 'Leave types and holidays']);
  if (can('payroll.read')) tabs.push(['payroll', 'Payroll'], ['pay', 'Pay'], ['rates', 'Statutory rates']);
  const active = tabs.some(([k]) => k === sub) ? sub! : tabs.length > 1 && can('hr.read') ? 'employees' : 'me';
  if (!entity) return <p className="muted">No company is available.</p>;
  return (
    <>
      <Tabs tabs={tabs} active={active} onSelect={(k) => (window.location.hash = `#/people/${k}`)} />
      {active === 'me' && <MyLeave />}
      {active === 'employees' && <Employees key={route[2] ?? 'list'} id={route[2]} />}
      {active === 'leave' && <LeaveRequests />}
      {active === 'changes' && <ChangeRequests />}
      {active === 'certifications' && <Certifications />}
      {active === 'settings' && <LeaveSettings />}
      {active === 'payroll' && <PayrollRuns />}
      {active === 'pay' && <PayTerms />}
      {active === 'rates' && <PayrollRates />}
    </>
  );
}
