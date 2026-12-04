import { useMemo, useState } from 'react';
import { useSession } from '../session';
import { today } from '../format';
import { ErrorText, Tabs } from '../components/ui';

interface Kind {
  key: string;
  path: string;
  label: string;
  permission: string;
  perCompany: boolean;
  dated: boolean;
  help: string;
  template: string;
}

const KINDS: Kind[] = [
  {
    key: 'CUSTOMERS', path: 'customers', label: 'Customers', permission: 'sales.manage', perCompany: false, dated: false,
    help: 'One row per customer. Customers are shared by every company in the group. Code and name are required; the code is how you find them later (letters, digits, - and _).',
    template: 'code,name,tax_number,email,phone,address,currency,payment_terms_days\nACME,Acme Weighing Ltd,P051234567X,accounts@acme.example,0722000000,"Mombasa Road, Nairobi",KES,30\n',
  },
  {
    key: 'SUPPLIERS', path: 'suppliers', label: 'Suppliers', permission: 'purchasing.manage', perCompany: false, dated: false,
    help: 'One row per supplier, shared by every company in the group. Code and name are required.',
    template: 'code,name,tax_number,email,phone,address,currency,payment_terms_days,bank_details\nMETTLER,Mettler Toledo EA,P000111222Q,orders@mettler.example,,Nairobi,KES,30,KCB 1234567890\n',
  },
  {
    key: 'ITEMS', path: 'items', label: 'Items', permission: 'inventory.manage', perCompany: false, dated: false,
    help: 'Products, spare parts and services. kind is STOCK (counted in a warehouse) or SERVICE. tax_code is the letter of the sales tax rate, as on the item form.',
    template: 'code,name,description,kind,unit,category,tax_code,sale_price,reorder_level\nLC-100,"Load cell, 100 kg",,STOCK,pcs,Load cells,B,12500,5\nCAL,Calibration visit,,SERVICE,visit,Services,B,8000,\n',
  },
  {
    key: 'ACCOUNTS', path: 'accounts', label: 'Chart of accounts', permission: 'accounting.manage', perCompany: true, dated: false,
    help: 'Accounts to add to the standard chart of the chosen company, such as each bank account. type is ASSET, LIABILITY, EQUITY, INCOME or EXPENSE.',
    template: 'code,name,type,is_bank\n1035,Bank - Equity current account,ASSET,yes\n6150,Generator fuel,EXPENSE,\n',
  },
  {
    key: 'OPENING_STOCK', path: 'opening-stock', label: 'Opening stock', permission: 'inventory.adjust', perCompany: true, dated: true,
    help: 'What you hold on the opening date, and what each unit cost. Import the items first. Leave warehouse_code empty for the main store. Serial-numbered items are added with a stock adjustment instead.',
    template: 'item_code,warehouse_code,quantity,unit_cost\nLC-100,MAIN,10,1500\n',
  },
  {
    key: 'TRIAL_BALANCE', path: 'trial-balance', label: 'Opening balances', permission: 'accounting.post', perCompany: true, dated: true,
    help: 'Your trial balance at the opening date, from your old system or accountant: every account with a balance, as a debit or a credit. It must balance. Accounts not listed are set to zero at that date. Import opening stock first, then this.',
    template: 'account_code,account_name,debit,credit\n1010,Bank - KES current account,250000,\n1300,Inventory,15000,\n2000,Accounts payable,,40000\n3100,Retained earnings,,225000\n',
  },
];

export const IMPORT_PERMISSIONS = [...new Set(KINDS.map((k) => k.permission))].join('|');

interface Result {
  kind: string;
  rows: number;
  created: number;
  applied: boolean;
  problems: { row: number; message: string }[];
  notes: string[];
}

/** A light CSV reader for the preview; the server reads the file properly. */
function preview(text: string): string[][] {
  const clean = text.replace(/^﻿/, '');
  const firstLine = clean.split(/\r?\n/, 1)[0] ?? '';
  const sep = (firstLine.match(/;/g)?.length ?? 0) > (firstLine.match(/,/g)?.length ?? 0) ? ';' : ',';
  const rows: string[][] = [];
  let row: string[] = [];
  let field = '';
  let quoted = false;
  for (let i = 0; i < clean.length && rows.length < 9; i++) {
    const ch = clean[i];
    if (quoted) {
      if (ch === '"' && clean[i + 1] === '"') { field += '"'; i++; } else if (ch === '"') quoted = false; else field += ch;
    } else if (ch === '"') quoted = true;
    else if (ch === sep) { row.push(field); field = ''; }
    else if (ch === '\n' || ch === '\r') {
      if (ch === '\r' && clean[i + 1] === '\n') i++;
      row.push(field); field = '';
      if (row.some((c) => c.trim())) rows.push(row);
      row = [];
    } else field += ch;
  }
  if (field || row.length) { row.push(field); if (row.some((c) => c.trim())) rows.push(row); }
  return rows;
}

