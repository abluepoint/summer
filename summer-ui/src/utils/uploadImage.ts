export const avatarUploadMaxEdge = 384;

export function createUploadImageContext(width: number, height: number) {
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const context = canvas.getContext('2d');
  if (!context) throw new Error();
  context.imageSmoothingQuality = 'high';
  return context;
}

function hasTransparency(context: CanvasRenderingContext2D) {
  const { width, height } = context.canvas;
  const { data } = context.getImageData(0, 0, width, height);
  for (let alpha = 3; alpha < data.length; alpha += 4) {
    if (data[alpha] !== 255) return true;
  }
  return false;
}

export async function encodeUploadImage(
  context: CanvasRenderingContext2D,
  fileName: string,
  sourceType: string
) {
  const { canvas } = context;
  let image = await new Promise<Blob | null>((resolve) =>
    canvas.toBlob(resolve, 'image/png')
  );
  if (!image) throw new Error();

  // Keep sharp edges on small graphics, and never discard transparency.
  if (
    (sourceType === 'image/jpeg' || image.size > 64 * 1024) &&
    !hasTransparency(context)
  ) {
    const photo = await new Promise<Blob | null>((resolve) =>
      canvas.toBlob(resolve, 'image/jpeg', 0.9)
    );
    if (photo?.type === 'image/jpeg' && photo.size < image.size * 0.8) {
      image = photo;
    }
  }

  const extension = image.type === 'image/jpeg' ? 'jpg' : 'png';
  return new File([image], `${fileName}.${extension}`, { type: image.type });
}

export async function compressManagedAvatar(file: File) {
  if (!file.size || file.size > 2 * 1024 * 1024) {
    throw new Error('请选择不超过 2 MB 的头像图片');
  }
  if (file.type && !['image/jpeg', 'image/png'].includes(file.type)) {
    throw new Error('请选择 JPG 或 PNG 头像图片');
  }

  const source = URL.createObjectURL(file);
  try {
    const image = new Image();
    image.src = source;
    await image.decode();
    const { naturalWidth, naturalHeight } = image;
    const scale = Math.min(
      1,
      avatarUploadMaxEdge / Math.max(naturalWidth, naturalHeight)
    );
    const width = Math.max(1, Math.round(naturalWidth * scale));
    const height = Math.max(1, Math.round(naturalHeight * scale));
    const context = createUploadImageContext(width, height);
    context.drawImage(image, 0, 0, width, height);
    const compressed = await encodeUploadImage(context, 'avatar', file.type);
    return scale === 1 && file.size <= compressed.size ? file : compressed;
  } catch {
    throw new Error('请选择有效的 JPG 或 PNG 头像图片');
  } finally {
    URL.revokeObjectURL(source);
  }
}
