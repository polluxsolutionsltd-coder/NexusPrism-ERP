import { useEffect, useState, type ChangeEvent, type FormEvent } from 'react';
import { useLoad } from '../hooks';
import { useSession } from '../session';
import { ErrorText } from '../components/ui';
import { luminance, logoUrl, mix, type Branding } from '../branding';

const SWATCHES = ['#5b1fd8', '#0b5cad', '#0f7b6c', '#2e7d32', '#b26a00', '#c62828', '#ad1457', '#37474f'];
const DEFAULT_COLOR = '#5b1fd8';

/**
 * The workspace's own look: its name, colour and logo on every screen, the sign-in page and the
 * field app. Hiding "Powered by NexusPrism ERP" is for plans that include white-labelling.
 */
export function BrandingSettings() {
  const { api } = useSession();
  const loaded = useLoad(() => api.get<Branding>('/api/v1/branding'), []);
  const b = loaded.data;
  const [appName, setAppName] = useState('');
  const [color, setColor] = useState('');
  const [hide, setHide] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState<string | null>(null);

  useEffect(() => {
    if (!b) return;
    setAppName(b.appName ?? '');
    setColor(b.primaryColor ?? '');
    setHide(b.hidePoweredByWanted ?? b.hidePoweredBy);
  }, [b]);

  if (loaded.error) return <section><h2>Branding</h2><ErrorText error={loaded.error} /></section>;
  if (!b) return null;

  const shown = /^#[0-9a-f]{6}$/i.test(color) ? color.toLowerCase() : DEFAULT_COLOR;
  const tooLight = luminance(shown) > 0.45;
  const origin = window.location.origin;
  const signInLink = b.customDomain ? `https://${b.customDomain}/` : `${origin}/?workspace=${b.slug}`;
  const fieldLink = b.customDomain ? `https://${b.customDomain}/field.html` : `${origin}/field.html?workspace=${b.slug}`;

  const changed = () => {
    window.dispatchEvent(new Event('branding-changed'));
    loaded.reload();
  };

  async function save(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    setSaved(null);
    try {
      await api.put('/api/v1/branding', {
        appName: appName.trim() || null,
        primaryColor: color ? color.toLowerCase() : null,
        hidePoweredBy: hide,
      });
      setSaved('Branding saved. Everyone sees it the next time a page loads.');
      changed();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  async function upload(e: ChangeEvent<HTMLInputElement>) {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    setBusy(true);
    setError(null);
    try {
      await api.putFile('/api/v1/branding/logo', file);
      changed();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  async function removeLogo() {
    setBusy(true);
    setError(null);
    try {
      await api.del('/api/v1/branding/logo');
      changed();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  const copy = (text: string) => navigator.clipboard?.writeText(text).then(() => setSaved('Link copied.'));
  const previewName = appName.trim() || b.name;

  return (
    <section>
      <h2>Branding</h2>
      <p className="muted small">
        Put your own name, colour and logo on the ERP, its sign-in page and the field app. Share the sign-in
        link below with your staff so they land on your branded page.
      </p>
      <form className="branding-form" onSubmit={save}>
        <div>
          <label>
            App name
            <input value={appName} maxLength={40} placeholder={b.name} onChange={(e) => setAppName(e.target.value)} />
          </label>
          <p className="muted small">Shown in the header and on the sign-in page. Leave blank to use the workspace name.</p>

          <label>
            Main colour
            <div className="color-row">
              <input type="color" value={shown} onChange={(e) => setColor(e.target.value)} />
              <input value={color} placeholder={DEFAULT_COLOR} maxLength={7} onChange={(e) => setColor(e.target.value.trim())} />
              {color && <button type="button" className="link" onClick={() => setColor('')}>Use default</button>}
            </div>
          </label>
          <div className="color-swatches">
            {SWATCHES.map((s) => (
              <button key={s} type="button" title={s} style={{ background: s }} onClick={() => setColor(s)} />
            ))}
          </div>
          {color && !/^#[0-9a-f]{6}$/i.test(color) && <p className="error small">Enter a colour like #0b5cad.</p>}
          {tooLight && <p className="error small">This colour is too light for white text on buttons. Pick a darker one.</p>}

          <label className="check" style={{ marginTop: '1rem' }}>
            <input type="checkbox" checked={hide} disabled={!b.whiteLabelAllowed} onChange={(e) => setHide(e.target.checked)} />
            Hide “Powered by NexusPrism ERP”
          </label>
          {!b.whiteLabelAllowed && (
            <p className="muted small">Full white-labelling comes with the Enterprise plan. <a href="#/billing">See plans</a></p>
          )}
        </div>

        <div>
          <span className="muted small">Preview</span>
          <div className="brand-preview">
            <div className="bar" style={{ background: `linear-gradient(90deg, ${mix(shown, '#000000', 0.3)}, ${shown}, ${mix(shown, '#ffffff', 0.45)})` }} />
            <div className="head">
              {b.hasLogo ? <img src={logoUrl(b)} alt="" /> : <strong style={{ color: shown }}>{previewName}</strong>}
            </div>
            <div className="body">
              <span className="pill" style={{ background: shown }}>Save</span>
              <span className="soft" style={{ background: mix(shown, '#ffffff', 0.9), color: mix(shown, '#000000', 0.3) }}>Selected</span>
            </div>
          </div>
          <p style={{ marginTop: '0.75rem' }}>
            <label className="upload-button">
              {b.hasLogo ? 'Replace logo' : 'Upload logo'}
              <input type="file" accept="image/png,image/jpeg,image/webp" hidden onChange={upload} disabled={busy} />
            </label>
            {b.hasLogo && <button type="button" className="link" onClick={removeLogo} disabled={busy}>Remove logo</button>}
          </p>
          <p className="muted small">PNG, JPEG or WebP. A wide logo on a clear background works best.</p>
        </div>

        <div className="wide">
          <span className="muted small">Your sign-in link</span>
          <div className="copy-row"><code>{signInLink}</code><button type="button" className="secondary" onClick={() => copy(signInLink)}>Copy</button></div>
          <span className="muted small">Field app link</span>
          <div className="copy-row"><code>{fieldLink}</code><button type="button" className="secondary" onClick={() => copy(fieldLink)}>Copy</button></div>
          {b.customDomain
            ? <p className="muted small">Your own web address: <strong>{b.customDomain}</strong></p>
            : b.whiteLabelAllowed && <p className="muted small">Want your own web address, such as erp.yourfirm.com? Ask NexusPrism support to connect it.</p>}
        </div>

        <div className="wide">
          <ErrorText error={error} />
          {saved && <p className="ok-text small">{saved}</p>}
          <button disabled={busy || tooLight || (!!color && !/^#[0-9a-f]{6}$/i.test(color))}>{busy ? 'Saving…' : 'Save branding'}</button>
        </div>
      </form>
    </section>
  );
}
