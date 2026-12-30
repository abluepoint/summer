import React, { useContext } from 'react';
import { Trigger } from '@arco-design/web-react';
import { IconCheck, IconPalette } from '@arco-design/web-react/icon';
import { SketchPicker } from 'react-color';
import { generate, getRgbStr } from '@arco-design/color';
import { useSelector, useDispatch } from 'react-redux';
import { GlobalState } from '@/store';
import { GlobalContext } from '@/context';
import useLocale from '@/utils/useLocale';
import styles from './style/color-panel.module.less';

const presets = ['#165DFF', '#635BDB', '#098775', '#CA561B', '#C34175'];

export default function ColorPanel() {
  const { theme } = useContext(GlobalContext);
  const settings = useSelector((state: GlobalState) => state.settings);
  const locale = useLocale();
  const selected = settings.themeColor.toUpperCase();
  const dispatch = useDispatch();
  function change(themeColor: string) {
    dispatch({
      type: 'update-settings',
      payload: { settings: { ...settings, themeColor } },
    });
    generate(themeColor, { list: true, dark: theme === 'dark' }).forEach(
      (color, index) => {
        document.body.style.setProperty(
          '--arcoblue-' + (index + 1),
          getRgbStr(color)
        );
      }
    );
  }
  return (
    <div className={styles.row}>
      <span>{locale['settings.themeColor']}</span>
      <div className={styles.colors}>
        {presets.map((color) => (
          <button
            key={color}
            type="button"
            aria-label={locale['settings.themeColor'] + ' ' + color}
            title={color}
            aria-pressed={selected === color}
            onClick={() => change(color)}
          >
            <span style={{ backgroundColor: color }}>
              {selected === color && <IconCheck />}
            </span>
          </button>
        ))}
        <Trigger
          trigger="click"
          position="br"
          escToClose
          popup={() => (
            <SketchPicker
              disableAlpha
              color={selected}
              onChangeComplete={({ hex }) => change(hex)}
            />
          )}
        >
          <button
            type="button"
            title={locale['settings.customColor'] + ' ' + selected}
            aria-label={locale['settings.customColor']}
            aria-pressed={!presets.includes(selected)}
          >
            <IconPalette />
          </button>
        </Trigger>
      </div>
    </div>
  );
}
