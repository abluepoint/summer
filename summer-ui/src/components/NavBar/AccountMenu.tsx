import React, { useEffect, useRef, useState } from 'react';
import {
  Avatar,
  Divider,
  Dropdown,
  Menu,
  Message,
} from '@arco-design/web-react';
import {
  IconCheck,
  IconDashboard,
  IconDown,
  IconExperiment,
  IconHome,
  IconInteraction,
  IconLoading,
  IconPoweroff,
  IconUser,
} from '@arco-design/web-react/icon';
import { useDispatch, useSelector } from 'react-redux';
import { matchPath, useHistory, useLocation } from 'react-router-dom';
import { GlobalState } from '@/store';
import { getAccessTokenFromMemory, signOut } from '@/auth/oidc';
import useActiveEnterprise, { CustomerType } from '@/hooks/useActiveEnterprise';
import { platformManagementPaths } from '@/menu/managementNavigation';
import useLocale from '@/utils/useLocale';
import styles from './style/account-menu.module.less';

function TenantIcon({ type }: { type?: CustomerType }) {
  if (type === 'PERSONAL') return <IconUser />;
  if (type === 'FAMILY') return <IconHome />;
  return (
    <svg
      width="1em"
      height="1em"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.8"
      strokeLinejoin="round"
      aria-hidden="true"
    >
      <path d="M2 21h20M4 21V3h11v18M15 9h5v12M7 7h1m3 0h1m-5 4h1m3 0h1M8 21v-5h3v5" />
    </svg>
  );
}

export default function AccountMenu({
  personalCenterAvailable,
  mobile,
}: {
  personalCenterAvailable: boolean;
  mobile: boolean;
}) {
  const t = useLocale();
  const tenant = useActiveEnterprise();
  const history = useHistory();
  const { pathname } = useLocation();
  const platformPage =
    pathname.startsWith('/platform/') ||
    Boolean(
      matchPath(pathname, { path: platformManagementPaths, exact: true })
    );
  const showTenant =
    tenant.options.length > 0 &&
    (!platformPage ||
      tenant.options.some((option) => option.customerType === 'PERSONAL'));
  const { customer } = tenant;
  const tenantName = customer?.displayName || t['navbar.chooseTenant'];
  const tenantType =
    customer && t['navbar.tenant.' + (customer.customerType || 'ENTERPRISE')];
  const [open, setOpen] = useState(false);
  const button = useRef<HTMLButtonElement>(null);
  useEffect(() => setOpen(false), [pathname, mobile]);

  const { userInfo, userLoading, avatarRevision } = useSelector(
    (state: GlobalState) => state
  );
  const dispatch = useDispatch();
  const subject = userInfo?.subject;

  useEffect(() => {
    if (!subject) return;
    const controller = new AbortController();
    let avatar: string;
    getAccessTokenFromMemory()
      .then(async (token) => {
        if (!token || controller.signal.aborted) return;
        // Development Mock.js wraps XHR without forwarding the binary response type.
        const response = await fetch('/api/v1/profile/avatar', {
          headers: { Authorization: `Bearer ${token}` },
          signal: controller.signal,
        });
        if (response.status !== 200) return;
        const blob = await response.blob();
        if (
          controller.signal.aborted ||
          !['image/png', 'image/jpeg'].includes(blob.type)
        )
          return;
        avatar = URL.createObjectURL(blob);
        dispatch({ type: 'update-avatar', payload: { subject, avatar } });
      })
      .catch(() => undefined);
    return () => {
      controller.abort();
      if (avatar) {
        URL.revokeObjectURL(avatar);
        dispatch({ type: 'update-avatar', payload: { subject } });
      }
    };
  }, [subject, avatarRevision, dispatch]);

  async function logout() {
    try {
      await signOut();
    } catch {
      window.location.replace('/login?logoutError');
    }
  }

  if (!userInfo) return null;

  function onMenuItemClick(key: string) {
    if (key.startsWith('tenant:')) {
      tenant.change(key.slice('tenant:'.length));
    } else if (key === 'logout') {
      logout();
    } else if (key === 'personal-center') {
      history.push('/personal-center');
    } else {
      Message.info(`You clicked ${key}`);
    }
  }

  const droplist = (
    <Menu
      className={styles.menu}
      aria-label={t['navbar.accountMenu']}
      onClickMenuItem={onMenuItemClick}
      onKeyDown={(event) => {
        if (event.key === 'Escape') {
          setOpen(false);
          button.current?.focus();
        }
      }}
    >
      <div className={styles.identity} role="presentation">
        <span>{t['navbar.account']}</span>
        <strong>{userInfo.name}</strong>
      </div>
      {showTenant && (
        <Menu.ItemGroup
          className={styles.tenants}
          title={t['navbar.switchTenant']}
        >
          {tenant.options.map(({ value, displayName, customerType }) => {
            const selected = value === tenant.tenantId;
            return (
              <Menu.Item
                key={`tenant:${value}`}
                className={styles.tenant}
                role="menuitemradio"
                aria-checked={selected}
                aria-disabled={tenant.busy}
                disabled={tenant.busy}
              >
                <TenantIcon type={customerType} />
                <span className={styles.name}>{displayName}</span>
                <span className={styles.type}>
                  {t['tenant.' + (customerType || 'ENTERPRISE')]}
                </span>
                <IconCheck className={styles.check} aria-hidden="true" />
              </Menu.Item>
            );
          })}
        </Menu.ItemGroup>
      )}
      {personalCenterAvailable && (
        <Menu.Item key="personal-center">
          <IconUser className={styles['dropdown-icon']} />
          {t['menu.user']}
        </Menu.Item>
      )}
      <Menu.SubMenu
        key="more"
        title={
          <div>
            <IconExperiment className={styles['dropdown-icon']} />
            {t['message.seeMore']}
          </div>
        }
      >
        <Menu.Item key="workplace">
          <IconDashboard className={styles['dropdown-icon']} />
          {t['menu.dashboard.workplace']}
        </Menu.Item>
        <Menu.Item key="card list">
          <IconInteraction className={styles['dropdown-icon']} />
          {t['menu.list.cardList']}
        </Menu.Item>
      </Menu.SubMenu>

      <Divider />
      <Menu.Item key="logout">
        <IconPoweroff className={styles['dropdown-icon']} />
        {t['navbar.logout']}
      </Menu.Item>
    </Menu>
  );

  return (
    <Dropdown
      trigger="click"
      position="br"
      disabled={userLoading}
      droplist={droplist}
      popupVisible={open}
      onVisibleChange={setOpen}
      getPopupContainer={(node) => node.closest('header') || document.body}
      triggerProps={{ escToClose: true }}
    >
      <button
        ref={button}
        className={styles.trigger}
        type="button"
        aria-haspopup="menu"
        aria-expanded={open}
        aria-label={
          showTenant
            ? [t['navbar.accountMenu'], tenantName, tenantType]
                .filter(Boolean)
                .join(' · ')
            : t['navbar.accountMenu']
        }
      >
        <Avatar size={mobile ? 26 : 32}>
          {userLoading ? (
            <IconLoading />
          ) : userInfo.avatar ? (
            <img alt="" src={userInfo.avatar} />
          ) : (
            <IconUser />
          )}
        </Avatar>
        {showTenant && (
          <>
            <span
              className={styles.current}
              aria-label={t['navbar.activeTenant']}
              aria-busy={tenant.busy}
              title={customer?.displayName}
            >
              {tenantName}
            </span>
            <IconDown className={styles.caret} />
          </>
        )}
      </button>
    </Dropdown>
  );
}
