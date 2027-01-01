import AppLoading from '@/components/AppLoading';
import { ReturnCode } from '@/utils/returnCodes';
import React, { useContext, useEffect, useRef, useState } from 'react';
import {
  Alert, Button, Card, Dropdown, Form, Input, InputNumber, Menu, Message, Modal, Radio, Space, Table, Typography,
} from '@arco-design/web-react';
import { IconEye, IconEyeInvisible, IconPlus, IconRefresh, IconSettings } from '@arco-design/web-react/icon';
import { useInterfaceOperationGroups } from '@/auth/useInterfaceOperations';
import { GlobalContext } from '@/context';
import { call, Failure, Page } from '@/pages/permissions/api';
import { SendReason, smtpFailure } from './smtpFailure';
import styles from './style.module.less';

const api = '/api/v1/platform/mail-accounts';
const operationGroups = [
  ['mailAccounts.create', 'mailAccounts.edit', 'mailAccounts.delete', 'mailAccounts.sendTest'],
  ['mailAccounts.senderSettings'],
  ['mailAccounts.password'],
];
const editorForm = 'mail-account-editor';
const titleId = 'mail-account-dialog-title';
const transport = {
  ssl: 'SSL',
  starttls: 'STARTTLS',
  none: 'NONE',
};

type Account = {
  id: number;
  email: string;
  username: string;
  smtpHost: string;
  smtpPort: number;
  sslEnabled: boolean;
  starttlsEnabled: boolean;
  remark: string | null;
  version: number;
  passwordConfigured: boolean;
};
type SenderSettings = { displayName: string; version: number };
type AccountPage = Page<Account> & { senderSettings: SenderSettings };
type Editor =
  | { kind: 'form'; account?: Account }
  | { kind: 'delete'; account: Account }
  | { kind: 'password'; account: Account }
  | { kind: 'sendTest'; account: Account }
  | { kind: 'senderSettings'; settings: SenderSettings };
type EditValues = Pick<Account, 'email' | 'username' | 'smtpHost' | 'smtpPort' | 'remark'> & {
  transport: string;
};
type SendResult = { sent: boolean; reason: SendReason | null; smtpCode: number | null };
type AccountFailure = Failure & { violations?: { field: string; message: string }[] };

