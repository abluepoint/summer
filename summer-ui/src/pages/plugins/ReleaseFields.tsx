import React from 'react';
import { PluginPackage, ReleaseInfo } from './api';
import { usePluginText } from './locale';
import { Field } from './shared';
import styles from './style.module.less';

export function ReleaseFields({ info }: { info: ReleaseInfo }) {
  const t = usePluginText();
  return (
    <>
      <Field label={t.publisher}>{info.publisher}</Field>
      <Field label={t.domain}>
        {info.domain === 'PLATFORM' ? t.platform : t.tenant}
      </Field>
      <Field label={t.symbolicName}>{info.mainBundle.symbolicName}</Field>
      <Field label={t.bundleVersion}>{info.mainBundle.version}</Field>
      <Field label={t.spiRange}>{info.spiRange}</Field>
      <Field label={t.sdkRange}>{info.uiSdkRange}</Field>
      <Field label="Feature" full>
        {info.featureName}
      </Field>
      <Field label={t.dependencies} full>
        {info.dependencies.length
          ? info.dependencies.map((dep) => (
              <div key={dep.symbolicName}>
                {dep.symbolicName} {dep.version} ·{' '}
                {dep.sharedFeature || t.privateBundle}
              </div>
            ))
          : null}
      </Field>
    </>
  );
}

export function PluginResources({
  menus,
  endpoints,
  domain,
  database,
  configurationReads,
  details,
  taskTypes,
}: {
  menus: Array<string | PluginPackage['menus'][number]>;
  endpoints: PluginPackage['endpoints'];
  domain: PluginPackage['domain'];
  database?: PluginPackage['database'];
  configurationReads?: PluginPackage['configurationReads'];
  details?: PluginPackage['details'];
  taskTypes?: PluginPackage['taskTypes'];
}) {
  const t = usePluginText();
  return (
    <>
      <h2>{t.resources}</h2>
      <dl className={styles.properties}>
        <Field label={t.menus} full>
          {menus?.length
            ? menus.map((item) =>
                typeof item === 'string' ? (
                  <div key={item}>/{item}</div>
                ) : (
                  <div key={item.menuId}>
                    {item.title} ·{' '}
                    {item.clientCode === 'web-business'
                      ? t.businessMenu
                      : t.settingsMenu}
                    <div>
                      <code>/{item.menuId}</code>
                    </div>
                  </div>
                )
              )
            : null}
        </Field>
        <Field label={t.endpoints} full>
          {endpoints?.length
            ? endpoints.map((op) => (
                <div key={op.method + op.path}>
                  <code>
                    {op.method} {op.path}
                  </code>
                </div>
              ))
            : null}
        </Field>
      </dl>
      <p className={styles.hint}>
        {domain === 'PLATFORM' ? t.platformAccess : t.tenantAccess}
      </p>
      {!!configurationReads?.length && (
        <>
          <h2>{t.publishedReads}</h2>
          <dl className={styles.properties}>
            {configurationReads.map(({ operation, dictionaries, parameters }) => (
              <Field key={operation} label={operation} full>
                {!!dictionaries.length && (
                  <div>{t.dictionaries} · <code>{dictionaries.join(', ')}</code></div>
                )}
                {!!parameters.length && (
                  <div>{t.parameters} · <code>{parameters.join(', ')}</code></div>
                )}
              </Field>
            ))}
          </dl>
          <p className={styles.hint}>{t.configurationAccess}</p>
        </>
      )}
      {!!taskTypes?.length && (
        <>
          <h2>{t.taskTypes}</h2>
          <dl className={styles.properties}>
            {taskTypes.map(item => (
              <Field key={item.id} label={item.name} full>
                <code>{item.id}</code>
                {item.description && <div>{item.description}</div>}
                {item.parameters.map(p => <div key={p.key}>
                  {p.label}{p.required ? ' *' : ''} · <code>{p.key} · {p.type}</code>
                  {p.type === 'INTEGER' && <span> · {p.min} – {p.max}</span>}
                  {p.type === 'TEXT' && <span> · ≤ {p.maxLength}</span>}
                  {p.type === 'SELECT' && <span> · {p.options.map(o => o.label).join(' / ')}</span>}
                  {p.defaultValue != null && <code> = {String(p.defaultValue)}</code>}
                </div>)}
              </Field>
            ))}
          </dl>
        </>
      )}
      {!!details?.length && (
        <>
          <h2>{t.recordDetail}</h2>
          <dl className={styles.properties}>
            {details.map(item => (
              <Field key={item.operation} label={item.operation} full>
                <code>{item.resource} · {item.versionColumn}</code>
                <div>{t.projection} · {item.columns.join(', ')}</div>
                {!!item.fileCategories.length && <div>{t.fileCategory} · {item.fileCategories.join(', ')}</div>}
              </Field>
            ))}
          </dl>
          {details.some(item => item.fileCategories.length) && <p className={styles.hint}>{t.attachmentSetup}</p>}
        </>
      )}
      {!!database?.resources.length && (
        <>
          <h2>{t.database}</h2>
          <dl className={styles.properties}>
            <Field label={t.isolation} full>
              {t[database.mode]}
            </Field>
            {database.resources.map((table) => (
              <Field key={table.id} label={table.id} full>
                {table.read.length > 0 && (
                  <div>
                    {t.readOperations} · <code>{table.read.join(', ')}</code>
                  </div>
                )}
                {table.write.length > 0 && (
                  <div>
                    {t.writeOperations} · <code>{table.write.join(', ')}</code>
                  </div>
                )}
                {table.scope && (
                  <div>
                    {t.ownerColumn} · <code>{table.scope.owner}</code>
                    {' · '}{t.departmentColumn} · <code>{table.scope.department}</code>
                    {!!table.write.length && <div>{t.journaledWrites}</div>}
                  </div>
                )}
              </Field>
            ))}
          </dl>
          {database.mode === 'UNBOUND' && (
            <p className={styles.hint}>{t.databaseRequired}</p>
          )}
        </>
      )}
    </>
  );
}
