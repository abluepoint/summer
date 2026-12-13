import React, { useEffect } from 'react';
import Footer from '@/components/Footer';
import { SystemLogo, useSystemBranding } from '@/systemBranding';
import { mayResumeLogin } from '@/auth/activityClock.mjs';
import { startLoginForUnavailable } from '@/auth/oidc';
import LoginForm from './form';
import TwoStepLogin from './twoStep';
import LoginBanner from './banner';
import styles from './style/index.module.less';

function Login() {
  const { branding } = useSystemBranding();
  useEffect(() => {
    document.body.setAttribute('arco-theme', 'light');
    if (window.parent === window && !window.location.search && mayResumeLogin(window)) {
      // The normal login guard also stops retries when a remembered session was revoked.
      void startLoginForUnavailable('missing', { notify: false }).catch(() => undefined);
    }
  }, []);

  return (
    <div className={styles.container}>
      <div className={styles.logo}>
        <SystemLogo src={branding.logoUrl} />
        <div className={styles['logo-text']} title={branding.name}>
          {branding.name}
        </div>
      </div>
      <div className={styles.banner}>
        <div className={styles['banner-inner']}>
          <LoginBanner />
        </div>
      </div>
      <div className={styles.content}>
        <div className={styles['content-inner']}>
          {new URLSearchParams(window.location.search).has('twoStep') ? (
            <TwoStepLogin />
          ) : (
            <LoginForm />
          )}
        </div>
        <div className={styles.footer}>
          <Footer />
        </div>
      </div>
    </div>
  );
}
Login.displayName = 'LoginPage';

export default Login;
