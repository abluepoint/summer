import useInitialLoading from '@/hooks/useInitialLoading';
import AppLoading from '@/components/AppLoading';
import React, { useEffect, useState } from 'react';
import { Alert, Button, Card, Input, Spin } from '@arco-design/web-react';
import { IconPlus, IconRefresh, IconSearch } from '@arco-design/web-react/icon';
import useActiveEnterprise from '@/hooks/useActiveEnterprise';
import { usePluginText } from '../plugins/locale';
import { Failure, usePluginRead } from '../plugins/shared';
import panel from '../plugins/style.module.less';
import { listSources, SourceRow, useSourceActions } from './api';
import SourceEditor from './SourceEditor';
import useText from './locale';
import styles from './style.module.less';

export default function PluginDataSourcesPage() {
  const { tenantId, contextVersion } = useActiveEnterprise();
  return <Sources key={tenantId + ':' + contextVersion} />;
}

function Sources() {
  const t = useText();
  const common = usePluginText();
  const actions = useSourceActions();
  const [query, search] = useState('');
  const [editor, open] = useState<{ row?: SourceRow; remove?: boolean }>();
  const { value, loading, error, refresh } = usePluginRead(listSources);
  const close = () => open(undefined);
  const reload = () => {
    close();
    refresh();
  };
  useEffect(() => {
    if (editor) return;
    const load = () => refresh();
    window.addEventListener('focus', load);
    return () => window.removeEventListener('focus', load);
  }, [editor, refresh]);
  const rows = (value?.items || []).filter(({ binding: b }) =>
    [b.pluginId, b.tablePrefix, b.schema, b.sourceBean, b.migrationBean].some(
      (s) => s?.toLowerCase().includes(query.trim().toLowerCase())
    )
  );

  const initializing = useInitialLoading(actions.checking || (loading && !value));
  if (initializing) return <AppLoading fullScreen={false} />;
  return (
    <Card className={panel.panel}>
      <header className={panel.heading}>
        <h1>{t.title}</h1>
        <div className={panel.buttons}>
          <Button
            aria-label={common.refresh}
            icon={<IconRefresh aria-hidden="true" />}
            onClick={reload}
          >
            {common.refresh}
          </Button>
          {actions.list && actions.save && (
            <Button
              type="primary"
              icon={<IconPlus aria-hidden="true" />}
              disabled={loading || !value?.sources.length}
              onClick={() => open({})}
            >
              {t.add}
            </Button>
          )}
        </div>
      </header>
      <Failure error={error} />
      {loading && !value && (
        <div className={panel.empty}>
          <Spin />
        </div>
      )}
      {value && (
        <>
          {!value.sources.length && (
            <Alert type="warning" content={t.noSource} />
          )}
          <div className={panel.filters}>
            <Input
              allowClear
              prefix={<IconSearch aria-hidden="true" />}
              aria-label={t.search}
              placeholder={t.search}
              value={query}
              onChange={search}
            />
          </div>
          <div
            className={panel.tableWrap}
            aria-busy={loading}
            role="region"
            aria-label={t.title}
            tabIndex={0}
          >
            <table className={styles.sources} aria-label={t.title}>
              <thead>
                <tr>
                  {[
                    t.pluginId,
                    t.runtime,
                    t.mode,
                    t.initialize,
                    t.updated,
                    common.actions,
                  ].map((title) => (
                    <th scope="col" key={title}>
                      {title}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {rows.map((row) => {
                  const b = row.binding;
                  const locked = value.locked.includes(b.pluginId);
                  return (
                    <tr key={b.pluginId}>
                      <th scope="row">{b.pluginId}</th>
                      <td data-label={t.runtime}>
                        <span>
                          {b.sourceBean}
                          {value.defaultSource === b.sourceBean && (
                            <small>{t.primary}</small>
                          )}
                        </span>
                      </td>
                      <td data-label={t.mode}>
                        <span>
                          {t[b.mode]}
                          <small>{b.tablePrefix || b.schema}</small>
                        </span>
                      </td>
                      <td data-label={t.initialize}>
                        <span>
                          {b.initialize ? t.createMissing : t.verifyOnly}
                          {b.initialize && (
                            <small>{b.migrationBean || t.same}</small>
                          )}
                        </span>
                      </td>
                      <td data-label={t.updated}>
                        <span>
                          {new Date(row.updatedAt).toLocaleString()}
                          <small>{row.updatedBy}</small>
                        </span>
                      </td>
                      <td data-label={common.actions}>
                        <div className={panel.actions}>
                          {locked ? (
                            <small>{t.blocked}</small>
                          ) : (
                            <>
                              {actions.save && (
                                <Button
                                  size="small"
                                  type="text"
                                  disabled={loading}
                                  onClick={() => open({ row })}
                                >
                                  {t.edit}
                                </Button>
                              )}
                              {actions.remove && (
                                <Button
                                  size="small"
                                  type="text"
                                  status="danger"
                                  disabled={loading}
                                  onClick={() => open({ row, remove: true })}
                                >
                                  {t.remove}
                                </Button>
                              )}
                              {!actions.save && !actions.remove && '—'}
                            </>
                          )}
                        </div>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
            {!rows.length && (
              <div className={panel.empty}>
                {value.items.length ? (
                  <>
                    {common.noMatch}
                    <Button type="text" onClick={() => search('')}>
                      {common.reset}
                    </Button>
                  </>
                ) : (
                  t.empty
                )}
              </div>
            )}
          </div>
        </>
      )}
      {editor && value && (
        <SourceEditor
          {...editor}
          page={value}
          actions={actions}
          onSaved={reload}
          onCancel={close}
          onRefresh={reload}
        />
      )}
    </Card>
  );
}
