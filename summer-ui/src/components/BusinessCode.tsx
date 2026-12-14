import React, { useContext } from 'react';
import { Message } from '@arco-design/web-react';
import { IconCopy } from '@arco-design/web-react/icon';
import { GlobalContext } from '@/context';
import copy from 'copy-to-clipboard';

export function matchesCode(code: string | null | undefined, query: string) {
  const compact = (s: string) => s.toUpperCase().replace(/[ -]/g, '');
  return !!code && compact(code) === compact(query);
}

export default function BusinessCode({
  code,
  legacyId,
  iconOnly,
  menuItem,
}: {
  code?: string | null;
  legacyId?: string;
  iconOnly?: boolean;
  menuItem?: { onSelect: () => void };
}) {
  const english = useContext(GlobalContext).lang === 'en-US';
  const value = code || legacyId;
  if (!value) return null;
  const label = code
    ? english ? 'Copy number' : '复制编号'
    : english ? 'Copy original ID' : '复制原始 ID';
  function handleCopy(event: React.MouseEvent<HTMLButtonElement>) {
    event.stopPropagation();
    if (copy(value)) Message.success(english ? 'Copied' : '已复制');
    else Message.error(english ? 'Copy failed' : '复制失败');
    menuItem?.onSelect();
  }
  if (menuItem) {
    return (
      <button type="button" role="menuitem" tabIndex={-1} onClick={handleCopy}>
        <IconCopy aria-hidden />
        {label}
      </button>
    );
  }
  return (
    <button
      type="button"
      title={label}
      aria-label={label + ' ' + value}
      style={{
        display: 'inline-flex', alignItems: 'center', gap: 4, width: 'fit-content',
        fontSize: 12, fontVariantNumeric: 'tabular-nums', lineHeight: '20px',
        whiteSpace: 'nowrap', padding: iconOnly ? '6px 4px' : 0, border: 0, cursor: 'pointer',
        color: 'var(--color-text-3)', background: 'transparent',
      }}
      onClick={handleCopy}
    >
      {!iconOnly && (code || (english ? 'Historical record' : '历史记录'))}
      <IconCopy />
    </button>
  );
}
