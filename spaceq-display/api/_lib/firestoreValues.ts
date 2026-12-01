// Converts between Firestore REST "Value" objects and plain JSON.

export type FsValue = Record<string, any>;

export function decodeValue(v: FsValue | undefined): any {
  if (!v || typeof v !== 'object') return undefined;
  if ('nullValue' in v) return null;
  if ('booleanValue' in v) return Boolean(v.booleanValue);
  if ('integerValue' in v) return Number(v.integerValue);
  if ('doubleValue' in v) return Number(v.doubleValue);
  if ('stringValue' in v) return String(v.stringValue);
  if ('timestampValue' in v) return String(v.timestampValue);
  if ('referenceValue' in v) return String(v.referenceValue);
  if ('arrayValue' in v) return (v.arrayValue?.values || []).map(decodeValue);
  if ('mapValue' in v) return decodeFields(v.mapValue?.fields || {});
  return undefined;
}

export function decodeFields(fields: Record<string, FsValue> | undefined): Record<string, any> {
  const out: Record<string, any> = {};
  for (const [k, v] of Object.entries(fields || {})) out[k] = decodeValue(v);
  return out;
}

export const sv = (v: string): FsValue => ({ stringValue: v });
export const iv = (n: number): FsValue => ({ integerValue: String(Math.trunc(n)) });
export const bv = (b: boolean): FsValue => ({ booleanValue: b });
export const tv = (iso: string): FsValue => ({ timestampValue: iso });
export const mv = (fields: Record<string, FsValue>): FsValue => ({ mapValue: { fields } });
export const av = (values: FsValue[]): FsValue => ({ arrayValue: { values } });

/** Quotes one segment of a Firestore field path when it isn't a simple identifier (dates, ids with dashes). */
export function fieldSeg(s: string): string {
  return /^[A-Za-z_][A-Za-z0-9_]*$/.test(s) ? s : '`' + s.replace(/\\/g, '\\\\').replace(/`/g, '\\`') + '`';
}

/** Last path segment of a document resource name. */
export function docIdFromName(name: string): string {
  const i = name.lastIndexOf('/');
  return i >= 0 ? name.slice(i + 1) : name;
}
