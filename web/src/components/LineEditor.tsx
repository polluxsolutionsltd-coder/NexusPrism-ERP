import { useState } from 'react';
import { AmountInput } from './AmountInput';
import { money, round2, num } from '../format';
import type { Account, BusinessLine } from '../pages/accounting/types';
import { AccountSelect, BusinessLineSelect } from './pickers';
import { useSession } from '../session';
import type { LegalEntity } from '../api';

/** Tax categories as [code, label, rate]: Kenya's, used until the company's own are known. */
export const TAX_CODES: [string, string, number][] = [
  ['B', 'VAT 16%', 0.16],
  ['E', 'VAT 8%', 0.08],
  ['C', 'Zero-rated', 0],
  ['A', 'Exempt', 0],
  ['D', 'Non-VAT', 0],
];

const ORDER = ['B', 'E', 'C', 'A', 'D'];

/** The tax codes a company can use, with its country's labels and rates (Uganda: B is VAT 18%, no E). */
export function taxCodesFor(entity: LegalEntity | null | undefined): [string, string, number][] {
  const pack = entity?.countryPack;
  if (!pack) return TAX_CODES;
  return ORDER.map((code) => pack.taxCodes.find((t) => t.code === code)!)
    .filter((t) => t && t.available)
    .map((t) => [t.code, t.label, Number(t.rate)]);
}

/** What the current company's sales tax is called: VAT, TVA or GST. */
export function useTaxName() {
  return useSession().entity?.countryPack?.taxName ?? 'VAT';
}

/** The current company's tax codes. */
export function useTaxCodes() {
  return taxCodesFor(useSession().entity);
}

export interface LineDraft {
  itemCode: string;
  description: string;
  quantity: string;
  unitPrice: string;
  discountPercent: string;
  taxCode: string;
  businessLineId: string;
  accountId: string;
  /** The period a service is delivered over (sales only); its income is recognised over it. */
  serviceFrom?: string;
  serviceTo?: string;
}

export const blankLine = (): LineDraft => ({
  itemCode: '',
  description: '',
  quantity: '1',
  unitPrice: '',
  discountPercent: '',
  taxCode: 'B',
  businessLineId: '',
  accountId: '',
});

/** Mirrors the server: net and VAT rounded per line. The server's figures are authoritative. */
export function lineAmounts(l: LineDraft, codes: [string, string, number][] = TAX_CODES) {
  const gross = (num(l.quantity) || 0) * (num(l.unitPrice) || 0);
  const net = round2(gross - (gross * (num(l.discountPercent) || 0)) / 100);
  const rate = codes.find((t) => t[0] === l.taxCode)?.[2] ?? 0;
  return { net, tax: round2(net * rate) };
}

export function totals(lines: LineDraft[], codes: [string, string, number][] = TAX_CODES) {
  let subtotal = 0;
  let tax = 0;
  for (const l of lines) {
    const a = lineAmounts(l, codes);
    subtotal += a.net;
    tax += a.tax;
  }
  return { subtotal: round2(subtotal), tax: round2(tax), total: round2(subtotal + tax) };
}

/** The request body form of the lines, skipping empty rows. */
export function toRequestLines(lines: LineDraft[]) {
  return lines
    .filter((l) => l.description.trim())
    .map((l) => ({
      itemCode: l.itemCode || null,
      description: l.description,
      quantity: l.quantity || '0',
      unitPrice: l.unitPrice || '0',
      discountPercent: l.discountPercent || '0',
      taxCode: l.taxCode,
      businessLineId: l.businessLineId || null,
      accountId: l.accountId || null,
      serviceFrom: l.serviceFrom || null,
      serviceTo: l.serviceTo || null,
    }));
}

