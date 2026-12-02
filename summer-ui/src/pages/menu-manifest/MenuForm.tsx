import React from 'react';
import {
  Form,
  Input,
  InputNumber,
  Select,
  Space,
  Switch,
} from '@arco-design/web-react';
import { MenuManifest, VisibleMenuItem } from '@/menu/api';
import { defaultMenuIcon, hiddenMenuIcon, menuIcons } from '@/menu/icons';

export const clientDictionaryHelp =
  '所属客户端由平台字典“菜单所属客户端”维护，发布并启用的字典值可供选择。';

export type MenuFields = Pick<
  VisibleMenuItem,
  | 'menuId'
  | 'titleKey'
  | 'parentMenuId'
  | 'iconKey'
  | 'sortOrder'
  | 'clientCode'
  | 'enabled'
>;
export function MenuForm({
  value,
  onChange,
  existing,
  parents,
  clients,
  disabled,
}: {
  value: MenuFields;
  onChange: (next: MenuFields) => void;
  existing: boolean;
  parents: { value: string; label: string }[];
  clients: MenuManifest['clientOptions'];
  disabled: boolean;
}) {
  const icons = [
    { key: '', label: '默认图标', Icon: defaultMenuIcon(value.menuId.trim()) },
    { key: hiddenMenuIcon, label: '无图标' },
    ...Array.from(menuIcons, ([key, icon]) => ({ key, ...icon })),
  ];
  const selectedIcon =
    value.iconKey === 'user-management' ? 'user' : value.iconKey;
  return (
    <Form layout="vertical" disabled={disabled}>
      <Form.Item label="菜单名称" required>
        <Input
          aria-label="菜单名称"
          maxLength={240}
          value={value.titleKey}
          onChange={(titleKey) => onChange({ ...value, titleKey })}
        />
      </Form.Item>
      <Form.Item label="菜单 ID" required>
        <Input
          aria-label="菜单 ID"
          disabled={existing || disabled}
          maxLength={160}
          value={value.menuId}
          onChange={(menuId) => onChange({ ...value, menuId })}
        />
      </Form.Item>
      <Form.Item label="路径">
        <Input
          aria-label="路径"
          readOnly
          value={value.menuId ? '/' + value.menuId : ''}
        />
      </Form.Item>
      <Form.Item label="父菜单">
        <Select
          aria-label="父菜单"
          showSearch
          value={value.parentMenuId || ''}
          options={[{ value: '', label: '根菜单' }, ...parents]}
          onChange={(parentMenuId) => onChange({ ...value, parentMenuId })}
        />
      </Form.Item>
      {!value.parentMenuId && (
        <Form.Item label={<span id="menu-icon-label">菜单图标</span>}>
          <Select
            aria-labelledby="menu-icon-label"
            showSearch
            value={
              icons.some(({ key }) => key === selectedIcon) ? selectedIcon : ''
            }
            filterOption={(query, option) => {
              const search = query.trim().toLowerCase();
              return (
                option.props.value.includes(search) ||
                option.props.extra.includes(search)
              );
            }}
            options={icons.map(({ key, label, Icon }) => ({
              value: key,
              extra: label,
              label: (
                <Space size={8}>
                  {Icon && <Icon aria-hidden="true" />}
                  {label}
                </Space>
              ),
            }))}
            onChange={(iconKey) => onChange({ ...value, iconKey })}
          />
        </Form.Item>
      )}
      <Form.Item
        label="所属客户端"
        required
        extra={<span id="menu-client-help">{clientDictionaryHelp}</span>}
      >
        <Select
          aria-label="所属客户端"
          aria-describedby="menu-client-help"
          value={value.clientCode}
          options={clients.map((option) => ({
            ...option,
            disabled: !option.enabled,
          }))}
          onChange={(clientCode) => onChange({ ...value, clientCode })}
        />
      </Form.Item>
      <Form.Item label="排序">
        <InputNumber
          aria-label="排序"
          min={0}
          precision={0}
          value={value.sortOrder}
          onChange={(sortOrder) => onChange({ ...value, sortOrder })}
        />
      </Form.Item>
      <Form.Item label="状态">
        <Switch
          aria-label="启用菜单"
          checked={value.enabled}
          checkedText="启用"
          uncheckedText="停用"
          onChange={(enabled) => onChange({ ...value, enabled })}
        />
      </Form.Item>
    </Form>
  );
}
