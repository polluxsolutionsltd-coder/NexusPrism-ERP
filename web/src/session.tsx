import { createContext, useContext } from 'react';
import type { Client, LegalEntity, Me } from './api';

export interface Session {
  api: Client;
  me: Me;
  /** All companies in the organisation. */
  entities: LegalEntity[];
  /** The company the user is working in. */
  entity: LegalEntity | null;
  can: (permission: string) => boolean;
  refreshEntities: () => void;
}

export const SessionContext = createContext<Session | null>(null);

export function useSession(): Session {
  const session = useContext(SessionContext);
  if (!session) throw new Error('useSession outside SessionContext');
  return session;
}
