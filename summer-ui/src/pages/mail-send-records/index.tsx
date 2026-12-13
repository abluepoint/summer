import { useBusinessDictionary } from '@/pages/dictionary/business';
import BusinessCode from '@/components/BusinessCode';
import React, { useContext, useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Input, Modal, Table, Tag, Typography } from '@arco-design/web-react';
import { IconRefresh } from '@arco-design/web-react/icon';
import { GlobalContext } from '@/context';
import { call, Failure, Page } from '@/pages/permissions/api';
import { SendReason, smtpFailure } from '@/pages/mail-accounts/smtpFailure';
import directory from '@/pages/mail-accounts/style.module.less';
import styles from './style.module.less';

const api = '/api/v1/platform/mail-send-records';
const colors = { ACCEPTED: 'green', FAILED: 'red', UNCONFIRMED: 'orange' };
type Status = keyof typeof colors;
type Entry = {
  id: string;
  businessCode?: string | null;
  senderEmail: string;
  senderName: string;
  recipientEmail: string;
  subject: string;
  status: Status;
  reason: SendReason | null;
  smtpCode: number | null;
  startedAt: string;
  finishedAt: string | null;
};

export default function MailSendRecordsPage() {
  const { lang } = useContext(GlobalContext);
  const tr = (zh: string, en: string) => lang === 'en-US' ? en : zh;
  const title = tr('邮件发送记录', 'Mail send records');
  const statusLabel = tr('发送结果', 'Status');
  const { labels, options } = useBusinessDictionary<Status>('mail-delivery', {
    ACCEPTED: tr('SMTP 已接收', 'Accepted by SMTP'),
    FAILED: tr('发送失败', 'Failed'),
    UNCONFIRMED: tr('结果未确认', 'Unconfirmed'),
  });
  const [keyword, setKeyword] = useState('');
  const [status, setStatus] = useState<Status | ''>('');
  const [query, setQuery] = useState({ keyword: '', status: '', page: 0, size: 20 });
  const [result, setResult] = useState<Page<Entry>>();
  const [loading, setLoading] = useState(true);
  const [failure, setFailure] = useState<Failure>();
  const [detail, setDetail] = useState<Entry>();
  const detailTrigger = useRef<HTMLButtonElement>();

  useEffect(() => {
    let current = true;
    const params = new URLSearchParams({ keyword: query.keyword, page: String(query.page), size: String(query.size) });
    if (query.status) params.set('status', query.status);
    setLoading(true);
    setFailure(undefined);
    call<Page<Entry>>(api, '?' + params).then((page) => {
      if (current) setResult(page);
    }).catch((error: Failure) => {
      if (current) setFailure(error);
    }).finally(() => {
      if (current) setLoading(false);
    });
    return () => { current = false; };
  }, [query]);

  const failureMessage = failure?.status === 403
    ? tr('没有查看邮件发送记录的权限。', 'You do not have permission to view mail send records.')
    : failure?.message || tr('无法加载邮件发送记录。', 'Could not load mail send records.');
  const formatTime = (value: string) => <time dateTime={value}>{new Date(value).toLocaleString(lang)}</time>;

  return (
    <Card className={directory.card} title={title} extra={
      <Button icon={<IconRefresh />} aria-label={tr('刷新', 'Refresh')} disabled={loading}
        onClick={() => setQuery({ ...query })} />
    }>
      <form className={directory.search} role="search" method="get" action={api}
        aria-label={tr('查询邮件发送记录', 'Search mail send records')}
        onSubmit={(event) => {
          event.preventDefault();
          setQuery({ ...query, keyword: keyword.trim(), status, page: 0 });
        }}>
        <label htmlFor="mail-send-record-keyword">{tr('关键词', 'Keyword')}</label>
        <Input id="mail-send-record-keyword" name="keyword" value={keyword} onChange={setKeyword}
          maxLength={254} allowClear placeholder={tr('邮件编号、发件邮箱、收件邮箱或主题', 'Number, sender, recipient or subject')} />
        <label htmlFor="mail-send-record-status">{statusLabel}</label>
        <select id="mail-send-record-status" className={styles.statusFilter} value={status}
          onChange={(event) => setStatus(event.currentTarget.value as Status | '')}>
          <option value="">{tr('全部', 'All')}</option>
          {options.map(({ value }) => <option key={value} value={value}>{labels[value]}</option>)}
        </select>
        <Button type="primary" htmlType="submit">{tr('搜索', 'Search')}</Button>
        <Button htmlType="button" onClick={() => {
          setKeyword('');
          setStatus('');
          setQuery({ ...query, keyword: '', status: '', page: 0 });
        }}>{tr('重置', 'Reset')}</Button>
      </form>
      {failure && <div role="alert"><Alert type="error" content={failureMessage} /></div>}
      <Table<Entry> className={`${directory.table} ${styles.records}`} rowKey="id" tableLayoutFixed loading={loading}
        data={failure ? [] : result?.items || []}
        pagination={{ current: query.page + 1, pageSize: query.size, total: failure ? 0 : result?.total ?? 0,
          showTotal: true, sizeCanChange: true }}
        onChange={({ current, pageSize }) => setQuery({ ...query, page: current - 1, size: pageSize })}
        columns={[
          { title: tr('邮件', 'Message'), dataIndex: 'subject', render: (_: string, row: Entry) => (
            <div className={styles.cell}>
              <Typography.Text bold>{row.subject}</Typography.Text>
              <BusinessCode code={row.businessCode} legacyId={row.id} />
              <Typography.Text type="secondary">
                {tr('发件', 'From')} · {row.senderName ? `${row.senderName} <${row.senderEmail}>` : row.senderEmail}
              </Typography.Text>
              <Typography.Text type="secondary">{tr('收件', 'To')} · {row.recipientEmail}</Typography.Text>
            </div>
          ) },
          { title: statusLabel, dataIndex: 'status', width: '31%', render: (_: Status, row: Entry) => (
            <div className={styles.cell}>
              <span><Tag className={styles.status} color={colors[row.status]}>{labels[row.status]}</Tag></span>
              {row.reason && <Typography.Text type="secondary">{smtpFailure(row.reason, row.smtpCode, tr)}</Typography.Text>}
              <Button className={styles.detailButton} size="small" type="text" onClick={(event) => {
                detailTrigger.current = event.currentTarget as HTMLButtonElement;
                setDetail(row);
              }}>{tr('查看详情', 'View details')}</Button>
            </div>
          ) },
          { title: tr('发起时间', 'Started'), dataIndex: 'startedAt', width: '24%', render: (value: string) => {
            const time = new Date(value);
            return <time className={`${styles.cell} ${styles.started}`} dateTime={value}>
              <span className={styles.startedLabel}>{tr('发起时间', 'Started')}</span>
              <span>{time.toLocaleDateString(lang)}</span>
              <span>{time.toLocaleTimeString(lang)}</span>
            </time>;
          } },
        ]} />
      <Modal visible={!!detail} title={tr('邮件发送详情', 'Mail send details')}
        style={{ width: 'min(620px, calc(100vw - 32px))' }}
        focusLock autoFocus unmountOnExit maskClosable={false}
        cancelText={tr('关闭', 'Close')} cancelButtonProps={{ autoFocus: true }}
        footer={(close) => close} onCancel={() => setDetail(undefined)}
        afterClose={() => { if (detailTrigger.current?.isConnected) detailTrigger.current.focus(); }}>
        {detail && <dl className={styles.details}>
          <dt>{tr('主题', 'Subject')}</dt><dd>{detail.subject}</dd>
          <dt>{tr('发件邮箱', 'Sender email')}</dt><dd>{detail.senderEmail}</dd>
          {detail.senderName && <>
            <dt>{tr('发件人名称', 'Sender name')}</dt><dd>{detail.senderName}</dd>
          </>}
          <dt>{tr('收件邮箱', 'Recipient email')}</dt><dd>{detail.recipientEmail}</dd>
          <dt>{statusLabel}</dt>
          <dd><Tag className={styles.status} color={colors[detail.status]}>{labels[detail.status]}</Tag></dd>
          {detail.reason && <>
            <dt>{tr('结果说明', 'Result details')}</dt><dd>{smtpFailure(detail.reason, null, tr)}</dd>
          </>}
          {detail.smtpCode != null && <>
            <dt>{tr('SMTP 返回码', 'SMTP response code')}</dt><dd>{detail.smtpCode}</dd>
          </>}
          <dt>{tr('发起时间', 'Started')}</dt><dd>{formatTime(detail.startedAt)}</dd>
          <dt>{tr('结束时间', 'Finished')}</dt>
          <dd>{detail.finishedAt ? formatTime(detail.finishedAt) : tr('尚未记录', 'Pending')}</dd>
          <dt>{tr('邮件编号', 'Mail number')}</dt>
          <dd><BusinessCode code={detail.businessCode} legacyId={detail.id} /></dd>
          {!detail.businessCode && <><dt>{tr('原始 ID', 'Original ID')}</dt><dd>{detail.id}</dd></>}
        </dl>}
      </Modal>
    </Card>
  );
}
