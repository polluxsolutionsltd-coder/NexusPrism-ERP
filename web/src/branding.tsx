import { useEffect, useState } from 'react';
import { api } from './api';

/** A workspace's own look, as the server gives it (see BrandingController). */
export interface Branding {
  slug: string;
  name: string;
  appName: string | null;
  primaryColor: string | null;
  hasLogo: boolean;
  logoUpdatedAt: string | null;
  hidePoweredBy: boolean;
  hidePoweredByWanted?: boolean;
  whiteLabelAllowed?: boolean;
  customDomain?: string | null;
}

const WORKSPACE_KEY = 'nexusprism.workspace';
const PROPS = ['--np-violet', '--np-violet-dark', '--np-violet-soft', '--hero', '--np-gradient'];

function channels(hex: string) {
  const n = parseInt(hex.slice(1), 16);
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
}

/** Blends a colour towards another: t = 0 keeps it, 1 gives the other. */
export function mix(hex: string, other: string, t: number) {
  const a = channels(hex);
  const b = channels(other);
  return `#${a.map((c, i) => Math.round(c + (b[i] - c) * t).toString(16).padStart(2, '0')).join('')}`;
}

/** Relative luminance, 0 (black) to 1 (white). White text needs a colour well under 0.5. */
export function luminance(hex: string) {
  const [r, g, b] = channels(hex).map((c) => {
    const s = c / 255;
    return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

/** Sets the app's main colour, or puts NexusPrism's violet back when there is none. */
export function applyTheme(color: string | null | undefined) {
  const root = document.documentElement.style;
  if (!color) {
    PROPS.forEach((p) => root.removeProperty(p));
    delete document.documentElement.dataset.brand;
    return;
  }
  document.documentElement.dataset.brand = color;
  const dark = mix(color, '#000000', 0.3);
  root.setProperty('--np-violet', color);
  root.setProperty('--np-violet-dark', dark);
  root.setProperty('--np-violet-soft', mix(color, '#ffffff', 0.9));
  root.setProperty('--np-gradient', `linear-gradient(90deg, ${dark}, ${color}, ${mix(color, '#ffffff', 0.45)})`);
  root.setProperty('--hero', `linear-gradient(135deg, ${dark} 0%, ${color} 55%, ${mix(color, '#ffffff', 0.25)} 100%)`);
}

export function logoUrl(b: Pick<Branding, 'slug' | 'logoUpdatedAt'>) {
  return `/api/v1/branding/public/logo?slug=${encodeURIComponent(b.slug)}&v=${encodeURIComponent(b.logoUpdatedAt ?? '')}`;
}

export function displayName(b: Branding | null | undefined, fallback = 'NexusPrism ERP') {
  return b?.appName || fallback;
}

/** Remembers the workspace signed in to, so the sign-in page shows its look next time. */
export function rememberWorkspace(slug: string | null) {
  if (slug) localStorage.setItem(WORKSPACE_KEY, slug);
  else localStorage.removeItem(WORKSPACE_KEY);
}

/**
 * The sign-in page's look: the workspace named in the link (?workspace=acme), the one whose own
 * domain the page is on, or the one last signed in to on this device.
 */
export function usePublicBranding(): [Branding | null, () => void] {
  const [branding, setBranding] = useState<Branding | null>(null);
  const [version, setVersion] = useState(0);
  useEffect(() => {
    const fromLink = new URLSearchParams(window.location.search).get('workspace');
    if (fromLink) rememberWorkspace(fromLink.toLowerCase());
    const slug = fromLink ?? localStorage.getItem(WORKSPACE_KEY);
    const q = slug ? `slug=${encodeURIComponent(slug)}` : `host=${encodeURIComponent(window.location.hostname)}`;
    api.get<Branding>(`/api/v1/branding/public?${q}`).then(
      (b) => { setBranding(b); applyTheme(b.primaryColor); },
      () => { setBranding(null); applyTheme(null); },
    );
  }, [version]);
  const forget = () => {
    rememberWorkspace(null);
    const url = new URL(window.location.href);
    url.searchParams.delete('workspace');
    window.history.replaceState(null, '', url);
    setVersion((v) => v + 1);
  };
  return [branding, forget];
}

export function PoweredBy({ branding }: { branding: Branding | null | undefined }) {
  if (!branding?.appName && !branding?.hasLogo) return null;
  if (branding.hidePoweredBy) return null;
  return <p className="powered-by">Powered by <strong>NexusPrism ERP</strong></p>;
}
