import React, { useEffect, useRef, useState } from 'react';
import { Alert, Button, Message } from '@arco-design/web-react';
import { mutationKey, PluginApiError } from '../plugins/api';
import { usePluginText } from '../plugins/locale';
import { Failure, PluginDialog } from '../plugins/shared';
import { ReturnCode } from '@/utils/returnCodes';
import {
  Binding,
  SourcePage,
  SourceRow,
  checkSource,
  removeSource,
  saveSource,
  useSourceActions,
} from './api';
import useText from './locale';
import styles from './style.module.less';

type Props = {
  page: SourcePage;
  row?: SourceRow;
  fixedId?: string;
  remove?: boolean;
  actions: ReturnType<typeof useSourceActions>;
  onCancel: () => void;
  onSaved: (result: SourceRow) => void;
  onRefresh: () => void;
};

export default function SourceEditor({
  page,
  row,
  fixedId,
  remove,
  actions,
  onCancel,
  onSaved,
  onRefresh,
}: Props) {
  const t = useText();
  const common = usePluginText();
  const [input, setInput] = useState<Binding>(
    () =>
      row?.binding || {
        pluginId: fixedId || '',
        sourceBean:
          page.defaultSource ||
          (page.sources.length === 1 ? page.sources[0] : ''),
        mode: 'TABLE_PREFIX',
        tablePrefix: '',
        schema: '',
        initialize: false,
      }
  );
  const [busy, setBusy] = useState<'save' | 'check'>();
  const [error, setError] = useState<PluginApiError>();
  const [product, setProduct] = useState('');
  const key = useRef<string>();
  const sending = useRef(false);
  const mounted = useRef(true);
  useEffect(
    () => () => {
      mounted.current = false;
    },
    []
  );
  const prefix = input.mode === 'TABLE_PREFIX';
  const locked = page.locked.includes(input.pluginId);
  const existing =
    !row && page.items.some((r) => r.binding.pluginId === input.pluginId);
  const changed =
    row &&
    !remove &&
    (row.binding.sourceBean !== input.sourceBean ||
      row.binding.mode !== input.mode ||
      row.binding.tablePrefix !== (prefix ? input.tablePrefix : null) ||
      row.binding.schema !== (prefix ? null : input.schema));
  const stale = error?.code === ReturnCode.SUMMER_CONFLICT;
  const editable =
    actions.list &&
    (remove ? actions.remove : actions.save) &&
    !locked &&
    !existing;
  const title = remove ? t.remove : row ? t.edit : fixedId ? t.setup : t.add;

  function update(patch: Partial<Binding>) {
    setInput((old) => ({ ...old, ...patch }));
    key.current = undefined;
    setError(undefined);
    setProduct('');
  }

  function problem() {
    if (!/^[a-z][a-z0-9-]{2,119}$/.test(input.pluginId)) return t.badId;
    if (
      !page.sources.includes(input.sourceBean) ||
      (input.initialize &&
        input.migrationBean &&
        !page.sources.includes(input.migrationBean))
    )
      return t.chooseSource;
    if (prefix && !/^[a-z][a-z0-9_]{0,30}_$/.test(input.tablePrefix || ''))
      return t.badPrefix;
    if (!prefix && !/^[a-z][a-z0-9_]{0,47}$/.test(input.schema || ''))
      return t.badSchema;
  }

  async function submit(action: 'save' | 'check') {
    if (sending.current || !editable || (action === 'check' && !actions.check))
      return;
    const message = !remove && problem();
    if (message) {
      setError({ status: 400, message });
      return;
    }
    const payload = {
      ...input,
      tablePrefix: prefix ? input.tablePrefix : undefined,
      schema: prefix ? undefined : input.schema,
      migrationBean: input.initialize
        ? input.migrationBean || undefined
        : undefined,
    };
    sending.current = true;
    setBusy(action);
    setError(undefined);
    setProduct('');
    try {
      if (action === 'check') {
        const result = await checkSource(payload);
        if (mounted.current) setProduct(result.product);
      } else {
        key.current ||= mutationKey();
        const result = remove
          ? await removeSource(row, key.current)
          : await saveSource(payload, row?.revision || 0, key.current);
        if (mounted.current) {
          Message.success(remove ? t.removed : t.saved);
          onSaved(result);
        }
      }
    } catch (failure) {
      if (mounted.current) setError(failure);
    } finally {
      sending.current = false;
      if (mounted.current) setBusy(undefined);
    }
  }

  function options(current?: string) {
    return (
      <>
        {current && !page.sources.includes(current) && (
          <option disabled value={current}>
            {current}
          </option>
        )}
        {page.sources.map((name) => (
          <option key={name} value={name}>
            {name === page.defaultSource ? t.primary + ' · ' + name : name}
          </option>
        ))}
      </>
    );
  }

  return (
    <PluginDialog title={title} busy={!!busy} onClose={onCancel}>
      <form
        className={styles.form}
        onSubmit={(event) => {
          event.preventDefault();
          if (!stale) submit('save');
        }}
      >
        {remove ? (
          <div>
            <strong>{input.pluginId}</strong>
            <p>
              {t[input.mode]} · {input.tablePrefix || input.schema}
            </p>
            <p>{t.removePrompt}</p>
          </div>
        ) : (
          <fieldset disabled={!!busy || stale}>
            <label>
              <span>{t.pluginId}</span>
              <input
                list="plugin-ids"
                autoComplete="off"
                spellCheck={false}
                maxLength={120}
                placeholder={t.idPlaceholder}
                value={input.pluginId}
                readOnly={!!row || !!fixedId}
                onChange={(e) => update({ pluginId: e.target.value.trim() })}
              />
            </label>
            <datalist id="plugin-ids">
              {page.pluginIds
                .filter(
                  (id) =>
                    !page.items.some((r) => r.binding.pluginId === id) &&
                    !page.locked.includes(id)
                )
                .map((id) => (
                  <option key={id} value={id} />
                ))}
            </datalist>
            <label>
              <span>{t.runtime}</span>
              <select
                value={input.sourceBean}
                onChange={(e) => update({ sourceBean: e.target.value })}
              >
                <option disabled value="">
                  {t.choose}
                </option>
                {options(input.sourceBean)}
              </select>
            </label>
            <label>
              <span>{t.mode}</span>
              <select
                value={input.mode}
                onChange={(e) =>
                  update({ mode: e.target.value as Binding['mode'] })
                }
              >
                <option value="TABLE_PREFIX">{t.TABLE_PREFIX}</option>
                <option value="SCHEMA">{t.SCHEMA}</option>
              </select>
            </label>
            <label>
              <span>{prefix ? t.tablePrefix : t.schema}</span>
              <input
                key={input.mode}
                autoComplete="off"
                spellCheck={false}
                maxLength={prefix ? 32 : 48}
                placeholder={prefix ? 'ledger_' : 'ledger_app'}
                value={(prefix ? input.tablePrefix : input.schema) || ''}
                onChange={(e) =>
                  update(
                    prefix
                      ? { tablePrefix: e.target.value }
                      : { schema: e.target.value }
                  )
                }
              />
            </label>
            <label className={styles.toggle}>
              <input
                type="checkbox"
                checked={input.initialize}
                onChange={(e) => update({ initialize: e.target.checked })}
              />
              {t.initLabel}
            </label>
            {input.initialize && (
              <label>
                <span>{t.migration}</span>
                <select
                  value={input.migrationBean || ''}
                  onChange={(e) => update({ migrationBean: e.target.value })}
                >
                  <option value="">{t.same}</option>
                  {options(input.migrationBean)}
                </select>
              </label>
            )}
          </fieldset>
        )}
        {locked || existing || changed || (!remove && !page.sources.length) ? (
          <Alert
            type="warning"
            content={
              locked
                ? t.blocked
                : existing
                ? t.exists
                : changed
                ? t.changed
                : t.noSource
            }
          />
        ) : null}
        {product && (
          <div role="status">
            <Alert type="success" content={t.valid + ' · ' + product} />
          </div>
        )}
        {stale ? (
          <Alert type="warning" content={t.stale} />
        ) : (
          <Failure error={error} />
        )}
        <footer>
          {!remove && actions.check && !stale && (
            <Button
              className={styles.check}
              htmlType="button"
              onClick={() => submit('check')}
              disabled={!editable || !!busy}
              loading={busy === 'check'}
            >
              {t.check}
            </Button>
          )}
          <Button htmlType="button" disabled={!!busy} onClick={onCancel}>
            {common.cancel}
          </Button>
          {stale ? (
            <Button type="primary" htmlType="button" onClick={onRefresh}>
              {common.refresh}
            </Button>
          ) : (
            <Button
              htmlType="submit"
              type="primary"
              status={remove ? 'danger' : 'default'}
              loading={busy === 'save'}
              disabled={!editable || !!busy}
            >
              {remove ? t.remove : t.save}
            </Button>
          )}
        </footer>
      </form>
    </PluginDialog>
  );
}
