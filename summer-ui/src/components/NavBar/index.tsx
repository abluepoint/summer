import React, { useContext, useEffect, useRef, useState } from 'react';
import {
  Tooltip,
  Input,
  Avatar,
  Select,
  Dropdown,
  Menu,
  Divider,
  Message,
  Button,
  Trigger,
} from '@arco-design/web-react';
import {
  IconLanguage,
  IconNotification,
  IconSunFill,
  IconMoonFill,
  IconUser,
  IconSettings,
  IconPoweroff,
  IconExperiment,
  IconDashboard,
  IconInteraction,
  IconLoading,
  IconMore,
} from '@arco-design/web-react/icon';
import { useDispatch, useSelector } from 'react-redux';
import { GlobalState } from '@/store';
import { GlobalContext } from '@/context';
import useLocale from '@/utils/useLocale';
import { SystemLogo, useSystemBranding } from '@/systemBranding';
import MessageBox from '@/components/MessageBox';
import IconButton from './IconButton';
import Settings from '../Settings';
import styles from './style/index.module.less';
import defaultLocale from '@/locale';
import { getAccessTokenFromMemory, signOut } from '@/auth/oidc';
import { matchPath, useHistory, useLocation } from 'react-router-dom';
import { platformManagementPaths } from '@/menu/managementNavigation';
import useActiveEnterprise from '@/hooks/useActiveEnterprise';
import cs from 'classnames';

