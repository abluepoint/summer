import axios from 'axios';
import { showActionError } from '@/auth/requestErrors';
import { sha256 } from 'js-sha256';
import { readEnvelope, readFailure } from '../../customer/contract.mjs';
import { base } from '../directory';

const chunkSize = 2 * 1024 * 1024;
type Destination = { repo: string; repoName: string; folder: string };
type Checkpoint = Destination & {
  id: string;
  name: string;
  size: number;
  digest?: string;
  offset: number;
};
export type UploadTask = Checkpoint & {
  status:
    | '等待上传'
    | '校验文件中'
    | '上传中'
    | '已暂停'
    | '上传失败'
    | '已上传';
  file?: File;
  verified?: boolean;
  sent: number;
  error?: string;
  checkpointUnavailable?: boolean;
};

function failureMessage(error) {
  let reason = error.message || '上传请求失败，请重试';
  if (error.status === 413) reason = '文件超过服务器允许的上传大小';
  if (error.status === 0) reason = '未收到服务器响应，请检查网络后继续上传';
  return error.requestId
    ? reason + '（请求 ID：' + error.requestId + '）'
    : reason;
}

async function send(
  task: UploadTask,
  signal: AbortSignal,
  changed: () => void,
  offset?: number
) {
  const params = new URLSearchParams({
    uploadId: task.id,
    size: String(task.size),
  });
  if (task.folder) params.set('folder', task.folder);
  if (offset !== undefined) params.set('offset', String(offset));
  const blob =
    offset === undefined
      ? new Blob([])
      : task.file.slice(offset, offset + chunkSize);
  const form = new FormData();
  form.append('file', blob, task.name);
  let response;
  try {
    response = await axios.post(
      base + '/files/' + encodeURIComponent(task.repo) + '/upload?' + params,
      form,
      {
        signal,
        onUploadProgress: (event: ProgressEvent) => {
          if (signal.aborted || !event.total || offset === undefined) return;
          task.sent =
            offset +
            Math.floor(blob.size * Math.min(1, event.loaded / event.total));
          changed();
        },
      }
    );
  } catch (error) {
    if (!axios.isAxiosError(error)) throw error;
    throw readFailure(
      error.response?.data,
      error.response?.status || 0,
      error.response?.headers?.['x-request-id']
    );
  }
  const data = readEnvelope(response.data, response.status);
  const header = response.headers['upload-offset'];
  const confirmed = Number(header);
  if (
    !/^\d+$/.test(header) ||
    !Number.isSafeInteger(confirmed) ||
    confirmed > task.size ||
    typeof data?.uploaded !== 'boolean' ||
    (data.uploaded && confirmed !== task.size)
  )
    throw new Error('服务器未确认上传进度，请重试');
  return { confirmed, uploaded: data.uploaded };
}

export class UploadQueue {
  tasks: UploadTask[] = [];
  private active?: { task: UploadTask; controller: AbortController };
  private disposed = false;
  private prefix: string;
  private storage?: Storage;

  constructor(
    subject: string,
    private changed: () => void,
    private completed: (task: UploadTask) => void
  ) {
    this.prefix = 'platform.files.upload.' + encodeURIComponent(subject) + ':';
    try {
      this.storage = window.localStorage;
    } catch {
      return;
    }
    for (const key of Object.keys(this.storage).filter((key) =>
      key.startsWith(this.prefix)
    )) {
      try {
        const saved: Checkpoint = JSON.parse(this.storage.getItem(key));
        if (
          key !== this.prefix + saved.id ||
          !/^[a-f0-9]{32}$/.test(saved.id) ||
          typeof saved.name !== 'string' ||
          typeof saved.repo !== 'string' ||
          typeof saved.folder !== 'string' ||
          !Number.isSafeInteger(saved.size) ||
          !Number.isSafeInteger(saved.offset) ||
          saved.offset < 0 ||
          saved.offset > saved.size
        )
          continue;
        this.tasks.push({ ...saved, sent: saved.offset, status: '已暂停' });
      } catch {
        // Skip a malformed checkpoint without hiding the other transfers.
      }
    }
  }

