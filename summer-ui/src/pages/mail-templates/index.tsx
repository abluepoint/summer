import AppLoading from '@/components/AppLoading';
import { ReturnCode } from '@/utils/returnCodes';
import React, { useCallback, useContext, useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Form, Input, Message, Modal, Select, Space, Table, Typography } from '@arco-design/web-react';
import { IconPlus, IconRefresh } from '@arco-design/web-react/icon';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import { GlobalContext } from '@/context';
import { call, Failure, Page } from '@/pages/permissions/api';
import directory from '@/pages/mail-accounts/style.module.less';
import TemplateEditor, { contentLimit, EditorHandle } from './TemplateEditor';
import styles from './style.module.less';

const api = '/api/v1/platform/mail-templates';
const operations = ['mailTemplates.create', 'mailTemplates.edit', 'mailTemplates.delete'];
const formId = 'mail-template-form';
const titleId = 'mail-template-dialog-title';
const bodyLabel = 'mail-template-content-label';
const bodyHint = 'mail-template-content-hint';
const variablePattern = /\{([A-Za-z_][A-Za-z0-9_.-]*)\}/g;

type Template = { id: number; version: number; name: string; code: string; email: string; subject: string };
type Account = { id: number; email: string };
type Detail = { summary: Template; accountId: number; senderName: string; defaultSenderName: string; content: string };
type Values = Pick<Template, 'name' | 'code' | 'subject'> & { accountId: number; senderName?: string };
type Dialog =
  | { kind: 'form'; row?: Template; detail?: Detail; accounts?: Account[] }
  | { kind: 'preview'; row: Template; detail?: Detail }
  | { kind: 'delete'; row: Template };
type TemplateFailure = Failure & { violations?: { field: string; message: string }[] };

