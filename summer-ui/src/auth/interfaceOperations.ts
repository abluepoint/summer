import { createContext, useContext } from 'react';
import axios from 'axios';
import { readEnvelope, readFailure } from '@/pages/customer/contract.mjs';

export type AuthorizationDomain =
  | { kind: 'PLATFORM' }
  | { kind: 'TENANT'; id: string };

/** Current server hints. Actual operations always authorize again on the server. */
export async function qualifyOperations(
  domain: AuthorizationDomain,
  actions: string[]
): Promise<Record<string, boolean>> {
  const base =
    domain.kind === 'PLATFORM'
      ? '/api/v1/platform'
      : `/api/v1/enterprises/${encodeURIComponent(domain.id)}`;
  const response = await axios.get(`${base}/authorization/operations`, {
    params: { actions: actions.join(',') },
    timeout: 10000,
    expectedAccessProbe: true,
  });
  const result = readEnvelope(response.data, response.status) as {
    actions: Record<string, boolean>;
  };
  return Object.fromEntries(
    actions.map((action) => [action, result?.actions?.[action] === true])
  );
}

function unsupportedActions(error: unknown) {
  if (!axios.isAxiosError(error) || error.response?.status !== 400) return false;
  return readFailure(error.response.data, 400).code === 10401;
}

/** Older servers reject the entire request when they don't know a newer action. */
export async function qualifyOperationGroups(
  domain: AuthorizationDomain,
  groups: string[][]
): Promise<Record<string, boolean>> {
  if (groups.length === 1) return qualifyOperations(domain, groups[0]);
  try {
    return await qualifyOperations(domain, groups.flat());
  } catch (error) {
    if (!unsupportedActions(error)) throw error;
    const results = await Promise.all(
      groups.map((actions) =>
        qualifyOperations(domain, actions).catch((failure) => {
          if (!unsupportedActions(failure)) throw failure;
          return {};
        })
      )
    );
    return Object.assign({}, ...results);
  }
}

export type OperationHints = {
  pending?: boolean;
  engineMode?: 'LEGACY' | 'MANAGED';
  actions: Record<string, boolean>;
};
export const InterfaceOperationHints = createContext<OperationHints>({
  actions: {},
});
export const useOperationHints = () => useContext(InterfaceOperationHints);
