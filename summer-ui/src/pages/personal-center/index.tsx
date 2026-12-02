import React, { useEffect, useState } from 'react';
import { useSelector } from 'react-redux';
import { Link, useHistory, useLocation } from 'react-router-dom';
import {
  Alert,
  Button,
  Card,
  Skeleton,
  Space,
  Tabs,
} from '@arco-design/web-react';
import { IconArrowLeft } from '@arco-design/web-react/icon';
import '@arco-design/web-react/es/Link/style';
import { GlobalState } from '@/store';
import useLocale from '@/utils/useLocale';
import { PersonalProfile, readProfile } from './api';
import InfoHeader from './header';
import InfoForm, { ProfileDetails } from './info';
import Security from './security';
import Verification from './verification';
import {
  personalCenterPath,
  personalCenterView,
  securityTabPath,
  verificationTabPath,
} from './navigation';
import locale from './locale';
import styles from './style/profile.module.less';

export default function PersonalCenter() {
  const t = useLocale(locale);
  const history = useHistory();
  const location = useLocation();
  const view = personalCenterView(location.search);
  const editing = view === 'edit';
  const tabPaths = {
    basic: personalCenterPath,
    security: securityTabPath,
    verification: verificationTabPath,
  };
  const activeTab =
    view === 'security' || view === 'verification' ? view : 'basic';
  const subject = useSelector((state: GlobalState) => state.userInfo?.subject);
  const [profile, setProfile] = useState<PersonalProfile>();
  const [error, setError] = useState<string>();
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let current = true;
    setError(undefined);
    setProfile(undefined);
    readProfile()
      .then((result) => {
        if (current) setProfile(result);
      })
      .catch((failure) => {
        if (current) setError(failure.message || '');
      });
    return () => {
      current = false;
    };
  }, [subject, attempt]);

  return (
    <section
      className={styles.cardStack}
      aria-labelledby="personal-center-title"
    >
      <Card
        title={
          <h1 id="personal-center-title" className={styles.cardTitle}>
            {t['menu.user']}
          </h1>
        }
        extra={
          view !== 'overview' && (
            <Link className="arco-link" to={personalCenterPath}>
              <Space size="mini">
                <IconArrowLeft aria-hidden="true" />
                {t['userSetting.btn.back']}
              </Space>
            </Link>
          )
        }
      >
        {error !== undefined ? (
          <Alert
            type="error"
            content={error || t['userSetting.loadFailed']}
            action={
              <Button onClick={() => setAttempt((value) => value + 1)}>
                {t['userSetting.retry']}
              </Button>
            }
          />
        ) : profile ? (
          <InfoHeader profile={profile} />
        ) : (
          <Skeleton animation />
        )}
      </Card>
      {profile && (
        <Card bodyStyle={{ padding: 0 }}>
          <Tabs
            className={styles.profileTabs}
            type="rounded"
            activeTab={activeTab}
            onChange={(tab) => history.push(tabPaths[tab])}
            renderTabHeader={(props, Header) => (
              <div
                className={styles.tabHeader}
                role="tablist"
                aria-label={t['menu.user']}
              >
                <Header {...props} />
              </div>
            )}
            destroyOnHide
          >
            <Tabs.TabPane key="basic" title={t['userSetting.title.basicInfo']}>
              <Card
                bordered={false}
                title={
                  <Space size={16}>
                    <h2
                      className={styles.cardTitle}
                      id="personal-details-title"
                    >
                      {t['userSetting.title.basicInfo']}
                    </h2>
                    {!editing && (
                      <Link
                        className="arco-link"
                        to={`${personalCenterPath}?edit=1`}
                      >
                        {t['userSetting.btn.edit']}
                      </Link>
                    )}
                  </Space>
                }
              >
                {editing ? (
                  <InfoForm details={profile.details} onSaved={setProfile} />
                ) : (
                  <ProfileDetails details={profile.details} />
                )}
              </Card>
            </Tabs.TabPane>
            <Tabs.TabPane
              key="security"
              title={t['userSetting.title.security']}
            >
              <Security username={profile.username} />
            </Tabs.TabPane>
            <Tabs.TabPane
              key="verification"
              title={t['identityVerification.title']}
            >
              <Verification key={subject} />
            </Tabs.TabPane>
          </Tabs>
        </Card>
      )}
    </section>
  );
}
