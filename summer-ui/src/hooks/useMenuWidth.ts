import { useEffect, useState } from 'react';
import { useDispatch, useSelector } from 'react-redux';
import { GlobalState } from '@/store';
import { minMenuWidth, saveMenuWidth } from '@/store/menuWidthPreference';

function getMaxWidth() {
  return Math.max(minMenuWidth, Math.floor(window.innerWidth * 0.75));
}

export default function useMenuWidth() {
  const settings = useSelector((state: GlobalState) => state.settings);
  const dispatch = useDispatch();
  const [maxWidth, setMaxWidth] = useState(getMaxWidth);

  useEffect(() => {
    const onResize = () => setMaxWidth(getMaxWidth());
    window.addEventListener('resize', onResize);
    return () => window.removeEventListener('resize', onResize);
  }, []);

  function setWidth(menuWidth: number) {
    if (
      !Number.isSafeInteger(menuWidth) ||
      menuWidth < minMenuWidth ||
      menuWidth === settings.menuWidth
    ) return;
    saveMenuWidth(menuWidth);
    dispatch({
      type: 'update-settings',
      payload: { settings: { ...settings, menuWidth } },
    });
  }

  const width = Math.min(maxWidth, Math.max(minMenuWidth, settings.menuWidth));
  return { width, setWidth, minWidth: minMenuWidth, maxWidth };
}
