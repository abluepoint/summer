import React, { useEffect, useRef, useState } from 'react';
import { Button, Input } from '@arco-design/web-react';
import {
  IconCheck,
  IconDesktop,
  IconDown,
  IconStarFill,
  IconSwap,
} from '@arco-design/web-react/icon';
import {
  PinnedListFilter,
  usePinnedListFilter,
} from '@/components/PinnedListFilter';
import { moveInMenu } from './ModelPicker';
import type { ProjectRuntime } from './ProjectDialog';

const legacy = 'default-workspace';
type Option = { id: string; name: string };
type Props = {
  runtimes: ProjectRuntime[];
  runtimeId: string | null;
  hasDefaultWorkspace: boolean;
  preferenceKey?: string;
  mobile: boolean;
  disabled: boolean;
  onSwitch: (id: string | null) => void;
  describe: (id: string | null) => string;
  getPopupContainer: (node: HTMLElement) => Element;
};

function compactName(name: string) {
  const local = name.replace(/^本机\s*·?\s+/, '');
  if (local === 'Codex App Server') return 'Codex';
  if (local === 'Claude Code') return 'Claude';
  if (local === 'DeepSeek Harness') return 'DeepSeek';
  return local;
}

export default function RuntimePicker({
  runtimes,
  runtimeId,
  hasDefaultWorkspace,
  mobile,
  disabled,
  preferenceKey,
  onSwitch,
  describe,
  getPopupContainer,
}: Props) {
  const choices: Option[] = [...runtimes];
  if (hasDefaultWorkspace) choices.unshift({ id: legacy, name: '默认工作区' });
  const activeId = runtimeId ?? legacy;
  const active = choices.find((item) => item.id === activeId);
  const { toolbar } = usePinnedListFilter(
    choices,
    preferenceKey && preferenceKey + '/pinned-runtimes',
    undefined,
    0
  );
  function choose(id: string) {
    onSwitch(id === legacy ? null : id);
  }
  if (mobile) {
    const first = toolbar.pinned;
    return (
      <MobileRuntimePicker
        active={active}
        choices={[...first, ...choices.filter((item) => !first.includes(item))]}
        pinnedCount={first.length}
        disabled={disabled}
        choose={choose}
        describe={describe}
      />
    );
  }
  return (
    <DesktopRuntimePicker
      {...toolbar}
      active={active}
      kind="运行时"
      activeId={active?.id || '运行时不可用'}
      disabled={disabled}
      getPopupContainer={getPopupContainer}
      select={choose}
    />
  );
}

function DesktopRuntimePicker({
  active,
  ...filter
}: React.ComponentProps<typeof PinnedListFilter> & { active?: Option }) {
  const trigger = useRef<HTMLButtonElement>(null);
  const [open, setOpen] = useState(false);
  const [search, setSearch] = useState('');
  const name = active?.name || '运行时不可用';
  const label = '切换运行时，' + name;
  const pinned = active && filter.pinned.includes(active);
  return (
    <PinnedListFilter
      {...filter}
      selectProps={{
        triggerElement: (
          <Button
            ref={trigger}
            className="runtime-switch"
            type="text"
            title={label}
            aria-label={label}
            aria-haspopup="listbox"
            aria-expanded={open}
            icon={<IconSwap />}
            disabled={filter.disabled}
          >
            {!pinned && <span>{name}</span>}
          </Button>
        ),
        triggerProps: {
          autoAlignPopupWidth: false,
          popupStyle: { width: 280 },
        },
        inputValue: search,
        onVisibleChange: (visible) => {
          setOpen(visible);
          if (!visible) {
            setSearch('');
            trigger.current?.focus();
          }
        },
        dropdownRender: (options) => (
          <>
            <div className="runtime-search">
              <Input
                autoFocus
                aria-label="搜索运行时"
                placeholder="搜索运行时"
                value={search}
                onChange={setSearch}
              />
            </div>
            {options}
          </>
        ),
      }}
    />
  );
}

function MobileRuntimePicker({
  active,
  choices,
  pinnedCount,
  disabled,
  choose,
  describe,
}: {
  active?: Option;
  choices: Option[];
  pinnedCount: number;
  disabled: boolean;
  choose: (id: string) => void;
  describe: Props['describe'];
}) {
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const name = active?.name || '运行时不可用';
  const short = compactName(name);
  const unique =
    choices.filter((item) => compactName(item.name) === short).length === 1;
  useEffect(() => {
    if (!open) return;
    const current =
      root.current?.querySelector<HTMLButtonElement>('[aria-checked="true"]') ||
      root.current?.querySelector<HTMLButtonElement>('[role="menuitemradio"]');
    current?.focus();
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
      ref={root}
      className="runtime-mobile"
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
        className="runtime-trigger"
        aria-label={'切换运行时，' + name}
        aria-haspopup="menu"
        aria-expanded={open}
        disabled={disabled}
        onClick={() => setOpen(!open)}
        onKeyDown={(event) => {
          if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
            event.preventDefault();
            setOpen(true);
          }
        }}
      >
        <span>{unique ? short : name}</span>
        <IconDown aria-hidden />
      </button>
      {open && (
        <div
          role="menu"
          aria-label="切换运行时"
          className="runtime-menu"
          onKeyDown={moveInMenu}
        >
          {choices.map(({ id, name }, i) => {
            const checked = active?.id === id;
            return (
              <button
                key={id}
                type="button"
                role="menuitemradio"
                aria-checked={checked}
                tabIndex={checked || (!active && !i) ? 0 : -1}
                onClick={() => {
                  choose(id);
                  close();
                }}
              >
                {i < pinnedCount ? (
                  <IconStarFill aria-hidden />
                ) : (
                  <IconDesktop aria-hidden />
                )}
                <span>
                  <strong>{name}</strong>
                  <small>{describe(id === legacy ? null : id)}</small>
                </span>
                {checked && <IconCheck aria-hidden />}
              </button>
            );
          })}
        </div>
      )}
    </div>
  );
}
