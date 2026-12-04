import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { FieldApp } from './FieldApp';
import './field.css';

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <FieldApp />
  </StrictMode>,
);

// Keep the app on the phone so it opens without signal. Only on the built site: the
// development server's files change on every save.
if ('serviceWorker' in navigator && import.meta.env.PROD) {
  navigator.serviceWorker.register('/field-sw.js', { scope: '/field' }).then((reg) => {
    if (navigator.onLine) reg.active?.postMessage('refresh-shell');
  }).catch(() => undefined);
}
