import React from 'react';
import useActiveEnterprise from '@/hooks/useActiveEnterprise';
import FamilyPage from '../FamilyPage';
import FamilyInbox from '../FamilyInbox';
import styles from '../style.module.less';

export default function Page() {
  const tenant = useActiveEnterprise();
  return (
    <div className={styles.stack}>
      <FamilyInbox />
      {tenant.customer?.customerType === 'FAMILY' && (
        <FamilyPage section="information" />
      )}
    </div>
  );
}
