import React, { useContext } from 'react';
import { useSelector } from 'react-redux';
import { Avatar, Descriptions, Typography } from '@arco-design/web-react';
import { IconUser } from '@arco-design/web-react/icon';
import { GlobalContext } from '@/context';
import { GlobalState } from '@/store';
import useLocale from '@/utils/useLocale';
import { PersonalProfile } from './api';
import locale from './locale';
import styles from './style/profile.module.less';

export default function InfoHeader({ profile }: { profile: PersonalProfile }) {
  const t = useLocale(locale);
  const { lang } = useContext(GlobalContext);
  const avatar = useSelector((state: GlobalState) => state.userInfo?.avatar);

  return (
    <header>
      <div className={styles.summary}>
        <Avatar size={80}>
          {avatar ? <img src={avatar} alt="" /> : <IconUser />}
        </Avatar>
        <div>
          <Typography.Title heading={2} className={styles.name}>
            {profile.details?.nickname || profile.username}
          </Typography.Title>
          <Descriptions
            column={1}
            data={[
              { label: t['userSetting.label.name'], value: profile.username },
              {
                label: t['userSetting.label.registrationTime'],
                value: (
                  <time dateTime={profile.createdAt}>
                    {new Date(profile.createdAt).toLocaleDateString(lang)}
                  </time>
                ),
              },
            ]}
          />
        </div>
      </div>
    </header>
  );
}
