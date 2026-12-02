import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import type { Account, BusinessLine } from './types';

/** The current company's chart of accounts and the group's business lines. */
export function useAccountingLookups() {
  const { api, entity } = useSession();
  const accounts = useLoad(
    () => (entity ? api.get<Account[]>(`/api/v1/accounting/accounts?entityId=${entity.id}`) : undefined),
    [entity?.id],
  );
  const businessLines = useLoad(() => api.get<BusinessLine[]>('/api/v1/accounting/business-lines'), []);
  return { accounts, businessLines };
}
