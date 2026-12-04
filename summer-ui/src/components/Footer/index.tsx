import React from 'react';
import { Layout } from '@arco-design/web-react';
import { FooterProps } from '@arco-design/web-react/es/Layout/interface';
import cs from 'classnames';
import { useSystemBranding } from '@/systemBranding';
import styles from './style/index.module.less';

function Footer(props: FooterProps = {}) {
  const { className, ...restProps } = props;
  const { branding } = useSystemBranding();
  return (
    <Layout.Footer className={cs(styles.footer, className)} {...restProps}>
      <span>{branding.name}</span>
      {branding.filingInformation && <span>{branding.filingInformation}</span>}
    </Layout.Footer>
  );
}

export default Footer;
