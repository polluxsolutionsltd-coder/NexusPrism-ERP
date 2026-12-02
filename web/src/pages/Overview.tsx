import { useState } from 'react';
import { useSession } from '../session';
import type { UserSummary } from '../api';
import { useLoad } from '../hooks';
import { StatusTag } from '../components/ui';
import { CompanyLogo } from '../components/CompanyLogo';
import { CompanyProfile } from './CompanyProfile';

export function Overview() {
  const { api, entities, can } = useSession();
  const [profileId, setProfileId] = useState<string | null>(null);
  const profile = entities.find((e) => e.id === profileId) ?? null;
  const users = useLoad(() => (can('users.read') ? api.get<UserSummary[]>('/api/v1/users') : undefined), []);

  return (
    <>
      <section>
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
      </section>

      {users.data && (
        <section>
          <h2>Users</h2>
          <table>
            <thead>
              <tr><th>Name</th><th>Email</th><th>Roles</th><th>Status</th></tr>
            </thead>
            <tbody>
              {users.data.map((u) => (
                <tr key={u.id}>
                  <td>{u.fullName}</td><td>{u.email}</td>
                  <td>{u.roles.map((r) => <span key={r} className={`tag ${r === 'ADMIN' ? 'tag-admin' : 'tag-viewer'}`}>{r}</span>)}</td>
                  <td><StatusTag status={u.status} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>
      )}
    </>
  );
}