function Navbar({
  show,
  mobile,
  navigationTrigger,
  personalCenterAvailable,
}: {
  show: boolean;
  mobile: boolean;
  navigationTrigger?: React.ReactNode;
  personalCenterAvailable: boolean;
}) {
  const tenant = useActiveEnterprise();
  const history = useHistory();
  const { pathname } = useLocation();
  const platformPage =
    pathname.startsWith('/platform/') ||
    Boolean(
      matchPath(pathname, { path: platformManagementPaths, exact: true })
    );
  const showTenant = !platformPage || tenant.options.some((option) => option.customerType === 'PERSONAL');
  const t = useLocale();
  const { branding } = useSystemBranding();
  const { userInfo, userLoading, avatarRevision } = useSelector(
    (state: GlobalState) => state
  );
  const dispatch = useDispatch();
  const subject = userInfo?.subject;
  const [moreOpen, setMoreOpen] = useState(false);
  const moreButton = useRef<HTMLButtonElement>(null);

  useEffect(() => setMoreOpen(false), [pathname, mobile, show]);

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

  const { setLang, lang, theme, setTheme } = useContext(GlobalContext);
  const languages = [
    { label: '中文', value: 'zh-CN' },
    { label: 'English', value: 'en-US' },
  ];
  const themeIcon = theme !== 'dark' ? <IconMoonFill /> : <IconSunFill />;
  const toggleTheme = () => setTheme(theme === 'light' ? 'dark' : 'light');

  function changeLanguage(value: string) {
    setLang(value);
    const nextLang = defaultLocale[value];
    Message.info(`${nextLang['message.lang.tips']}${value}`);
  }

  function closeMore() {
    setMoreOpen(false);
    moreButton.current?.focus();
  }

  async function logout() {
    try {
      await signOut();
    } catch {
      window.location.replace('/login?logoutError');
    }
  }

  function onMenuItemClick(key) {
    if (key === 'logout') {
      logout();
    } else if (key === 'personal-center') {
      history.push('/personal-center');
    } else {
      Message.info(`You clicked ${key}`);
    }
  }

  const search = (
    <Input.Search
      className={styles.round}
      aria-label={t['navbar.search.placeholder']}
      placeholder={t['navbar.search.placeholder']}
    />
  );
  const notifications = (
    <MessageBox trigger={mobile ? 'click' : 'hover'}>
      <IconButton
        icon={<IconNotification />}
        aria-label={t['navbar.notifications']}
        type={mobile ? 'text' : 'secondary'}
        shape={mobile ? 'square' : 'circle'}
      />
    </MessageBox>
  );

  const moreActions = mobile && (
    <Trigger
      trigger="click"
      position="br"
      popupAlign={{ bottom: 8 }}
      escToClose
      popupVisible={moreOpen}
      onVisibleChange={setMoreOpen}
      getPopupContainer={(node) => node.parentElement}
      unmountOnExit={false}
      popup={() => (
        <div
          className={styles['mobile-actions']}
          id="mobile-header-actions"
          role="group"
          aria-label={t['navbar.moreActions']}
          onKeyDown={(event) => {
            if (event.key === 'Escape') closeMore();
          }}
        >
          {search}
          {showTenant && (
            <label>
              {t['navbar.activeTenant']}
              <select
                value={tenant.enterpriseId}
                onChange={(event) => tenant.change(event.target.value)}
                disabled={tenant.busy}
              >
                <option value="" disabled>
                  {t['navbar.chooseTenant']}
                </option>
                {tenant.options.map(({ value, label }) => (
                  <option key={value} value={value}>
                    {label}
                  </option>
                ))}
              </select>
            </label>
          )}
          <label>
            {t['navbar.language']}
            <select
              value={lang}
              onChange={(event) => changeLanguage(event.target.value)}
            >
              {languages.map(({ value, label }) => (
                <option key={value} value={value}>
                  {label}
                </option>
              ))}
            </select>
          </label>
          <Button icon={themeIcon} onClick={toggleTheme}>
            {t[theme === 'light' ? 'navbar.darkMode' : 'navbar.lightMode']}
          </Button>
          <Settings
            onOpen={closeMore}
            trigger={
              <Button icon={<IconSettings />}>{t['settings.title']}</Button>
            }
          />
          {userInfo && !userLoading && (
            <div className={styles['mobile-account']}>
              <span>{userInfo.name}</span>
              {personalCenterAvailable && (
                <Button
                  icon={<IconUser />}
                  onClick={() => onMenuItemClick('personal-center')}
                >
                  {t['menu.user']}
                </Button>
              )}
              <Button icon={<IconPoweroff />} onClick={logout}>
                {t['navbar.logout']}
              </Button>
            </div>
          )}
        </div>
      )}
    >
      <IconButton
        ref={moreButton}
        icon={<IconMore />}
        type="text"
        shape="square"
        className={styles['more-button']}
        aria-label={t['navbar.moreActions']}
        aria-controls="mobile-header-actions"
        aria-expanded={moreOpen}
      />
    </Trigger>
  );

  if (!show) {
    if (mobile) {
      return (
        <div
          className={
            navigationTrigger
              ? styles['standalone-more']
              : styles['fixed-settings']
          }
        >
          {moreActions}
        </div>
      );
    }
    return (
      <div className={styles['fixed-settings']}>
        {showTenant && (
          <Select
            aria-label={t['navbar.activeTenant']}
            placeholder={t['navbar.chooseTenant']}
            value={tenant.enterpriseId || undefined}
            options={tenant.options}
            onChange={tenant.change}
            disabled={tenant.busy}
            style={{ width: 180 }}
          />
        )}
        <Settings
          trigger={
            <Button icon={<IconSettings />} type="primary" size="large" />
          }
        />
      </div>
    );
  }

  const droplist = (
    <Menu onClickMenuItem={onMenuItemClick}>
      <Menu.Item key="identity" disabled>
        <IconUser className={styles['dropdown-icon']} />
        {userInfo?.name}
      </Menu.Item>
      {personalCenterAvailable && (
        <Menu.Item key="personal-center">
          <IconUser className={styles['dropdown-icon']} />
          {t['menu.user']}
        </Menu.Item>
      )}
      <Menu.SubMenu
        key="more"
        title={
          <div style={{ width: 80 }}>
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

      <Divider style={{ margin: '4px 0' }} />
      <Menu.Item key="logout">
        <IconPoweroff className={styles['dropdown-icon']} />
        {t['navbar.logout']}
      </Menu.Item>
    </Menu>
  );

  return (
    <div className={cs(styles.navbar, { [styles.mobile]: mobile })}>
      <div className={styles.left}>
        {navigationTrigger}
        <div className={styles.logo}>
          <SystemLogo src={branding.logoUrl} />
          <div className={styles['logo-name']} title={branding.name}>
            {branding.name}
          </div>
        </div>
      </div>
      {mobile ? (
        <div className={styles['mobile-toolbar']}>
          {notifications}
          {moreActions}
        </div>
      ) : (
        <ul className={styles.right}>
          <li>
            {showTenant && (
              <Select
                aria-label={t['navbar.activeTenant']}
                placeholder={t['navbar.chooseTenant']}
                value={tenant.enterpriseId || undefined}
                options={tenant.options}
                onChange={tenant.change}
                disabled={tenant.busy}
                style={{ width: 180 }}
              />
            )}
          </li>
          <li>{search}</li>
          <li>
            <Select
              triggerElement={<IconButton icon={<IconLanguage />} />}
              options={languages}
              value={lang}
              triggerProps={{
                autoAlignPopupWidth: false,
                autoAlignPopupMinWidth: true,
                position: 'br',
              }}
              trigger="hover"
              onChange={changeLanguage}
            />
          </li>
          <li>{notifications}</li>
          <li>
            <Tooltip
              content={
                theme === 'light'
                  ? t['settings.navbar.theme.toDark']
                  : t['settings.navbar.theme.toLight']
              }
            >
              <IconButton icon={themeIcon} onClick={toggleTheme} />
            </Tooltip>
          </li>
          <Settings />
          {userInfo && (
            <li>
              <Dropdown
                droplist={droplist}
                position="br"
                disabled={userLoading}
              >
                <Avatar size={32} style={{ cursor: 'pointer' }}>
                  {userLoading ? (
                    <IconLoading />
                  ) : userInfo.avatar ? (
                    <img alt="avatar" src={userInfo.avatar} />
                  ) : (
                    <IconUser />
                  )}
                </Avatar>
              </Dropdown>
            </li>
          )}
        </ul>
      )}
    </div>
  );
}

export default Navbar;
