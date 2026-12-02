import React, { useRef, useState } from 'react';
import { Badge, Button, Popover, Space } from '@arco-design/web-react';
import { UploadQueue, UploadTask } from './UploadQueue';
import styles from './style.module.less';

const panelId = 'file-manager-upload-status';
function focusPanel(panel: HTMLElement | null) {
  panel?.focus({ preventScroll: true });
}

export default function UploadPanel({
  queue,
  canUpload,
}: {
  queue: UploadQueue;
  canUpload: boolean;
}) {
  const [visible, setVisible] = useState(false);
  const button = useRef<HTMLButtonElement>(null);
  const picker = useRef<HTMLInputElement>(null);
  const selected = useRef<UploadTask>();
  const uploading = queue.tasks.filter(
    (task) => task.status === '上传中'
  ).length;
  const content = (
    <section
      id={panelId}
      aria-label="上传状态"
      tabIndex={-1}
      ref={focusPanel}
      onKeyDown={(event) => {
        if (event.key === 'Escape') {
          setVisible(false);
          button.current?.focus();
        }
      }}
    >
      {!queue.tasks.length && <span>暂无上传任务</span>}
      <ul className={styles.transfers}>
        {queue.tasks.map((task) => {
          const pending =
            task.status === '已暂停' || task.status === '上传失败';
          const percent =
            task.status === '已上传'
              ? 100
              : Math.min(99, Math.floor((task.sent * 100) / (task.size || 1)));
          return (
            <li key={task.id}>
              <div>
                <strong>{task.name}</strong>
                <small>
                  {task.repoName} / {task.folder || '根目录'}
                </small>
              </div>
              <div>
                <span role="status">{task.status}</span> · {percent}%
                <progress
                  aria-label={task.name + ' 上传进度'}
                  value={percent}
                  max={100}
                />
                {task.checkpointUnavailable && task.status !== '已上传' && (
                  <small>浏览器无法保存进度，请在当前页继续上传</small>
                )}
                {task.error && <span role="alert">{task.error}</span>}
              </div>
              <Space>
                {pending && canUpload && (
                  <Button
                    size="mini"
                    onClick={() => {
                      if (task.file) queue.resume(task);
                      else {
                        selected.current = task;
                        picker.current?.click();
                      }
                    }}
                  >
                    {task.file ? '继续上传' : '选择原文件继续'}
                  </Button>
                )}
                {pending || task.status === '已上传' ? (
                  <Button size="mini" onClick={() => queue.remove(task)}>
                    移除
                  </Button>
                ) : (
                  <Button size="mini" onClick={() => queue.pause(task)}>
                    暂停
                  </Button>
                )}
              </Space>
            </li>
          );
        })}
      </ul>
    </section>
  );
  return (
    <>
      <Popover
        trigger="click"
        position="br"
        title="上传状态"
        content={content}
        style={{
          width: queue.tasks.length ? 520 : undefined,
          maxWidth: 'calc(100vw - 24px)',
        }}
        popupVisible={visible}
        onVisibleChange={setVisible}
        escToClose
      >
        <Badge
          count={uploading}
          offset={[-3, 3]}
          dotStyle={uploading ? undefined : { display: 'none' }}
        >
          <Button
            ref={button}
            aria-label={
              uploading ? `上传状态，${uploading} 个文件正在上传` : '上传状态'
            }
            aria-expanded={visible}
            aria-controls={visible ? panelId : undefined}
          >
            上传状态
          </Button>
        </Badge>
      </Popover>
      <input
        hidden
        ref={picker}
        type="file"
        aria-label="选择续传原文件"
        onChange={(event) => {
          const file = event.target.files?.[0];
          event.target.value = '';
          if (file && selected.current) queue.resume(selected.current, file);
        }}
      />
    </>
  );
}