export default function MailAccountsPage() {
  const { lang } = useContext(GlobalContext);
  const tr = (zh: string, en: string) => lang === 'en-US' ? en : zh;
  const [email, setEmail] = useState('');
  const [query, setQuery] = useState({ email: '', page: 0, size: 20 });
  const [result, setResult] = useState<AccountPage>();
  const passwordActions = result?.items.some(item => typeof item.passwordConfigured === 'boolean');
  const { actions: ops, pending: checking } = useInterfaceOperationGroups(
    { kind: 'PLATFORM' },
    operationGroups
  );
  const canDelete = ops['mailAccounts.delete'];
  const canSetPassword = passwordActions && ops['mailAccounts.password'];
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [editor, setEditor] = useState<Editor>();
  const [saving, setSaving] = useState(false);
  const [editorError, setEditorError] = useState('');
  const [canRefresh, setCanRefresh] = useState(false);
  const [passwordVisible, setPasswordVisible] = useState(false);
  const [sendResult, setSendResult] = useState<SendResult>();
  const trigger = useRef<HTMLElement>();
  const submitting = useRef(false);

  const labels = {
    email: tr('邮箱', 'Email'),
    username: tr('用户名', 'Username'),
    password: tr('密码', 'Password'),
    smtpHost: tr('SMTP 服务器域名', 'SMTP hostname'),
    smtpPort: tr('SMTP 服务器端口', 'SMTP port'),
    sslEnabled: 'SSL',
    starttlsEnabled: 'STARTTLS',
    transport: tr('传输加密', 'Transport security'),
    remark: tr('备注', 'Remarks'),
    recipient: tr('收件邮箱', 'Recipient email'),
    displayName: tr('发件人名称', 'Sender name'),
  };
  const account = editor?.kind === 'form' ? editor.account : undefined;
  const deleting = editor?.kind === 'delete';
  const testing = editor?.kind === 'sendTest';
  const sent = testing && sendResult?.sent;

  useEffect(() => {
    let current = true;
    setLoading(true);
    setError('');
    const params = new URLSearchParams({
      email: query.email, page: String(query.page), size: String(query.size),
    });
    call<AccountPage>(api, '?' + params).then((page) => {
      if (!current) return;
      const lastPage = Math.max(0, Math.ceil(page.total / page.size) - 1);
      if (query.page > lastPage) setQuery({ ...query, page: lastPage });
      else setResult(page);
    }).catch((failure: Failure) => {
      if (current) setError(failure.message || String(failure));
    }).finally(() => {
      if (current) setLoading(false);
    });
    return () => { current = false; };
  }, [query]);

  function filter(value: string) {
    setQuery({ ...query, email: value.trim(), page: 0 });
  }

  function refresh() {
    setQuery({ ...query });
  }

  function open(next: Editor, element: HTMLElement) {
    trigger.current = element;
    setCanRefresh(false);
    setEditorError('');
    setSendResult(undefined);
    setPasswordVisible(false);
    setEditor(next);
  }

  function reportFailure(failure: AccountFailure) {
    if (failure.status === 403) return tr('没有执行此操作的权限。', 'You do not have permission for this operation.');
    if (failure.code === ReturnCode.MAIL_ACCOUNT_STALE) return tr(
      '邮箱账号已变更，请关闭弹窗并刷新列表后重试。',
      'The mail account has changed. Close the dialog and refresh the list to try again.'
    );
    if (failure.code === ReturnCode.MAIL_ACCOUNT_IN_USE) return tr(
      '该邮箱账号仍被邮件模板使用。请先修改模板所用账号或删除相关模板。',
      'This account is used by a mail template. Change the template account or delete the template first.'
    );
    if (failure.code === ReturnCode.MAIL_ACCOUNT_SENDER_SETTINGS_STALE) return tr(
      '发件人设置已变更，请关闭弹窗并刷新列表后重试。',
      'The sender settings have changed. Close the dialog and refresh the list to try again.'
    );
    if (failure.code === ReturnCode.MAIL_ACCOUNT_TLS_CONFLICT) return tr(
      'SSL 和 STARTTLS 只能开启一项。', 'Enable either SSL or STARTTLS.'
    );
    const violations = failure.violations?.map(({ field, message }) =>
      `${labels[field as keyof typeof labels] || field} · ${message}`
    );
    return violations?.length ? violations.join('；') : failure.message || String(failure);
  }

  function close() {
    if (!submitting.current) setEditor(undefined);
  }

  async function perform(action: () => Promise<void>) {
    if (submitting.current) return;
    submitting.current = true;
    setSaving(true);
    setCanRefresh(false);
    setEditorError('');
    try {
      await action();
    } catch (failure) {
      setCanRefresh(['REFRESH', 'RETRY_LATER'].includes((failure as Failure)?.recoveryAction));
      setEditorError(reportFailure(failure as AccountFailure));
    } finally {
      submitting.current = false;
      setSaving(false);
    }
  }

  function save(values: EditValues) {
    void perform(async () => {
      const fields = {
        email: values.email.trim(),
        username: values.username.trim(),
        smtpHost: values.smtpHost.trim(),
        smtpPort: values.smtpPort,
        sslEnabled: values.transport === transport.ssl,
        starttlsEnabled: values.transport === transport.starttls,
        remark: values.remark || '',
      };
      if (account) await call(api, '/' + account.id, 'PUT', { ...fields, version: account.version });
      else await call(api, '', 'POST', fields);
      setEditor(undefined);
      Message.success(tr('已保存邮箱账号', 'Mail account saved'));
      refresh();
    });
  }

  function remove() {
    if (editor?.kind !== 'delete') return;
    void perform(async () => {
      const { id, version } = editor.account;
      await call(api, `/${id}?version=${version}`, 'DELETE');
      setEditor(undefined);
      Message.success(tr('已删除邮箱账号', 'Mail accounts deleted'));
      refresh();
    });
  }

  function savePassword({ password }: { password: string }) {
    if (editor?.kind !== 'password') return;
    void perform(async () => {
      const { id, version } = editor.account;
      await call(api, '/' + id + '/password', 'PUT', { password, version });
      setEditor(undefined);
      Message.success(tr('已保存邮箱密码', 'Mail password saved'));
      refresh();
    });
  }

  function sendTest({ recipient }: { recipient: string }) {
    if (editor?.kind !== 'sendTest' || sendResult?.sent) return;
    void perform(async () => {
      setSendResult(undefined);
      const { id, version } = editor.account;
      const result = await call<SendResult>(api, '/' + id + '/send-test', 'POST', {
        recipient: recipient.trim(), version,
      });
      setSendResult(result);
    });
  }

  function saveSenderSettings({ displayName }: { displayName?: string }) {
    if (editor?.kind !== 'senderSettings') return;
    void perform(async () => {
      const senderSettings = await call<SenderSettings>(api, '/sender-settings', 'PUT', {
        displayName: displayName?.trim() ?? '', version: editor.settings.version,
      });
      setResult(current => current && { ...current, senderSettings });
      setEditor(undefined);
      Message.success(tr('已保存发件人名称', 'Sender name saved'));
    });
  }


  const sendLabel = tr('发送测试邮件', 'Send test email');
  const passwordLabel = (row: Account) => row.passwordConfigured
    ? tr('修改密码', 'Change password') : tr('设置密码', 'Set password');
  const senderSettingsLabel = tr('发件人设置', 'Sender settings');
  const senderSettings = result?.senderSettings;
  const displayName = senderSettings?.displayName;
  const title = deleting
    ? tr('删除邮箱账号', 'Delete mail accounts')
    : testing ? sendLabel : editor?.kind === 'senderSettings' ? senderSettingsLabel
      : editor?.kind === 'password' ? passwordLabel(editor.account)
        : account ? tr('修改邮箱账号', 'Edit mail account') : tr('新增邮箱账号', 'Add mail account');
  const hasRowActions = ops['mailAccounts.edit'] || ops['mailAccounts.sendTest'] || canDelete || canSetPassword;
  const required = { required: true, message: tr('请填写此字段。', 'Complete this field.') };
  const emailRules = [required, { type: 'email' as const, message: tr('请输入有效的邮箱地址。', 'Enter a valid email address.') }];

  if (checking || (loading && !result)) return <AppLoading fullScreen={false} />;
  return (
    <Card
      className={styles.card}
      title={tr('邮箱账号列表', 'Mail accounts')}
      extra={<Space wrap size={['small', 0]}>
        {ops['mailAccounts.create'] && <Button type="primary" icon={<IconPlus />}
          onClick={(event) => open({ kind: 'form' }, event.currentTarget as HTMLButtonElement)}>
          {tr('新增邮箱账号', 'Add mail account')}
        </Button>}
        <Button icon={<IconRefresh />} aria-label={tr('刷新', 'Refresh')} onClick={refresh} disabled={loading} />
        {ops['mailAccounts.senderSettings'] && senderSettings && (
          <Button icon={<IconSettings />} disabled={loading}
            onClick={(event) => open({ kind: 'senderSettings', settings: senderSettings }, event.currentTarget as HTMLButtonElement)}>
            {senderSettingsLabel}
          </Button>
        )}
      </Space>}
    >
      <form className={styles.search} role="search" action={api} method="get" aria-label={tr('搜索邮箱账号', 'Search mail accounts')}
        onSubmit={(event) => { event.preventDefault(); filter(email); }}>
        <label htmlFor="mail-account-search">{labels.email}</label>
        <Input id="mail-account-search" name="email" value={email} onChange={setEmail} allowClear maxLength={254}
          placeholder={tr('请输入邮箱', 'Enter an email address')} />
        <Button type="primary" htmlType="submit">{tr('搜索', 'Search')}</Button>
        <Button htmlType="button" onClick={() => { setEmail(''); filter(''); }}>{tr('重置', 'Reset')}</Button>
      </form>
      {error && <div role="alert"><Alert type="error" content={error} /></div>}
      <Table<Account>
        className={styles.table}
        rowKey="id" data={result?.items || []} loading={loading} tableLayoutFixed
        pagination={{ current: query.page + 1, pageSize: query.size, total: result?.total ?? 0, showTotal: true, sizeCanChange: true }}
        onChange={({ current, pageSize }) => setQuery({ ...query, page: current - 1, size: pageSize })}
        columns={[
          { title: labels.email, dataIndex: 'email', ellipsis: true,
            render: (email: string) => <span title={email}>{email}</span> },
          { title: tr('SMTP 服务器', 'SMTP server'), dataIndex: 'smtpHost',
            width: hasRowActions ? '28%' : '45%', ellipsis: true, render: (_: unknown, row: Account) => {
              const address = `${row.smtpHost}:${row.smtpPort}`;
              return <span title={address}>{address}</span>;
            } },
          ...(hasRowActions ? [{
            title: tr('操作', 'Actions'), width: '38%', align: 'right' as const, render: (_: unknown, row: Account) => (
              <div className={styles.rowActions}>
                {ops['mailAccounts.edit'] && <Button size="small" type="text" disabled={loading}
                  aria-label={`${tr('修改', 'Edit')} ${row.email}`}
                  onClick={(event) => open({ kind: 'form', account: row }, event.currentTarget as HTMLButtonElement)}>
                  {tr('修改', 'Edit')}
                </Button>}
                {ops['mailAccounts.sendTest'] && <Button size="small" type="text" disabled={loading}
                  aria-label={`${sendLabel} ${row.email}`}
                  onClick={(event) => open({ kind: 'sendTest', account: row }, event.currentTarget as HTMLButtonElement)}>
                  {sendLabel}
                </Button>}
                {(canSetPassword || canDelete) && (
                  <AccountActionMenu account={row} disabled={loading} label={tr('更多', 'More')}
                    passwordLabel={canSetPassword ? passwordLabel(row) : undefined}
                    deleteLabel={canDelete ? tr('删除', 'Delete') : undefined}
                    onSelect={(kind, element) => open({ kind, account: row }, element)} />
                )}
              </div>
            ),
          }] : []),
        ]}
      />
      <Modal
        visible={!!editor}
        title={<span id={titleId}>{title}</span>}
        style={{ width: 'min(540px, calc(100vw - 32px))' }}
        maskClosable={false} escToExit={!saving} closable={!saving}
        focusLock autoFocus unmountOnExit
        onCancel={close} afterClose={() => trigger.current?.focus()}
        confirmLoading={saving}
        cancelText={tr('取消', 'Cancel')}
        cancelButtonProps={{ disabled: saving, autoFocus: deleting }}
        okText={sent ? tr('关闭', 'Close') : testing ? tr('发送', 'Send') : deleting ? tr('确认删除', 'Delete') : tr('保存', 'Save')}
        okButtonProps={deleting ? { status: 'danger', disabled: saving } : sent ? {} : {
          form: editorForm, htmlType: 'submit', disabled: saving,
        }}
        onOk={deleting ? remove : sent ? close : undefined}
        footer={sent ? (_, ok) => ok : undefined}
      >
        {editor?.kind === 'delete' && (
          <Typography.Paragraph className={styles.sender}>
            {tr(`确定删除邮箱账号 ${editor.account.email}？`, `Delete mail account ${editor.account.email}?`)}
          </Typography.Paragraph>
        )}
        {editor?.kind === 'password' && (
          <Form key="password" id={editorForm} layout="vertical" method="post"
            action={api + '/' + editor.account.id + '/password'} aria-labelledby={titleId}
            aria-busy={saving} disabled={saving} validateTrigger="onBlur" onSubmit={savePassword}>
            <Form.Item label={labels.email}>
              <Typography.Text className={styles.sender}>{editor.account.email}</Typography.Text>
            </Form.Item>
            <Form.Item field="password" label={labels.password} rules={[required]}
              extra={<span id="mail-account-password-hint">
                {tr('请输入 SMTP 密码或邮箱服务商生成的授权码。', 'Enter the SMTP password or the app password issued by your provider.')}
              </span>}>
              <Input.Password name="password" autoComplete="new-password" maxLength={1024} required autoFocus
                visibility={passwordVisible} visibilityToggle={false} aria-describedby="mail-account-password-hint"
                suffix={<Button type="text" size="mini" htmlType="button"
                  aria-label={tr('显示密码', 'Show password')} aria-pressed={passwordVisible}
                  icon={passwordVisible ? <IconEyeInvisible /> : <IconEye />}
                  onClick={() => setPasswordVisible(!passwordVisible)} />} />
            </Form.Item>
          </Form>
        )}
        {editor?.kind === 'sendTest' && (
          <Form key="send-test" id={editorForm} layout="vertical" method="post"
            action={api + '/' + editor.account.id + '/send-test'} aria-labelledby={titleId}
            aria-busy={saving} disabled={saving || !!sent} validateTrigger="onBlur" onSubmit={sendTest}>
            <Form.Item label={tr('发件邮箱', 'Sender email')}>
              <Typography.Text className={styles.sender}>
                {displayName ? `${displayName} <${editor.account.email}>` : editor.account.email}
              </Typography.Text>
            </Form.Item>
            <Form.Item field="recipient" label={labels.recipient} rules={emailRules}>
              <Input name="recipient" type="email" autoComplete="email" autoCapitalize="none" spellCheck={false}
                required maxLength={254} autoFocus onChange={() => {
                  setSendResult(undefined);
                  setCanRefresh(false);
                  setEditorError('');
                }} />
            </Form.Item>
          </Form>
        )}
        {editor?.kind === 'senderSettings' && (
          <Form key="sender-settings" id={editorForm} layout="vertical" method="post"
            action={api + '/sender-settings'} aria-labelledby={titleId} aria-busy={saving}
            disabled={saving} initialValues={{ displayName: editor.settings.displayName }}
            onSubmit={saveSenderSettings}>
            <Form.Item field="displayName" label={labels.displayName}
              extra={tr('此名称适用于所有邮箱账号，留空时显示发件邮箱地址。',
                'This name applies to all mail accounts. Leave it blank to show the sender email address.')}>
              <Input name="displayName" placeholder={tr('例如 Abluepoint', 'For example, Abluepoint')}
                maxLength={100} autoFocus />
            </Form.Item>
          </Form>
        )}
        {editor?.kind === 'form' && (
          <Form key={account?.id ?? 'create'} id={editorForm} layout="vertical" method="post"
            action={api + (account ? '/' + account.id : '')} aria-labelledby={titleId}
            aria-busy={saving} validateTrigger="onBlur" scrollToFirstError disabled={saving}
            initialValues={{
              ...account,
              smtpPort: account?.smtpPort ?? 465,
              transport: !account || account.sslEnabled ? transport.ssl
                : account.starttlsEnabled ? transport.starttls : transport.none,
            }}
            onSubmit={save}>
            <Form.Item field="email" label={labels.email} rules={emailRules}>
              <Input name="email" type="email" autoComplete="off" maxLength={254} required autoFocus />
            </Form.Item>
            <Form.Item field="username" label={labels.username} rules={[required]}>
              <Input name="username" autoComplete="off" maxLength={255} required />
            </Form.Item>
            <Form.Item field="smtpHost" label={labels.smtpHost} rules={[required]}>
              <Input name="smtpHost" required maxLength={253} placeholder="smtp.example.com" />
            </Form.Item>
            <Form.Item field="smtpPort" label={labels.smtpPort} rules={[required]}>
              <InputNumber name="smtpPort" min={1} max={65535} precision={0} step={1} required />
            </Form.Item>
            <Form.Item field="transport" label={<span id="mail-account-transport">{labels.transport}</span>} rules={[required]}>
              <Radio.Group name="transport" aria-labelledby="mail-account-transport"
                options={[transport.ssl, transport.starttls, { value: transport.none, label: tr('不加密', 'No encryption') }]} />
            </Form.Item>
            <Form.Item field="remark" label={labels.remark}>
              <Input.TextArea name="remark" rows={2} maxLength={500} />
            </Form.Item>
          </Form>
        )}
        {editorError && <div role="alert"><Alert type="error" action={canRefresh && (
            <Button size="small" loading={loading} onClick={() => refresh()}>{tr('刷新列表', 'Refresh list')}</Button>
          )} content={editorError} /></div>}
        <div role="status">
          {testing && sendResult && <Alert type={sendResult.sent ? 'success' : 'error'}
            title={sendResult.sent ? tr('测试邮件已发送', 'Test email sent') : tr('测试邮件发送失败', 'Test email failed')}
            content={sendResult.sent
              ? tr('SMTP 服务器已接受邮件，请查看收件箱。', 'The SMTP server accepted the message. Check the recipient inbox.')
              : smtpFailure(sendResult.reason, sendResult.smtpCode, tr)} />}
        </div>
      </Modal>
    </Card>
  );
}

