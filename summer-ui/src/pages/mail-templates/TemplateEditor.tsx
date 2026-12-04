import React, { forwardRef, useEffect, useImperativeHandle, useRef, useState } from 'react';
import { Alert, Button } from '@arco-design/web-react';
import Quill, { Delta, Range } from 'quill';
import 'quill/dist/quill.snow.css';
import styles from './style.module.less';

const imageTypes = ['image/png', 'image/jpeg', 'image/gif'];
const imageLimit = 512 * 1024;
export const contentLimit = 1_000_000;

type Props = {
  content: string;
  disabled: boolean;
  labelId: string;
  hintId: string;
  onChange: () => void;
  tr: (zh: string, en: string) => string;
};

export type EditorHandle = {
  read: () => string;
  empty: () => boolean;
  uploading: () => boolean;
};

export default forwardRef<EditorHandle, Props>(function TemplateEditor(
  { content, disabled, labelId, hintId, onChange, tr }, ref
) {
  const host = useRef<HTMLDivElement>(null);
  const toolbar = useRef<HTMLDivElement>(null);
  const fileInput = useRef<HTMLInputElement>(null);
  const quill = useRef<Quill>();
  const uploadSelection = useRef<Range>();
  const uploading = useRef(false);
  const [imageError, setImageError] = useState<'size' | 'content' | 'read'>();

  useImperativeHandle(ref, () => ({
    read: () => quill.current?.getSemanticHTML() || '',
    empty: () => !quill.current?.getText().trim() && !quill.current?.root.querySelector('img'),
    uploading: () => uploading.current,
  }), []);

  useEffect(() => {
    const container = host.current;
    const tools = toolbar.current;
    const node = document.createElement('div');
    container.appendChild(node);
    const editor = new Quill(node, {
      theme: 'snow',
      bounds: node,
      formats: ['header', 'bold', 'italic', 'underline', 'strike', 'list', 'blockquote', 'link', 'image'],
      modules: {
        toolbar: tools,
        history: { userOnly: true },
        uploader: {
          mimetypes: imageTypes,
          handler(range: Range, files: File[]) { upload(range, files); },
        },
      },
    });
    quill.current = editor;
    editor.root.setAttribute('role', 'textbox');
    editor.root.setAttribute('aria-multiline', 'true');
    editor.root.setAttribute('aria-required', 'true');
    editor.root.setAttribute('aria-labelledby', labelId);
    editor.root.setAttribute('aria-describedby', hintId);
    editor.clipboard.addMatcher('IMG', (image, delta) =>
      /^data:image\/(png|jpeg|gif);base64,/.test((image as HTMLElement).getAttribute('src') || '') ? delta : new Delta()
    );
    editor.setContents(editor.clipboard.convert({ html: content }), 'silent');
    editor.history.clear();
    editor.on('text-change', onChange);
    return () => {
      editor.off('text-change', onChange);
      quill.current = undefined;
      node.remove();
    };
  }, [content, labelId, hintId, onChange]);

  useEffect(() => { quill.current?.enable(!disabled); }, [disabled]);

  async function upload(range: Range, files: File[]) {
    const editor = quill.current;
    if (!editor?.isEnabled() || files.length === 0 || uploading.current) return;
    setImageError(undefined);
    if (files.some(file => !imageTypes.includes(file.type) || file.size === 0 || file.size > imageLimit)) {
      setImageError('size');
      return;
    }
    uploading.current = true;
    try {
      const images = await Promise.all(files.map(file => new Promise<string>((resolve, reject) => {
        const reader = new FileReader();
        reader.onload = () => resolve(String(reader.result));
        reader.onerror = reject;
        reader.readAsDataURL(file);
      })));
      if (quill.current !== editor || !editor.isEnabled()) return;
      if (editor.getSemanticHTML().length + images.reduce((total, src) => total + src.length + 20, 0) > contentLimit) {
        setImageError('content');
        return;
      }
      const index = Math.min(range.index, editor.getLength() - 1);
      const change = images.reduce((delta, image) => delta.insert({ image }),
        new Delta().retain(index).delete(Math.min(range.length, editor.getLength() - 1 - index)));
      editor.updateContents(change, 'user');
      editor.setSelection(index + images.length, 0, 'silent');
    } catch {
      if (quill.current === editor) setImageError('read');
    } finally {
      uploading.current = false;
    }
  }

  return (
    <div className={styles.editor}>
      <fieldset disabled={disabled} className={styles.toolbar}>
        <legend className={styles.visuallyHidden}>{tr('正文格式和图片', 'Formatting and images')}</legend>
        <div ref={toolbar}>
          <span className="ql-formats">
            <button type="button" className="ql-bold" title={tr('加粗', 'Bold')} aria-label={tr('加粗', 'Bold')} />
            <button type="button" className="ql-italic" title={tr('斜体', 'Italic')} aria-label={tr('斜体', 'Italic')} />
            <button type="button" className="ql-underline" title={tr('下划线', 'Underline')} aria-label={tr('下划线', 'Underline')} />
            <button type="button" className="ql-strike" title={tr('删除线', 'Strikethrough')} aria-label={tr('删除线', 'Strikethrough')} />
          </span>
          <span className="ql-formats">
            <button type="button" className="ql-header" value="2" title={tr('小标题', 'Heading')} aria-label={tr('小标题', 'Heading')} />
            <button type="button" className="ql-list" value="ordered" title={tr('编号列表', 'Numbered list')} aria-label={tr('编号列表', 'Numbered list')} />
            <button type="button" className="ql-list" value="bullet" title={tr('项目列表', 'Bulleted list')} aria-label={tr('项目列表', 'Bulleted list')} />
            <button type="button" className="ql-blockquote" title={tr('引用', 'Quote')} aria-label={tr('引用', 'Quote')} />
            <button type="button" className="ql-link" title={tr('链接', 'Link')} aria-label={tr('链接', 'Link')} />
            <button type="button" className="ql-clean" title={tr('清除格式', 'Clear formatting')} aria-label={tr('清除格式', 'Clear formatting')} />
          </span>
        </div>
        <Button htmlType="button" size="small" onClick={() => {
          uploadSelection.current = quill.current?.getSelection(true);
          fileInput.current?.click();
        }}>{tr('图片上传', 'Upload image')}</Button>
        <input ref={fileInput} type="file" accept={imageTypes.join(',')} hidden
          onChange={(event) => {
            const files = Array.from(event.currentTarget.files || []);
            event.currentTarget.value = '';
            const range = uploadSelection.current || { index: (quill.current?.getLength() || 1) - 1, length: 0 };
            void upload(range, files);
          }} />
      </fieldset>
      <div ref={host} />
      {imageError && <Alert type="error" content={imageError === 'size'
        ? tr('请选择不超过 512 KB 的 PNG、JPEG 或 GIF 图片。', 'Choose a PNG, JPEG, or GIF image up to 512 KB.')
        : imageError === 'content' ? tr('模板内容过大。请减少图片大小或数量。', 'The template is too large. Use fewer or smaller images.')
          : tr('图片读取失败，请重试。', 'Could not read the image. Try again.')} />}
    </div>
  );
});
