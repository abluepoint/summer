import React, { useContext, useEffect } from 'react';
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

function Navbar({
  show,
  personalCenterAvailable,
}: {
  show: boolean;
  personalCenterAvailable: boolean;
}) {
  const tenant = useActiveEnterprise();
  const history = useHistory();
  const { pathname } = useLocation();
  const platformPage =
    pathname.startsWith('/platform/') ||
    Boolean(matchPath(pathname, { path: platformManagementPaths, exact: true }));
  const t = useLocale();
  const { branding } = useSystemBranding();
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
      .catch(() => {});
    return () => {
      controller.abort();
      if (avatar) {
        URL.revokeObjectURL(avatar);
        dispatch({ type: 'update-avatar', payload: { subject } });
      }
    };
  }, [subject, avatarRevision, dispatch]);

  const { setLang, lang, theme, setTheme } = useContext(GlobalContext);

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

  if (!show) {
    return (
      <div className={styles['fixed-settings']}>
        {!platformPage && <Select aria-label="全局活动租户" placeholder="选择活动租户" value={tenant.enterpriseId || undefined} options={tenant.options} onChange={tenant.change} disabled={tenant.busy} style={{ width: 180 }} />}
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
    <div className={styles.navbar}>
      <div className={styles.left}>
        <div className={styles.logo}>
          <SystemLogo src={branding.logoUrl} />
          <div className={styles['logo-name']} title={branding.name}>
            {branding.name}
          </div>
        </div>
      </div>
      <ul className={styles.right}>
        <li>
          {!platformPage && <Select aria-label="全局活动租户" placeholder="选择活动租户" value={tenant.enterpriseId || undefined} options={tenant.options} onChange={tenant.change} disabled={tenant.busy} style={{ width: 180 }} />}
        </li>
        <li>
          <Input.Search
            className={styles.round}
            placeholder={t['navbar.search.placeholder']}
          />
        </li>
        <li>
          <Select
            triggerElement={<IconButton icon={<IconLanguage />} />}
            options={[
              { label: '中文', value: 'zh-CN' },
              { label: 'English', value: 'en-US' },
            ]}
            value={lang}
            triggerProps={{
              autoAlignPopupWidth: false,
              autoAlignPopupMinWidth: true,
              position: 'br',
            }}
            trigger="hover"
            onChange={(value) => {
              setLang(value);
              const nextLang = defaultLocale[value];
              Message.info(`${nextLang['message.lang.tips']}${value}`);
            }}
          />
        </li>
        <li>
          <MessageBox>
            <IconButton icon={<IconNotification />} />
          </MessageBox>
        </li>
        <li>
          <Tooltip
            content={
              theme === 'light'
                ? t['settings.navbar.theme.toDark']
                : t['settings.navbar.theme.toLight']
            }
          >
            <IconButton
              icon={theme !== 'dark' ? <IconMoonFill /> : <IconSunFill />}
              onClick={() => setTheme(theme === 'light' ? 'dark' : 'light')}
            />
          </Tooltip>
        </li>
        <Settings />
        {userInfo && (
          <li>
            <Dropdown droplist={droplist} position="br" disabled={userLoading}>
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
    </div>
  );
}

export default Navbar;
