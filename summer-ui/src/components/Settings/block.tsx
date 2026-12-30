import React from 'react';
import { Switch, InputNumber } from '@arco-design/web-react';
import { useSelector, useDispatch } from 'react-redux';
import { GlobalState } from '../../store';
import useLocale from '../../utils/useLocale';
import useMenuWidth from '@/hooks/useMenuWidth';
import styles from './style/block.module.less';

export interface BlockProps {
  options: { name: string; value: string; type?: 'switch' | 'number' }[];
}

function MenuWidthInput() {
  const { width, setWidth, minWidth, maxWidth } = useMenuWidth();
  const locale = useLocale();
  return (
    <InputNumber
      aria-label={locale['settings.menuWidth']}
      style={{ width: 100 }}
      min={minWidth}
      max={maxWidth}
      precision={0}
      value={width}
      onChange={setWidth}
    />
  );
}

export default function Block(props: BlockProps) {
  const { options } = props;
  const locale = useLocale();
  const settings = useSelector((state: GlobalState) => state.settings);
  const dispatch = useDispatch();

  return (
    <div className={styles.block}>
      {options.map((option) => {
        const type = option.type || 'switch';

        return (
          <div className={styles['switch-wrapper']} key={option.value}>
            <span>{locale[option.name]}</span>
            {type === 'switch' && (
              <Switch
                aria-label={locale[option.name]}
                checked={!!settings[option.value]}
                onChange={(checked) => {
                  const newSetting = {
                    ...settings,
                    [option.value]: checked,
                  };
                  dispatch({
                    type: 'update-settings',
                    payload: { settings: newSetting },
                  });
                  if (option.value === 'colorWeek')
                    document.body.style.filter = checked ? 'invert(80%)' : '';
                }}
              />
            )}
            {type === 'number' && <MenuWidthInput />}
          </div>
        );
      })}
    </div>
  );
}
