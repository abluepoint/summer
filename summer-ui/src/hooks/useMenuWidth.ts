import { useEffect, useState } from 'react';
import { useDispatch, useSelector } from 'react-redux';
import { GlobalState } from '@/store';
import { minMenuWidth, saveMenuWidth } from '@/store/menuWidthPreference';

export default function useMenuWidth(minContentWidth = 0) {
  const settings = useSelector((state: GlobalState) => state.settings);
  const dispatch = useDispatch();
  const [viewportWidth, setViewportWidth] = useState(() => window.innerWidth);
  const maxWidth = Math.max(
    minMenuWidth,
    Math.min(Math.floor(viewportWidth * 0.75), viewportWidth - minContentWidth)
  );

  useEffect(() => {
    const onResize = () => setViewportWidth(window.innerWidth);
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
