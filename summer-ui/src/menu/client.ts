// Published value in the platform's menu-client dictionary.
const configured = import.meta.env.VITE_MENU_CLIENT_CODE;
export const menuClientCode =
  (typeof configured === 'string' && configured.trim()) || 'web';

// Other deployments select their own single client. Only the standard web
// shell requests the two published menus together.
export const businessMenuClientCode =
  menuClientCode === 'web' ? 'web-business' : undefined;
