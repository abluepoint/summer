import { useBusinessDictionary } from '@/pages/dictionary/business';
import React, { useContext, useEffect, useState } from 'react';
import { Alert, Button, Card, Input, Table, Tag } from '@arco-design/web-react';
import { IconRefresh } from '@arco-design/web-react/icon';
import { GlobalContext } from '@/context';
import { call, Failure, Page } from '@/pages/permissions/api';
import directory from '@/pages/mail-accounts/style.module.less';
import styles from './style.module.less';

const api = '/api/v1/platform/login-logs';
type LoginResult = 'SUCCESS' | 'FAILURE';
type Entry = {
  id: number;
  loginType: 'ACCOUNT';
  username?: string;
  loginAddress?: string;
  browser?: string;
  result: LoginResult;
  loginDate: string;
};

export default function LoginLogsPage() {
  const { lang } = useContext(GlobalContext);
  const tr = (zh: string, en: string) => (lang === 'en-US' ? en : zh);
  const title = tr('登录日志', 'Login logs');
  const usernameLabel = tr('用户名称', 'Username');
  const addressLabel = tr('登录地址', 'Login address');
  const resultLabel = tr('登录结果', 'Result');
  const { labels: results, options } = useBusinessDictionary<LoginResult>('operation-result', {
    SUCCESS: tr('成功', 'Success'),
    FAILURE: tr('失败', 'Failure'),
  });
  const [keyword, setKeyword] = useState('');
  const [outcome, setOutcome] = useState<LoginResult>();
  const [query, setQuery] = useState<{
    keyword: string;
    result?: LoginResult;
    page: number;
    size: number;
  }>({
    keyword: '',
    page: 0,
    size: 20,
  });
  const [data, setData] = useState<Page<Entry>>();
  const [loading, setLoading] = useState(true);
  const [failure, setFailure] = useState<Failure>();
  const dateFormat = new Intl.DateTimeFormat(lang, {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  });

  useEffect(() => {
    let current = true;
    const params = new URLSearchParams({
      keyword: query.keyword,
      page: String(query.page),
      size: String(query.size),
    });
    if (query.result) params.set('result', query.result);
    setLoading(true);
    setFailure(undefined);
    call<Page<Entry>>(api, '?' + params)
      .then((page) => {
        if (current) setData(page);
      })
      .catch((error) => {
        if (current) setFailure(error);
      })
      .finally(() => {
        if (current) setLoading(false);
      });
    return () => {
      current = false;
    };
  }, [query]);

  const failureMessage =
    failure?.status === 403
      ? tr(
          '没有查看登录日志的权限。',
          'You do not have permission to view login logs.'
        )
      : failure?.message ||
        tr('无法加载登录日志。', 'Could not load login logs.');

  function cell(label: string, value: React.ReactNode) {
    return (
      <span className={styles.cell}>
        <span className={styles.mobileLabel}>{label}</span>
        <span className={styles.value}>{value ?? '—'}</span>
      </span>
    );
  }

  const idLabel = tr('日志编号', 'Log ID');
  const typeLabel = tr('登录类型', 'Login type');
  const browserLabel = tr('浏览器', 'Browser');
  const dateLabel = tr('登录日期', 'Login date');

  return (
    <Card
      className={directory.card}
      title={title}
      extra={
        <Button
          icon={<IconRefresh />}
          aria-label={tr('刷新', 'Refresh')}
          disabled={loading}
          onClick={() => setQuery({ ...query })}
        />
      }
    >
      <form
        className={directory.search}
        role="search"
        aria-label={tr('查询登录日志', 'Search login logs')}
        onSubmit={(event) => {
          event.preventDefault();
          setQuery({
            ...query,
            keyword: keyword.trim(),
            result: outcome,
            page: 0,
          });
        }}
      >
        <label htmlFor="login-log-keyword">{tr('关键词', 'Keyword')}</label>
        <Input
          id="login-log-keyword"
          name="keyword"
          value={keyword}
          onChange={setKeyword}
          maxLength={200}
          allowClear
          placeholder={tr('用户名称或登录地址', 'Username or login address')}
        />
        <label htmlFor="login-log-result">{resultLabel}</label>
        <select
          id="login-log-result"
          className={styles.resultFilter}
          value={outcome ?? ''}
          onChange={(event) =>
            setOutcome((event.currentTarget.value as LoginResult) || undefined)
          }
        >
          <option value="">{tr('全部', 'All')}</option>
          {options.map(({ value, label }) => <option key={value} value={value}>{label}</option>)}
        </select>
        <Button type="primary" htmlType="submit">
          {tr('搜索', 'Search')}
        </Button>
        <Button
          htmlType="button"
          onClick={() => {
            setKeyword('');
            setOutcome(undefined);
            setQuery({ ...query, keyword: '', result: undefined, page: 0 });
          }}
        >
          {tr('重置', 'Reset')}
        </Button>
      </form>
      {failure && (
        <div role="alert">
          <Alert type="error" content={failureMessage} />
        </div>
      )}
      <div
        role="region"
        aria-label={title}
        className={styles.tableRegion}
        tabIndex={0}
      >
        <Table<Entry>
          className={`${directory.table} ${styles.table}`}
          rowKey="id"
          tableLayoutFixed
          loading={loading}
          data={failure ? [] : data?.items || []}
          pagination={{
            current: query.page + 1,
            pageSize: query.size,
            total: failure ? 0 : data?.total ?? 0,
            showTotal: true,
            sizeCanChange: true,
          }}
          onChange={({ current, pageSize }) =>
            setQuery({
              ...query,
              page: pageSize === query.size ? current - 1 : 0,
              size: pageSize,
            })
          }
          columns={[
            {
              title: idLabel,
              dataIndex: 'id',
              align: 'center',
              width: '10%',
              render: (value) => cell(idLabel, value),
            },
            {
              title: typeLabel,
              dataIndex: 'loginType',
              align: 'center',
              width: '13%',
              render: () =>
                cell(
                  typeLabel,
                  <Tag color="blue">{tr('账号登录', 'Account login')}</Tag>
                ),
            },
            {
              title: usernameLabel,
              dataIndex: 'username',
              align: 'center',
              width: '13%',
              render: (value) => cell(usernameLabel, value),
            },
            {
              title: addressLabel,
              dataIndex: 'loginAddress',
              align: 'center',
              width: '16%',
              render: (value) => cell(addressLabel, value),
            },
            {
              title: browserLabel,
              dataIndex: 'browser',
              width: '20%',
              render: (value) =>
                cell(
                  browserLabel,
                  value && (
                    <span className={styles.browser} title={value}>
                      {value}
                    </span>
                  )
                ),
            },
            {
              title: resultLabel,
              dataIndex: 'result',
              align: 'center',
              width: '10%',
              render: (value: LoginResult) =>
                cell(
                  resultLabel,
                  <Tag color={value === 'SUCCESS' ? 'green' : 'red'}>
                    {results[value]}
                  </Tag>
                ),
            },
            {
              title: dateLabel,
              dataIndex: 'loginDate',
              align: 'center',
              width: '18%',
              render: (value) =>
                cell(
                  dateLabel,
                  <time dateTime={value}>
                    {dateFormat.format(new Date(value))}
                  </time>
                ),
            },
          ]}
        />
      </div>
    </Card>
  );
}
