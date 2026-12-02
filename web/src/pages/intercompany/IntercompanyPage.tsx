import { useState } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { Empty, ErrorText, Loading, PageHeader } from '../../components/ui';

interface Company {
  entityId: string;
  code: string;
  name: string;
  baseCurrency: string;
  customerId: string | null;
  customerCode: string | null;
  supplierId: string | null;
  supplierCode: string | null;
}

interface Balance {
  sellerId: string;
  sellerName: string;
  buyerId: string;
  buyerName: string;
  currency: string;
  receivable: number;
  payable: number;
  difference: number;
}

interface Item {
  issue: 'NO_BILL' | 'BILL_NOT_POSTED' | 'BALANCE_DIFFERS' | 'BILL_WITHOUT_INVOICE';
  sellerName: string;
  buyerName: string;
  invoiceId: string | null;
  invoiceNumber: string | null;
  billNumber: string | null;
  documentDate: string;
  currency: string;
  invoiceBalance: number | null;
  billBalance: number | null;
}

const ISSUES: Record<Item['issue'], string> = {
  NO_BILL: 'Buyer has no bill',
  BILL_NOT_POSTED: 'Buyer has not posted the bill',
  BALANCE_DIFFERS: 'Payment recorded on one side only',
  BILL_WITHOUT_INVOICE: 'Bill entered by hand, no matching invoice',
};

/** Trading between group companies: links, and whether both sets of books agree. */
export function IntercompanyPage() {
  const { api, can } = useSession();
  const companies = useLoad(() => api.get<Company[]>('/api/v1/intercompany/companies'), []);
  const rec = useLoad(() => api.get<{ balances: Balance[]; items: Item[] }>('/api/v1/intercompany/reconciliation'), []);
  const [error, setError] = useState<string | null>(null);
  const [note, setNote] = useState<string | null>(null);

  async function act(run: () => Promise<string>) {
    setError(null);
    setNote(null);
    try {
      setNote(await run());
      companies.reload();
      rec.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const missing = (companies.data ?? []).some((c) => !c.customerId || !c.supplierId);

  return (
    <>
      <PageHeader title="Group companies">
        {missing && can('sales.manage') && can('purchasing.manage') && (
          <button onClick={() => act(async () => {
            const r = await api.post<{ customersCreated: number; suppliersCreated: number }>('/api/v1/intercompany/setup');
            return `Added ${r.customersCreated} customer and ${r.suppliersCreated} supplier records.`;
          })}>Link group companies</button>
        )}
      </PageHeader>
      <p className="inline-note">
        Invoices to a group company post to "Due from group companies" and intercompany revenue. The buyer gets a
        matching draft bill to check and post, and credit notes reduce the buyer's bill automatically.
      </p>
      <ErrorText error={error ?? companies.error} />
      {note && <p className="inline-note"><strong>{note}</strong></p>}
      {!companies.data ? <Loading /> : (
        <table>
          <thead><tr><th>Company</th><th>Currency</th><th>As a customer</th><th>As a supplier</th></tr></thead>
          <tbody>
            {companies.data.map((c) => (
              <tr key={c.entityId}>
                <td>{c.name}</td>
                <td>{c.baseCurrency}</td>
                <td>{c.customerCode ?? <span className="muted">not linked</span>}</td>
                <td>{c.supplierCode ?? <span className="muted">not linked</span>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      {can('accounting.read') && (
        <>
          <h3 className="group-title">Reconciliation</h3>
          <ErrorText error={rec.error} />
          {!rec.data ? <Loading /> : rec.data.balances.length === 0 ? <Empty>No trading between group companies yet.</Empty> : (
            <table>
              <thead><tr><th>Seller</th><th>Buyer</th><th>Currency</th><th className="num">Seller's receivable</th><th className="num">Buyer's payable</th><th className="num">Difference</th></tr></thead>
              <tbody>
                {rec.data.balances.map((b) => (
                  <tr key={`${b.sellerId}-${b.buyerId}-${b.currency}`}>
                    <td>{b.sellerName}</td>
                    <td>{b.buyerName}</td>
                    <td>{b.currency}</td>
                    <td className="num">{money(b.receivable)}</td>
                    <td className="num">{money(b.payable)}</td>
                    <td className="num">{Number(b.difference) === 0 ? <span className="tag tone-good">agrees</span> : <strong>{money(b.difference)}</strong>}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          {rec.data && rec.data.items.length > 0 && (
            <>
              <h3 className="group-title">To resolve</h3>
              <table>
                <thead><tr><th>Date</th><th>Seller</th><th>Buyer</th><th>Invoice</th><th>Bill</th><th>Issue</th><th className="num">Invoice due</th><th className="num">Bill due</th><th /></tr></thead>
                <tbody>
                  {rec.data.items.map((i, n) => (
                    <tr key={n}>
                      <td>{i.documentDate}</td>
                      <td>{i.sellerName}</td>
                      <td>{i.buyerName}</td>
                      <td>{i.invoiceNumber ?? '—'}</td>
                      <td>{i.billNumber ?? '—'}</td>
                      <td>{ISSUES[i.issue]}</td>
                      <td className="num">{i.invoiceBalance == null ? '' : `${i.currency} ${money(i.invoiceBalance)}`}</td>
                      <td className="num">{i.billBalance == null ? '' : `${i.currency} ${money(i.billBalance)}`}</td>
                      <td className="num">
                        {i.issue === 'NO_BILL' && i.invoiceId && can('purchasing.manage') && (
                          <button className="link" onClick={() => act(async () => {
                            await api.post(`/api/v1/intercompany/invoices/${i.invoiceId}/bill`);
                            return `Created a draft bill in ${i.buyerName} for ${i.invoiceNumber}.`;
                          })}>Create bill</button>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </>
          )}
        </>
      )}
    </>
  );
}