  private save(task: UploadTask) {
    const { id, repo, repoName, folder, name, size, digest, offset } = task;
    try {
      this.storage.setItem(
        this.prefix + id,
        JSON.stringify({
          id,
          repo,
          repoName,
          folder,
          name,
          size,
          digest,
          offset,
        })
      );
      task.checkpointUnavailable = false;
    } catch {
      task.checkpointUnavailable = true;
    }
  }

  add(destination: Destination, files: File[]) {
    for (const file of files) {
      const previous = this.tasks.find(
        (t) =>
          t.repo === destination.repo &&
          t.folder === destination.folder &&
          t.name === file.name &&
          t.size === file.size &&
          (t.status === '已暂停' || t.status === '上传失败')
      );
      if (previous) {
        this.resume(previous, file);
        continue;
      }
      const id = Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) =>
        b.toString(16).padStart(2, '0')
      ).join('');
      const task: UploadTask = {
        ...destination,
        id,
        name: file.name,
        size: file.size,
        file,
        offset: 0,
        sent: 0,
        status: '等待上传',
      };
      this.tasks.push(task);
      this.save(task);
    }
    this.changed();
    this.next();
  }

  pause(task: UploadTask) {
    if (this.active?.task === task) this.active.controller.abort();
    task.status = '已暂停';
    task.sent = task.offset;
    this.changed();
  }

  resume(task: UploadTask, file?: File) {
    if (file) {
      if (file.name !== task.name || file.size !== task.size) {
        task.error = '所选文件与原文件不一致，请重新选择';
        this.changed();
        return;
      }
      task.file = file;
      task.verified = false;
    }
    if (!task.file) return;
    task.status = '等待上传';
    task.error = undefined;
    this.changed();
    this.next();
  }

  remove(task: UploadTask) {
    this.tasks = this.tasks.filter((t) => t !== task);
    this.storage?.removeItem(this.prefix + task.id);
    this.changed();
  }

  dispose() {
    this.disposed = true;
    this.active?.controller.abort();
  }

  private async next() {
    if (this.active || this.disposed) return;
    const task = this.tasks.find((t) => t.status === '等待上传');
    if (!task) return;
    const controller = new AbortController();
    const signal = controller.signal;
    this.active = { task, controller };
    try {
      if (!task.verified) {
        task.status = '校验文件中';
        this.changed();
        const hash = sha256.create();
        for (let i = 0; i < task.size; i += chunkSize) {
          const bytes = await task.file.slice(i, i + chunkSize).arrayBuffer();
          if (signal.aborted) return;
          hash.update(bytes);
        }
        const digest = hash.hex();
        if (task.digest && task.digest !== digest) {
          task.file = undefined;
          throw new Error('文件内容与原文件不一致，请重新选择原文件');
        }
        task.digest = digest;
        task.verified = true;
        this.save(task);
      }
      task.status = '上传中';
      this.changed();
      let offset: number | undefined;
      for (;;) {
        const { confirmed, uploaded } = await send(
          task,
          signal,
          this.changed,
          offset
        );
        if (signal.aborted) return;
        task.offset = task.sent = confirmed;
        if (uploaded) break;
        if (offset !== undefined && confirmed === offset)
          throw new Error('分片未获确认，请继续上传');
        offset = confirmed;
        this.save(task);
        this.changed();
      }
      task.status = '已上传';
      task.file = undefined;
      this.storage?.removeItem(this.prefix + task.id);
      this.completed(task);
    } catch (error) {
      if (!signal.aborted) {
        task.status = '上传失败';
        task.sent = task.offset;
        task.error = failureMessage(error);
        showActionError(
          error,
          task.name + ' 上传失败：' + task.error,
          'platform-file-upload-error'
        );
      }
    } finally {
      this.active = undefined;
      if (!this.disposed) {
        this.changed();
        this.next();
      }
    }
  }
}
