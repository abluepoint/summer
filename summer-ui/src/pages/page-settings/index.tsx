import React from 'react';
import { Button, Card, Message, Typography } from '@arco-design/web-react';
import { IconCopy } from '@arco-design/web-react/icon';
import copy from 'copy-to-clipboard';
import { useSelector } from 'react-redux';
import { GlobalState } from '@/store';
import Block from '@/components/Settings/block';
import ColorPanel from '@/components/Settings/color';
import useLocale from '@/utils/useLocale';

export default function PageSettings() {
  const locale = useLocale();
  const settings = useSelector((state: GlobalState) => state.settings);

  function onCopySettings() {
    if (copy(JSON.stringify(settings, null, 2)))
      Message.success(locale['settings.copySettings.message']);
    else Message.error(locale['settings.copySettings.failed']);
  }

  return (
    <Card title={locale['settings.title']}>
      <ColorPanel />
      <Block
        options={[
          { name: 'settings.navbar', value: 'navbar' },
          { name: 'settings.menu', value: 'menu' },
          { name: 'settings.footer', value: 'footer' },
          { name: 'settings.menuWidth', value: 'menuWidth', type: 'number' },
          { name: 'settings.colorWeek', value: 'colorWeek' },
        ]}
      />
      <Typography.Paragraph type="secondary">
        {locale['settings.alertContent']}
      </Typography.Paragraph>
      <Button icon={<IconCopy />} onClick={onCopySettings}>
        {locale['settings.copySettings']}
      </Button>
    </Card>
  );
}
