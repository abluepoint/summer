import React, { FormEvent, useCallback, useContext, useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Message, Space, Table, Tag } from '@arco-design/web-react';
import { GlobalContext } from '@/context';
import { call } from '@/pages/permissions/api';
import styles from './connection-role.module.less';

const root = '/api/v1/platform/rathole-connections';

type Role = 'servers' | 'clients';
type Agent = {
  id: string; name: string; version: number; managementUrl: string | null;
  deliveryError: string | null; lastPollAt: string | null;
};
type Server = Agent & {
  listenAddress: string | null; remoteUrl: string | null; enabled: boolean;
};
type State = 'WAITING' | 'PENDING' | 'APPROVED' | 'REJECTED' | 'REVOKED';
type Client = Agent & {
  serverId: string | null; localAddress: string | null; protocol: string | null; state: State;
};
type ServerOption = Pick<Server, 'id' | 'name' | 'remoteUrl' | 'enabled'>;
type Review = {
  id: string; name: string; serverId: string; localAddress: string; protocol: string;
  state: State; expiresAt: string | null; forwardHost: string | null; forwardPort: number | null;
  version: number;
};
type ModalDialog = HTMLDialogElement & { open: boolean; showModal(): void; close(): void };
type Decision = 'APPROVE' | 'REJECT' | 'REVOKE';
type Editor =
  | { type: 'management'; row?: Agent }
  | { type: 'server-forwarding'; row: Server }
  | { type: 'client-forwarding'; row: Client }
  | { type: 'review'; row: Review; decision: Decision }
  | { type: 'reapply'; row: Agent };

