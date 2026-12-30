import { createContext, RefObject, useContext, useLayoutEffect } from 'react';

export const NavbarContainer = createContext<RefObject<HTMLElement>>(null);

// Business pages can have a resizable panel instead of the settings menu.
// Measure its actual edge, including page insets, without resizing the page.
export function usePanelAlignment(
  panel: RefObject<HTMLElement>,
  visible: boolean
) {
  const container = useContext(NavbarContainer);
  useLayoutEffect(() => {
    const navbar = container?.current;
    const element = panel.current;
    if (!visible || !navbar || !element) return;
    const align = () => {
      const edge = element.getBoundingClientRect().right;
      navbar.style.setProperty('--panel-edge', `${edge}px`);
    };
    align();
    const observer = new ResizeObserver(align);
    observer.observe(element);
    // A route transition can move the panel without changing its own width.
    observer.observe(element.parentElement);
    return () => {
      observer.disconnect();
      navbar.style.removeProperty('--panel-edge');
    };
  }, [container, panel, visible]);
}
