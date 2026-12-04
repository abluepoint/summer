import React, { createContext, useContext, useEffect, useState } from 'react';
import defaultFavicon from '@/assets/favicon.png';
import DefaultLogo from '@/assets/logo.svg';
import { call } from '@/pages/permissions/api';

export type SystemBranding = {
  name: string;
  filingInformation: string;
  logoUrl: string | null;
};

const defaultBranding: SystemBranding = {
  name: 'Summer UI',
  filingInformation: '',
  logoUrl: null,
};

const BrandingContext = createContext<{
  branding: SystemBranding;
  setBranding: (value: SystemBranding) => void;
}>({
  branding: defaultBranding,
  setBranding: () => undefined,
});

export function SystemBrandingProvider({
  children,
}: {
  children: React.ReactNode;
}) {
  const [savedBranding, setBranding] = useState<SystemBranding>();
  const branding = savedBranding || defaultBranding;

  useEffect(() => {
    let active = true;
    call<SystemBranding>('', '/public/system-settings')
      .then((value) => {
        if (active) setBranding((current) => current || value);
      })
      .catch(() => {
        // Login and navigation can still use the bundled branding.
      });
    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    document.title = branding.name;
  }, [branding.name]);

  useEffect(() => {
    const favicon = document.querySelector<HTMLLinkElement>('#summer-favicon');
    if (favicon) favicon.href = branding.logoUrl || defaultFavicon;
  }, [branding.logoUrl]);

  return (
    <BrandingContext.Provider value={{ branding, setBranding }}>
      {children}
    </BrandingContext.Provider>
  );
}

export function useSystemBranding() {
  return useContext(BrandingContext);
}

export function SystemLogo({
  src,
  size = 33,
}: {
  src?: string;
  size?: number;
}) {
  const [failedSrc, setFailedSrc] = useState<string>();
  return src && src !== failedSrc ? (
    <img
      src={src}
      alt=""
      width={size}
      height={size}
      style={{ flexShrink: 0, objectFit: 'contain' }}
      onError={() => setFailedSrc(src)}
    />
  ) : (
    <DefaultLogo
      width={size}
      height={size}
      aria-hidden="true"
      style={{ flexShrink: 0 }}
    />
  );
}
