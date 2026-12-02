import React, { useState } from 'react';
import WidthResizeHandle from '../WidthResizeHandle';
import styles from './style.module.less';

const minWidth = 200;
const maxWidth = 480;
const defaultWidth = 320;

type Props = {
  id: string;
  label: string;
  children: React.ReactNode;
};

export default function ResizableTreePanel({ id, label, children }: Props) {
  const [width, setWidth] = useState(defaultWidth);
  return (
    <aside
      id={id}
      className={styles.panel}
      aria-label={label}
      style={{ width }}
    >
      <WidthResizeHandle
        controls={id}
        label={`调整${label}宽度`}
        className={styles.divider}
        width={width}
        minWidth={minWidth}
        maxWidth={maxWidth}
        onChange={setWidth}
      />
      {children}
    </aside>
  );
}
