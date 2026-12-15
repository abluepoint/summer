import axios from 'axios';
import { getAccessTokenFromMemory } from '@/auth/oidc';
import { apiRequest, ApiFailure } from '@/utils/apiRequest';

export type DictionaryOption = {
  description?: string;
  value: string;
  label: string;
  sortOrder: number;
  enabled: boolean;
};

export type PublicDictionary = {
  code: string;
  items: DictionaryOption[];
  version?: number;
};

export type DictionaryNotification = {
  id: number;
  dictionaryCode: string;
  eventType: string;
  version: number;
  requestId?: string;
};

export type DictionaryStreamState =
  | 'CONNECTING'
  | 'OPEN'
  | 'RECONNECTING'
  | 'CLOSED';

const publicDictionaryPath = (code: string) =>
  `/public/dictionaries/${encodeURIComponent(code)}`;

function dictionaryError(failure: ApiFailure) {
  const message = failure.message || `HTTP ${failure.status || 'network'}`;
  return Object.assign(new Error(message), failure, { message });
}

async function readPublicDictionary<T>(path: string, signal?: AbortSignal): Promise<T> {
  const token = await getAccessTokenFromMemory();
  return apiRequest<T>(
    () => axios.get(path, {
      signal,
      ...(token ? { headers: { Authorization: `Bearer ${token}` } } : {}),
    }),
    dictionaryError
  );
}

export const getPublicDictionary = (code: string) =>
  readPublicDictionary<PublicDictionary>(publicDictionaryPath(code));

export const getPublicDictionaryItem = (code: string, value: string) =>
  readPublicDictionary<DictionaryOption>(
    `${publicDictionaryPath(code)}/items/${encodeURIComponent(value)}`
  );

export function subscribeDictionaryNotifications(
  code: string,
  onEvent: (event: DictionaryNotification) => void,
  onState: (state: DictionaryStreamState) => void,
  onError: () => void
): () => void {
  const source = new EventSource(
    `/api/v1/platform/dictionaries/${encodeURIComponent(code)}/events`
  );
  // Browser EventSource automatically sends Last-Event-ID on reconnect.
  const eventTypes = [
    'DICTIONARY_PUBLISHED',
    'DICTIONARY_DISABLED',
    'DICTIONARY_ROLLED_BACK',
    'dictionary.published',
    'dictionary.disabled',
    'dictionary.rolled_back',
  ];
  const handle = (event: Event) => {
    const message = event as MessageEvent<string>;
    try {
      const data = JSON.parse(message.data) as Omit<
        DictionaryNotification,
        'id'
      >;
      onEvent({ ...data, id: Number(message.lastEventId || 0) });
    } catch {
      onError();
    }
  };
  eventTypes.forEach((type) => source.addEventListener(type, handle));
  source.addEventListener('connected', () => onState('OPEN'));
  source.addEventListener('resync', () => onError());
  source.onopen = () => onState('OPEN');
  source.onerror = () => {
    onState('RECONNECTING');
    onError();
  };
  onState('CONNECTING');
  return () => {
    source.close();
    onState('CLOSED');
  };
}

export type EffectiveDictionary = {
  code: string;
  name: string | null;
  publishedVersion: number;
  status: string;
  publicReadable: boolean;
  enabled: boolean;
  items: DictionaryOption[];
  groups: DictionarySnapshotGroup[];
  effectiveRevision: number;
};
export type DictionaryType = {
  code: string;
  name: string;
  published: boolean;
  publicReadable: boolean;
  enabled: boolean;
  publishedVersion: number | null;
  draftRevision: number;
  effectiveRevision: number;
  items: DictionaryOption[];
};
export type CreateDictionary = {
  code: string;
  name: string;
  publicReadable: boolean;
  enabled: boolean;
};
export const getDictionaryDraftList = (signal?: AbortSignal) =>
  readPublicDictionary<DictionaryType[]>('/api/v1/platform/dictionaries', signal);
