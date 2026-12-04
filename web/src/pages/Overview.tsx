import { useState } from 'react';
import { useSession } from '../session';
import { StatusTag } from '../components/ui';
import { CompanyLogo } from '../components/CompanyLogo';
import { CompanyProfile } from './CompanyProfile';
import { Users } from './Users';
import { RolesAndPermissions } from './Roles';
import { MyProfile } from './Profile';

export function Overview() {
  const { entities, can } = useSession();
  const [profileId, setProfileId] = useState<string | null>(null);
  const profile = entities.find((e) => e.id === profileId) ?? null;

  // Company details (tax PIN, locked books) are for administrators and finance; everyone else
  // sees their own profile and the parts of the ERP their roles open.
  const companies = can('entities.manage') || can('accounting.read');
  return (
    <>
      <MyProfile />
      {companies && <section>
        <h2>Companies</h2>
        {profile && <CompanyProfile key={profile.id} entity={profile} onClose={() => setProfileId(null)} />}
        <p className="muted small">Select a company to see its profile, logo and the details printed on its documents.</p>
        <table className="clickable">
          <thead>
            <tr><th>Logo</th><th>Code</th><th>Name</th><th>Tax PIN</th><th>Currency</th><th>Country</th><th>Books locked to</th><th>Status</th></tr>
          </thead>
          <tbody>
            {entities.map((e) => (
              <tr key={e.id} onClick={() => setProfileId(e.id)}>
                <td><CompanyLogo entity={e} className="company-logo" /></td>
                <td>{e.code}</td><td>{e.name}</td><td>{e.taxPin ?? '—'}</td><td>{e.baseCurrency}</td><td>{e.countryCode}</td>
                <td>{e.booksLockedUntil ?? '—'}</td><td><StatusTag status={e.isActive ? 'ACTIVE' : 'INACTIVE'} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>}

      {can('users.read') && <Users />}
      {can('roles.read') && <RolesAndPermissions />}
    </>
  );
}