export default function MailTemplatesPage() {
  const { lang } = useContext(GlobalContext);
  const tr = (zh: string, en: string) => lang === 'en-US' ? en : zh;
  const { actions: ops, pending: checking } = useInterfaceOperations({ kind: 'PLATFORM' }, operations);
  const [keyword, setKeyword] = useState('');
  const [query, setQuery] = useState({ keyword: '', page: 0, size: 20 });
  const [result, setResult] = useState<Page<Template>>();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [dialog, setDialog] = useState<Dialog>();
  const [dialogError, setDialogError] = useState('');
  const [canRefresh, setCanRefresh] = useState(false);
  const [bodyError, setBodyError] = useState('');
  const clearBodyError = useCallback(() => setBodyError(''), []);
  const [pending, setPending] = useState(false);
  const content = useRef<EditorHandle>(null);
  const trigger = useRef<HTMLElement>();
  const add = useRef<HTMLElement>();
  const busy = useRef(false);
  const errorSummary = useRef<HTMLDivElement>(null);
  const labels = {
    name: tr('模板名称', 'Template name'),
    code: tr('模板编码', 'Template code'),
    accountId: tr('邮箱账号', 'Mail account'),
    senderName: tr('发件人名称', 'Sender name'),
    subject: tr('模板标题', 'Subject'),
    content: tr('模板内容', 'Template content'),
  };
  const required = { required: true, message: tr('请填写此字段。', 'Complete this field.') };
  const deleting = dialog?.kind === 'delete';
  const previewing = dialog?.kind === 'preview';
  const editing = dialog?.kind === 'form';
  const detail = editing ? dialog.detail : undefined;
  const title = deleting ? tr('删除邮件模板', 'Delete mail template')
    : previewing ? tr('预览邮件模板', 'Preview mail template')
      : dialog?.row ? tr('修改邮件模板', 'Edit mail template') : tr('新增邮件模板', 'Add mail template');

  useEffect(() => {
    let current = true;
    setLoading(true);
    setError('');
    const params = new URLSearchParams({ keyword: query.keyword, page: String(query.page), size: String(query.size) });
    call<Page<Template>>(api, '?' + params).then((page) => {
      if (!current) return;
      const last = Math.max(0, Math.ceil(page.total / page.size) - 1);
      if (query.page > last) setQuery({ ...query, page: last });
      else setResult(page);
    }).catch((failure: Failure) => {
      if (current) setError(failure.message || String(failure));
    }).finally(() => {
      if (current) setLoading(false);
    });
    return () => { current = false; };
  }, [query]);

  useEffect(() => { if (dialogError || bodyError) errorSummary.current?.focus(); }, [dialogError, bodyError]);

  function report(failure: TemplateFailure) {
    const translations: Record<number, string> = {
      [ReturnCode.MAIL_TEMPLATE_DUPLICATE_CODE]: tr('此模板编码已存在。', 'This template code already exists.'),
      [ReturnCode.MAIL_TEMPLATE_STALE]: tr('模板已变更，请关闭弹窗并刷新列表。', 'The template has changed. Close the dialog and refresh the list.'),
      [ReturnCode.MAIL_TEMPLATE_NOT_FOUND]: tr('找不到该邮件模板。', 'This mail template was not found.'),
      [ReturnCode.MAIL_TEMPLATE_INVALID_ACCOUNT]: tr('所选邮箱账号已不存在，请重新打开表单。', 'That mail account no longer exists. Reopen the form to select another.'),
      [ReturnCode.MAIL_TEMPLATE_EMPTY_CONTENT]: tr('请输入模板内容。', 'Enter the template content.'),
      [ReturnCode.MAIL_TEMPLATE_INVALID_IMAGE]: tr('请上传不超过 512 KB 的 PNG、JPEG 或 GIF 图片。', 'Upload PNG, JPEG, or GIF images up to 512 KB each.'),
      [ReturnCode.MAIL_TEMPLATE_STORAGE_REQUIRED]: tr('请先在「文件存储策略」中配置邮件模板图片的存储位置。',
        'Configure the destination for mail template images under File storage policies first.'),
      [ReturnCode.MAIL_TEMPLATE_IMAGE_UNAVAILABLE]: tr('模板中的图片暂时无法读取，请检查文件存储库。',
        'A template image is unavailable. Check the file repository.'),
      [ReturnCode.MAIL_TEMPLATE_CONTENT_TOO_LARGE]: tr('模板内容过大。请减少图片大小或数量。', 'The template is too large. Use fewer or smaller images.'),
    };
    if (failure.status === 403) return tr('没有执行此操作的权限。', 'You do not have permission for this operation.');
    if (failure.code !== undefined && translations[failure.code]) return translations[failure.code];
    return failure.violations?.map(({ field, message }) => `${labels[field as keyof typeof labels] || field} · ${message}`).join('；')
      || failure.message || String(failure);
  }

  async function perform(action: () => Promise<void>) {
    if (busy.current) return;
    busy.current = true;
    setPending(true);
    setCanRefresh(false);
    setDialogError('');
    try {
      await action();
    } catch (failure) {
      setCanRefresh(['REFRESH', 'RETRY_LATER'].includes((failure as Failure)?.recoveryAction));
      setDialogError(report(failure as TemplateFailure));
    } finally {
      busy.current = false;
      setPending(false);
    }
  }

  function open(next: Dialog, element: HTMLElement) {
    trigger.current = element;
    setCanRefresh(false);
    setDialogError('');
    clearBodyError();
    setDialog(next);
    if (next.kind === 'delete') return;
    void perform(async () => {
      if (next.kind === 'preview') {
        setDialog({ ...next, detail: await call<Detail>(api, '/' + next.row.id) });
      } else {
        const [loaded, accounts] = await Promise.all([
          next.row ? call<Detail>(api, '/' + next.row.id) : Promise.resolve(undefined),
          call<Account[]>(api, '/accounts'),
        ]);
        setDialog({ ...next, detail: loaded, accounts });
      }
    });
  }

  function save(values: Values) {
    setCanRefresh(false);
    setDialogError('');
    if (content.current?.uploading()) {
      setBodyError(tr('图片正在插入，请稍后保存。', 'Wait for the image to finish loading before saving.'));
      return;
    }
    if (!content.current || content.current.empty()) {
      setBodyError(tr('请输入模板内容。', 'Enter the template content.'));
      return;
    }
    const html = content.current.read();
    const fields = { name: values.name, code: values.code.trim(), accountId: values.accountId,
      senderName: values.senderName || '', subject: values.subject, content: html };
    const payload = detail ? { ...fields, version: detail.summary.version } : fields;
    if (html.length > contentLimit || new Blob([JSON.stringify(payload)]).size > 1024 * 1024) {
      setBodyError(tr('模板内容过大。请减少图片大小或数量。', 'The template is too large. Use fewer or smaller images.'));
      return;
    }
    clearBodyError();
    void perform(async () => {
      await call(api, detail ? '/' + detail.summary.id : '', detail ? 'PUT' : 'POST', payload);
      setDialog(undefined);
      setQuery({ ...query });
      Message.success(tr('已保存邮件模板', 'Mail template saved'));
    });
  }

  function remove() {
    if (!deleting) return;
    void perform(async () => {
      await call(api, `/${dialog.row.id}?version=${dialog.row.version}`, 'DELETE');
      setDialog(undefined);
      setQuery({ ...query });
      Message.success(tr('已删除邮件模板', 'Mail template deleted'));
    });
  }

  if (checking || (loading && !result)) return <AppLoading fullScreen={false} />;
  return (
    <Card className={directory.card} title={tr('邮件模板列表', 'Mail templates')}
      extra={<Space wrap size={['small', 0]}>
        {ops['mailTemplates.create'] && <Button type="primary" icon={<IconPlus />}
          onClick={(event) => {
            add.current = event.currentTarget as HTMLButtonElement;
            open({ kind: 'form' }, add.current);
          }}>{tr('新增邮件模板', 'Add mail template')}</Button>}
        <Button icon={<IconRefresh />} aria-label={tr('刷新', 'Refresh')} disabled={loading}
          onClick={() => setQuery({ ...query })} />
      </Space>}>
      <form className={directory.search} role="search" method="get" action={api} aria-label={tr('搜索邮件模板', 'Search mail templates')}
        onSubmit={(event) => { event.preventDefault(); setQuery({ ...query, keyword: keyword.trim(), page: 0 }); }}>
        <label htmlFor="mail-template-search">{tr('搜索模板', 'Find template')}</label>
        <Input id="mail-template-search" name="keyword" value={keyword} onChange={setKeyword} allowClear maxLength={254}
          placeholder={tr('模板名称或编码', 'Name or code')} />
        <Button type="primary" htmlType="submit">{tr('搜索', 'Search')}</Button>
        <Button htmlType="button" onClick={() => { setKeyword(''); setQuery({ ...query, keyword: '', page: 0 }); }}>
          {tr('重置', 'Reset')}
        </Button>
      </form>
      {error && <Alert type="error" content={error} />}
      <Table<Template> className={directory.table} rowKey="id" data={result?.items || []} loading={loading} tableLayoutFixed
        pagination={{ current: query.page + 1, pageSize: query.size, total: result?.total ?? 0, showTotal: true, sizeCanChange: true }}
        onChange={({ current, pageSize }) => setQuery({ ...query, page: current - 1, size: pageSize })}
        columns={[
          { title: labels.name, dataIndex: 'name', render: (_: string, row: Template) => (
            <div className={styles.metadata}>
              <Typography.Text>{row.name}</Typography.Text>
              <Typography.Text type="secondary">{row.code}</Typography.Text>
            </div>
          ) },
          { title: labels.accountId, dataIndex: 'email', width: '32%', ellipsis: true,
            render: (email: string) => <span title={email}>{email}</span> },
          { title: tr('操作', 'Actions'), width: '37%', align: 'right', render: (_: unknown, row: Template) => (
            <div className={directory.rowActions}>
              <Button size="small" type="text" onClick={(event) =>
                open({ kind: 'preview', row }, event.currentTarget as HTMLButtonElement)}>{tr('预览', 'Preview')}</Button>
              {ops['mailTemplates.edit'] && <Button size="small" type="text" onClick={(event) =>
                open({ kind: 'form', row }, event.currentTarget as HTMLButtonElement)}>{tr('修改', 'Edit')}</Button>}
              {ops['mailTemplates.delete'] && <Button size="small" type="text" status="danger" onClick={(event) =>
                open({ kind: 'delete', row }, event.currentTarget as HTMLButtonElement)}>{tr('删除', 'Delete')}</Button>}
            </div>
          ) },
        ]} />
      <Modal visible={!!dialog} title={<span id={titleId}>{title}</span>}
        style={{ width: deleting ? 'min(460px, calc(100vw - 32px))' : 'min(780px, calc(100vw - 32px))' }}
        maskClosable={false} closable={!pending} escToExit={!pending} focusLock autoFocus unmountOnExit
        onCancel={() => { if (!busy.current) setDialog(undefined); }}
        afterClose={() => (trigger.current?.isConnected ? trigger.current : add.current)?.focus()}
        confirmLoading={pending} cancelButtonProps={{ disabled: pending, autoFocus: deleting }}
        cancelText={previewing ? tr('关闭', 'Close') : tr('取消', 'Cancel')}
        okText={deleting ? tr('确认删除', 'Delete') : tr('保存', 'Save')}
        okButtonProps={deleting ? { status: 'danger' } : {
          form: formId, htmlType: 'submit', disabled: pending || !editing || !dialog.accounts?.length,
        }}
        onOk={deleting ? remove : undefined}
        footer={previewing ? (cancel) => cancel : undefined}>
        {(bodyError || dialogError) && <div ref={errorSummary} tabIndex={-1} role="alert">
          <Alert type="error" action={canRefresh && (
            <Button size="small" loading={loading} onClick={() => setQuery({ ...query })}>{tr('刷新列表', 'Refresh list')}</Button>
          )} content={bodyError || dialogError} />
        </div>}
        {pending && !deleting && !(editing && dialog.accounts) &&
          <Typography.Paragraph role="status">{tr('正在加载…', 'Loading…')}</Typography.Paragraph>}
        {deleting && <Typography.Paragraph className={styles.metadata}>
          {tr(`确定删除邮件模板「${dialog.row.name}」？`, `Delete mail template “${dialog.row.name}”?`)}
        </Typography.Paragraph>}
        {previewing && dialog.detail && <Preview detail={dialog.detail} tr={tr} />}
        {editing && dialog.accounts && (
          <Form id={formId} aria-labelledby={titleId} aria-busy={pending} layout="vertical" method="post" action={api}
            disabled={pending} onSubmit={save} scrollToFirstError validateTrigger="onBlur"
            initialValues={detail ? { name: detail.summary.name, code: detail.summary.code, subject: detail.summary.subject,
              accountId: detail.accountId, senderName: detail.senderName } : {}}>
            <Form.Item field="name" label={labels.name} rules={[required]}>
              <Input name="name" autoFocus required maxLength={100} />
            </Form.Item>
            <Form.Item field="code" label={labels.code} rules={[
              required, { match: /^[A-Za-z0-9][A-Za-z0-9_-]*$/, message: tr('以字母或数字开头，仅使用字母、数字、下划线或连字符。',
                'Start with a letter or digit and use only letters, digits, underscores, or hyphens.') },
            ]} extra={tr('安全邮箱验证使用编码 security_email_verification，正文须包含 {code}，可用 {expiresMinutes} 表示有效分钟数。',
              'Security email verification uses security_email_verification. Include {code} in the body and use {expiresMinutes} for the validity in minutes.')}>
              <Input name="code" required maxLength={64} spellCheck={false} autoCapitalize="none" placeholder="welcome_01" />
            </Form.Item>
            <Form.Item field="accountId" label={labels.accountId} rules={[required]}
              extra={dialog.accounts.length ? undefined : tr('请先在「邮箱账号」中新增一个账号。', 'Add an account under Mail accounts first.')}>
              <Select aria-label={labels.accountId} showSearch disabled={!dialog.accounts.length}
                options={dialog.accounts.map(({ id, email }) => ({ value: id, label: email }))}
                placeholder={tr('请选择邮箱账号', 'Select a mail account')} />
            </Form.Item>
            <Form.Item field="senderName" label={labels.senderName}>
              <Input name="senderName" maxLength={100} placeholder={tr('留空时沿用统一发件人设置', 'Use the default sender if blank')} />
            </Form.Item>
            <Form.Item field="subject" label={labels.subject} rules={[required]}>
              <Input name="subject" required maxLength={255} />
            </Form.Item>
            <Form.Item label={<span id={bodyLabel}>{labels.content}</span>} required
              extra={<span id={bodyHint}>{tr('标题和正文可使用 {name} 等变量。图片支持 PNG、JPEG 和 GIF，每张最大 512 KB。',
                'Use variables such as {name} in the subject or body. PNG, JPEG, and GIF images can be up to 512 KB each.')}</span>}>
              <TemplateEditor ref={content} content={detail?.content || ''} disabled={pending}
                labelId={bodyLabel} hintId={bodyHint} onChange={clearBodyError} tr={tr} />
            </Form.Item>
          </Form>
        )}
      </Modal>
    </Card>
  );
}

