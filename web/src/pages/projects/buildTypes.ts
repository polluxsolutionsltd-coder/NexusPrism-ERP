export type Zone = {
  id: string; code: string; name: string; kind: string; powerCapacityKw: number | null; coolingCapacityKw: number | null;
  notes: string | null; racks: number; loadKw: number;
};
export type RackItem = {
  id: string; rackId: string; position: number; height: number; kind: string; label: string; itemId: string | null;
  itemCode: string | null; serialId: string | null; serial: string | null; powerWatts: number; ports: number | null;
};
export type Rack = {
  id: string; zoneId: string; zoneCode: string; code: string; units: number; powerBudgetKw: number | null; notes: string | null;
  usedUnits: number; loadKw: number; items: RackItem[];
};
export type LinkCounts = { total: number; planned: number; installed: number; passed: number; failed: number };
export type Build = { zones: Zone[]; racks: Rack[]; links: LinkCounts };
export type Link = {
  id: string; label: string; rackId: string | null; rackCode: string | null; panel: string | null; port: string | null;
  toLocation: string; media: string; lengthM: number | null; status: string; certificateId: string | null; certificateNumber: string | null;
};
export type CertHeader = {
  id: string; projectId: string; number: string; kind: string; title: string; subject: string | null; standard: string | null;
  instrument: string | null; instrumentSerial: string | null; instrumentCalibratedUntil: string | null; testedOn: string;
  testedBy: string; result: string | null; status: string; notes: string | null; issuedAt: string | null; issuedByName: string | null;
  points: number; failures: number;
};
export type CertResult = {
  lineNo: number; linkId: string | null; linkLabel: string | null; point: string | null; reference: number | null;
  asFound: number | null; asLeft: number | null; tolerance: number | null; unit: string | null; lengthM: number | null;
  marginDb: number | null; passed: boolean; remark: string | null;
};
export type Certificate = { header: CertHeader; results: CertResult[] };
export type HandoverHeader = {
  id: string; projectId: string; number: string; handoverDate: string | null; scope: string; snags: string | null;
  warrantyUntil: string | null; recipientName: string | null; recipientTitle: string | null; recipientEmail: string | null;
  status: string; signedAt: string | null; witnessedByName: string | null; hasSignature: boolean;
};
export type CertificateRef = { id: string; number: string; kind: string; title: string; result: string | null };
export type Handover = { header: HandoverHeader; certificates: CertificateRef[] };

export const ZONE_KINDS: [string, string][] = [
  ['DATA_HALL', 'Data hall'], ['COMMS_ROOM', 'Comms room'], ['FLOOR', 'Floor'], ['OUTDOOR', 'Outdoor'], ['OTHER', 'Other'],
];
export const ITEM_KINDS: [string, string][] = [
  ['PATCH_PANEL', 'Patch panel'], ['SWITCH', 'Switch'], ['SERVER', 'Server'], ['STORAGE', 'Storage'], ['PDU', 'PDU'],
  ['UPS', 'UPS'], ['CABLE_MANAGER', 'Cable manager'], ['SHELF', 'Shelf'], ['OTHER', 'Other'],
];
export const MEDIA: [string, string][] = [
  ['CAT6', 'Cat6'], ['CAT6A', 'Cat6A'], ['CAT7', 'Cat7'], ['OM3', 'OM3 fibre'], ['OM4', 'OM4 fibre'], ['OS2', 'OS2 fibre'],
  ['COAX', 'Coax'], ['OTHER', 'Other'],
];
export const CERT_KINDS: [string, string][] = [
  ['CABLE_TEST', 'Cable test'], ['CALIBRATION', 'Calibration'], ['COMMISSIONING', 'Commissioning'], ['OTHER', 'Other'],
];
