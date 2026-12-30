import React, { useEffect, useRef, useState } from 'react';
import { Trigger } from '@arco-design/web-react';
import { IconRefresh } from '@arco-design/web-react/icon';
import { api } from './api';
import newId from './newId';
import type { ProjectRuntime } from './ProjectDialog';
import './runtimeLimits.less';

type RateWindow = {
  name?: string;
  windowDurationMins?: number;
  remainingPercent: number;
  resetsAt?: number;
};

type RateLimits = {
  planType?: string;
  windows: RateWindow[];
  balance?: string;
  unlimited?: boolean;
  availableResets?: number;
};

function duration(minutes?: number) {
  if (!minutes) return '使用限额';
  if (minutes === 10080) return '每周限额';
  if (minutes === 1440) return '每日限额';
  if (minutes % 1440 === 0) return minutes / 1440 + ' 天限额';
  if (minutes % 60 === 0) return minutes / 60 + ' 小时限额';
  return minutes + ' 分钟限额';
}

function windowName({ name, windowDurationMins }: RateWindow) {
  return [name, duration(windowDurationMins)].filter(Boolean).join(' · ');
}

function planName(plan?: string) {
  if (!plan || plan === 'unknown') return '';
  if (plan === 'prolite') return 'Pro';
  if (plan === 'promax') return 'Pro (Max)';
  return plan
    .replace(/_/g, ' ')
    .replace(/\b\w/g, (letter) => letter.toUpperCase());
}

const percent = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 2 });
const resetTime = new Intl.DateTimeFormat('zh-CN', {
  month: 'long',
  day: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
});

function LimitRing({ remaining }: { remaining?: number }) {
  return (
    <svg
      className="runtime-limit-ring"
      viewBox="0 0 24 24"
      width="24"
      height="24"
      fill="none"
      strokeWidth="1.8"
      aria-hidden="true"
    >
      <circle
        cx="12"
        cy="12"
        r="11"
        className="runtime-limit-trail"
        strokeDasharray={remaining == null ? '3 2' : undefined}
      />
      {remaining > 0 && (
        <circle
          cx="12"
          cy="12"
          r="11"
          pathLength="100"
          stroke="currentColor"
          strokeDasharray={remaining + ' 100'}
          strokeLinecap="round"
          transform="rotate(-90 12 12)"
        />
      )}
      <rect
        x="8.5"
        y="8.5"
        width="7"
        height="7"
        rx="1.5"
        transform="rotate(45 12 12)"
      />
    </svg>
  );
}

function LimitRows({ limits }: { limits: RateLimits }) {
  const balance = limits.unlimited ? '不限' : limits.balance;
  if (!limits.windows.length && balance == null && !limits.availableResets)
    return <p>当前运行时暂未提供限额信息</p>;
  return (
    <ul role="list">
      {limits.windows.map((window, index) => {
        const { remainingPercent, resetsAt } = window;
        return (
          <li key={index}>
            <div>
              <strong>{windowName(window)}</strong>
              <span>剩余 {percent.format(remainingPercent)}%</span>
            </div>
            <div className="runtime-limit-track" aria-hidden="true">
              <i style={{ width: remainingPercent + '%' }} />
            </div>
            {resetsAt && (
              <time dateTime={new Date(resetsAt * 1000).toISOString()}>
                {resetTime.format(resetsAt * 1000)} 重置
              </time>
            )}
          </li>
        );
      })}
      {balance != null && (
        <li>
          <div>
            <strong>额度余额</strong>
            <span>{balance}</span>
          </div>
        </li>
      )}
      {!!limits.availableResets && (
        <li>
          <div>
            <strong>可用重置次数</strong>
            <span>{limits.availableResets}</span>
          </div>
        </li>
      )}
    </ul>
  );
}

type Props = {
  base: string;
  runtime?: ProjectRuntime;
};

