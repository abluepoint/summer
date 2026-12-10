import React, { useEffect, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  List,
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
  const [error, setError] = useState('');
  const [pending, setPending] = useState(false);
  const [loading, setLoading] = useState(true);
  const [revision, setRevision] = useState(0);
  const errorMessage = t['personalDevices.error'];

  function refresh() {
    setError('');
    setLoading(true);
    setRevision((value) => value + 1);
  }

  useEffect(() => {
    const controller = new AbortController();
    readPersonalDevices(controller.signal)
      .then((items) => {
        if (!controller.signal.aborted) setDevices(items);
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
    if (loading || pending) return;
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

  return (
    <Card
      title={<h1 className={styles.heading}>{t['menu.personalDevices']}</h1>}
      extra={
        <Button
          className={styles.control}
          disabled={pending}
          loading={loading}
          onClick={refresh}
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
          {!devices.some((device) => device.current) && (
            <Button
              className={styles.control}
              disabled={loading || pending}
              onClick={() => update(registerPersonalDevice)}
            >
              {t['personalDevices.register']}
            </Button>
          )}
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
                      disabled={loading || pending}
                      type="text"
                    >
                      {t['personalDevices.remove']}
                    </Button>
                  </Popconfirm>
                }
              >
                <List.Item.Meta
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
