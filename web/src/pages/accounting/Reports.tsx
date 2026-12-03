import { useState } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { firstOfMonth, money, today } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Tabs } from '../../components/ui';
import { AccountSelect, BusinessLineFilter } from '../../components/pickers';
import { useAccountingLookups } from './lookups';

interface TrialBalance {
  asOf: string;
  rows: { accountId: string; code: string; name: string; type: string; debit: number; credit: number }[];
  totalDebit: number;
  totalCredit: number;
}

interface ProfitAndLoss {
  rows: { accountCode: string; accountName: string; type: string; businessLine: string; amount: number }[];
  totalIncome: number;
  totalExpenses: number;
  netProfit: number;
}

interface AccountLedger {
  openingBalance: number;
  closingBalance: number;
  rows: { entryId: string; number: string; entryDate: string; memo: string; description: string | null; debit: number; credit: number; balance: number }[];
}

export function Reports() {
  const [report, setReport] = useState('tb');
  return (
    <>
      <Tabs tabs={[['tb', 'Trial balance'], ['pnl', 'Profit and loss'], ['ledger', 'Account ledger']]} active={report} onSelect={setReport} />
      {report === 'tb' && <TrialBalanceReport />}
      {report === 'pnl' && <ProfitAndLossReport />}
      {report === 'ledger' && <LedgerReport />}
    </>
  );
}

function TrialBalanceReport() {
  const { api, entity } = useSession();
  const [asOf, setAsOf] = useState(today());
  const tb = useLoad(() => api.get<TrialBalance>(`/api/v1/accounting/reports/trial-balance?entityId=${entity!.id}&asOf=${asOf}`), [entity!.id, asOf]);
  return (
    <>
      <PageHeader title={`Trial balance · ${entity!.name}`}>
        <label className="inline">As of<input type="date" value={asOf} onChange={(e) => setAsOf(e.target.value)} /></label>
      </PageHeader>
      <ErrorText error={tb.error} />
      {!tb.data ? <Loading /> : tb.data.rows.length === 0 ? <Empty>Nothing posted yet.</Empty> : (
        <table>
          <thead><tr><th>Code</th><th>Account</th><th>Type</th><th className="num">Debit</th><th className="num">Credit</th></tr></thead>
          <tbody>
            {tb.data.rows.map((r) => (
              <tr key={r.accountId}>
                <td>{r.code}</td><td>{r.name}</td><td className="muted">{r.type.toLowerCase()}</td>
                <td className="num">{Number(r.debit) ? money(r.debit) : ''}</td>
                <td className="num">{Number(r.credit) ? money(r.credit) : ''}</td>
              </tr>
            ))}
          </tbody>
          <tfoot>
            <tr><td colSpan={3}><strong>Total</strong></td><td className="num"><strong>{money(tb.data.totalDebit)}</strong></td><td className="num"><strong>{money(tb.data.totalCredit)}</strong></td></tr>
          </tfoot>
        </table>
      )}
    </>
  );
}

