import React, { useEffect, useRef, useState } from 'react';
import { Alert, Modal } from '@arco-design/web-react';
import useLocale from '@/utils/useLocale';
import {
  avatarUploadMaxEdge,
  createUploadImageContext,
  encodeUploadImage,
} from '@/utils/uploadImage';
import locale from './locale';
import styles from './style/profile.module.less';

type Point = { x: number; y: number };
type ImageSize = { width: number; height: number };

const arrowOffsets: Record<string, Point> = {
  ArrowLeft: { x: -0.04, y: 0 },
  ArrowRight: { x: 0.04, y: 0 },
  ArrowUp: { x: 0, y: -0.04 },
  ArrowDown: { x: 0, y: 0.04 },
};

function limitOffset(offset: Point, image: ImageSize, cropSide: number): Point {
  const maxX = (image.width / cropSide - 1) / 2;
  const maxY = (image.height / cropSide - 1) / 2;
  return {
    x: Math.max(-maxX, Math.min(maxX, offset.x)),
    y: Math.max(-maxY, Math.min(maxY, offset.y)),
  };
}

export default function AvatarCropDialog({
  file,
  onCancel,
  onConfirm,
  title,
  previewLabel,
  outputSize,
  fileName = 'avatar',
}: {
  file: File;
  onCancel: () => void;
  onConfirm: (file: File) => void;
  title?: string;
  previewLabel?: string;
  outputSize?: number;
  fileName?: string;
}) {
  const t = useLocale(locale);
  const [source] = useState(() => URL.createObjectURL(file));
  const imageRef = useRef<HTMLImageElement>(null);
  const drag = useRef<{ id: number; x: number; y: number }>();
  const [imageSize, setImageSize] = useState<ImageSize>();
  const [zoom, setZoom] = useState(1);
  const [offset, setOffset] = useState<Point>({ x: 0, y: 0 });
  const [cropping, setCropping] = useState(false);
  const [error, setError] = useState('');
  const minEdge = imageSize ? Math.min(imageSize.width, imageSize.height) : 0;
  const cropSide = minEdge / zoom;

  useEffect(() => () => URL.revokeObjectURL(source), [source]);

  function moveImage(x: number, y: number) {
    if (!imageSize || cropping) return;
    setOffset((current) =>
      limitOffset({ x: current.x + x, y: current.y + y }, imageSize, cropSide)
    );
  }

  function startDrag(event: React.PointerEvent<HTMLDivElement>) {
    if (!imageSize || cropping || event.button !== 0 || drag.current) return;
    event.currentTarget.setPointerCapture(event.pointerId);
    drag.current = { id: event.pointerId, x: event.clientX, y: event.clientY };
  }

  function dragImage(event: React.PointerEvent<HTMLDivElement>) {
    const previous = drag.current;
    if (previous?.id !== event.pointerId) return;
    const side = event.currentTarget.clientWidth;
    if (!side) return;
    drag.current = { id: event.pointerId, x: event.clientX, y: event.clientY };
    moveImage(
      (event.clientX - previous.x) / side,
      (event.clientY - previous.y) / side
    );
  }

  async function applyCrop() {
    const image = imageRef.current;
    if (!image || !imageSize || cropping) return;
    setCropping(true);
    setError('');
    try {
      const size =
        outputSize ??
        Math.max(1, Math.min(avatarUploadMaxEdge, Math.round(cropSide)));
      const context = createUploadImageContext(size, size);
      context.drawImage(
        image,
        (imageSize.width - cropSide) / 2 - offset.x * cropSide,
        (imageSize.height - cropSide) / 2 - offset.y * cropSide,
        cropSide,
        cropSide,
        0,
        0,
        size,
        size
      );
      onConfirm(await encodeUploadImage(context, fileName, file.type));
    } catch {
      setError(t['userSetting.avatar.cropFailed']);
      setCropping(false);
    }
  }

  return (
    <Modal
      visible
      title={title || t['userSetting.avatar.crop']}
      okText={t['userSetting.avatar.applyCrop']}
      cancelText={t['userSetting.btn.cancel']}
      okButtonProps={{ disabled: !imageSize }}
      cancelButtonProps={{ disabled: cropping }}
      confirmLoading={cropping}
      style={{ width: 'min(448px, calc(100vw - 32px))' }}
      autoFocus
      focusLock
      maskClosable={false}
      escToExit={!cropping}
      closable={!cropping}
      onCancel={onCancel}
      onOk={applyCrop}
    >
      <div
        className={styles.cropViewport}
        role="group"
        aria-label={previewLabel || t['userSetting.avatar.cropPreview']}
        aria-describedby="personal-avatar-crop-instructions"
        tabIndex={0}
        onPointerDown={startDrag}
        onPointerMove={dragImage}
        onLostPointerCapture={() => {
          drag.current = undefined;
        }}
        onKeyDown={(event) => {
          const step = arrowOffsets[event.key];
          if (!step) return;
          event.preventDefault();
          moveImage(step.x, step.y);
        }}
      >
        <img
          ref={imageRef}
          src={source}
          alt=""
          draggable={false}
          onLoad={(event) => {
            const { naturalWidth: width, naturalHeight: height } =
              event.currentTarget;
            setImageSize({ width, height });
          }}
          onError={() => setError(t['userSetting.avatar.cropInvalid'])}
          style={
            imageSize
              ? {
                  width: `${(imageSize.width / cropSide) * 100}%`,
                  height: `${(imageSize.height / cropSide) * 100}%`,
                  left: `${(0.5 + offset.x) * 100}%`,
                  top: `${(0.5 + offset.y) * 100}%`,
                }
              : undefined
          }
        />
      </div>
      <p
        id="personal-avatar-crop-instructions"
        className={styles.cropInstructions}
      >
        {t['userSetting.avatar.cropInstructions']}
      </p>
      <label className={styles.cropZoom}>
        <span>{t['userSetting.avatar.zoom']}</span>
        <input
          type="range"
          min={1}
          max={3}
          step={0.01}
          value={zoom}
          disabled={!imageSize || cropping}
          onChange={(event) => {
            const nextZoom = event.currentTarget.valueAsNumber;
            setZoom(nextZoom);
            setOffset((current) =>
              limitOffset(current, imageSize, minEdge / nextZoom)
            );
          }}
        />
      </label>
      {error && (
        <Alert className={styles.feedback} type="error" content={error} />
      )}
    </Modal>
  );
}