/** Converts lines returned by the API back into editable drafts. */
export function fromServerLines(
  lines: { itemCode: string | null; description: string; quantity: number; unitPrice: number; discountPercent: number; taxCode: string; businessLineId: string | null; incomeAccountId?: string | null; expenseAccountId?: string | null; serviceFrom?: string | null; serviceTo?: string | null }[],
  /** The document's own business line: lines that only inherited it are shown as "same as document". */
  documentBusinessLineId?: string | null,
): LineDraft[] {
  return lines.map((l) => ({
    itemCode: l.itemCode ?? '',
    description: l.description,
    quantity: String(Number(l.quantity)),
    unitPrice: String(Number(l.unitPrice)),
    discountPercent: Number(l.discountPercent) ? String(Number(l.discountPercent)) : '',
    taxCode: l.taxCode,
    businessLineId: l.businessLineId && l.businessLineId !== documentBusinessLineId ? l.businessLineId : '',
    accountId: l.incomeAccountId ?? l.expenseAccountId ?? '',
    serviceFrom: l.serviceFrom ?? '',
    serviceTo: l.serviceTo ?? '',
  }));
}

/**
 * Editable document lines with live totals. `accounts` and `accountLabel` add an account
 * column (income account on invoices, expense account on bills).
 */
export function LineEditor({
  lines,
  onChange,
  businessLines,
  accounts,
  accountLabel,
  accountFilter,
  currency,
  lineBusinessLineLabel = 'No business line',
  servicePeriods = false,
}: {
  /** Adds a service period to each line: income over a period is recognised month by month. */
  servicePeriods?: boolean;
  lines: LineDraft[];
  onChange: (lines: LineDraft[]) => void;
  businessLines: BusinessLine[];
  /** What an empty business line on a line means, such as "Same as document". */
  lineBusinessLineLabel?: string;
  accounts?: Account[];
  accountLabel?: string;
  accountFilter?: (a: Account) => boolean;
  currency: string;
}) {
  const [periodsOpen, setPeriodsOpen] = useState(false);
  const showPeriods = servicePeriods && (periodsOpen || lines.some((l) => l.serviceFrom || l.serviceTo));
  const update = (i: number, patch: Partial<LineDraft>) => onChange(lines.map((l, j) => (j === i ? { ...l, ...patch } : l)));
  const taxCodes = useTaxCodes();
  const taxName = useTaxName();
  const t = totals(lines, taxCodes);
  return (
    <div className="scroll-x">
      <table className="lines">
        <thead>
          <tr>
            <th style={{ minWidth: '16rem' }}>Description</th>
            <th style={{ width: '5rem' }} className="num">Qty</th>
            <th style={{ width: '8rem' }} className="num">Unit price</th>
            <th style={{ width: '4.5rem' }} className="num">Disc %</th>
            <th style={{ width: '8rem' }}>Tax</th>
            <th>Business line</th>
            {accounts && <th>{accountLabel}</th>}
            {showPeriods && <th title="For a service delivered over time, such as support: its income is recognised month by month over the period">Service period</th>}
            <th className="num" style={{ width: '8rem' }}>Net</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {lines.map((l, i) => (
            <tr key={i}>
              <td><input value={l.description} onChange={(e) => update(i, { description: e.target.value })} placeholder="What is being sold or bought" /></td>
              <td><AmountInput className="num" value={l.quantity} onChange={(e) => update(i, { quantity: e.target.value })} /></td>
              <td><AmountInput className="num" value={l.unitPrice} onChange={(e) => update(i, { unitPrice: e.target.value })} /></td>
              <td><AmountInput className="num" value={l.discountPercent} onChange={(e) => update(i, { discountPercent: e.target.value })} /></td>
              <td>
                <select value={l.taxCode} onChange={(e) => update(i, { taxCode: e.target.value })}>
                  {taxCodes.map(([code, label]) => <option key={code} value={code}>{code} · {label}</option>)}
                </select>
              </td>
              <td><BusinessLineSelect lines={businessLines} value={l.businessLineId} onChange={(v) => update(i, { businessLineId: v })} emptyLabel={lineBusinessLineLabel} /></td>
              {accounts && (
                <td><AccountSelect accounts={accounts} filter={accountFilter} value={l.accountId} onChange={(v) => update(i, { accountId: v })} /></td>
              )}
              {showPeriods && (
                <td className="nowrap">
                  <input type="date" value={l.serviceFrom ?? ''} onChange={(e) => update(i, { serviceFrom: e.target.value })} aria-label="Service from" style={{ width: '9.5rem' }} />
                  {' '}to{' '}
                  <input type="date" value={l.serviceTo ?? ''} onChange={(e) => update(i, { serviceTo: e.target.value })} aria-label="Service to" style={{ width: '9.5rem' }} />
                </td>
              )}
              <td className="num">{money(lineAmounts(l, taxCodes).net)}</td>
              <td>{lines.length > 1 && <button type="button" className="link" onClick={() => onChange(lines.filter((_, j) => j !== i))}>Remove</button>}</td>
            </tr>
          ))}
        </tbody>
      </table>
      <div className="line-footer">
        <span>
          <button type="button" className="link" onClick={() => onChange([...lines, blankLine()])}>Add line</button>
          {servicePeriods && !showPeriods && (
            <> · <button type="button" className="link" title="For support, subscriptions and other services delivered over time: the income is recognised month by month" onClick={() => setPeriodsOpen(true)}>Add service periods</button></>
          )}
        </span>
        <table className="totals">
          <tbody>
            <tr><td>Subtotal</td><td className="num">{money(t.subtotal)}</td></tr>
            <tr><td>{taxName}</td><td className="num">{money(t.tax)}</td></tr>
            <tr><td><strong>Total {currency}</strong></td><td className="num"><strong>{money(t.total)}</strong></td></tr>
          </tbody>
        </table>
      </div>
    </div>
  );
}