export default function ConnectionRolePage({ role }: { role: Role }) {
  const { lang } = useContext(GlobalContext);
  const tr = (zh: string, en: string) => lang === 'en-US' ? en : zh;
  const serverPage = role === 'servers';
  const [servers, setServers] = useState<Server[]>([]);
  const [clients, setClients] = useState<Client[]>([]);
  const [options, setOptions] = useState<ServerOption[]>([]);
  const [reviews, setReviews] = useState<Review[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [editor, setEditor] = useState<Editor | null>(null);
  const [editorError, setEditorError] = useState('');
  const [saving, setSaving] = useState(false);
  const dialog = useRef<ModalDialog>(null);
  const request = useRef(0);

  const refresh = useCallback(async () => {
    const current = ++request.current;
    try {
      if (serverPage) {
        const [rows, requests] = await Promise.all([
          call<Server[]>(root, '/servers'), call<Review[]>(root, '/servers/reviews'),
        ]);
        if (current !== request.current) return;
        setServers(rows);
        setReviews(requests);
      } else {
        const [rows, choices] = await Promise.all([
          call<Client[]>(root, '/clients'), call<ServerOption[]>(root, '/clients/server-options'),
        ]);
        if (current !== request.current) return;
        setClients(rows);
        setOptions(choices);
      }
      setError('');
    } catch (failure) {
      if (current === request.current) setError(failure.message || String(failure));
    } finally {
      if (current === request.current) setLoading(false);
    }
  }, [serverPage]);

  useEffect(() => {
    refresh();
    const timer = window.setInterval(refresh, 8000);
    return () => {
      window.clearInterval(timer);
      request.current++;
    };
  }, [refresh]);

  useEffect(() => {
    const element = dialog.current;
    if (editor && element && !element.open) element.showModal();
  }, [editor]);

  useEffect(() => {
    const element = dialog.current;
    const onCancel = (event: Event) => { if (saving) event.preventDefault(); };
    const onClose = () => setEditor(null);
    element?.addEventListener('cancel', onCancel);
    element?.addEventListener('close', onClose);
    return () => {
      element?.removeEventListener('cancel', onCancel);
      element?.removeEventListener('close', onClose);
    };
  }, [saving]);

  function open(next: Editor) {
    setEditorError('');
    setEditor(next);
  }

  function close() {
    dialog.current?.close();
    setEditor(null);
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (saving || !editor) return;
    const data = new FormData(event.currentTarget);
    const field = (key: string) => String(data.get(key) ?? '').trim();
    const endpoint = '/' + role;
    const rowPath = endpoint + '/' + editor.row?.id;
    setSaving(true);
    setEditorError('');
    try {
      switch (editor.type) {
        case 'management': {
          const password = String(data.get('password') ?? '');
          const body = {
            name: field('name'), managementUrl: field('managementUrl'), ...(password ? { password } : {}),
          };
          if (editor.row) {
            await call(root, rowPath + '/management', 'PUT', { ...body, version: editor.row.version });
          } else {
            await call(root, endpoint + '/management', 'POST', body);
          }
          break;
        }
        case 'server-forwarding':
          await call(root, rowPath + '/forwarding', 'PUT', {
            listenAddress: field('listenAddress'), remoteUrl: field('remoteUrl'),
            enabled: data.has('enabled'), version: editor.row.version,
          });
          break;
        case 'client-forwarding':
          await call(root, rowPath + '/forwarding', 'PUT', {
            serverId: field('serverId'), localAddress: field('localAddress'),
            protocol: field('protocol'), version: editor.row.version,
          });
          break;
        case 'review': {
          const extra = editor.decision === 'APPROVE'
            ? { token: field('pairingCode'), forwardHost: field('forwardHost'), forwardPort: Number(field('forwardPort')) }
            : {};
          await call(root, '/servers/reviews/' + editor.row.id, 'POST',
            { ...extra, version: editor.row.version, decision: editor.decision });
          break;
        }
        case 'reapply':
          await call(root, rowPath + '/forwarding/reapply', 'POST', { version: editor.row.version });
          break;
      }
      close();
      Message.success(tr('已保存', 'Saved'));
      refresh();
    } catch (failure) {
      setEditorError(failure.message || String(failure));
      refresh();
    } finally {
      setSaving(false);
    }
  }

  const serverById = new Map((serverPage ? servers : options).map((row) => [row.id, row]));
  const stateLabels = {
    WAITING: tr('等待客户端同步', 'Awaiting client sync'),
    PENDING: tr('待审核', 'Pending review'),
    APPROVED: tr('已批准', 'Approved'),
    REJECTED: tr('已拒绝', 'Rejected'),
    REVOKED: tr('已撤销', 'Revoked'),
  };
  const decisionLabels = {
    APPROVE: tr('批准', 'Approve'),
    REJECT: tr('拒绝', 'Reject'),
    REVOKE: tr('撤销连接', 'Revoke connection'),
  };
  const date = (value: string | null) => value ? new Date(value).toLocaleString(lang) : '—';
  const deliveryStatus = (row: Agent) => {
    if (!row.managementUrl) return tr('旧版拉取', 'Legacy polling');
    if (row.deliveryError?.startsWith('HTTP_')) return row.deliveryError.replace('_', ' ');
    if (row.deliveryError === 'UNREACHABLE') return tr('接口不可达', 'Endpoint unreachable');
    if (row.deliveryError === 'TIMEOUT') return tr('下发超时', 'Delivery timed out');
    if (row.deliveryError) return tr('下发配置错误', 'Delivery configuration error');
    return row.lastPollAt ? tr('已同步', 'Synced') : tr('待同步', 'Pending sync');
  };
  const serverLabel = (id: string | null) => id ? serverById.get(id)?.name ?? '—' : '—';
  const status = (state: State) => <Tag color={state === 'APPROVED' ? 'green' : state === 'PENDING' ? 'orange' : undefined}>{stateLabels[state]}</Tag>;
  const reapplyLabel = tr('重新申请', 'Apply again');
  const addLabel = serverPage ? tr('新增服务端', 'Add server') : tr('新增客户端', 'Add client');
  const forwardingLabel = tr('转发配置', 'Forwarding configuration');
  const unconfigured = tr('待配置', 'Awaiting configuration');
  const title = !editor ? '' : {
    management: editor.type === 'management' && editor.row ? tr('编辑管理接口', 'Edit management endpoint') : addLabel,
    'server-forwarding': forwardingLabel,
    'client-forwarding': forwardingLabel,
    review: editor.type === 'review' ? decisionLabels[editor.decision] : '',
    reapply: reapplyLabel,
  }[editor.type];

  return (
    <Card title={serverPage ? tr('网络连接服务端', 'Connection servers') : tr('网络连接客户端', 'Connection clients')}
      extra={<Button onClick={refresh}>{tr('刷新', 'Refresh')}</Button>}>
      {error && <Alert type="error" content={error} />}
      <Space direction="vertical" size="large" style={{ width: '100%' }}>
        <div className={styles.sectionHeader}>
          <h2 className={styles.section}>{tr('管理接口配置', 'Management endpoint configuration')}</h2>
          <Button type="primary" onClick={() => open({ type: 'management' })}>{addLabel}</Button>
        </div>
        <Table<Agent> rowKey="id" loading={loading} data={serverPage ? servers : clients} scroll={{ x: 760 }} columns={[
          { title: tr('名称', 'Name'), dataIndex: 'name' },
          { title: tr('管理接口地址', 'Management address'), render: (_, row: Agent) => row.managementUrl ?? '—' },
          { title: tr('配置下发', 'Configuration delivery'), render: (_, row: Agent) => <Space direction="vertical" size="mini">
            <span>{deliveryStatus(row)}</span><small>{date(row.lastPollAt)}</small>
          </Space> },
          { title: tr('操作', 'Actions'), render: (_, row: Agent) => (
            <Button type="text" onClick={() => open({ type: 'management', row })}>{tr('编辑管理接口', 'Edit management endpoint')}</Button>
          ) },
        ]} />

        <h2 className={styles.section}>{forwardingLabel}</h2>
        {serverPage ? <Table rowKey="id" loading={loading} data={servers} scroll={{ x: 760 }} columns={[
          { title: tr('名称', 'Name'), dataIndex: 'name' },
          { title: tr('WebSocket 连接地址', 'WebSocket address'), render: (_, row: Server) => row.remoteUrl ?? '—' },
          { title: tr('监听地址', 'Listen address'), render: (_, row: Server) => row.listenAddress ?? '—' },
          { title: tr('状态', 'Status'), render: (_, row: Server) => row.remoteUrl ? (row.enabled ? tr('启用', 'Enabled') : tr('停用', 'Disabled')) : unconfigured },
          { title: tr('操作', 'Actions'), render: (_, row: Server) => (
            <Button type="text" onClick={() => open({ type: 'server-forwarding', row })}>{tr('编辑转发', 'Edit forwarding')}</Button>
          ) },
        ]} /> : <Table rowKey="id" loading={loading} data={clients} scroll={{ x: 1040 }} columns={[
          { title: tr('名称', 'Name'), dataIndex: 'name' },
          { title: tr('服务端', 'Server'), render: (_, row: Client) => serverLabel(row.serverId) },
          { title: tr('WebSocket 连接地址', 'WebSocket address'), render: (_, row: Client) => row.serverId ? serverById.get(row.serverId)?.remoteUrl ?? '—' : '—' },
          { title: tr('本地目标', 'Local target'), render: (_, row: Client) => row.localAddress ?? '—' },
          { title: tr('协议', 'Protocol'), render: (_, row: Client) => row.protocol?.toUpperCase() ?? '—' },
          { title: tr('状态', 'Status'), render: (_, row: Client) => row.serverId ? status(row.state) : unconfigured },
          { title: tr('操作', 'Actions'), render: (_, row: Client) => <Space>
            <Button type="text" onClick={() => open({ type: 'client-forwarding', row })}>{tr('编辑转发', 'Edit forwarding')}</Button>
            {['REJECTED', 'REVOKED'].includes(row.state) && <Button type="text" onClick={() => open({ type: 'reapply', row })}>{reapplyLabel}</Button>}
          </Space> },
        ]} />}

        {serverPage && <>
          <h2 className={styles.section}>{tr('连接申请与审核', 'Connection requests')}</h2>
          <Table rowKey="id" loading={loading} data={reviews} scroll={{ x: 900 }} columns={[
            { title: tr('客户端', 'Client'), dataIndex: 'name' },
            { title: tr('服务端', 'Server'), render: (_, row: Review) => serverLabel(row.serverId) },
            { title: tr('目标地址', 'Target'), dataIndex: 'localAddress' },
            { title: tr('状态', 'Status'), render: (_, row: Review) => status(row.state) },
            { title: tr('配对码到期', 'Pairing code expires'), render: (_, row: Review) => date(row.expiresAt) },
            { title: tr('转发监听', 'Forward listener'), render: (_, row: Review) => row.forwardPort ? row.forwardHost + ':' + row.forwardPort : '—' },
            { title: tr('操作', 'Actions'), render: (_, row: Review) => <Space>
              {row.state === 'PENDING' && (['APPROVE', 'REJECT'] as const).map((decision) =>
                <Button key={decision} type="text" onClick={() => open({ type: 'review', row, decision })}>{decisionLabels[decision]}</Button>
              )}
              {row.state === 'APPROVED' && <Button type="text" status="danger" onClick={() => open({ type: 'review', row, decision: 'REVOKE' })}>{decisionLabels.REVOKE}</Button>}
            </Space> },
          ]} />
        </>}
      </Space>

      <dialog ref={dialog} className={styles.dialog} aria-labelledby="connection-dialog-title">
        <h1 id="connection-dialog-title">{title}</h1>
        {editorError && <div role="alert"><Alert type="error" content={editorError} /></div>}
        <form onSubmit={submit} method="post" aria-labelledby="connection-dialog-title" className={styles.form}>
          {editor?.type === 'management' && <>
            <div className={styles.field}>
              <label htmlFor="connection-name">{tr('名称', 'Name')}</label>
              <input id="connection-name" name="name" required maxLength={100} defaultValue={editor.row?.name} />
            </div>
            <div className={styles.field}>
              <label htmlFor="connection-management-url">{tr('管理接口地址', 'Management address')}</label>
              <input id="connection-management-url" name="managementUrl" type="url" required maxLength={512}
                autoCapitalize="none" autoCorrect="off" spellCheck={false}
                aria-describedby="connection-management-help" defaultValue={editor.row?.managementUrl ?? ''}
                placeholder={serverPage ? 'http://127.0.0.1:8233' : 'http://127.0.0.1:8234'} />
              <small id="connection-management-help">{tr('填写 Summer 能访问的管理源地址，例如 https://rathole.example.com。', 'Enter an origin reachable by Summer, such as https://rathole.example.com.')}</small>
            </div>
            <div className={styles.field}>
              <label htmlFor="connection-management-password">{tr('管理密码', 'Management password')}</label>
              <input id="connection-management-password" name="password" type="password" autoComplete="new-password"
                required={!editor.row?.managementUrl} minLength={12} maxLength={200}
                aria-describedby="connection-password-help" />
              <small id="connection-password-help">{editor.row?.managementUrl
                ? tr('留空保留当前凭据。更改时请填写 12–200 个字符，并同步更新容器的管理密码。', 'Leave blank to keep the current credential. To change it, enter 12–200 characters and update the container password.')
                : tr('填写 12–200 个字符，并在容器的 RATHOLE_MANAGEMENT_PASSWORD 中设置相同密码。', 'Enter 12–200 characters and set the same password in the container’s RATHOLE_MANAGEMENT_PASSWORD.')}</small>
            </div>
          </>}
          {editor?.type === 'server-forwarding' && <>
            <div className={styles.field}>
              <label htmlFor="connection-listen">{tr('监听地址', 'Listen address')}</label>
              <input id="connection-listen" name="listenAddress" required maxLength={255} defaultValue={editor.row.listenAddress ?? '127.0.0.1:2333'} />
            </div>
            <div className={styles.field}>
              <label htmlFor="connection-remote">{tr('WebSocket 连接地址', 'WebSocket address')}</label>
              <input id="connection-remote" name="remoteUrl" type="url" required maxLength={512} placeholder="wss://tunnel.example.com/rathole" defaultValue={editor.row.remoteUrl ?? ''} />
            </div>
            <div className={styles.check}>
              <input id="connection-enabled" name="enabled" type="checkbox" defaultChecked={editor.row.remoteUrl ? editor.row.enabled : true} />
              <label htmlFor="connection-enabled">{tr('启用服务端', 'Enable server')}</label>
            </div>
          </>}
          {editor?.type === 'client-forwarding' && <>
            <div className={styles.field}>
              <label htmlFor="connection-server">{tr('服务端', 'Server')}</label>
              <select id="connection-server" name="serverId" required defaultValue={editor.row.serverId ?? ''} aria-describedby={options.length ? undefined : 'connection-no-servers'}>
                <option value="" disabled>{tr('请选择服务端', 'Select a server')}</option>
                {options.map((row) => <option key={row.id} value={row.id}>{row.name} · {row.remoteUrl}</option>)}
              </select>
              {!options.length && <small id="connection-no-servers">{tr('请先在网络连接服务端完成转发配置。', 'Configure forwarding on a connection server first.')}</small>}
            </div>
            <div className={styles.field}>
              <label htmlFor="connection-target">{tr('本地目标地址', 'Local target address')}</label>
              <input id="connection-target" name="localAddress" required maxLength={255} placeholder="127.0.0.1:8080" defaultValue={editor.row.localAddress ?? ''} />
            </div>
            <div className={styles.field}>
              <label htmlFor="connection-protocol">{tr('协议', 'Protocol')}</label>
              <select id="connection-protocol" name="protocol" defaultValue={editor.row.protocol ?? 'tcp'}>
                <option value="tcp">TCP</option><option value="udp">UDP</option>
              </select>
            </div>
            {editor.row.state === 'APPROVED' && <p>{tr('更改服务端、目标地址或协议后，客户端会重新提交审核。', 'Changing the server, target or protocol requires a new approval.')}</p>}
          </>}
          {editor?.type === 'review' && <>
            <p>{editor.row.name} · {serverLabel(editor.row.serverId)} · {editor.row.localAddress} ({editor.row.protocol.toUpperCase()})</p>
            {editor.decision === 'APPROVE' && <>
              <div className={styles.field}>
                <label htmlFor="connection-pairing-code">{tr('客户端显示的八位配对码', 'Eight-digit code shown by the client')}</label>
                <input id="connection-pairing-code" name="pairingCode" type="password" inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{8}" maxLength={8} required />
              </div>
              <div className={styles.field}>
                <label htmlFor="connection-forward-host">{tr('转发监听 IP', 'Forward listener IP')}</label>
                <input id="connection-forward-host" name="forwardHost" required maxLength={64} defaultValue="127.0.0.1" />
              </div>
              <div className={styles.field}>
                <label htmlFor="connection-forward-port">{tr('转发端口', 'Forward port')}</label>
                <input id="connection-forward-port" name="forwardPort" required type="number" min={1} max={65535} />
              </div>
            </>}
          </>}
          {editor?.type === 'reapply' && <p>{editor.row.name} · {tr('同步后会生成新的配对码。', 'A new pairing code will be sent on the next sync.')}</p>}
          <div className={styles.actions}>
            <Button disabled={saving} onClick={close}>{tr('取消', 'Cancel')}</Button>
            <Button type="primary" htmlType="submit" loading={saving}>
              {editor?.type === 'review' ? decisionLabels[editor.decision]
                : editor?.type === 'reapply' ? reapplyLabel : tr('保存', 'Save')}
            </Button>
          </div>
        </form>
      </dialog>
    </Card>
  );
}
