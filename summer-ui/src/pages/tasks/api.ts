import axios from 'axios';
import { apiRequest as request } from '@/utils/apiRequest';

export type Task = {
  businessCode?: string | null;
  taskId: string; name: string; taskType: string;
  cronExpression: string; parameters: Record<string, unknown>; maxRetries: number;
  timeoutMs: number;
  typeName?: string; pluginName?: string; available: boolean; nextRunAt?: string;
  recentRuns: Pick<TaskExecution, 'status' | 'startedAt' | 'finishedAt' | 'failureCode'>[];
  status: 'ACTIVE' | 'PAUSED'; version: number; createdAt: string; updatedAt: string;
};
export type TaskExecution = {
  businessCode?: string | null;
  executionId: string; taskId: string; fireInstanceId: string;
  status: 'RUNNING' | 'SUCCESS' | 'FAILED'; attempt: number; startedAt: string;
  finishedAt?: string; failureCode?: string;
  idempotencyKey: string; recovered: boolean;
  progress?: number;
  attempts: { attempt: number; status: string; startedAt: string; finishedAt?: string; failureCode?: string; nodeId?: string }[];
};
export type TaskParameter = {
  key: string; label: string; type: 'TEXT' | 'INTEGER' | 'BOOLEAN' | 'SELECT' | 'DATE'; required: boolean;
  description?: string; defaultValue?: string | boolean | number; min?: number; max?: number; maxLength?: number;
  options: { value: string; label: string }[];
};
export type TrustedTaskType = {
  taskType: string; name: string; description: string; pluginId?: string; pluginName?: string;
  version?: string; parameters: TaskParameter[];
};
export type Preview = { times: string[]; timeZone: string };
export type TaskApiError = { status: number; code: number | 'SUMMER_TASK_SSE_DISCONNECTED' | undefined; message: string; requestId: string };
export type TaskProgressEvent = {
  id: number; type: string; taskId?: string; executionId?: string; status?: string;
  progress?: number; attempt?: number; failureCode?: string; reason?: string; message?: string;
};

const base = '/api/v1/platform/tasks';
export const previewSchedule = (previewCron: string) =>
  request<Preview>(() => axios.get(base, { params: { previewCron } }));
export const listTasks = () => request<{ items: Task[] }>(() => axios.get(base));
export const listTrustedTaskTypes = () => request<TrustedTaskType[]>(() => axios.get(`${base}/types`));
export const createTask = (payload: Pick<Task, 'name' | 'taskType' | 'cronExpression' | 'parameters' | 'maxRetries' | 'timeoutMs'>, key: string) => request<Task>(() => axios.post(base, payload, { headers: { 'Idempotency-Key': key } }));
export const updateTask = (task: Task, payload: Partial<Pick<Task, 'name' | 'cronExpression' | 'parameters' | 'maxRetries' | 'timeoutMs'>>) => request<Task>(() => axios.patch(`${base}/${encodeURIComponent(task.taskId)}`, payload, { headers: { 'If-Match': `"${task.version}"` } }));
export const setTaskStatus = (task: Task, status: Task['status']) => request<Task>(() => axios.post(`${base}/${encodeURIComponent(task.taskId)}:${status === 'ACTIVE' ? 'resume' : 'pause'}`, null, { headers: { 'If-Match': `"${task.version}"` } }));
export const newTaskTriggerKey = () => `ui-task-${Array.from(crypto.getRandomValues(new Uint8Array(16)), (value) => value.toString(16).padStart(2, '0')).join('')}`;
export const triggerTask = (taskId: string, key = newTaskTriggerKey()) => request<{ taskId: string; status: string }>(() => axios.post(`${base}/${encodeURIComponent(taskId)}:trigger`, null, { headers: { 'Idempotency-Key': key } }));
export const listExecutions = (taskId: string) => request<{ items: TaskExecution[] }>(() => axios.get(`${base}/${encodeURIComponent(taskId)}/executions`));

export function subscribeTaskProgress(taskId: string,
                                       onEvent: (event: TaskProgressEvent) => void,
                                       onError: () => void): () => void {
  const source = new EventSource(`${base}/${encodeURIComponent(taskId)}/events`);
  const eventTypes = ['execution.started', 'execution.attempt', 'execution.progress', 'execution.succeeded', 'execution.failed', 'execution.log', 'resync'];
  const handle = (event: Event) => {
    const message = event as MessageEvent<string>;
    try {
      const data = JSON.parse(message.data) as Omit<TaskProgressEvent, 'id' | 'type'>;
      onEvent({ ...data, id: Number(message.lastEventId || 0), type: message.type });
    } catch {
      onError();
    }
  };
  eventTypes.forEach((type) => source.addEventListener(type, handle));
  source.onerror = onError;
  return () => source.close();
}
