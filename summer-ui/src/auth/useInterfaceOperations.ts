import { useEffect, useState } from 'react';
import { oidcManager } from './oidc';
import {
  AuthorizationDomain,
  qualifyOperationGroups,
} from './interfaceOperations';

const noOperations: Record<string, boolean> = {};

export function useInterfaceOperations(
  domain: AuthorizationDomain,
  actions: string[],
  enabled = true
) {
  return useInterfaceOperationGroups(domain, [actions], enabled);
}

/** Only the initial read is pending. Publish all groups in one render. */
export function useInterfaceOperationGroups(
  domain: AuthorizationDomain,
  groups: string[][],
  enabled = true
) {
  const kind = domain.kind;
  const id = domain.kind === 'TENANT' ? domain.id : 'platform';
  const actionKey = JSON.stringify(groups);
  const active = enabled && !!id && groups.some((group) => group.length > 0);
  const key = `${kind}:${id}:${actionKey}:${active}`;
  const [state, setState] = useState<{
    key: string;
    actions: Record<string, boolean>;
  }>();
  useEffect(() => {
    // Drop the previous snapshot even if we switch back before this read settles.
    setState(undefined);
    if (!active) return;
    const requested: string[][] = JSON.parse(actionKey);
    const target: AuthorizationDomain =
      kind === 'PLATFORM' ? { kind } : { kind, id };
    let generation = 0;
    let alive = true;
    const clear = () => {
      generation++;
      if (alive) setState({ key, actions: noOperations });
    };
    const load = () => {
      const request = ++generation;
      qualifyOperationGroups(target, requested)
        .catch(() => noOperations)
        .then((actions) => {
          if (alive && request === generation) setState({ key, actions });
        });
    };
    // A focus refresh keeps the current buttons. A new identity must start empty.
    const userLoaded = () => {
      clear();
      load();
    };
    const visible = () => {
      if (document.visibilityState === 'visible') load();
    };
    load();
    window.addEventListener('focus', load);
    document.addEventListener('visibilitychange', visible);
    oidcManager.events.addUserLoaded(userLoaded);
    oidcManager.events.addUserUnloaded(clear);
    return () => {
      alive = false;
      generation++;
      window.removeEventListener('focus', load);
      document.removeEventListener('visibilitychange', visible);
      oidcManager.events.removeUserLoaded(userLoaded);
      oidcManager.events.removeUserUnloaded(clear);
    };
  }, [kind, id, actionKey, key, active]);
  const current = active && state?.key === key;
  return {
    actions: current ? state.actions : noOperations,
    pending: active && !current,
  };
}
