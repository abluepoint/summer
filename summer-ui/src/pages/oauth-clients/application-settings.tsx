import React, { useEffect, useRef, useState } from 'react';
import {
  Alert,
  Button,
  Empty,
  Form,
  Input,
  Modal,
  Space,
  Spin,
  Typography,
} from '@arco-design/web-react';
import useLocale from '@/utils/useLocale';
import PermissionGroupTree from '../permissions/components/PermissionGroupTree';
import {
  GroupPermissionCheckbox,
  indexGroupPermissions,
} from '../permissions/components/GroupPermissionCheckbox';
import permissionStyles from '../permissions/components/permission-group-tree.module.less';
import {
  ApplicationPermissions,
  ApplicationProfile,
  readApplicationPermissions,
  readApplicationSecurity,
  saveApplicationPermissions,
  saveApplicationSecurity,
  SecuritySettings,
} from './api';
import locale from './locale';

type SecurityFields = { [Key in keyof SecuritySettings]: string };

const securityFields = [
  ['ipAllowlist', 'ipAllowlistHint', 4096],
  ['redirectUris', 'redirectUrisHint', 2048],
  ['inAppLoginUrls', 'inAppLoginUrlsHint', 4096],
] as const;

export default function ApplicationSettings({
  application,
  panel,
  canWrite,
  failureText,
  onClose,
  onSaved,
}: {
  application: ApplicationProfile;
  panel: 'security' | 'permissions';
  canWrite: boolean;
  failureText: (error: unknown) => string;
  onClose: () => void;
  onSaved: () => void;
}) {
  const t = useLocale(locale);
  const [form] = Form.useForm<SecurityFields>();
  const [values, setValues] = useState<SecurityFields>();
  const [permissions, setPermissions] = useState<ApplicationPermissions>();
  const [selected, setSelected] = useState<string[]>([]);
  const [groupId, setGroupId] = useState<string>();
  const [version, setVersion] = useState<number>();
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState('');
  const [attempt, setAttempt] = useState(0);
  const saving = useRef(false);

  useEffect(() => {
    let current = true;
    setFailure('');
    const load = async () => {
      try {
        if (panel === 'security') {
          const settings = await readApplicationSecurity(application);
          if (!current) return;
          setValues({
            ipAllowlist: settings.ipAllowlist.join('\n'),
            redirectUris: settings.redirectUris.join('\n'),
            inAppLoginUrls: settings.inAppLoginUrls.join('\n'),
          });
          setVersion(settings.version);
        } else {
          const catalog = await readApplicationPermissions(application);
          if (!current) return;
          setPermissions(catalog);
          setSelected(catalog.permissionIds);
          setVersion(catalog.version);
        }
      } catch (error) {
        if (current) setFailure(failureText(error));
      }
    };
    void load();
    return () => {
      current = false;
    };
  }, [application, panel, failureText, attempt]);

  const save = async (fields: SecurityFields) => {
    if (version === undefined || saving.current || !canWrite) return;
    saving.current = true;
    setBusy(true);
    setFailure('');
    try {
      if (panel === 'security') {
        await saveApplicationSecurity(application, version, fields);
      } else {
        await saveApplicationPermissions(application, version, selected);
      }
    } catch (error) {
      setFailure(failureText(error));
      return;
    } finally {
      saving.current = false;
      setBusy(false);
    }
    onSaved();
  };

  const groups = permissions?.groups || [];
  const choices = permissions?.choices || [];
  const assignable = new Set(
    permissions?.assignablePermissionIds ??
      choices.map((item) => item.permissionId)
  );
  const selectedIds = new Set(selected);
  const byGroup = indexGroupPermissions(groups, choices);
  const visible = groupId ? byGroup.get(groupId) || [] : choices;
  const toggle = (ids: string[], checked: boolean) => {
    setSelected((current) => {
      const next = new Set(current);
      for (const id of ids) {
        if (checked) next.add(id);
        else next.delete(id);
      }
      return Array.from(next);
    });
  };
  const title = t[`oauthClients.${panel}`];
  const url = `/api/security/applications/${encodeURIComponent(
    application.applicationId
  )}/${panel}`;
  const close = () => {
    if (saving.current) return;
    const changed = values
      ? securityFields.some(
          ([field]) => form.getFieldValue(field) !== values[field]
        )
      : permissions &&
        (selected.length !== permissions.permissionIds.length ||
          selected.some((id) => !permissions.permissionIds.includes(id)));
    if (!changed) {
      onClose();
      return;
    }
    Modal.confirm({
      title: t['oauthClients.discard'],
      okText: t['oauthClients.discardOk'],
      cancelText: t['oauthClients.cancel'],
      onOk: onClose,
    });
  };
  return (
    <Modal
      visible
      title={<span id="application-settings-title">{title}</span>}
      footer={null}
      style={{
        width: `min(${
          panel === 'permissions' ? 900 : 680
        }px, calc(100vw - 32px))`,
      }}
      escToExit={!busy}
      maskClosable={!busy}
      closable={!busy}
      onCancel={close}
    >
      <Typography.Paragraph>{application.name}</Typography.Paragraph>
      {failure && (
        <div role="alert">
          <Alert type="error" content={failure} />
        </div>
      )}
      {version === undefined ? (
        failure ? (
          <Button onClick={() => setAttempt(attempt + 1)}>
            {t['oauthClients.retry']}
          </Button>
        ) : (
          <Spin block />
        )
      ) : (
        <Form
          id="application-settings-form"
          form={form}
          layout="vertical"
          aria-labelledby="application-settings-title"
          method="post"
          action={url}
          initialValues={values}
          disabled={busy || !canWrite}
          onSubmit={(fields) => void save(fields)}
        >
          {panel === 'security' ? (
            securityFields.map(([field, hint, limit]) => (
              <Form.Item
                key={field}
                field={field}
                label={t[`oauthClients.${field}`]}
                extra={
                  <span id={`application-security-${field}-hint`}>
                    {t[`oauthClients.${hint}`]}
                  </span>
                }
              >
                <Input.TextArea
                  name={field}
                  maxLength={limit}
                  autoSize={{ minRows: 3, maxRows: 7 }}
                  spellCheck={false}
                  aria-describedby={`application-security-${field}-hint`}
                />
              </Form.Item>
            ))
          ) : (
            <>
              <Typography.Paragraph type="secondary">
                {t['oauthClients.permissionCatalogSource']}
              </Typography.Paragraph>
              {permissions.legacyProfileAccess && (
                <Alert
                  type="info"
                  content={t['oauthClients.legacyPermissions']}
                />
              )}
              {choices.length === 0 ? (
                <Empty description={t['oauthClients.noPermissions']} />
              ) : (
                <div className={permissionStyles.workspace}>
                  {groups.length > 0 && (
                    <PermissionGroupTree
                      groups={groups}
                      selected={groups.find(
                        (group) => group.groupId === groupId
                      )}
                      onSelect={setGroupId}
                      loading={false}
                      renderGroupCheckbox={(group) => (
                        <GroupPermissionCheckbox
                          group={group}
                          items={(byGroup.get(group.groupId) || []).filter(
                            (item) => assignable.has(item.permissionId)
                          )}
                          selectedIds={selectedIds}
                          disabled={busy || !canWrite}
                          onSelect={toggle}
                        />
                      )}
                    />
                  )}
                  <section
                    className={permissionStyles.permissionTables}
                    aria-label={t['oauthClients.permissions']}
                  >
                    <ul className="application-permission-list">
                      {visible.map((item) => {
                        const checked = selectedIds.has(item.permissionId);
                        const available = assignable.has(item.permissionId);
                        return (
                          <li key={item.permissionId}>
                            <label className={permissionStyles.menuCheck}>
                              <input
                                type="checkbox"
                                checked={checked}
                                disabled={
                                  busy || !canWrite || (!checked && !available)
                                }
                                onChange={(event) =>
                                  toggle(
                                    [item.permissionId],
                                    event.target.checked
                                  )
                                }
                              />
                              <span>{item.name}</span>
                            </label>
                            <Typography.Text type="secondary">
                              {item.code}
                            </Typography.Text>
                            {!available && (
                              <Typography.Text type="secondary">
                                {
                                  t[
                                    item.status === 'DISABLED'
                                      ? 'oauthClients.disabled'
                                      : 'oauthClients.permissionUnbound'
                                  ]
                                }
                              </Typography.Text>
                            )}
                          </li>
                        );
                      })}
                    </ul>
                  </section>
                </div>
              )}
            </>
          )}
          <Space className="application-settings-actions">
            <Button htmlType="button" disabled={busy} onClick={close}>
              {t[canWrite ? 'oauthClients.cancel' : 'oauthClients.close']}
            </Button>
            {canWrite && (
              <Button htmlType="submit" type="primary" loading={busy}>
                {t['oauthClients.save']}
              </Button>
            )}
          </Space>
        </Form>
      )}
    </Modal>
  );
}
