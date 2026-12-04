import { useSession } from '../session';
import { useLoad } from '../hooks';
import { accessIn, MODULE_SECTION, ACCESS_LABEL } from '../permissions';
import { AccessCell } from './Roles';
import type { EmployeeDetail } from './people/types';
import { label } from './projects/types';
import { EMPLOYMENT_TYPES } from './people/types';

/**
 * The signed-in person's own profile: who they are, their role titles with department, head
 * and job description, their employee record in this company, and what they can do.
 */
export function MyProfile() {
  const { api, me, entity, catalog } = useSession();
  const mine = useLoad(
    () => (entity ? api.get<{ detail: EmployeeDetail | null }>(`/api/v1/hr/me?entityId=${entity.id}`) : undefined),
    [entity?.id],
  );
  const e = mine.data?.detail?.employee;
  const areas = catalog
    .map((m) => ({ m, access: accessIn(m, me.permissions) }))
    .filter(({ m, access }) => access !== 'none' && MODULE_SECTION[m.key]);
  return (
    <section>
      <h2>My profile</h2>
      <div className="profile-head">
        <div>
          <strong className="profile-name">{me.user.fullName}</strong>
          <div className="muted">{me.user.email}</div>
        </div>
        {e && (
          <div className="detail-grid profile-employee">
            <div><span>Staff number</span>{e.code}</div>
            <div><span>Job title</span>{e.jobTitle ?? '–'}</div>
            <div><span>Department</span>{e.department ?? '–'}</div>
            <div><span>Reports to</span>{e.managerName ?? '–'}</div>
            <div><span>Employment</span>{label(EMPLOYMENT_TYPES, e.employmentType)}</div>
            <div><span>Started</span>{e.hireDate ?? '–'}</div>
          </div>
        )}
      </div>

      <h4 className="group-title">{me.roles.length === 1 ? 'My role' : 'My roles'}</h4>
      <div className="role-cards">
        {me.roles.map((r) => (
          <div key={r.code} className="role-card">
            <strong>{r.name}</strong>
            <div className="muted small">
              {r.department ?? 'No department'}
              {r.reportsTo ? ` · reports to ${r.reportsTo}` : r.department ? ' · head of department' : ''}
            </div>
            {r.jobDescription && <p className="small">{r.jobDescription}</p>}
          </div>
        ))}
      </div>

      <h4 className="group-title">Where I can work</h4>
      {areas.length === 0 ? (
        <p className="muted small">Only your own leave, pay and hours, under People.</p>
      ) : (
        <div className="work-tiles">
          {areas.map(({ m, access }) => (
            <a key={m.key} className="work-tile" href={`#/${MODULE_SECTION[m.key]}`} title={ACCESS_LABEL[access]}>
              <span>{m.name}</span>
              <AccessCell access={access} />
              <small>{m.permissions.filter((p) => me.permissions.includes(p.code)).map((p) => p.label).join(' · ')}</small>
            </a>
          ))}
        </div>
      )}
      <p className="muted small">If you need more access, ask an administrator to change your role. A change applies the next time you sign in.</p>
    </section>
  );
}