function ProfitAndLossReport() {
  const { api, entity } = useSession();
  const [from, setFrom] = useState(firstOfMonth());
  const [to, setTo] = useState(today());
  const [line, setLine] = useState('');
  const { businessLines } = useAccountingLookups();
  const pnl = useLoad(
    () => api.get<ProfitAndLoss>(`/api/v1/accounting/reports/profit-and-loss?entityId=${entity!.id}&from=${from}&to=${to}${line ? `&businessLineId=${line}` : ''}`),
    [entity!.id, from, to, line],
  );

  const data = pnl.data;
  const lines = data ? [...new Set(data.rows.map((r) => r.businessLine))].sort() : [];
  const accounts = data ? [...new Map(data.rows.map((r) => [r.accountCode, r])).values()] : [];
  const cell = (code: string, line: string) => data!.rows.filter((r) => r.accountCode === code && r.businessLine === line).reduce((s, r) => s + Number(r.amount), 0);
  const rowTotal = (code: string) => data!.rows.filter((r) => r.accountCode === code).reduce((s, r) => s + Number(r.amount), 0);
  const total = (type: string, line?: string) => data!.rows.filter((r) => r.type === type && (!line || r.businessLine === line)).reduce((s, r) => s + Number(r.amount), 0);

  return (
    <>
      <PageHeader title={`Profit and loss by business line · ${entity!.name}`}>
        <BusinessLineFilter lines={businessLines.data ?? []} value={line} onChange={setLine} />
        <label className="inline">From<input type="date" value={from} onChange={(e) => setFrom(e.target.value)} /></label>
        <label className="inline">To<input type="date" value={to} onChange={(e) => setTo(e.target.value)} /></label>
      </PageHeader>
      <ErrorText error={pnl.error} />
      {!data ? <Loading /> : data.rows.length === 0 ? <Empty>No income or expenses in this period.</Empty> : (
        <div className="scroll-x">
          <table>
            <thead>
              <tr><th>Account</th>{lines.map((l) => <th key={l} className="num">{l.replaceAll('_', ' ')}</th>)}<th className="num">Total</th></tr>
            </thead>
            <tbody>
              {(['INCOME', 'EXPENSE'] as const).map((type) => [
                <tr key={type} className="group-row"><td colSpan={lines.length + 2}>{type === 'INCOME' ? 'Income' : 'Expenses'}</td></tr>,
                ...accounts.filter((a) => a.type === type).map((a) => (
                  <tr key={a.accountCode}>
                    <td>{a.accountCode} · {a.accountName}</td>
                    {lines.map((l) => <td key={l} className="num">{cell(a.accountCode, l) ? money(cell(a.accountCode, l)) : ''}</td>)}
                    <td className="num">{money(rowTotal(a.accountCode))}</td>
                  </tr>
                )),
                <tr key={`${type}-total`} className="subtotal">
                  <td>Total {type === 'INCOME' ? 'income' : 'expenses'}</td>
                  {lines.map((l) => <td key={l} className="num">{money(total(type, l))}</td>)}
                  <td className="num">{money(total(type))}</td>
                </tr>,
              ])}
            </tbody>
            <tfoot>
              <tr>
                <td><strong>Net profit</strong></td>
                {lines.map((l) => <td key={l} className="num"><strong>{money(total('INCOME', l) - total('EXPENSE', l))}</strong></td>)}
                <td className="num"><strong>{money(data.netProfit)}</strong></td>
              </tr>
            </tfoot>
          </table>
        </div>
      )}
    </>
  );
}

function LedgerReport() {
  const { api } = useSession();
  const { accounts } = useAccountingLookups();
  const [accountId, setAccountId] = useState('');
  const [from, setFrom] = useState(firstOfMonth());
  const [to, setTo] = useState(today());
  const ledger = useLoad(
    () => (accountId ? api.get<AccountLedger>(`/api/v1/accounting/reports/account-ledger?accountId=${accountId}&from=${from}&to=${to}`) : undefined),
    [accountId, from, to],
  );
  return (
    <>
      <PageHeader title="Account ledger">
        <AccountSelect accounts={accounts.data ?? []} value={accountId} onChange={setAccountId} />
        <label className="inline">From<input type="date" value={from} onChange={(e) => setFrom(e.target.value)} /></label>
        <label className="inline">To<input type="date" value={to} onChange={(e) => setTo(e.target.value)} /></label>
      </PageHeader>
      <ErrorText error={ledger.error} />
      {!accountId ? <Empty>Choose an account.</Empty> : !ledger.data ? <Loading /> : (
        <table>
          <thead><tr><th>Date</th><th>Entry</th><th>Memo</th><th className="num">Debit</th><th className="num">Credit</th><th className="num">Balance</th></tr></thead>
          <tbody>
            <tr className="muted"><td colSpan={5}>Opening balance</td><td className="num">{money(ledger.data.openingBalance)}</td></tr>
            {ledger.data.rows.map((r, i) => (
              <tr key={i}>
                <td>{r.entryDate}</td><td>{r.number}</td><td>{r.description || r.memo}</td>
                <td className="num">{Number(r.debit) ? money(r.debit) : ''}</td>
                <td className="num">{Number(r.credit) ? money(r.credit) : ''}</td>
                <td className="num">{money(r.balance)}</td>
              </tr>
            ))}
          </tbody>
          <tfoot><tr><td colSpan={5}><strong>Closing balance</strong> <span className="muted">(debit positive)</span></td><td className="num"><strong>{money(ledger.data.closingBalance)}</strong></td></tr></tfoot>
        </table>
      )}
    </>
  );
}
