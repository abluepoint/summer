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
  readPersonalSessions,
  revokePersonalSession,
} from '../personal-center/api';
import locale from '../personal-center/locale';
import styles from '../personal-center/style/security-list.module.less';
import type { SessionPage } from '../sessions/api';

export default function PersonalSessionsPage() {
  const t = useLocale(locale);
  const [page, setPage] = useState<SessionPage>();
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [pending, setPending] = useState<string>();
  const [attempt, setAttempt] = useState(0);
  const [loading, setLoading] = useState(true);
  const refresh = () => {
    setLoading(true);
    setError('');
    setAttempt((value) => value + 1);
  };

  useEffect(() => {
    const controller = new AbortController();
    readPersonalSessions(controller.signal)
      .then((result) => {
        if (!controller.signal.aborted) setPage(result);
      })
      .catch((failure) => {
        if (!controller.signal.aborted) {
          setPage(undefined);
          setError(
            failure.message || t['personalSecurity.sessionsUnavailable']
          );
        }
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false);
      });
    return () => controller.abort();
  }, [attempt, t]);

  async function revoke(reference: string) {
    if (pending || loading) return;
    setPending(reference);
    setError('');
    setNotice('');
    try {
      await revokePersonalSession(reference);
      setPage((current) =>
        current
          ? {
              ...current,
              items: current.items.filter(
                (item) => item.sessionRef !== reference
              ),
            }
          : current
      );
      setNotice(t['personalSecurity.sessionRevoked']);
    } catch (failure) {
      setError(failure.message || t['personalSecurity.sessionsUnavailable']);
    } finally {
      setPending(undefined);
    }
  }

  const items = [...(page?.items || [])].sort(
    (first, second) => Number(second.current) - Number(first.current)
  );

  return (
    <Card
      title={<h1 className={styles.heading}>{t['menu.personalSessions']}</h1>}
      extra={
        <Button
          className={styles.control}
          disabled={!!pending}
          loading={loading}
          onClick={refresh}
        >
          {t['personalSecurity.refreshSessions']}
        </Button>
      }
    >
      <Typography.Paragraph type="secondary">
        {t['personalSecurity.sessionHelp']}
      </Typography.Paragraph>
      {error && <Alert type="error" content={error} />}
      {page?.availability === 'AVAILABLE' && (
        <List
          bordered={false}
          dataSource={items}
          noDataElement={t['personalSecurity.noSessions']}
          render={(session) => {
            const device = [
              session.device?.operatingSystem,
              session.device?.browser,
            ]
              .filter(Boolean)
              .join(' · ');
            return (
              <List.Item
                key={session.sessionRef}
                className={styles.row}
                extra={
                  session.current ? (
                    <Tag key="current" color="arcoblue">
                      {t['personalSecurity.currentSession']}
                    </Tag>
                  ) : (
                    <Popconfirm
                      key="revoke"
                      title={t['personalSecurity.confirmRevoke']}
                      onOk={() => revoke(session.sessionRef)}
                    >
                      <Button
                        className={styles.control}
                        disabled={loading || !!pending}
                        loading={pending === session.sessionRef}
                        type="text"
                      >
                        {t['personalSecurity.revoke']}
                      </Button>
                    </Popconfirm>
                  )
                }
              >
                <List.Item.Meta
                  title={device || t['personalSecurity.unknownDevice']}
                  description={
                    <Space wrap>
                      <span>{session.clientId}</span>
                      <span>
                        {t['personalSecurity.lastSeen']}{' '}
                        {new Date(session.lastSeenAt).toLocaleString()}
                      </span>
                      <span>
                        {t['personalSecurity.expires']}{' '}
                        {new Date(session.expiresAt).toLocaleString()}
                      </span>
                    </Space>
                  }
                />
              </List.Item>
            );
          }}
        />
      )}
      {page?.availability === 'UNAVAILABLE' && (
        <Alert content={t['personalSecurity.sessionsUnavailable']} />
      )}
      {!page && loading && <Skeleton animation />}
      <div role="status" className={notice ? styles.notice : undefined}>
        {notice && <Typography.Text type="success">{notice}</Typography.Text>}
      </div>
    </Card>
  );
}