function Preview({ detail, tr }: { detail: Detail; tr: (zh: string, en: string) => string }) {
  const [values, setValues] = useState<Record<string, string>>({});
  const doc = new DOMParser().parseFromString(detail.content, 'text/html');
  const keys = new Set<string>();
  function substitute(text: string) {
    return text.replace(variablePattern, (match, key: string) => {
      keys.add(key);
      return Object.prototype.hasOwnProperty.call(values, key) ? values[key] : match;
    });
  }
  const subject = substitute(detail.summary.subject);
  const walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT);
  for (let node = walker.nextNode(); node; node = walker.nextNode()) node.nodeValue = substitute(node.nodeValue || '');
  doc.body.querySelectorAll('a').forEach(link => link.removeAttribute('href'));
  const from = detail.senderName || detail.defaultSenderName;
  const html = `<!doctype html><html><head><meta charset="UTF-8">
    <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'">
    <style>body{font:15px/1.6 system-ui,sans-serif;margin:14px;overflow-wrap:anywhere}img{max-width:100%;height:auto}a{color:#165dff;text-decoration:underline}</style>
    </head><body>${doc.body.innerHTML}</body></html>`;

  return (
    <>
      <div className={styles.metadata}>
        <Typography.Text>{tr('发件人', 'From')} · {from ? `${from} <${detail.summary.email}>` : detail.summary.email}</Typography.Text>
        <Typography.Text bold>{tr('标题', 'Subject')} · {subject}</Typography.Text>
      </div>
      {keys.size > 0 && <div className={styles.variables}>
        {Array.from(keys, (key) => <label key={key}>{`{${key}}`}
          <Input value={Object.prototype.hasOwnProperty.call(values, key) ? values[key] : ''} maxLength={1000}
            placeholder={tr('填写预览值', 'Enter a preview value')}
            onChange={(value) => setValues(previous => ({ ...previous, [key]: value }))} />
        </label>)}
      </div>}
      <iframe className={styles.preview} title={tr('邮件正文预览', 'Email body preview')} sandbox="" srcDoc={html} />
    </>
  );
}
