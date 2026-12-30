import React, { useMemo, useState } from 'react';
import { Alert, Button, Select, SelectProps } from '@arco-design/web-react';
import { IconStar, IconStarFill } from '@arco-design/web-react/icon';
import styles from './style.module.less';

type Choice = { id: string; name: string };

export function usePinnedListFilter<T extends Choice>(
  choices: T[],
  storageKey: string | undefined,
  allLabel?: string,
  defaultPinnedCount = 3
) {
  const saved = useMemo(() => {
    try {
      const ids = storageKey && JSON.parse(localStorage.getItem(storageKey));
      if (Array.isArray(ids) && ids.every((id) => typeof id === 'string'))
        return ids as string[];
    } catch {
      /* Unavailable storage or an old preference uses the default buttons. */
    }
    return undefined;
  }, [storageKey]);
  const [pins, setPins] = useState<{ key?: string; ids: string[] }>();
  const [activeId, select] = useState<string>();
  const [preferenceError, setPreferenceError] = useState('');
  const ids = pins && pins.key === storageKey ? pins.ids : saved;
  const pinned = ids
    ? choices.filter((choice) => ids.includes(choice.id))
    : choices.slice(0, defaultPinnedCount);
  const active =
    choices.find((choice) => choice.id === activeId) ||
    (allLabel ? undefined : pinned[0]);

  function togglePin(id: string) {
    const current = ids || pinned.map((choice) => choice.id);
    const next = current.includes(id)
      ? current.filter((value) => value !== id)
      : [...current, id];
    try {
      if (storageKey) localStorage.setItem(storageKey, JSON.stringify(next));
      setPins({ key: storageKey, ids: next });
      if (active) select(active.id);
      setPreferenceError('');
    } catch {
      setPreferenceError('浏览器未能保存展示配置，请重试');
    }
  }

  return {
    active,
    toolbar: {
      choices,
      pinned,
      activeId: active?.id,
      select,
      togglePin,
      preferenceError,
      allLabel,
    },
  };
}

function PinnedOption({
  pinAction,
  ...option
}: React.ComponentProps<typeof Select.Option> & {
  pinAction: React.ReactNode;
}) {
  return (
    <div className={styles.option}>
      <Select.Option {...option} />
      {pinAction}
    </div>
  );
}

export function PinnedListFilter({
  kind,
  choices,
  pinned,
  activeId,
  select,
  togglePin,
  preferenceError,
  allLabel,
  actionsLabel,
  disabled,
  selectProps,
  getPopupContainer,
  children,
}: ReturnType<typeof usePinnedListFilter>['toolbar'] & {
  kind: string;
  actionsLabel?: string;
  disabled?: boolean;
  selectProps?: Pick<
    SelectProps,
    | 'triggerElement'
    | 'triggerProps'
    | 'dropdownRender'
    | 'placeholder'
    | 'inputValue'
    | 'onVisibleChange'
  >;
  getPopupContainer?: (trigger: HTMLElement) => Element;
  children?: React.ReactNode;
}) {
  return (
    <>
      <div
        className={styles.toolbar}
        role="search"
        aria-label={`按${kind}筛选`}
      >
        <Select
          {...selectProps}
          className={styles.search}
          aria-label={`搜索${kind}`}
          placeholder={selectProps?.placeholder ?? `搜索并选择${kind}`}
          showSearch
          disabled={disabled}
          getPopupContainer={getPopupContainer}
          value={activeId}
          onChange={select}
          filterOption={(input, option) =>
            option.props.children
              .toLowerCase()
              .includes(input.trim().toLowerCase())
          }
          notFoundContent={`没有匹配的${kind}`}
        >
          {choices.map((choice) => {
            const isPinned = pinned.includes(choice);
            const label =
              (isPinned ? '取消常显：' : '设为常显：') + choice.name;
            return (
              <PinnedOption
                key={choice.id}
                value={choice.id}
                isSelectOption
                pinAction={
                  <Button
                    aria-label={label}
                    title={label}
                    aria-pressed={isPinned}
                    type="text"
                    size="small"
                    icon={isPinned ? <IconStarFill /> : <IconStar />}
                    onMouseDown={(event) => event.preventDefault()}
                    onClick={() => togglePin(choice.id)}
                  />
                }
              >
                {choice.name}
              </PinnedOption>
            );
          })}
        </Select>
        <Button.Group
          className={styles.pinned}
          {...{ role: 'group', 'aria-label': '常显' + kind }}
        >
          {allLabel && (
            <Button
              type={activeId ? 'secondary' : 'primary'}
              disabled={disabled}
              aria-pressed={!activeId}
              onClick={() => select(undefined)}
            >
              {allLabel}
            </Button>
          )}
          {pinned.map((choice) => (
            <Button
              key={choice.id}
              disabled={disabled}
              type={activeId === choice.id ? 'primary' : 'secondary'}
              aria-pressed={activeId === choice.id}
              onClick={() => select(choice.id)}
            >
              {choice.name}
            </Button>
          ))}
        </Button.Group>
        {children && (
          <Button.Group
            className={styles.actions}
            {...{ role: 'group', 'aria-label': actionsLabel }}
          >
            {children}
          </Button.Group>
        )}
      </div>
      {preferenceError && <Alert type="error" content={preferenceError} />}
    </>
  );
}