function download(name: string, text: string) {
  const url = URL.createObjectURL(new Blob([text], { type: 'text/csv' }));
  const a = document.createElement('a');
  a.href = url;
  a.download = name;
  a.click();
  URL.revokeObjectURL(url);
}

/** Brings records in from spreadsheets saved as CSV: check the file, fix what it reports, then import. */
export function ImportPage({ sub }: { sub?: string }) {
  const { api, can, entities, entity } = useSession();
  const kinds = KINDS.filter((k) => can(k.permission));
  const kind = kinds.find((k) => k.path === sub) ?? kinds[0];
  const [entityId, setEntityId] = useState(entity?.id ?? '');
  const [date, setDate] = useState(() => `${today().slice(0, 4)}-01-01`);
  const [file, setFile] = useState<{ name: string; text: string } | null>(null);
  const [result, setResult] = useState<Result | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const rows = useMemo(() => (file ? preview(file.text) : []), [file]);

  if (!kind) return <p className="muted">Your role does not allow importing anything.</p>;

  function choose(path: string) {
    window.location.hash = `#/import/${path}`;
    setFile(null);
    setResult(null);
    setError(null);
  }

  async function send(apply: boolean) {
    if (!file) return;
    setBusy(true);
    setError(null);
    try {
      const params = new URLSearchParams({ apply: String(apply) });
      if (kind.perCompany) params.set('entityId', entityId);
      if (kind.dated) params.set('date', date);
      setResult(await api.postText<Result>(`/api/v1/imports/${kind.path}?${params}`, file.text));
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  const checkedOk = result && !result.applied && result.problems.length === 0;
  return (
    <section>
      <h2>Import data</h2>
      <p className="muted small">
        Bring your records in from a spreadsheet. In Excel or Google Sheets, start from the template, fill it in and save it as
        CSV. Checking a file saves nothing; importing saves every row, or nothing at all if any row has a problem.
      </p>
      <Tabs tabs={kinds.map((k) => [k.path, k.label])} active={kind.path} onSelect={choose} />
      <div className="import-step">
        <p>{kind.help}</p>
        <button type="button" className="secondary" onClick={() => download(`${kind.path}-template.csv`, kind.template)}>Download the template</button>
      </div>
      <div className="grid-form import-options">
        {kind.perCompany && (
          <label>Company
            <select value={entityId} onChange={(e) => { setEntityId(e.target.value); setResult(null); }}>
              {entities.map((e) => <option key={e.id} value={e.id}>{e.name}</option>)}
            </select>
          </label>
        )}
        {kind.dated && <label>Opening date<input type="date" value={date} onChange={(e) => { setDate(e.target.value); setResult(null); }} /></label>}
        <label className="wide">CSV file
          <input type="file" accept=".csv,text/csv" onChange={async (e) => {
            const f = e.target.files?.[0];
            setResult(null);
            setFile(f ? { name: f.name, text: await f.text() } : null);
          }} />
        </label>
      </div>
      {rows.length > 0 && (
        <>
          <p className="muted small">The first rows of {file!.name}:</p>
          <div className="table-scroll">
            <table className="preview">
              <thead><tr><th>Row</th>{rows[0].map((h, i) => <th key={i}>{h}</th>)}</tr></thead>
              <tbody>{rows.slice(1).map((r, i) => <tr key={i}><td className="muted">{i + 2}</td>{rows[0].map((_, c) => <td key={c}>{r[c]}</td>)}</tr>)}</tbody>
            </table>
          </div>
        </>
      )}
      <ErrorText error={error} />
      {file && (
        <div className="actions-row">
          <button type="button" className="secondary" disabled={busy} onClick={() => send(false)}>{busy ? 'Checking…' : 'Check the file'}</button>
          {checkedOk && <button type="button" disabled={busy} onClick={() => send(true)}>Import {result.rows} row{result.rows === 1 ? '' : 's'}</button>}
        </div>
      )}
      {result && result.problems.length > 0 && (
        <section className="panel import-problems">
          <h3>{result.problems.length} problem{result.problems.length === 1 ? '' : 's'} in {result.rows} rows. Nothing was saved.</h3>
          <p className="muted small">Fix these in the spreadsheet, save it as CSV again, and choose it again.</p>
          <table>
            <thead><tr><th>Row</th><th>Problem</th></tr></thead>
            <tbody>{result.problems.map((p, i) => <tr key={i}><td>{p.row === 0 ? 'File' : p.row}</td><td>{p.message}</td></tr>)}</tbody>
          </table>
        </section>
      )}
      {checkedOk && (
        <p className="inline-note ok-text">All {result.rows} rows are fine. {result.notes.join(' ')}</p>
      )}
      {result?.applied && (
        <p className="inline-note ok-text">Imported {result.created} {result.created === 1 ? 'record' : 'records'} from {file?.name}. {result.notes.join(' ')}</p>
      )}
    </section>
  );
}
