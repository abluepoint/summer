import { useEffect, useState } from 'react';

const mobileViewport =
  '(max-width: 768px), (max-width: 1024px) and (pointer: coarse)';

export default function useMobileViewport() {
  const [mobile, setMobile] = useState(
    () => window.matchMedia(mobileViewport).matches
  );

  useEffect(() => {
    const query = window.matchMedia(mobileViewport);
    const update = () => setMobile(query.matches);
    query.addEventListener('change', update);
    update();
    return () => query.removeEventListener('change', update);
  }, []);

  return mobile;
}
