import { useEffect, useState } from 'react';
import type { LegalEntity } from '../api';
import { useSession } from '../session';

/**
 * A company's logo. The image needs the user's token, so it is fetched and shown from a
 * local blob; it reloads whenever the logo changes.
 */
export function CompanyLogo({ entity, className }: { entity: LegalEntity; className?: string }) {
  const { api } = useSession();
  const [url, setUrl] = useState<string | null>(null);

  useEffect(() => {
    if (!entity.logoUpdatedAt) {
      setUrl(null);
      return;
    }
    let objectUrl: string | null = null;
    let cancelled = false;
    api.blob(`/api/v1/legal-entities/${entity.id}/logo`).then(
      (blob) => {
        if (cancelled) return;
        objectUrl = URL.createObjectURL(blob);
        setUrl(objectUrl);
      },
      () => !cancelled && setUrl(null),
    );
    return () => {
      cancelled = true;
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [api, entity.id, entity.logoUpdatedAt]);

  if (!url) return <span className={`logo-placeholder ${className ?? ''}`}>{entity.code}</span>;
  return <img className={className} src={url} alt={`${entity.name} logo`} />;
}
