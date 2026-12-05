import React, { FormEvent, ReactNode, useCallback, useContext, useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Message, Space, Table, Tag } from '@arco-design/web-react';
import { GlobalContext } from '@/context';
import { call } from '@/pages/permissions/api';
import styles from './connection-role.module.less';

const root = '/api/v1/platform/rathole-connections';
type Role = 'servers' | 'clients';
type ModalDialog = HTMLDialogElement & { open: boolean; showModal(): void; close(): void };
type Agent = {
  id: string; name: string; version: number; managementUrl: string | null;
  deliveryError: string | null; lastPollAt: string | null;
};
type Server = Agent & { listenAddress: string | null; remoteUrl: string | null; enabled: boolean };
type State = 'WAITING' | 'PENDING' | 'APPROVED' | 'REJECTED' | 'REVOKED' | 'EXPIRED' | 'DISABLED' | 'DELETED';
type Client = Agent & {
  serverId: string | null; remoteUrl: string | null; pairName: string | null;
  purpose: string | null; pairEnabled: boolean; state: State;
};
type ServerOption = Pick<Server, 'id' | 'name' | 'remoteUrl' | 'enabled'>;
type Review = { id: string; name: string; serverId: string; purpose: string | null; state: State; version: number };
type Forward = {
  id: string; ownerId: string; pairId: string; name: string; address: string; protocol: string; version: number;
};
type Editor =
  | { type: 'management'; row?: Agent }
  | { type: 'transport'; row: Server }
  | { type: 'pair'; row: Client }
  | { type: 'forward'; row?: Forward }
  | { type: 'confirm'; title: string; name: string; detail?: string; danger?: boolean; run: () => Promise<unknown> };

const withVersion = (path: string, version: number) => path + '?version=' + version;

function Field({ label, children }: { label: string; children: ReactNode }) {
  return <label className={styles.field}>{label}{children}</label>;
}