export async function createDictionary(
  input: CreateDictionary
): Promise<DictionaryType> {
  return apiRequest<DictionaryType>(
    () => axios.post('/api/v1/platform/dictionaries', input),
    dictionaryError
  );
}
export const getEffectiveDictionary = (code: string, signal?: AbortSignal) =>
  readPublicDictionary<EffectiveDictionary>(
    `/api/v1/platform/dictionaries/${encodeURIComponent(code)}/effective`,
    signal
  );

export type DictionaryDraftItem = DictionaryOption & {
  id: string;
  everPublished: boolean;
};
export type DictionaryDraftGroup = {
  id: string;
  code: string;
  name: string;
  enabled: boolean;
  everPublished: boolean;
  memberIds: string[];
  memberSortOrders?: Record<string, number>;
};
export type DictionarySnapshotGroup = {
  id: string;
  code: string;
  name: string;
  enabled: boolean;
  memberValues: string[];
  memberSortOrders?: Record<string, number>;
};
export type DictionaryDraft = {
  code: string;
  name: string;
  publicReadable: boolean;
  enabled: boolean;
  draftRevision: number;
  publishedVersion: number;
  effectiveRevision: number;
  items: DictionaryDraftItem[];
  itemOrder: string[];
  groups: DictionaryDraftGroup[];
};
const draftPath = (code: string) =>
  `/api/v1/platform/dictionaries/${encodeURIComponent(code)}/draft`;
export const getDictionaryDraft = (code: string, signal?: AbortSignal) =>
  readPublicDictionary<DictionaryDraft>(draftPath(code), signal);
export async function saveDictionaryDraft(
  draft: DictionaryDraft
): Promise<DictionaryDraft> {
  const itemIds = new Set(draft.items.map((item) => item.id));
  return apiRequest<DictionaryDraft>(
    () => axios.put(draftPath(draft.code), {
      expectedDraftRevision: draft.draftRevision,
      name: draft.name,
      publicReadable: draft.publicReadable,
      enabled: draft.enabled,
      items: draft.items.map(
        ({ id, value, label, description, enabled, sortOrder }) => ({
          id,
          value,
          label,
          description,
          enabled,
          sortOrder,
        })
      ),
      itemOrder: draft.itemOrder,
      // Preserve legacy groups in aggregate saves, pruning only deleted items.
      groups: draft.groups.map(
        ({ id, code, name, enabled, memberIds, memberSortOrders }) => {
          const members = memberIds.filter((id) => itemIds.has(id));
          let nextRank = Math.max(0, ...Object.values(memberSortOrders || {}));
          return {
            id,
            code,
            name,
            enabled,
            memberIds: members,
            memberOrder: members,
            memberSortOrders: Object.fromEntries(
              members.map((memberId) => [
                memberId,
                memberSortOrders?.[memberId] ??
                  (memberSortOrders
                    ? Math.min(++nextRank, 2147483647)
                    : memberIds.indexOf(memberId) + 1),
              ])
            ),
          };
        }
      ),
    }),
    dictionaryError
  );
}

export type DictionaryHistory = {
  version: number;
  status: string;
  createdAt: string;
  createdBy: string;
  snapshot?: Omit<
    EffectiveDictionary,
    'code' | 'publishedVersion' | 'status' | 'effectiveRevision'
  >;
};
const managementPath = (code: string) =>
  `/api/v1/platform/dictionaries/${encodeURIComponent(code)}`;
export const getDictionaryHistory = (code: string, signal?: AbortSignal) =>
  readPublicDictionary<DictionaryHistory[]>(`${managementPath(code)}/versions`, signal);
export const getDictionaryHistoryDetail = (code: string, version: number) =>
  readPublicDictionary<DictionaryHistory>(
    `${managementPath(code)}/versions/${version}`
  );
export async function changeDictionaryVersion(
  code: string,
  action: 'publish' | 'disable' | 'rollback',
  body: {
    expectedVersion: number;
    expectedEffectiveRevision: number;
    expectedDraftRevision?: number;
    targetVersion?: number;
    idempotencyKey: string;
  }
) {
  const result = await apiRequest(
    () => axios.post(`${managementPath(code)}/${action}`, body),
    dictionaryError
  );
  window.dispatchEvent(new Event('summer:dictionary-version'));
  return result;
}
