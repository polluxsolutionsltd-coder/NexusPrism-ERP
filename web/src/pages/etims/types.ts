export interface EtimsSettings {
  legalEntityId: string;
  mode: 'OFF' | 'SIMULATOR' | 'OSCU';
  branchId: string;
  deviceSerial: string | null;
  baseUrl: string | null;
  hasCmcKey: boolean;
  defaultItemClassCode: string;
  defaultPackageUnit: string;
  defaultQuantityUnit: string;
}

export interface Submission {
  id: string;
  invoiceId: string;
  invoiceNumber: string;
  invoiceKind: string;
  invoiceDate: string;
  customerName: string;
  mode: string;
  etimsNumber: number;
  status: string;
  attempts: number;
  lastError: string | null;
  receiptNumber: number | null;
  totalReceiptNumber: number | null;
  internalData: string | null;
  receiptSignature: string | null;
  sdcId: string | null;
  mrcNumber: string | null;
  signedAt: string | null;
  verificationUrl: string | null;
}
