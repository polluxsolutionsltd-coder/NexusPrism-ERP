export interface Account {
  id: string;
  legalEntityId: string;
  code: string;
  name: string;
  type: 'ASSET' | 'LIABILITY' | 'EQUITY' | 'INCOME' | 'EXPENSE';
  systemKey: string | null;
  isBank: boolean;
  isActive: boolean;
}

export interface BusinessLine {
  id: string;
  code: string;
  name: string;
  isActive: boolean;
}

export interface EntrySummary {
  id: string;
  number: string;
  entryDate: string;
  memo: string;
  sourceType: string;
  sourceId: string | null;
  reversalOf: string | null;
  reversedBy: string | null;
  total: number;
  createdAt: string;
}

export interface EntryDetail {
  entry: EntrySummary;
  lines: {
    lineNo: number;
    accountId: string;
    accountCode: string;
    accountName: string;
    businessLineCode: string | null;
    description: string | null;
    debit: number;
    credit: number;
  }[];
}
