import locale from '@/locale';
import { Message } from '@arco-design/web-react';
import { classifyBusinessFailure } from './recovery.mjs';

export class AuthenticationUnavailable extends Error {}

/** Page actions receive normalized failures from readFailure (0 means no response). */
export function showActionError(
  error: unknown,
  content: string,
  id = `summer:action:${content}`
) {
  const status = (error as { status?: number })?.status;
  // Authentication, access denial and network failures already belong to the interceptor.
  if (
    error instanceof AuthenticationUnavailable ||
    classifyBusinessFailure(status, status !== 0) !== 'other'
  )
    return;
  const action = (error as { recoveryAction?: string })?.recoveryAction;
  const language = localStorage.getItem('arco-lang') === 'en-US' ? 'en-US' : 'zh-CN';
  const text = locale[language];
  if (action === 'CONTACT_ADMIN') content = text['auth.forbidden'];
  if (action === 'RETRY_LATER' && !content.includes(text['failure.retryLater']))
    content = [content, text['failure.retryLater']].join(' ');
  Message.error({ id, content });
}
