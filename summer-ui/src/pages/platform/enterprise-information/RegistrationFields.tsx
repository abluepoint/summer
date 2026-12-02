import React from 'react';
import AreaCascader from '@/components/AreaCascader';
export const labels = {
  creditCode: '统一社会信用代码',
  name: '企业名称',
  registrationNumber: '注册号',
  legalRepresentative: '法定代表人',
  enterpriseType: '类型',
  establishedOn: '成立日期',
  registeredCapital: '注册资本',
  approvedOn: '核准日期',
  registrationAuthority: '登记机关',
  registrationStatus: '登记状态',
  province: '省（自治区、直辖市）',
  city: '市',
  district: '区县',
  address: '住所',
};
type Key = keyof typeof labels;
export type Draft = Partial<Record<Key, string>>;
export type Row = {
  enterpriseId: string;
  name: string;
  version: number;
  status: string;
  registration?: Draft;
};
const keys = Object.keys(labels) as Key[];
const required = ['name', 'creditCode', 'province', 'city', 'district'];
const autocomplete = {
  address: 'street-address',
  name: 'organization',
};

export function registrationPayload(draft: Draft) {
  return Object.fromEntries(
    keys.map((key) => [key, draft[key]?.trim() || null])
  );
}

export function RegistrationFields({
  draft,
  readOnly,
  areasEndpoint,
  onChange,
}: {
  draft: Draft;
  readOnly?: boolean;
  areasEndpoint: string;
  onChange: (draft: Draft) => void;
}) {
  const region = [draft.province, draft.city, draft.district].filter(Boolean);
  return (
    <div className="enterprise-info-grid">
      {keys.map((key) => {
        const date = key === 'establishedOn' || key === 'approvedOn';
        if (key === 'city' || key === 'district') return null;
        if (key === 'province')
          return (
            <div key={key} className="enterprise-info-address">
              <label htmlFor="enterprise-info-area">
                省市区{readOnly ? '' : ' *'}
              </label>
              {readOnly ? (
                <div>{region.join(' / ') || '—'}</div>
              ) : (
                <AreaCascader
                  endpoint={areasEndpoint}
                  value={region}
                  onChange={([province, city, district]) =>
                    onChange({ ...draft, province, city, district })
                  }
                />
              )}
            </div>
          );
        const id = 'enterprise-info-' + key;
        return (
          <div
            key={key}
            className={
              key === 'address' ? 'enterprise-info-address' : undefined
            }
          >
            <label htmlFor={id}>
              {labels[key]}
              {!readOnly && required.includes(key) && ' *'}
            </label>
            {readOnly ? (
              <div>{draft[key] || '—'}</div>
            ) : (
              <input
                className="arco-input"
                id={id}
                name={key}
                value={draft[key] || ''}
                required={required.includes(key)}
                type={date ? 'date' : 'text'}
                autoComplete={autocomplete[key]}
                maxLength={
                  key === 'creditCode' ? 18 : key === 'address' ? 500 : 200
                }
                pattern={
                  key === 'creditCode'
                    ? '[0-9ABCDEFGHJKLMNPQRTUWXY]{18}'
                    : undefined
                }
                title={
                  key === 'creditCode'
                    ? '请输入18位统一社会信用代码'
                    : undefined
                }
                onChange={(e) =>
                  onChange({
                    ...draft,
                    [key]:
                      key === 'creditCode'
                        ? e.target.value.toUpperCase()
                        : e.target.value,
                  })
                }
              />
            )}
          </div>
        );
      })}
    </div>
  );
}
