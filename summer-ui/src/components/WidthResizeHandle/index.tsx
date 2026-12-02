import React, { useRef } from 'react';
import cs from 'classnames';
import useLocale from '@/utils/useLocale';
import styles from './style.module.less';

type Props = {
  controls: string;
  label: string;
  className: string;
  width: number;
  minWidth: number;
  maxWidth: number;
  onChange: (width: number) => void;
};

export default function WidthResizeHandle({
  controls,
  label,
  className,
  width,
  minWidth,
  maxWidth,
  onChange,
}: Props) {
  const locale = useLocale();
  const drag =
    useRef<{ pointerId: number; startX: number; startWidth: number }>();
  function resize(next: number) {
    onChange(Math.min(maxWidth, Math.max(minWidth, Math.round(next))));
  }
  return (
    <div
      className={cs(styles.divider, className)}
      role="separator"
      tabIndex={0}
      aria-label={label}
      title={locale['layout.resizeHint']}
      aria-orientation="vertical"
      aria-controls={controls}
      aria-valuemin={minWidth}
      aria-valuemax={maxWidth}
      aria-valuenow={width}
      aria-valuetext={`${width} ${locale['layout.pixels']}`}
      onPointerDown={(event) => {
        if (!event.isPrimary || event.button !== 0) return;
        event.currentTarget.setPointerCapture(event.pointerId);
        drag.current = {
          pointerId: event.pointerId,
          startX: event.clientX,
          startWidth: width,
        };
      }}
      onPointerMove={(event) => {
        const active = drag.current;
        if (active && active.pointerId === event.pointerId) {
          resize(active.startWidth + event.clientX - active.startX);
        }
      }}
      onLostPointerCapture={() => {
        drag.current = undefined;
      }}
      onKeyDown={(event) => {
        const next = {
          ArrowLeft: width - 10,
          ArrowRight: width + 10,
          Home: minWidth,
          End: maxWidth,
        }[event.key];
        if (next === undefined) return;
        event.preventDefault();
        resize(next);
      }}
    />
  );
}
