import React, { useContext, useEffect, useRef, useState } from 'react';
import {
  Tooltip,
  Select,
  Message,
  Button,
  Trigger,
} from '@arco-design/web-react';
import {
  IconLanguage,
  IconNotification,
  IconSunFill,
  IconMoonFill,
  IconSettings,
  IconMore,
  IconMenuUnfold,
} from '@arco-design/web-react/icon';
import { GlobalContext } from '@/context';
import useLocale from '@/utils/useLocale';
import { SystemLogo, useSystemBranding } from '@/systemBranding';
import MessageBox from '@/components/MessageBox';
import IconButton from './IconButton';
import BusinessNavigation, {
  BusinessNavigationProps,
} from './BusinessNavigation';
import styles from './style/index.module.less';
import defaultLocale from '@/locale';
import { useLocation } from 'react-router-dom';
import AccountMenu from './AccountMenu';
import cs from 'classnames';

function Navbar({
  show,
  mobile,
  menuWidth,
  business,
  currentKey,
  onSettings,
  settingsActive,
  onNavigate,
  onRestoreNavbar,
  onRestoreMenu,
  personalCenterAvailable,
}: BusinessNavigationProps & {
  show: boolean;
  menuWidth: number;
  onSettings?: () => void;
  settingsActive: boolean;
  onRestoreNavbar: () => void;
  onRestoreMenu?: () => void;
  personalCenterAvailable: boolean;
}) {
  const { pathname } = useLocation();
  const t = useLocale();
  const { branding } = useSystemBranding();
  const [moreOpen, setMoreOpen] = useState(false);
  const moreButton = useRef<HTMLButtonElement>(null);

  useEffect(() => setMoreOpen(false), [pathname, mobile, show]);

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

  const settingsLink = onSettings && (
    <IconButton
      icon={<IconSettings aria-hidden="true" />}
      type={mobile ? 'text' : 'secondary'}
      shape={mobile ? 'square' : 'circle'}
      className={styles.settings}
      title={t['navbar.settings']}
      aria-label={t['navbar.settings']}
      aria-current={settingsActive ? 'page' : undefined}
      onClick={onSettings}
    />
  );

  const account = (
    <AccountMenu
      personalCenterAvailable={personalCenterAvailable}
      mobile={mobile}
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
      getPopupContainer={(node) => node.closest('header') || document.body}
      unmountOnExit={false}
      popup={() => (
        <div
          className={styles['mobile-actions']}
          id="mobile-header-actions"
          role="group"
          aria-label={t['navbar.moreActions']}
          onKeyDown={(event) => {
            if (event.key === 'Escape') {
              setMoreOpen(false);
              moreButton.current?.focus();
            }
          }}
        >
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
        </div>
      )}
    >
      <IconButton
        ref={moreButton}
        icon={<IconMore />}
        type="text"
        shape="square"
        aria-label={t['navbar.moreActions']}
        aria-controls="mobile-header-actions"
        aria-expanded={moreOpen}
      />
    </Trigger>
  );

  if (!show) {
    return (
      <div className={styles['fixed-settings']}>
        <Button
          type="primary"
          icon={<IconMenuUnfold />}
          onClick={onRestoreNavbar}
        >
          {t['navbar.restore']}
        </Button>
      </div>
    );
  }

  const aligned = !mobile && business.length > 0 && !onRestoreMenu;
  const navigation = (
    <BusinessNavigation
      business={business}
      currentKey={currentKey}
      mobile={mobile}
      onNavigate={onNavigate}
    />
  );
  return (
    <header
      className={cs(styles.navbar, {
        [styles.mobile]: mobile,
        [styles.aligned]: aligned,
        [styles.collapsed]: aligned && menuWidth === 48,
      })}
    >
      <div className={styles.left}>
        {onRestoreMenu && (
          <IconButton
            icon={<IconMenuUnfold />}
            aria-label={t['navbar.restoreMenu']}
            title={t['navbar.restoreMenu']}
            type="text"
            onClick={onRestoreMenu}
          />
        )}
        <div
          className={styles.logo}
          style={
            aligned ? { width: `var(--panel-edge, ${menuWidth}px)` } : undefined
          }
        >
          <SystemLogo src={branding.logoUrl} size={mobile ? 26 : 33} />
          <div className={styles['logo-name']} title={branding.name}>
            {branding.name}
          </div>
        </div>
        {mobile && navigation}
      </div>
      {mobile ? (
        <div className={styles['mobile-toolbar']}>
          {notifications}
          {moreActions}
          {settingsLink}
          {account}
        </div>
      ) : (
        <div className={styles['desktop-toolbar']}>
          {navigation}
          <ul className={styles.right}>
            <li>
              <Select
                triggerElement={
                  <IconButton
                    aria-label={t['navbar.language']}
                    icon={<IconLanguage />}
                  />
                }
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
                <IconButton
                  aria-label={
                    t[
                      theme === 'light' ? 'navbar.darkMode' : 'navbar.lightMode'
                    ]
                  }
                  icon={themeIcon}
                  onClick={toggleTheme}
                />
              </Tooltip>
            </li>
            {settingsLink && <li>{settingsLink}</li>}
            <li className={styles['account-entry']}>{account}</li>
          </ul>
        </div>
      )}
    </header>
  );
}

export default Navbar;
