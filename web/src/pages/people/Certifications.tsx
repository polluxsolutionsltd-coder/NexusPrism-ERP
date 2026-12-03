import { useState } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { Empty, ErrorText, Loading, PageHeader } from '../../components/ui';
import { CERT_STATE, type Certification } from './types';

/** Certifications that have lapsed or are about to, across the company. */
export function Certifications() {
  const { api, entity } = useSession();
  const [within, setWithin] = useState(60);
  const list = useLoad(() => api.get<Certification[]>(`/api/v1/hr/certifications/expiring?entityId=${entity!.id}&days=${within}`), [entity!.id, within]);
  return (
    <>
      <PageHeader title="Certifications to renew">
        <select value={within} onChange={(e) => setWithin(Number(e.target.value))}>
          {[30, 60, 90, 180].map((n) => <option key={n} value={n}>Expired or expiring within {n} days</option>)}
        </select>
      </PageHeader>
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No certifications need renewing in that time.</Empty> : (
        <table className="clickable">
          <thead><tr><th>Employee</th><th>Certification</th><th>Issued by</th><th>Number</th><th>Expires</th><th>State</th></tr></thead>
          <tbody>
            {list.data.map((c) => (
              <tr key={c.id} onClick={() => (window.location.hash = `#/people/employees/${c.staffId}`)}>
                <td>{c.staffName}</td><td>{c.name}</td><td>{c.issuer ?? ''}</td><td>{c.number ?? ''}</td><td>{c.expiresOn}</td>
                <td><span className={`tag tone-${CERT_STATE[c.state][1]}`}>{CERT_STATE[c.state][0]}</span></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}
