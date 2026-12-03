import { useLayoutEffect, useRef, type ChangeEvent, type InputHTMLAttributes } from 'react';

/**
 * Groups the whole part with commas as it is typed: 13136040.65 shows as 13,136,040.65.
 * Anything other than digits, one decimal point and a leading minus is dropped.
 */
export function groupDigits(raw: string): string {
  const negative = raw.trim().startsWith('-');
  const cleaned = raw.replace(/[^0-9.]/g, '');
  const dot = cleaned.indexOf('.');
  const whole = (dot === -1 ? cleaned : cleaned.slice(0, dot)).replace(/^0+(?=\d)/, '');
  const fraction = dot === -1 ? null : cleaned.slice(dot + 1).replace(/\./g, '');
  const grouped = whole.replace(/\B(?=(\d{3})+(?!\d))/g, ',');
  return (negative ? '-' : '') + (dot === -1 ? grouped : `${grouped || '0'}.${fraction}`);
}

/**
 * A text box for amounts that adds thousands separators while the user types, keeping the
 * cursor next to the digit it was at. The value handed to onChange is the grouped text,
 * which the server reads as a plain number.
 */
export function AmountInput(props: InputHTMLAttributes<HTMLInputElement>) {
  const ref = useRef<HTMLInputElement>(null);
  const caret = useRef<number | null>(null);
  const { onChange, value, ...rest } = props;
  const shown = value === undefined || value === null || value === '' ? '' : groupDigits(String(value));

  useLayoutEffect(() => {
    const el = ref.current;
    if (el && caret.current !== null && document.activeElement === el) {
      el.setSelectionRange(caret.current, caret.current);
      caret.current = null;
    }
  });

  function change(e: ChangeEvent<HTMLInputElement>) {
    const el = e.target;
    const before = el.value.slice(0, el.selectionStart ?? el.value.length);
    // Count the digits and point before the cursor, then find the same spot in the grouped text.
    const significant = before.replace(/[^0-9.-]/g, '').length;
    const grouped = groupDigits(el.value);
    let pos = 0;
    for (let seen = 0; pos < grouped.length && seen < significant; pos++) {
      if (/[0-9.-]/.test(grouped[pos])) seen++;
    }
    caret.current = pos;
    el.value = grouped;
    onChange?.(e);
  }

  return <input {...rest} ref={ref} inputMode="decimal" autoComplete="off" value={shown} onChange={change} />;
}
