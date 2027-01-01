import React, { useEffect, useRef, useState } from 'react';
import { Dropdown, Input, Menu } from '@arco-design/web-react';
import {
  IconCheck,
  IconDown,
  IconMenu,
  IconSearch,
} from '@arco-design/web-react/icon';
import { resolveMenuIcon } from '@/menu/icons';
import type { BusinessMenu } from '@/menu/navigationAreas';
import useLocale from '@/utils/useLocale';
import MobileNavigationDrawer from './MobileNavigationDrawer';
import styles from './style/index.module.less';

export type BusinessNavigationProps = {
  business: BusinessMenu[];
  currentKey?: string;
  mobile: boolean;
  onNavigate: (key: string) => void;
};

type BusinessPagesProps = Omit<BusinessNavigationProps, 'mobile'>;
const searchThreshold = 6;

function PageIcon({ page }: { page: BusinessMenu['root'] }) {
  const Icon = resolveMenuIcon(page.key, page.iconKey);
  if (!Icon || (!page.iconKey && Icon === IconMenu)) return null;
  return <Icon aria-hidden="true" />;
}

function BusinessPages({
  business,
  currentKey,
  onNavigate,
}: BusinessPagesProps) {
  const t = useLocale();
  const [search, setSearch] = useState('');
  const list = useRef<HTMLDivElement>(null);
  const selected = useRef<HTMLButtonElement>(null);
  const searchable =
    business.reduce((count, menu) => count + menu.pages.length, 0) >
    searchThreshold;
  const term = searchable ? search.trim().toLowerCase() : '';
  useEffect(() => {
    list.current.scrollTop = 0;
    if (!term) selected.current?.scrollIntoView({ block: 'nearest' });
  }, [term, currentKey]);
  const label = (name: string) =>
    typeof t[name] === 'string' ? t[name] : name;
  const groups = business
    .map(({ root, pages, grouped: isGroup }) => {
      const title = isGroup ? root.name : label(root.name);
      const grouped = pages.length > 1 || pages[0].key !== root.key;
      const matches = title.toLowerCase().includes(term)
        ? pages
        : pages.filter((page) => label(page.name).toLowerCase().includes(term));
      return { key: root.key, title: grouped ? title : undefined, matches };
    })
    .filter(({ matches }) => matches.length);

  return (
    <>
      {searchable && (
        <div className={styles['business-search']}>
          <Input
            allowClear
            prefix={<IconSearch aria-hidden="true" />}
            aria-label={t['navbar.searchBusiness']}
            placeholder={t['navbar.searchBusiness']}
            value={search}
            onChange={setSearch}
          />
        </div>
      )}
      <div ref={list} className={styles['business-pages']}>
        {!groups.length && <p role="status">{t['navbar.noBusinessResults']}</p>}
        {groups.map(({ key, title, matches }) => (
          <div key={key} role={title ? 'group' : undefined} aria-label={title}>
            {title && <h3>{title}</h3>}
            {matches.map((page) => {
              const active = page.key === currentKey;
              return (
                <button
                  key={page.key}
                  ref={active ? selected : undefined}
                  type="button"
                  aria-current={active ? 'page' : undefined}
                  onClick={() => onNavigate(page.key)}
                >
                  <PageIcon page={page} />
                  <span>{label(page.name)}</span>
                  {active && <IconCheck aria-hidden="true" />}
                </button>
              );
            })}
          </div>
        ))}
      </div>
    </>
  );
}

function MobileBusinessMenu({
  business,
  currentKey,
  onNavigate,
}: BusinessPagesProps) {
  const t = useLocale();
  const [open, setOpen] = useState(false);
  useEffect(() => setOpen(false), [currentKey]);
  const active = business.find(({ pages }) =>
    pages.some((page) => page.key === currentKey)
  );
  const root = active?.root ?? (business.length === 1 ? business[0].root : undefined);
  const entry = root?.businessSidebar
    ? root
    : active?.pages.find((page) => page.key === currentKey);
  const title = t['navbar.business'];
  const name = entry
    ? t[entry.name] || entry.name
    : t['navbar.businessShort'];
  return (
    <nav aria-label={title} className={styles.business}>
      <button
        type="button"
        className={styles.destination}
        aria-label={entry ? name + ' · ' + title : title}
        aria-current={active ? 'page' : undefined}
        aria-controls="mobile-business-navigation"
        aria-expanded={open}
        aria-haspopup="dialog"
        title={entry ? name : title}
        onClick={() => setOpen(true)}
      >
        <span>{name}</span>
        <IconDown aria-hidden="true" />
      </button>
      <MobileNavigationDrawer
        id="mobile-business-navigation"
        title={title}
        open={open}
        setOpen={setOpen}
      >
        <BusinessPages
          business={business}
          currentKey={currentKey}
          onNavigate={(key) => {
            setOpen(false);
            onNavigate(key);
          }}
        />
      </MobileNavigationDrawer>
    </nav>
  );
}

export default function BusinessNavigation({
  business,
  currentKey,
  mobile,
  onNavigate,
}: BusinessNavigationProps) {
  const t = useLocale();
  if (!business.length) return null;
  if (mobile && (business.length > 1 || business[0].pages.length > 1)) {
    return (
      <MobileBusinessMenu
        business={business}
        currentKey={currentKey}
        onNavigate={onNavigate}
      />
    );
  }
  return (
    <nav aria-label={t['navbar.business']} className={styles.business}>
      {business.map(({ root, pages, grouped }) => {
        const current = pages.find((page) => page.key === currentKey);
        const multiple =
          !mobile && !root.businessSidebar && (grouped || pages.length > 1);
        const entry =
          mobile && !root.businessSidebar ? current || pages[0] : root;
        const name =
          (grouped && !mobile) || typeof t[entry.name] !== 'string'
            ? entry.name
            : t[entry.name];
        const Icon = resolveMenuIcon(entry.key, entry.iconKey);
        const button = (
          <button
            key={root.key}
            type="button"
            className={styles.destination}
            aria-current={current ? 'page' : undefined}
            aria-haspopup={multiple ? 'menu' : undefined}
            title={name}
            onClick={multiple ? undefined : () => onNavigate(pages[0].key)}
          >
            {Icon && <Icon aria-hidden="true" />}
            <span>{name}</span>
            {multiple && <IconDown aria-hidden="true" />}
          </button>
        );
        if (!multiple) return button;
        return (
          <Dropdown
            key={root.key}
            trigger="click"
            position="bl"
            triggerProps={{ escToClose: true }}
            droplist={
              <Menu
                selectedKeys={current ? [currentKey] : []}
                onClickMenuItem={onNavigate}
              >
                {pages.map((page) => (
                  <Menu.Item key={page.key}>
                    <span className={styles['business-option']}>
                      <PageIcon page={page} />
                      {t[page.name] || page.name}
                    </span>
                  </Menu.Item>
                ))}
              </Menu>
            }
          >
            {button}
          </Dropdown>
        );
      })}
    </nav>
  );
}
