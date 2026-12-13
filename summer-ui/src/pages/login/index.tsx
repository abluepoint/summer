import React, { useContext, useEffect } from 'react';
import Footer from '@/components/Footer';
import { GlobalContext } from '@/context';
import { SystemLogo, useSystemBranding } from '@/systemBranding';
import { mayResumeLogin } from '@/auth/activityClock.mjs';
import { startLoginForUnavailable } from '@/auth/oidc';
import useLocale from '@/utils/useLocale';
import LoginForm from './form';
import locale from './locale';
import TwoStepLogin from './twoStep';
import styles from './style/index.module.less';

function Login() {
  const { branding } = useSystemBranding();
  const { lang } = useContext(GlobalContext);
  const t = useLocale(locale);
  const twoStep = new URLSearchParams(window.location.search).has('twoStep');

  useEffect(() => {
    document.body.setAttribute('arco-theme', 'light');
    if (
      window.parent === window &&
      !window.location.search &&
      mayResumeLogin(window)
    ) {
      // The normal login guard also stops retries when a remembered session was revoked.
      void startLoginForUnavailable('missing', { notify: false }).catch(
        () => undefined
      );
    }
  }, []);

  return (
    <div className={styles.container} lang={lang}>
      <div className={styles.content}>
        <main className={styles.panel}>
          <header className={styles.heading}>
            <SystemLogo src={branding.logoUrl} size={64} />
            <h1>
              {twoStep
                ? t['login.twoStep.title']
                : t['login.form.title'].replace('{name}', () => branding.name)}
            </h1>
          </header>
          {twoStep ? <TwoStepLogin /> : <LoginForm />}
        </main>
        {(branding.filingInformation || twoStep) && (
          <Footer className={styles.footer} />
        )}
      </div>
    </div>
  );
}
Login.displayName = 'LoginPage';

export default Login;
