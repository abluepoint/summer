import React, { createContext, useCallback, useContext, useEffect, useRef, useState } from 'react';
import { showActionError } from '@/auth/requestErrors';
import { call } from '@/pages/permissions/api';
import { useMessageDeletion } from './deletion';

export type Entry = {
  id: string;
  title: string;
  content: string;
  createdAt: string;
  unread: boolean;
  agentSession?: { tenantId?: string; enterpriseId?: string; sessionId: string; threadId?: string | null } | null;
};
type Page = { items: Entry[]; total: number; unread: number; newest: string | null };
const base = '/api/v1/profile/messages';

function useSound(subject?: string) {
  const key = 'summer.messageSound.' + subject;
  const [enabled, setEnabled] = useState(true);
  const context = useRef<AudioContext>();
  useEffect(() => {
    try { setEnabled(localStorage.getItem(key) !== 'off'); } catch { setEnabled(true); }
  }, [key]);
  const unlock = useCallback(() => {
    if (!window.AudioContext) return;
    try {
      const audio = context.current || (context.current = new AudioContext());
      if (audio.state === 'suspended') void audio.resume().catch(() => undefined);
    } catch { /* The badge is still available when audio is disabled. */ }
  }, []);
  useEffect(() => {
    if (!subject || !enabled) return;
    window.addEventListener('pointerup', unlock);
    window.addEventListener('keydown', unlock);
    return () => {
      window.removeEventListener('pointerup', unlock);
      window.removeEventListener('keydown', unlock);
      void context.current?.close().catch(() => undefined);
      context.current = undefined;
    };
  }, [subject, enabled, unlock]);
  const play = useCallback(() => {
    const audio = context.current;
    if (audio?.state !== 'running') return;
    const note = audio.createOscillator();
    const volume = audio.createGain();
    const now = audio.currentTime;
    note.frequency.setValueAtTime(660, now);
    note.frequency.setValueAtTime(880, now + 0.12);
    volume.gain.setValueAtTime(0, now);
    volume.gain.linearRampToValueAtTime(0.1, now + 0.02);
    volume.gain.exponentialRampToValueAtTime(0.001, now + 0.45);
    note.connect(volume).connect(audio.destination);
    note.start(now);
    note.stop(now + 0.46);
  }, []);
  return { enabled, play, toggle(value: boolean) {
    if (value) unlock();
    setEnabled(value);
    try { localStorage.setItem(key, value ? 'on' : 'off'); } catch { /* Session only. */ }
  } };
}

function useInboxState(subject?: string) {
  const [snapshot, setSnapshot] = useState<{ owner: string; page: Page }>();
  const [failed, setFailed] = useState(false);
  const [revision, setRevision] = useState(0);
  const [saving, setSaving] = useState(false);
  const sound = useSound(subject);
  const { play } = sound;
  const disconnect = useRef<() => void>();
  const latest = useRef<string | null>();
  const refresh = useCallback(() => setRevision(n => n + 1), []);
  const deletion = useMessageDeletion('inbox', async target => {
    if ('throughId' in target) {
      const action = target.onlyRead ? '/clear-read-through' : '/clear-through';
      await call(base, '/' + target.throughId + action, 'POST');
    } else await call(base, '/' + target.id, 'DELETE');
    refresh();
  });
  const { requestDelete } = deletion;
  useEffect(() => {
    latest.current = undefined;
    requestDelete(undefined);
    setSnapshot(undefined);
    setFailed(false);
  }, [subject, requestDelete]);
  useEffect(() => {
    if (!subject) return;
    let retry: number;
    let closed = false;
    let source: EventSource;
    function connect() {
      if (closed) return;
      source = new EventSource(base + '/events');
      // Subscribe before reading: the snapshot also covers changes during a disconnect.
      source.addEventListener('ready', refresh);
      source.addEventListener('changed', refresh);
      source.onerror = () => {
        source.close();
        if (closed) return;
        retry = window.setTimeout(connect, 5000);
      };
    }
    disconnect.current = () => {
      closed = true;
      window.clearTimeout(retry);
      source?.close();
    };
    connect();
    window.addEventListener('focus', refresh);
    return () => {
      disconnect.current?.();
      window.removeEventListener('focus', refresh);
    };
  }, [subject, refresh]);
  useEffect(() => {
    if (!subject) return;
    let active = true;
    let timer: number;
    async function load() {
      try {
        const page = await call<Page>(base, '');
        if (!active) return;
        const previous = latest.current;
        latest.current = page.newest;
        setSnapshot({ owner: subject, page });
        setFailed(false);
        // Removing the newest message can expose an older unread one.
        if (previous !== undefined && page.items[0]?.unread
          && (previous === null || BigInt(page.newest) > BigInt(previous))) play();
      } catch (error) {
        if (!active) return;
        setFailed(true);
        if (error.status === 401 || error.status === 403) {
          disconnect.current?.();
          setSnapshot(undefined);
          return;
        }
        timer = window.setTimeout(load, 5000);
      }
    }
    // Normally ready triggers the initial read. Keep the inbox usable if a proxy blocks SSE.
    if (revision === 0) timer = window.setTimeout(load, 3000);
    else void load();
    return () => {
      active = false;
      window.clearTimeout(timer);
    };
  }, [subject, revision, play]);
  async function read(id: string, all = false) {
    if (saving) return;
    setSaving(true);
    try {
      await call(base, '/' + id + (all ? '/read-through' : '/read'), 'POST');
      refresh();
    } catch (error) { showActionError(error, '无法标记已读，请重试'); }
    finally { setSaving(false); }
  }
  return { subject, page: subject && snapshot?.owner === subject ? snapshot.page : undefined,
    failed, saving: saving || deletion.deleting, sound, requestDelete, read, refresh, revision,
    dialog: deletion.dialog };
}

type InboxAccess = { agentExecutionAvailable: boolean };
const Inbox = createContext<ReturnType<typeof useInboxState> & InboxAccess>(null);
export const useInbox = () => useContext(Inbox);
export function InboxProvider({ subject, agentExecutionAvailable, children }: InboxAccess & {
  subject?: string;
  children: React.ReactNode;
}) {
  const value = useInboxState(subject);
  return <Inbox.Provider value={{ ...value, agentExecutionAvailable }}>{children}{value.dialog}</Inbox.Provider>;
}

export function useHistoryPage(index: number) {
  const { subject, revision, page } = useInbox();
  const [result, setResult] = useState<{ owner: string; index: number; data?: Page }>();
  useEffect(() => {
    if (!subject || !index) return;
    let active = true;
    call<Page>(base, '?page=' + index).then(data => {
      if (active) setResult({ owner: subject, index, data });
    }).catch(() => {
      if (active) setResult({ owner: subject, index });
    });
    return () => { active = false; };
  }, [index, subject, revision, page?.newest, page?.unread, page?.total]);
  if (!index) return page;
  return result?.owner === subject && result?.index === index ? result.data || null : undefined;
}