/** Read-only lines of a saved document. */
export function LinesTable({ lines, currency, subtotal, taxTotal, total, businessLines }: {
  lines: { lineNo: number; description: string; quantity: number; unitPrice: number; discountPercent: number; taxCode: string; businessLineId: string | null; netAmount: number; taxAmount: number; serviceFrom?: string | null; serviceTo?: string | null }[];
  currency: string;
  subtotal: number;
  taxTotal: number;
  total: number;
  businessLines: BusinessLine[];
}) {
  const lineName = (id: string | null) => businessLines.find((b) => b.id === id)?.name ?? '';
  const taxName = useTaxName();
  return (
    <>
      <table>
        <thead>
          <tr><th>Description</th><th className="num">Qty</th><th className="num">Unit price</th><th className="num">Disc %</th><th>Tax</th><th>Business line</th><th className="num">Net</th><th className="num">{taxName}</th></tr>
        </thead>
        <tbody>
          {lines.map((l) => (
            <tr key={l.lineNo}>
              <td>{l.description}{l.serviceFrom && <div className="inline-note">Service {l.serviceFrom} to {l.serviceTo}, recognised over the period</div>}</td>
              <td className="num">{Number(l.quantity)}</td>
              <td className="num">{money(l.unitPrice)}</td>
              <td className="num">{Number(l.discountPercent) ? Number(l.discountPercent) : ''}</td>
              <td>{l.taxCode}</td>
              <td>{lineName(l.businessLineId)}</td>
              <td className="num">{money(l.netAmount)}</td>
              <td className="num">{money(l.taxAmount)}</td>
            </tr>
          ))}
        </tbody>
      </table>
      <div className="line-footer">
        <span />
        <table className="totals">
          <tbody>
            <tr><td>Subtotal</td><td className="num">{money(subtotal)}</td></tr>
            <tr><td>{taxName}</td><td className="num">{money(taxTotal)}</td></tr>
            <tr><td><strong>Total {currency}</strong></td><td className="num"><strong>{money(total)}</strong></td></tr>
          </tbody>
        </table>
      </div>
    </>
  );
}
