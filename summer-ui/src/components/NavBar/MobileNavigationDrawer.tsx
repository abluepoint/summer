import React, { useLayoutEffect, useRef } from 'react';
import { IconClose } from '@arco-design/web-react/icon';
import useLocale from '@/utils/useLocale';
import styles from '@/style/layout.module.less';
import IconButton from './IconButton';

type NavigationDialog = HTMLDialogElement & {
  open: boolean;
  showModal(): void;
  close(): void;
};

export default function MobileNavigationDrawer({
  id,
  title,
  open,
  setOpen,
  children,
}: {
  id: string;
  title: string;
  open: boolean;
  setOpen: (open: boolean) => void;
  children: React.ReactNode;
}) {
  const t = useLocale();
  const ref = useRef<NavigationDialog>(null);

  useLayoutEffect(() => {
    if (!open) return;
    const drawer = ref.current;
    // Escape can be followed by another activation before the queued close event.
    const onCancel = () => setOpen(false);
    const onClose = () => setOpen(drawer.open);
    drawer.addEventListener('cancel', onCancel);
    drawer.addEventListener('close', onClose);
    drawer.showModal();
    return () => {
      drawer.removeEventListener('cancel', onCancel);
      drawer.removeEventListener('close', onClose);
      drawer.close();
    };
  }, [open, setOpen]);

  return (
    <dialog
      ref={ref}
      id={id}
      className={styles['mobile-navigation']}
      aria-labelledby={id + '-title'}
      onClick={(event) => {
        if (event.target === event.currentTarget) setOpen(false);
      }}
    >
      <div className={styles['mobile-navigation-panel']}>
        <div className={styles['mobile-navigation-heading']}>
          <h2 id={id + '-title'}>{title}</h2>
          <IconButton
            icon={<IconClose aria-hidden="true" />}
            type="text"
            shape="square"
            aria-label={t['layout.closeNavigation']}
            onClick={() => setOpen(false)}
          />
        </div>
        {open && children}
      </div>
    </dialog>
  );
}
