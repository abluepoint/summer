import React from 'react';
import { Form, Input, InputNumber, Radio, Select, Typography } from '@arco-design/web-react';
import useLocale from '@/utils/useLocale';
import type { TrustedTaskType } from './api';

export function parameterValues(type: TrustedTaskType, values: Record<string, unknown>) {
  return Object.fromEntries(type.parameters.flatMap(({ key }) => {
    const value = values['param_' + key];
    return value == null || value === '' ? [] : [[key, value]];
  }));
}

export function parameterFields(type?: TrustedTaskType, data?: Record<string, unknown>) {
  return Object.fromEntries((type?.parameters || []).map(p => ['param_' + p.key, data?.[p.key] ?? p.defaultValue ?? undefined]));
}

export default function TaskParameters({ type }: { type: TrustedTaskType }) {
  const t = useLocale();
  return <>
    {type.description && <Typography.Paragraph type="secondary">{type.description}</Typography.Paragraph>}
    {type.parameters.length === 0 && <Typography.Paragraph type="secondary">{t['tasks.noArgs']}</Typography.Paragraph>}
    {type.parameters.map(p => <Form.Item key={p.key} label={p.label} field={'param_' + p.key}
      extra={p.description || undefined} required={p.required}
      rules={[{ validator: (value, callback) => {
        if (p.required && (value == null || (typeof value === 'string' && !value.trim()))) callback(t['tasks.required']);
        else if (value != null && p.type === 'INTEGER' && (!Number.isInteger(value) || value < p.min || value > p.max))
          callback(p.min + ' – ' + p.max);
        else callback();
      } }]}>
      {p.type === 'TEXT' ? <Input maxLength={p.maxLength} showWordLimit allowClear /> :
        p.type === 'DATE' ? <Input type="date" allowClear={!p.required} /> :
        p.type === 'INTEGER' ? <InputNumber min={p.min} max={p.max} precision={0} placeholder={p.min + ' – ' + p.max} /> :
          p.type === 'SELECT' ? <Select placeholder={t['tasks.choose']} options={p.options} allowClear={!p.required} /> :
            <Radio.Group><Radio value={true}>{t['tasks.yes']}</Radio><Radio value={false}>{t['tasks.no']}</Radio></Radio.Group>}
    </Form.Item>)}
  </>;
}
