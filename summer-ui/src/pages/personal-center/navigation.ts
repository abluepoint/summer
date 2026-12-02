export const personalCenterPath = '/personal-center';
export const securityTabPath = `${personalCenterPath}?tab=security`;
export const verificationTabPath = `${personalCenterPath}?tab=verification`;

export function personalCenterView(search: string) {
  const params = new URLSearchParams(search);
  const tab = params.get('tab');
  if (tab === 'security' || tab === 'verification') return tab;
  return params.get('edit') === '1' ? 'edit' : 'overview';
}