function AccountActionMenu({
  account, disabled, label, passwordLabel, deleteLabel, onSelect,
}: {
  account: Account;
  disabled: boolean;
  label: string;
  passwordLabel?: string;
  deleteLabel?: string;
  onSelect: (kind: 'password' | 'delete', element: HTMLElement) => void;
}) {
  const [visible, setVisible] = useState(false);
  const buttonId = `mail-account-more-${account.id}`;
  const menuId = `${buttonId}-menu`;
  const focusFirst = () => document.getElementById(menuId)
    ?.querySelector<HTMLElement>('[role="menuitem"]')?.focus({ preventScroll: true });

  function handleMenuKey(event: React.KeyboardEvent<HTMLDivElement>) {
    if (event.key === 'Escape' || event.key === 'Tab') {
      document.getElementById(buttonId)?.focus({ preventScroll: true });
      setVisible(false);
      if (event.key === 'Escape') {
        event.preventDefault();
        event.stopPropagation();
      }
    } else if (event.key === ' ' && event.target instanceof HTMLElement) {
      event.preventDefault();
      event.target.click();
    } else if (['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) {
      const items = Array.from(event.currentTarget.querySelectorAll<HTMLElement>('[role="menuitem"]'));
      const index = items.findIndex(item => item === document.activeElement);
      const offset = event.key === 'ArrowUp' ? -1 : 1;
      const next = event.key === 'Home' ? 0 : event.key === 'End' ? items.length - 1
        : (index + offset + items.length) % items.length;
      event.preventDefault();
      items[next]?.focus({ preventScroll: true });
    }
  }

  return (
    <Dropdown trigger="click" position="br" disabled={disabled} unmountOnExit
      triggerProps={{ escToClose: true }}
      popupVisible={visible} onVisibleChange={setVisible}
      droplist={
        <Menu id={menuId} aria-labelledby={buttonId} onKeyDown={handleMenuKey}
          onClickMenuItem={(key) => {
            const button = document.getElementById(buttonId);
            if (button && (key === 'password' || key === 'delete')) onSelect(key, button);
          }}>
          {passwordLabel && <Menu.Item key="password" tabIndex={-1}>{passwordLabel}</Menu.Item>}
          {deleteLabel && <Menu.Item key="delete" tabIndex={-1}>
            <Typography.Text type="error">{deleteLabel}</Typography.Text>
          </Menu.Item>}
        </Menu>
      }>
      <Button id={buttonId} size="small" type="text" aria-label={`${label} ${account.email}`}
        aria-haspopup="menu" aria-expanded={visible} aria-controls={visible ? menuId : undefined}
        onClick={(event) => {
          if (!visible && (event as MouseEvent).detail === 0) requestAnimationFrame(focusFirst);
        }}
        onKeyDown={(event) => {
          if (event.key === 'ArrowDown') {
            event.preventDefault();
            if (visible) focusFirst();
            else event.currentTarget.click();
          } else if (event.key === 'Tab' && visible) {
            setVisible(false);
          }
        }}>
        {label}
      </Button>
    </Dropdown>
  );
}
