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
} from '@arco-design/web-react/icon';
import { GlobalContext } from '@/context';
import useLocale from '@/utils/useLocale';
import { SystemLogo, useSystemBranding } from '@/systemBranding';
import MessageBox from '@/components/MessageBox';
import IconButton from './IconButton';
import Settings from '../Settings';
import styles from './style/index.module.less';
import defaultLocale from '@/locale';
import { useLocation } from 'react-router-dom';
import AccountMenu from './AccountMenu';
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

  function closeMore() {
    setMoreOpen(false);
    moreButton.current?.focus();
  }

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
            if (event.key === 'Escape') closeMore();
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
          <Settings
            onOpen={closeMore}
            trigger={
              <Button icon={<IconSettings />}>{t['settings.title']}</Button>
            }
          />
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
    return (
      <div
        className={
          mobile && navigationTrigger
            ? styles['standalone-more']
            : styles['fixed-settings']
        }
      >
        {mobile && moreActions}
        {account}
        {!mobile && (
          <Settings
            trigger={
              <Button icon={<IconSettings />} type="primary" size="large" />
            }
          />
        )}
      </div>
    );
  }

  return (
    <header className={cs(styles.navbar, { [styles.mobile]: mobile })}>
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
          {account}
        </div>
      ) : (
        <ul className={styles.right}>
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
          <li>
            <Settings />
          </li>
          <li className={styles['account-entry']}>{account}</li>
        </ul>
      )}
    </header>
  );
}

export default Navbar;
