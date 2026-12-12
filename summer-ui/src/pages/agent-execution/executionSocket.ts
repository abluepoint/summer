import { useEffect, useState } from 'react';

type Reply = {
  resolve: (value: unknown) => void;
  reject: (error: Error) => void;
};
type EventHandler = (method: string, params: any) => void;

// One logical connection per visible page. Only subscriptions are rebuilt after reconnect.
export class ExecutionSocket {
  private sequence = 0;
  private pending = new Map<number, Reply>();
  private listener?: EventHandler;
  private token = 0;
  private watchdog: ReturnType<typeof setTimeout>;

  constructor(private ws: WebSocket, notify: EventHandler) {
    this.resetTimeout();
    ws.onopen = () => {
      this.call('thread/list', {}).catch(() => ws.close());
    };
    ws.onmessage = ({ data }) => {
      this.resetTimeout();
      const { id, result, error, method, params } = JSON.parse(data);
      if (id != null) {
        const reply = this.pending.get(id);
        this.pending.delete(id);
        if (error)
          reply?.reject(Object.assign(new Error(error.message), error.data));
        else reply?.resolve(result);
      } else if (params?.token === this.token) {
        this.listener?.(method, params);
      } else notify(method, params);
    };
  }

  private resetTimeout() {
    clearTimeout(this.watchdog);
    this.watchdog = setTimeout(() => this.close(), 40000);
  }

  call<T>(method: string, params: object): Promise<T> {
    return new Promise<T>((resolve, reject) => {
      if (this.ws.readyState !== WebSocket.OPEN) {
        reject(new Error('连接已断开，请刷新确认执行状态'));
        return;
      }
      const id = ++this.sequence;
      this.ws.send(JSON.stringify({ id, method, params }));
      const timer = setTimeout(() => this.close(), 45000);
      this.pending.set(id, {
        resolve: (value) => {
          clearTimeout(timer);
          resolve(value as T);
        },
        reject: (error) => {
          clearTimeout(timer);
          reject(error);
        },
      });
    });
  }

  subscribe(method: string, params: object, listener: EventHandler) {
    const token = ++this.token;
    this.listener = listener;
    this.call(method, { ...params, token }).catch(() => {
      if (this.token === token) this.close();
    });
    return () => {
      if (this.token !== token) return;
      this.token++;
      this.listener = undefined;
      this.call('thread/unsubscribe', {}).catch(() => this.close());
    };
  }

  close() {
    clearTimeout(this.watchdog);
    this.ws.onmessage = null;
    this.ws.close();
    this.pending.forEach(({ reject }) =>
      reject(new Error('连接中断，操作结果尚未确认，请刷新检查'))
    );
    this.pending.clear();
  }
}

export function useExecutionSocket<I, C>(enterprise: string) {
  const [connecting, setConnecting] = useState(true);
  const [stream, setStream] =
    useState<{
      enterprise: string;
      socket: ExecutionSocket;
      index: I;
      usage: C[];
    }>();
  useEffect(() => {
    let stop: (() => void) | undefined;
    let timer: ReturnType<typeof setTimeout>;
    let delay = 1500;
    function connect() {
      if (document.hidden) return;
      const url = new URL('/ws/v1/agent-executions', window.location.href);
      url.protocol = location.protocol === 'https:' ? 'wss:' : 'ws:';
      url.searchParams.set('enterpriseId', enterprise);
      const ws = new WebSocket(url);
      let usage: C[] = [];
      const socket = new ExecutionSocket(ws, (method, params) => {
        if (method === 'summer/session/index') {
          delay = 1500;
          setStream({ enterprise, socket, index: params, usage });
          setConnecting(false);
        } else if (method === 'summer/runtime/concurrencyChanged') {
          usage = params;
          setStream((previous) =>
            previous?.socket === socket ? { ...previous, usage } : previous
          );
        }
      });
      ws.onclose = () => {
        setConnecting(false);
        socket.close();
        setStream(undefined);
        timer = setTimeout(connect, delay);
        delay = Math.min(delay * 2, 30000);
      };
      stop = () => {
        ws.onclose = null;
        socket.close();
      };
    }
    function disconnect() {
      clearTimeout(timer);
      stop?.();
    }
    function visibility() {
      disconnect();
      setStream(undefined);
      connect();
    }
    connect();
    document.addEventListener('visibilitychange', visibility);
    return () => {
      disconnect();
      document.removeEventListener('visibilitychange', visibility);
    };
  }, [enterprise]);
  return { connecting, stream: stream?.enterprise === enterprise ? stream : undefined };
}
