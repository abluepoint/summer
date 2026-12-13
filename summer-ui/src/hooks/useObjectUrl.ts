import { useEffect, useState } from 'react';

export function useObjectUrl(file?: Blob) {
  const [preview, setPreview] = useState<{ file: Blob; url: string }>();
  useEffect(() => {
    if (!file) {
      setPreview(undefined);
      return;
    }
    const url = URL.createObjectURL(file);
    setPreview({ file, url });
    return () => URL.revokeObjectURL(url);
  }, [file]);
  return preview && preview.file === file ? preview.url : undefined;
}