export default function ConnectionRolePage({ role }: { role: Role }) {
  const { lang } = useContext(GlobalContext);
  const tr = (zh: string, en: string) => lang === 'en-US' ? en : zh;
  const serverPage = role === 'servers';
  const endpoint = '/' + role;
  const [servers, setServers] = useState<Server[]>([]);
  const [clients, setClients] = useState<Client[]>([]);
  const [options, setOptions] = useState<ServerOption[]>([]);
  const [reviews, setReviews] = useState<Review[]>([]);
  const [forwards, setForwards] = useState<Forward[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [editor, setEditor] = useState<Editor | null>(null);
  const [editorError, setEditorError] = useState('');
  const [clientServer, setClientServer] = useState('remote');
  const [forwardOwner, setForwardOwner] = useState('');
  const [password, setPassword] = useState('');
  const [passwordLoading, setPasswordLoading] = useState(false);
  const [passwordChanged, setPasswordChanged] = useState(false);
  const [saving, setSaving] = useState(false);
  const dialog = useRef<ModalDialog>(null);
  const cancelButton = useRef<HTMLButtonElement>(null);
  const request = useRef(0);
  const passwordRequest = useRef(0);
  const agents: Agent[] = serverPage ? servers : clients;
  const labels = {
    management: tr('管理接口', 'Management endpoints'),
    pairs: tr('配对管理', 'Pairings'),
    forwards: tr('转发规则', 'Forwarding rules'),
    transport: tr('WebSocket 监听', 'WebSocket listeners'),
    name: tr('名称', 'Name'),
    clientName: tr('客户端名称', 'Client name'),
    purpose: tr('用途', 'Purpose'),
    state: tr('状态', 'Status'),
    action: tr('操作', 'Actions'),
    address: tr('管理接口地址', 'Management address'),
    password: tr('管理密码', 'Management password'),
    server: tr('服务端', 'Server'),
    client: tr('客户端', 'Client'),
    remote: tr('WebSocket 地址', 'WebSocket URL'),
    listener: tr('监听地址', 'Listener address'),
    target: tr('目标地址', 'Target address'),
    service: tr('规则名称', 'Rule name'),
    protocol: tr('协议', 'Protocol'),
    add: tr('新增', 'Add'),
    edit: tr('编辑', 'Edit'),
    remove: tr('删除', 'Delete'),
    enable: tr('启用', 'Enable'),
    disable: tr('禁用', 'Disable'),
    approve: tr('批准', 'Approve'),
    reject: tr('拒绝', 'Reject'),
    apply: tr('发起配对', 'Request pairing'),
    reapply: tr('重新申请', 'Request again'),
  };

  const refresh = useCallback(async () => {
    const current = ++request.current;
    try {
      if (role === 'servers') {
        const [rows, requests, rules] = await Promise.all([
          call<Server[]>(root, '/servers'), call<Review[]>(root, '/servers/reviews'),
          call<Forward[]>(root, '/servers/forwards'),
        ]);
        if (current !== request.current) return;
        setServers(rows);
        setReviews(requests);
        setForwards(rules);
      } else {
        const [rows, choices, rules] = await Promise.all([
          call<Client[]>(root, '/clients'), call<ServerOption[]>(root, '/clients/server-options'),
          call<Forward[]>(root, '/clients/forwards'),
        ]);
        if (current !== request.current) return;
        setClients(rows);
        setOptions(choices);
        setForwards(rules);
      }
      setError('');
    } catch (failure) {
      if (current === request.current) setError(failure.message || String(failure));
    } finally {
      if (current === request.current) setLoading(false);
    }
  }, [role]);

  useEffect(() => {
    refresh();
    const timer = window.setInterval(refresh, 8000);
    const invalidate = () => {
      request.current++;
      passwordRequest.current++;
    };
    return () => {
      window.clearInterval(timer);
      invalidate();
    };
  }, [refresh]);

  useEffect(() => {
    const element = dialog.current;
    if (editor && element && !element.open) {
      element.showModal();
      if (editor.type === 'confirm') cancelButton.current?.focus();
    }
  }, [editor]);

  useEffect(() => {
    const element = dialog.current;
    const onCancel = (event: Event) => { if (saving) event.preventDefault(); };
    const onClose = () => {
      passwordRequest.current++;
      setPassword('');
      setEditor(null);
    };
    element?.addEventListener('cancel', onCancel);
    element?.addEventListener('close', onClose);
    return () => {
      element?.removeEventListener('cancel', onCancel);
      element?.removeEventListener('close', onClose);
    };
  }, [saving]);

  function open(next: Editor) {
    const current = ++passwordRequest.current;
    setEditorError('');
    setPassword('');
    setPasswordLoading(false);
    setPasswordChanged(false);
    if (next.type === 'pair') setClientServer('remote');
    if (next.type === 'forward') setForwardOwner(next.row?.ownerId ?? '');
    if (next.type === 'management' && next.row) {
      setPasswordLoading(true);
      call<{ password: string | null }>(root, endpoint + '/' + next.row.id + '/management/password', 'POST')
        .then((result) => { if (current === passwordRequest.current) setPassword(result.password ?? ''); })
        .catch((failure) => { if (current === passwordRequest.current) setEditorError(failure.message || String(failure)); })
        .finally(() => { if (current === passwordRequest.current) setPasswordLoading(false); });
    }
    setEditor(next);
  }

  function confirm(title: string, name: string, run: () => Promise<unknown>, danger = false, detail?: string) {
    open({ type: 'confirm', title, name, run, danger, detail });
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!editor || saving || passwordLoading) return;
    const data = new FormData(event.currentTarget);
    const field = (key: string) => String(data.get(key) ?? '').trim();
    setSaving(true);
    setEditorError('');
    try {
      switch (editor.type) {
        case 'management': {
          const name = field('name');
          const managementUrl = field('managementUrl');
          const credential = password && (!editor.row || passwordChanged) ? { password } : {};
          if (editor.row) {
            await call(root, endpoint + '/' + editor.row.id + '/management', 'PUT',
              { name, managementUrl, ...credential, version: editor.row.version });
          } else {
            await call(root, endpoint + '/management', 'POST', { name, managementUrl, ...credential });
          }
          break;
        }
        case 'transport':
          await call(root, endpoint + '/' + editor.row.id + '/forwarding', 'PUT', {
            version: editor.row.version, listenAddress: field('listenAddress'), remoteUrl: field('remoteUrl'),
            enabled: data.has('enabled'),
          });
          break;
        case 'pair':
          await call(root, '/clients/' + editor.row.id + '/pairing', 'POST', {
            version: editor.row.version, name: field('name'), purpose: field('purpose'),
            ...(clientServer === 'remote' ? { remoteUrl: field('remoteUrl') } : { serverId: clientServer }),
          });
          break;
        case 'forward': {
          const path = endpoint + '/' + forwardOwner + '/forwards';
          const body = {
            name: field('name'), protocol: field('protocol'), address: field('address'),
            ...(serverPage ? { pairId: field('pairId') } : {}),
          };
          if (editor.row) await call(root, path + '/' + editor.row.id, 'PUT', { ...body, version: editor.row.version });
          else await call(root, path, 'POST', body);
          break;
        }
        case 'confirm':
          await editor.run();
          break;
      }
      Message.success(tr('已保存', 'Saved'));
      dialog.current?.close();
      await refresh();
    } catch (failure) {
      setEditorError(failure.message || String(failure));
    } finally {
      setSaving(false);
    }
  }

  const stateLabels: Record<State, string> = {
    WAITING: tr('等待提交', 'Waiting to submit'), PENDING: tr('待审核', 'Pending review'),
    APPROVED: tr('已配对', 'Paired'), REJECTED: tr('已拒绝', 'Rejected'), REVOKED: tr('已撤销', 'Revoked'),
    EXPIRED: tr('已过期', 'Expired'), DISABLED: tr('已禁用', 'Disabled'), DELETED: tr('已删除', 'Deleted'),
  };
  const status = (state: State) =>
    <Tag color={state === 'APPROVED' ? 'green' : state === 'PENDING' ? 'orange' : undefined}>{stateLabels[state]}</Tag>;
  const agentName = (id: string) => agents.find((row) => row.id === id)?.name ?? '—';
  const serverName = (id: string | null) => options.find((row) => row.id === id)?.name ?? '—';
  const delivery = (row: Agent) => {
    if (!row.managementUrl) return tr('旧版拉取', 'Legacy polling');
    if (row.deliveryError) return row.deliveryError;
    return row.lastPollAt ? tr('已同步', 'Synchronized') : tr('等待同步', 'Awaiting sync');
  };
  const action = (text: string, onClick: () => void, danger = false) =>
    <Button type="text" status={danger ? 'danger' : undefined} onClick={onClick}>{text}</Button>;
  const heading = (title: string, extra?: ReactNode) => <div className={styles.sectionHeader}>
    <h2 className={styles.section}>{title}</h2>{extra}
  </div>;
  const manageAgent = (row: Agent) => <Space>
    {action(labels.edit, () => open({ type: 'management', row }))}
    {action(labels.remove, () => confirm(labels.remove, row.name,
      () => call(root, withVersion(endpoint + '/' + row.id + '/management', row.version), 'DELETE'),
      true, tr('此操作会停止该实例的转发并删除其转发规则。', 'This stops forwarding and removes the instance’s forwarding rules.')), true)}
  </Space>;
  const changeReview = (row: Review, label: string, decision: string, danger = false) =>
    action(label, () => confirm(label, row.name, () => call(root, '/servers/reviews/' + row.id, 'POST',
      { decision, version: row.version }), danger), danger);
  const changePair = (row: Client, label: string, decision: string, danger = false) =>
    action(label, () => confirm(label, row.pairName ?? row.name, () => call(root, '/clients/' + row.id + '/pairing', 'PUT',
      { decision, version: row.version }), danger), danger);
  const ownerReviews = reviews.filter((row) => row.serverId === forwardOwner);
  const editorTitle = editor?.type === 'confirm' ? editor.title : editor?.type === 'pair' ? labels.apply :
    editor?.type === 'forward' ? labels.forwards : editor?.type === 'transport' ? labels.transport : labels.management;

  return (
    <Space direction="vertical" size={16} style={{ display: 'flex' }}>
      {error && <Alert type="error" content={error} />}
      <Card>
        {heading(labels.management, <Button type="primary" onClick={() => open({ type: 'management' })}>{labels.add}</Button>)}
        <Table<Agent> rowKey="id" loading={loading} data={agents} scroll={{ x: 660 }} columns={[
          { title: labels.name, dataIndex: 'name' },
          { title: labels.address, render: (_, row) => row.managementUrl ?? '—' },
          { title: labels.state, render: (_, row) => delivery(row) },
          { title: labels.action, render: (_, row) => manageAgent(row) },
        ]} />
      </Card>
      <Card>
        {heading(labels.pairs)}
        {serverPage ? <Table<Review> rowKey="id" loading={loading} data={reviews} scroll={{ x: 840 }} columns={[
          { title: labels.clientName, dataIndex: 'name' },
          { title: labels.purpose, render: (_, row) => row.purpose ?? '—' },
          { title: labels.server, render: (_, row) => agentName(row.serverId) },
          { title: labels.state, render: (_, row) => status(row.state) },
          { title: labels.action, render: (_, row) => <Space>
            {row.state === 'PENDING' && <>
              {changeReview(row, labels.approve, 'APPROVE')}
              {changeReview(row, labels.reject, 'REJECT')}
            </>}
            {row.state === 'APPROVED' && changeReview(row, labels.disable, 'DISABLE')}
            {row.state === 'DISABLED' && changeReview(row, labels.enable, 'ENABLE')}
            {changeReview(row, labels.remove, 'DELETE', true)}
          </Space> },
        ]} /> : <Table<Client> rowKey="id" loading={loading} data={clients} scroll={{ x: 920 }} columns={[
          { title: labels.clientName, render: (_, row) => row.pairName ?? row.name },
          { title: labels.server, render: (_, row) => row.remoteUrl ?? serverName(row.serverId) },
          { title: labels.purpose, render: (_, row) => row.purpose ?? '—' },
          { title: labels.state, render: (_, row) => row.serverId || row.remoteUrl ?
            status(row.pairEnabled ? row.state : 'DISABLED') : '—' },
          { title: labels.action, render: (_, row) => row.serverId || row.remoteUrl ? <Space>
            {row.pairEnabled ? changePair(row, labels.disable, 'DISABLE') : changePair(row, labels.enable, 'ENABLE')}
            {['REJECTED', 'REVOKED', 'EXPIRED', 'DELETED'].includes(row.state) &&
              action(labels.reapply, () => confirm(labels.reapply, row.pairName ?? row.name,
                () => call(root, '/clients/' + row.id + '/pairing/reapply', 'POST', { version: row.version })))}
            {changePair(row, labels.remove, 'DELETE', true)}
          </Space> : action(labels.apply, () => open({ type: 'pair', row })) },
        ]} />}
      </Card>
      {serverPage && <Card>
        {heading(labels.transport)}
        <Table<Server> rowKey="id" loading={loading} data={servers} scroll={{ x: 720 }} columns={[
          { title: labels.server, dataIndex: 'name' },
          { title: labels.listener, render: (_, row) => row.listenAddress ?? '—' },
          { title: labels.remote, render: (_, row) => row.remoteUrl ?? '—' },
          { title: labels.state, render: (_, row) => row.remoteUrl ? (row.enabled ? tr('已启用', 'Enabled') : stateLabels.DISABLED) : '—' },
          { title: labels.action, render: (_, row) => <Space>
            {action(row.remoteUrl ? labels.edit : labels.add, () => open({ type: 'transport', row }))}
            {row.remoteUrl && action(labels.remove, () => confirm(labels.remove, row.name,
              () => call(root, withVersion('/servers/' + row.id + '/forwarding', row.version), 'DELETE'), true), true)}
          </Space> },
        ]} />
      </Card>}
      <Card>
        {heading(labels.forwards,
          <Button type="primary" disabled={!agents.length || (serverPage && !reviews.length)}
            onClick={() => open({ type: 'forward' })}>{labels.add}</Button>)}
        <p>{tr('配对启用后，两端使用相同的规则名称和协议，分别保存各自的地址。', 'With an enabled pairing, save a rule on each side using the same name and protocol.')}</p>
        <Table<Forward> rowKey="id" loading={loading} data={forwards} scroll={{ x: 850 }} columns={[
          { title: serverPage ? labels.server : labels.client, render: (_, row) => agentName(row.ownerId) },
          ...(serverPage ? [{ title: labels.client, render: (_: unknown, row: Forward) =>
            reviews.find((pair) => pair.id === row.pairId)?.name ?? '—' }] : []),
          { title: labels.service, dataIndex: 'name' },
          { title: labels.protocol, dataIndex: 'protocol' },
          { title: serverPage ? labels.listener : labels.target, dataIndex: 'address' },
          { title: labels.action, render: (_, row) => <Space>
            {action(labels.edit, () => open({ type: 'forward', row }))}
            {action(labels.remove, () => confirm(labels.remove, row.name,
              () => call(root, withVersion(endpoint + '/' + row.ownerId + '/forwards/' + row.id, row.version), 'DELETE'), true), true)}
          </Space> },
        ]} />
      </Card>
      <dialog ref={dialog} className={styles.dialog} aria-labelledby="connection-editor-title">
        <h1 id="connection-editor-title">{editorTitle}</h1>
        {editorError && <Alert type="error" content={editorError} />}
        <form className={styles.form} onSubmit={submit}>
          {editor?.type === 'management' && <>
            <Field label={labels.name}><input name="name" required maxLength={100} defaultValue={editor.row?.name} /></Field>
            <Field label={labels.address}><input name="managementUrl" type="url" required maxLength={512}
              placeholder="http://127.0.0.1:8234" defaultValue={editor.row?.managementUrl ?? ''} /></Field>
            <Field label={labels.password}><input name="password" type="text" autoComplete="off" spellCheck={false}
              required={!editor.row?.managementUrl || passwordChanged} minLength={12} maxLength={200} value={password}
              disabled={passwordLoading} onChange={(event) => { setPassword(event.target.value); setPasswordChanged(true); }} /></Field>
            {editor.row && !password && !passwordLoading && <small>
              {tr('如需展示旧版配置的密码，请重新填写现用密码并保存。', 'To display a password from an older configuration, enter the current password and save it.')}
            </small>}
          </>}
          {editor?.type === 'transport' && <>
            <Field label={labels.listener}><input name="listenAddress" required maxLength={255}
              defaultValue={editor.row.listenAddress ?? '0.0.0.0:2333'} /></Field>
            <Field label={labels.remote}><input name="remoteUrl" type="url" required maxLength={512}
              defaultValue={editor.row.remoteUrl ?? ''} placeholder="wss://summer.example.com/message" /></Field>
            <label className={styles.check}><input type="checkbox" name="enabled"
              defaultChecked={editor.row.remoteUrl ? editor.row.enabled : true} />{labels.enable}</label>
          </>}
          {editor?.type === 'pair' && <>
            <Field label={labels.clientName}><input name="name" required maxLength={100} defaultValue={editor.row.name} /></Field>
            <Field label={labels.purpose}><textarea name="purpose" required maxLength={500} rows={3} /></Field>
            <Field label={labels.server}><select value={clientServer} onChange={(event) => setClientServer(event.target.value)}>
              <option value="remote">{tr('远端服务端', 'Remote server')}</option>
              {options.map((option) => <option key={option.id} value={option.id}>{option.name}</option>)}
            </select></Field>
            {clientServer === 'remote' && <Field label={labels.remote}>
              <input name="remoteUrl" type="url" required maxLength={512} placeholder="wss://summer.example.com/message" />
            </Field>}
          </>}
          {editor?.type === 'forward' && <>
            <Field label={serverPage ? labels.server : labels.client}>
              <select required value={forwardOwner} disabled={!!editor.row} onChange={(event) => setForwardOwner(event.target.value)}>
                <option value="">{tr('请选择', 'Choose an option')}</option>
                {agents.map((row) => <option key={row.id} value={row.id}>{row.name}</option>)}
              </select>
            </Field>
            {serverPage && <Field label={labels.client}>
              <select key={forwardOwner} name="pairId" required defaultValue={editor.row?.pairId ?? ''}>
                <option value="">{tr('请选择配对客户端', 'Choose a paired client')}</option>
                {ownerReviews.map((row) => <option key={row.id} value={row.id}>{row.name}</option>)}
              </select>
            </Field>}
            <Field label={labels.service}>
              <input name="name" required maxLength={48} pattern="[a-z0-9][a-z0-9_\-]{0,47}"
                defaultValue={editor.row?.name ?? ''} placeholder="example" />
            </Field>
            <Field label={labels.protocol}><select name="protocol" defaultValue={editor.row?.protocol ?? 'tcp'}>
              <option value="tcp">TCP</option><option value="udp">UDP</option>
            </select></Field>
            <Field label={serverPage ? labels.listener : labels.target}>
              <input name="address" required maxLength={255} defaultValue={editor.row?.address ?? ''}
                placeholder={serverPage ? '127.0.0.1:5217' : 'host.docker.internal:8090'} />
            </Field>
          </>}
          {editor?.type === 'confirm' && <><p>{editor.name}</p>{editor.detail && <p>{editor.detail}</p>}</>}
          <div className={styles.actions}>
            <button ref={cancelButton} type="button" className="arco-btn arco-btn-secondary" disabled={saving}
              onClick={() => dialog.current?.close()}>{tr('取消', 'Cancel')}</button>
            <Button htmlType="submit" type="primary" status={editor?.type === 'confirm' && editor.danger ? 'danger' : undefined}
              loading={saving} disabled={passwordLoading}>
              {editor?.type === 'confirm' ? editor.title : editor?.type === 'pair' ? labels.apply : tr('保存', 'Save')}
            </Button>
          </div>
        </form>
      </dialog>
    </Space>
  );
}