export default function RuntimeLimits({ base, runtime }: Props) {
  const [id] = useState(newId);
  const [open, setOpen] = useState(false);
  const [attempt, refresh] = useState(0);
  const [limits, setLimits] = useState<RateLimits>();
  const [pending, setPending] = useState(true);
  const button = useRef<HTMLButtonElement>(null);
  const reload = useRef<HTMLButtonElement>(null);
  const url =
    base +
    '/rate-limits' +
    (runtime ? '?runtimeId=' + encodeURIComponent(runtime.id) : '');

  useEffect(() => {
    let request: AbortController;
    let timer: ReturnType<typeof setTimeout>;
    function stop() {
      request?.abort();
      clearTimeout(timer);
    }
    async function load() {
      stop();
      if (document.hidden) return;
      const controller = new AbortController();
      request = controller;
      setPending(true);
      try {
        const data = await api<RateLimits>(
          url,
          'get',
          undefined,
          controller.signal
        );
        if (controller.signal.aborted) return;
        if (!Array.isArray(data?.windows))
          throw new Error('Invalid rate limits');
        setLimits(data);
        // Re-read at a window boundary. A clock alone cannot tell us the new balance.
        const now = Date.now();
        const resets = data.windows
          .map((w) => w.resetsAt * 1000)
          .filter((t) => t > now);
        if (data.windows.length || data.balance != null) {
          timer = setTimeout(
            load,
            Math.min(60000, Math.min(...resets) - now + 1000)
          );
        }
      } catch (error) {
        if (!controller.signal.aborted) {
          setLimits(undefined);
          if (error.status !== 403 && error.status !== 401)
            timer = setTimeout(load, 60000);
        }
      } finally {
        if (!controller.signal.aborted) setPending(false);
      }
    }
    void load();
    document.addEventListener('visibilitychange', load);
    return () => {
      document.removeEventListener('visibilitychange', load);
      stop();
    };
  }, [url, attempt]);

  const windows = limits?.windows || [];
  const summary = windows.length
    ? windows
        .map(
          (w) =>
            windowName(w) + '，剩余 ' + percent.format(w.remainingPercent) + '%'
        )
        .join('，')
    : limits
    ? '暂无限额窗口'
    : pending
    ? '正在读取'
    : '读取失败';
  const plan = planName(limits?.planType);
  return (
    <Trigger
      trigger="click"
      position="bottom"
      popupAlign={{ bottom: 6 }}
      boundaryDistance={{ left: 8, top: 8 }}
      popupVisible={open}
      onVisibleChange={setOpen}
      escToClose
      unmountOnExit
      popup={() => (
        <div
          className="runtime-limits-panel"
          id={id}
          role="group"
          aria-label="运行时限额详情"
          onKeyDown={(event) => {
            if (event.key === 'Escape' || event.key === 'Tab') {
              if (event.key === 'Escape' || event.shiftKey)
                event.preventDefault();
              setOpen(false);
              button.current?.focus();
            }
          }}
        >
          <div className="runtime-limits-heading">
            <span>
              {plan
                ? '额度来源 · ' + plan + ' 套餐'
                : runtime?.name || '运行时限额'}
            </span>
            <button
              ref={reload}
              type="button"
              aria-label="刷新限额"
              aria-disabled={pending}
              onClick={() => !pending && refresh((value) => value + 1)}
            >
              <IconRefresh aria-hidden />
            </button>
          </div>
          <div aria-live="polite" aria-busy={pending}>
            {limits ? (
              <LimitRows limits={limits} />
            ) : (
              <p>
                {pending ? '正在读取限额…' : '暂时无法读取限额，请刷新重试'}
              </p>
            )}
          </div>
        </div>
      )}
    >
      <button
        ref={button}
        type="button"
        className="runtime-limits-trigger"
        aria-label={'运行时限额，' + summary}
        aria-expanded={open}
        aria-controls={open ? id : undefined}
        onKeyDown={(event) => {
          if (!open) return;
          if (event.key === 'Escape') event.preventDefault();
          if (event.key === 'Tab') {
            if (event.shiftKey) setOpen(false);
            else {
              event.preventDefault();
              reload.current?.focus();
            }
          }
        }}
      >
        {windows.length ? (
          windows.map((w, index) => (
            <span key={index} title={windowName(w)}>
              <LimitRing remaining={w.remainingPercent} />
            </span>
          ))
        ) : (
          <LimitRing />
        )}
      </button>
    </Trigger>
  );
}
