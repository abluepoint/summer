import React, { useEffect, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Checkbox,
  List,
  Message,
  Popconfirm,
  Skeleton,
  Space,
  Tag,
  Typography,
} from '@arco-design/web-react';
import useLocale from '@/utils/useLocale';
import {
  readPersonalDevices,
  registerPersonalDevice,
  removePersonalDevice,
  type PersonalDevice,
} from '../personal-center/api';
import locale from '../personal-center/locale';
import styles from '../personal-center/style/security-list.module.less';

export default function PersonalDevicesPage() {
  const t = useLocale(locale);
  const [devices, setDevices] = useState<PersonalDevice[]>();
  const [selected, setSelected] = useState<Set<string>>(() => new Set());
  const [error, setError] = useState('');
  const [pending, setPending] = useState(false);
  const [loading, setLoading] = useState(true);
  const [revision, setRevision] = useState(0);
  const errorMessage = t['personalDevices.error'];
  const busy = loading || pending;

  function refresh() {
    setLoading(true);
    setRevision((value) => value + 1);
  }

  useEffect(() => {
    const controller = new AbortController();
    readPersonalDevices(controller.signal)
      .then((items) => {
        if (controller.signal.aborted) return;
        setDevices(items);
        const fingerprints = new Set(items.map((device) => device.fingerprint));
        setSelected(
          (previous) =>
            new Set(Array.from(previous).filter((key) => fingerprints.has(key)))
        );
      })
      .catch((failure) => {
        if (!controller.signal.aborted)
          setError(failure.message || errorMessage);
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false);
      });
    return () => controller.abort();
  }, [revision, errorMessage]);

  async function update(action: () => Promise<unknown>) {
    if (busy) return;
    setPending(true);
    setError('');
    try {
      await action();
      refresh();
    } catch (failure) {
      setError(failure.message || errorMessage);
    } finally {
      setPending(false);
    }
  }

  function selectDevice(fingerprint: string, checked: boolean) {
    setSelected((previous) => {
      const next = new Set(previous);
      if (checked) next.add(fingerprint);
      else next.delete(fingerprint);
      return next;
    });
  }

  async function removeSelectedDevices() {
    const removed = new Set<string>();
    for (const fingerprint of Array.from(selected)) {
      try {
        await removePersonalDevice(fingerprint);
        removed.add(fingerprint);
      } catch {
        // Continue with the other selected devices and keep failures selected.
      }
    }
    setDevices((items) =>
      items?.filter((device) => !removed.has(device.fingerprint))
    );
    setSelected(
      (previous) =>
        new Set(Array.from(previous).filter((key) => !removed.has(key)))
    );
    const failed = selected.size - removed.size;
    if (failed) {
      setError(
        t['personalDevices.batchFailed']
          .replace('{removed}', String(removed.size))
          .replace('{failed}', String(failed))
      );
    } else {
      Message.success(
        t['personalDevices.batchRemoved'].replace(
          '{count}',
          String(removed.size)
        )
      );
    }
  }

  return (
    <Card
      title={<h1 className={styles.heading}>{t['menu.personalDevices']}</h1>}
      extra={
        <Button
          className={styles.control}
          disabled={pending}
          loading={loading}
          onClick={() => {
            setError('');
            refresh();
          }}
        >
          {t['personalSecurity.refreshSessions']}
        </Button>
      }
    >
      <Typography.Paragraph type="secondary">
        {t['personalDevices.help']}
      </Typography.Paragraph>
      {error && <Alert type="error" content={error} />}
      {!devices && loading && <Skeleton animation />}
      {devices && (
        <>
          <Space wrap>
            {devices.length > 0 && (
              <>
                <Checkbox
                  checked={selected.size === devices.length}
                  indeterminate={
                    selected.size > 0 && selected.size < devices.length
                  }
                  disabled={busy}
                  onChange={(checked) =>
                    setSelected(
                      new Set(
                        checked
                          ? devices.map((device) => device.fingerprint)
                          : []
                      )
                    )
                  }
                >
                  {t['personalDevices.selectAll']}
                </Checkbox>
                <Popconfirm
                  title={t['personalDevices.confirmBatchRemove'].replace(
                    '{count}',
                    String(selected.size)
                  )}
                  disabled={busy || selected.size === 0}
                  okButtonProps={{ status: 'danger' }}
                  onOk={() => update(removeSelectedDevices)}
                >
                  <Button
                    className={styles.control}
                    status="danger"
                    disabled={busy || selected.size === 0}
                  >
                    {t['personalDevices.batchRemove']}
                  </Button>
                </Popconfirm>
              </>
            )}
            {!devices.some((device) => device.current) && (
              <Button
                className={styles.control}
                disabled={busy}
                onClick={() => update(registerPersonalDevice)}
              >
                {t['personalDevices.register']}
              </Button>
            )}
          </Space>
          <List
            bordered={false}
            dataSource={devices}
            noDataElement={t['personalDevices.empty']}
            render={(device) => (
              <List.Item
                key={device.fingerprint}
                className={styles.row}
                extra={
                  <Popconfirm
                    title={t['personalDevices.confirmRemove']}
                    onOk={() =>
                      update(() => removePersonalDevice(device.fingerprint))
                    }
                  >
                    <Button
                      className={styles.control}
                      disabled={busy}
                      type="text"
                    >
                      {t['personalDevices.remove']}
                    </Button>
                  </Popconfirm>
                }
              >
                <List.Item.Meta
                  avatar={
                    <Checkbox
                      checked={selected.has(device.fingerprint)}
                      disabled={busy}
                      onChange={(checked) =>
                        selectDevice(device.fingerprint, checked)
                      }
                    >
                      <span className={styles.visuallyHidden}>
                        {t['personalDevices.selectDevice']} {device.fingerprint}
                      </span>
                    </Checkbox>
                  }
                  title={
                    <Space wrap>
                      <span>
                        {[device.operatingSystem, device.browser]
                          .filter(Boolean)
                          .join(' · ') || t['personalSecurity.unknownDevice']}
                      </span>
                      {device.current && (
                        <Tag color="arcoblue">
                          {t['personalDevices.current']}
                        </Tag>
                      )}
                    </Space>
                  }
                  description={
                    <>
                      <div>
                        {t['personalDevices.fingerprint']}{' '}
                        <code>{device.fingerprint}</code>
                      </div>
                      <Space wrap>
                        <span>
                          {t['personalDevices.firstSeen']}{' '}
                          {new Date(device.firstSeenAt).toLocaleString()}
                        </span>
                        <span>
                          {t['personalDevices.lastSeen']}{' '}
                          {new Date(device.lastSeenAt).toLocaleString()}
                        </span>
                      </Space>
                    </>
                  }
                />
              </List.Item>
            )}
          />
        </>
      )}
    </Card>
  );
}
