import React, { useEffect, useRef, useState } from 'react';
import { Button, Spin } from '@arco-design/web-react';
import { PluginApiError } from '../plugins/api';
import { Failure } from '../plugins/shared';
import { listSources, SourcePage, useSourceActions } from './api';
import SourceEditor from './SourceEditor';
import useText from './locale';

// The same form is available while reviewing a package, without losing the selected file.
export default function ConfigureSource({
  pluginId,
  onRefresh,
  children,
}: {
  pluginId: string;
  onRefresh: () => void;
  children: React.ReactNode;
}) {
  const actions = useSourceActions();
  const t = useText();
  const [page, setPage] = useState<SourcePage>();
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<PluginApiError>();
  const active = useRef(true);
  useEffect(
    () => () => {
      active.current = false;
    },
    []
  );

  async function open() {
    if (loading) return;
    setError(undefined);
    setLoading(true);
    try {
      const value = await listSources();
      if (!active.current) return;
      if (value.items.some((r) => r.binding.pluginId === pluginId)) onRefresh();
      else setPage(value);
    } catch (failure) {
      if (active.current) setError(failure);
    } finally {
      if (active.current) setLoading(false);
    }
  }

  if (actions.checking) return <Spin block />;
  return (
    <>
      {children}
      {actions.list && actions.save && (
        <Button onClick={open} loading={loading}>
          {t.setup}
        </Button>
      )}
      <Failure error={error} />
      {page && (
        <SourceEditor
          page={page}
          actions={actions}
          fixedId={pluginId}
          onCancel={() => setPage(undefined)}
          onSaved={onRefresh}
          onRefresh={onRefresh}
        />
      )}
    </>
  );
}
