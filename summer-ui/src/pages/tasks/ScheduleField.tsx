import React, { useEffect, useState } from 'react';
import { Input, InputNumber, Select, Typography } from '@arco-design/web-react';
import useLocale from '@/utils/useLocale';
import { Preview, previewSchedule } from './api';

export const defaultCron = '0 0 9 * * ?';
const calendar = {
  daily: '* * ?', weekdays: '? * MON-FRI', weekly: '? * MON', monthly: '1 * ?',
};

function decode(expression: string) {
  const match = /^0 (\d{1,2}) (\*|\d{1,2}) (.+)$/.exec(expression);
  const mode = !match ? 'custom' : match[2] === '*' ? (match[3] === calendar.daily ? 'hourly' : 'custom') :
    Object.keys(calendar).find(k => calendar[k] === match[3]) || 'custom';
  return { mode, hour: match && match[2] !== '*' ? Number(match[2]) : 9, minute: Number(match?.[1] || 0) };
}

export function scheduleLabel(expression: string, t: ReturnType<typeof useLocale>) {
  const { mode, hour, minute } = decode(expression);
  if (mode === 'custom') return expression;
  return t['tasks.' + mode] + ' ' + (mode === 'hourly' ? 'xx' : String(hour).padStart(2, '0')) + ':' + String(minute).padStart(2, '0');
}

export default function ScheduleField({ value = '', onChange }: {
  value?: string; onChange?: (value: string) => void;
}) {
  const t = useLocale();
  const [mode, setMode] = useState(() => decode(value).mode);
  const { hour, minute } = decode(value);
  const [preview, setPreview] = useState<Preview | null>();
  useEffect(() => {
    let active = true;
    setPreview(undefined);
    const timer = window.setTimeout(() => {
      if (!value.trim()) return;
      previewSchedule(value).then(data => {
        if (active) setPreview(data);
      }).catch(() => { if (active) setPreview(null); });
    }, 350);
    return () => { active = false; clearTimeout(timer); };
  }, [value]);
  const change = (m: string, h: number, min: number) => {
    setMode(m);
    onChange?.(m === 'custom' ? value : ['0', min, m === 'hourly' ? '*' : h, calendar[m] || calendar.daily].join(' '));
  };
  return <>
    <div style={{ display: 'flex', gap: 8 }}>
      <Select style={{ width: 146 }} value={mode} onChange={m => change(m, hour, minute)}
        options={['hourly', ...Object.keys(calendar), 'custom'].map(id => ({ label: t['tasks.' + id], value: id }))} />
      {mode === 'custom' ? <Input aria-label={t['tasks.cron']} maxLength={120} value={value} onChange={onChange} />
        : mode === 'hourly' ? <InputNumber min={0} max={59} precision={0} prefix="xx :" value={minute}
          onChange={n => change(mode, hour, n ?? 0)} />
          : <input type="time" aria-label={t['tasks.schedule']} style={{ color: 'var(--color-text-1)', background: 'var(--color-fill-2)', border: 0, padding: '0 12px' }}
            value={String(hour).padStart(2, '0') + ':' + String(minute).padStart(2, '0')}
            onChange={event => {
              const [h, m] = event.target.value.split(':').map(Number);
              if (Number.isInteger(m)) change(mode, h, m);
            }} />}
    </div>
    {preview === null && <Typography.Text type="error">{t['tasks.invalidCron']}</Typography.Text>}
    {preview && <div style={{ marginTop: 10, fontSize: 12, color: 'var(--color-text-2)' }}>
      {t['tasks.preview']} · {preview.timeZone} {mode !== 'custom' && <code> · {value}</code>}
      <div style={{ display: 'flex', gap: '2px 16px', flexWrap: 'wrap', marginTop: 4 }}>
        {preview.times.map(time => <span key={time}>{new Date(time).toLocaleString(undefined, {
          timeZone: preview.timeZone, month: '2-digit', day: '2-digit', hour12: false,
          hour: '2-digit', minute: '2-digit', second: '2-digit',
        })}</span>)}
      </div>
    </div>}
  </>;
}
