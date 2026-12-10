import React, { useEffect, useRef, useState } from 'react';
import {
  IconCheck,
  IconCodeSquare,
  IconDown,
  IconLock,
  IconSafe,
} from '@arco-design/web-react/icon';
import { moveInMenu } from './ModelPicker';

const modes = {
  ASK: {
    label: '请求批准',
    text: '编辑外部文件和使用互联网时请求批准',
    icon: IconLock,
  },
  AUTO_REVIEW: {
    label: '帮我批准',
    text: '由 Codex 审查风险，需要人工决定时询问',
    icon: IconCodeSquare,
  },
  FULL_ACCESS: {
    label: '完全访问权限',
    text: '可访问互联网和运行机上当前系统账号可访问的文件',
    icon: IconSafe,
  },
};
export type PermissionPolicy = keyof typeof modes;

export default function PermissionPicker({
  value,
  policies,
  disabled,
  onChange,
}: {
  value: PermissionPolicy;
  policies: PermissionPolicy[];
  disabled: boolean;
  onChange: (value: PermissionPolicy) => void;
}) {
  const CurrentIcon = modes[value].icon;
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    if (!open) return;
    root.current
      ?.querySelector<HTMLButtonElement>('[aria-checked=true]')
      ?.focus();
    function outside(event: PointerEvent) {
      if (!root.current?.contains(event.target as Node)) setOpen(false);
    }
    document.addEventListener('pointerdown', outside);
    return () => document.removeEventListener('pointerdown', outside);
  }, [open]);
  function close() {
    setOpen(false);
    trigger.current?.focus();
  }
  return (
    <div
      className="execution-picker policy-picker"
      ref={root}
      onBlur={(event) => {
        if (
          event.relatedTarget &&
          !event.currentTarget.contains(event.relatedTarget as Node)
        )
          setOpen(false);
      }}
      onKeyDown={(event) => {
        if (open && event.key === 'Escape') {
          event.preventDefault();
          close();
        }
      }}
    >
      <button
        type="button"
        ref={trigger}
        className="picker-trigger"
        data-policy={value}
        aria-label={'权限策略，' + modes[value].label}
        aria-haspopup="menu"
        aria-expanded={open}
        disabled={disabled}
        onClick={() => setOpen(!open)}
        onKeyDown={(event) => {
          if (['ArrowDown', 'ArrowUp'].includes(event.key)) {
            event.preventDefault();
            setOpen(true);
          }
        }}
      >
        <CurrentIcon className="execution-policy-icon" aria-hidden />
        <span className="execution-policy-label">
          {value === 'FULL_ACCESS' ? '完全访问' : modes[value].label}
        </span>
        <IconDown aria-hidden />
      </button>
      {open && (
        <div className="picker-popup policy-popup">
          <div
            role="menu"
            aria-label="权限策略"
            className="picker-menu"
            onKeyDown={moveInMenu}
          >
            {policies.map((policy) => {
              const { label, text, icon: Icon } = modes[policy];
              return (
                <button
                  key={policy}
                  type="button"
                  role="menuitemradio"
                  aria-checked={value === policy}
                  data-policy={policy}
                  tabIndex={value === policy ? 0 : -1}
                  onClick={() => {
                    onChange(policy);
                    close();
                  }}
                >
                  <Icon aria-hidden />
                  <span>
                    <strong>{label}</strong>
                    <small>{text}</small>
                  </span>
                  {value === policy && <IconCheck aria-hidden />}
                </button>
              );
            })}
          </div>
        </div>
      )}
    </div>
  );
}
