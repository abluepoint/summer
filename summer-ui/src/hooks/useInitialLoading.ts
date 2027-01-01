import { useLayoutEffect, useRef } from 'react';

/** Wait for the first complete view, then keep forms mounted during refreshes. */
export default function useInitialLoading(pending: boolean) {
  const shown = useRef(false);
  useLayoutEffect(() => {
    if (!pending) shown.current = true;
  }, [pending]);
  return pending && !shown.current;
}
