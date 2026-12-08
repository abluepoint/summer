import React, { useEffect, useRef, useState } from 'react';
import {
  IconCheck,
  IconRight,
  IconThunderbolt,
} from '@arco-design/web-react/icon';

export type ModelOption = {
  model: string;
  displayName: string;
  efforts: string[];
  defaultEffort?: string;
  supportsFast?: boolean;
};

const effortLabels: Record<string, string> = {
  none: '关闭',
  minimal: '最低',
  low: '轻度',
  medium: '中',
  high: '高',
  xhigh: '极高',
  max: '最大',
  ultra: 'Ultra',
};

function modelName(option?: ModelOption) {
  return (option?.displayName || option?.model || '运行时默认').replace(
    /^(GPT-\d+(?:\.\d+)?)-(Sol|Astra|Terra|Luna)$/i,
    '$1 $2'
  );
}

export function moveInMenu(event: React.KeyboardEvent<HTMLDivElement>) {
  const buttons = Array.from(event.currentTarget.querySelectorAll('button'));
  const current = buttons.indexOf(event.target as HTMLButtonElement);
  const next = {
    ArrowDown: (current + 1) % buttons.length,
    ArrowUp: (current + buttons.length - 1) % buttons.length,
    Home: 0,
    End: buttons.length - 1,
  }[event.key];
  if (next !== undefined) {
    event.preventDefault();
    buttons[next].focus();
  }
}

type Props = {
  options: ModelOption[];
  option?: ModelOption;
  levels: string[];
  effort?: string;
  disabled: boolean;
  includeDefault: boolean;
  fast: boolean;
  onFastChange: (enabled: boolean) => void;
  onChange: (choice: { model: string; effort?: string }) => void;
};

export default function ModelPicker({
  options,
  option,
  levels,
  effort,
  disabled,
  includeDefault,
  fast,
  onFastChange,
  onChange,
}: Props) {
  const [panel, setPanel] = useState<'effort' | 'models'>();
  const root = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const modelButton = useRef<HTMLButtonElement>(null);
  const menu = useRef<HTMLDivElement>(null);
  const index = Math.max(0, levels.indexOf(effort));
  const label = effortLabels[effort] || effort || '运行时默认';
  const name = modelName(option);
  const choices = includeDefault ? [undefined, ...options] : options;

  useEffect(() => {
    if (!panel) return;
    if (panel === 'models') {
      const selected = menu.current?.querySelector<HTMLButtonElement>(
        '[aria-checked="true"]'
      );
      selected?.focus();
    } else {
      modelButton.current?.focus({ preventScroll: true });
    }
    function outside(event: PointerEvent) {
      if (!root.current?.contains(event.target as Node)) setPanel(undefined);
    }
    document.addEventListener('pointerdown', outside);
    return () => document.removeEventListener('pointerdown', outside);
  }, [panel]);

  return (
    <div
      className="execution-picker"
      ref={root}
      onBlur={(event) => {
        if (
          event.relatedTarget &&
          !event.currentTarget.contains(event.relatedTarget as Node)
        )
          setPanel(undefined);
      }}
      onKeyDown={(event) => {
        if (panel && event.key === 'Escape') {
          event.preventDefault();
          if (panel === 'models') setPanel('effort');
          else {
            setPanel(undefined);
            trigger.current.focus();
          }
        }
      }}
    >
      <button
        type="button"
        className="picker-trigger"
        ref={trigger}
        disabled={disabled}
        aria-label={
          '模型与推理强度，' + name + '，' + label + (fast ? '，已加速' : '')
        }
        aria-haspopup="dialog"
        aria-expanded={!!panel}
        onClick={() => setPanel(panel ? undefined : 'effort')}
      >
        {fast && (
          <IconThunderbolt
            className="picker-trigger-bolt"
            fill="currentColor"
            aria-hidden
          />
        )}
        <span className="picker-model-name">{name}</span>
        <span className="picker-effort">{label}</span>
      </button>
      {panel && (
        <div className="picker-popup" role="dialog" aria-label="模型与推理强度">
          {panel === 'models' ? (
            <>
              <div className="picker-heading">选择模型</div>
              <div
                className="picker-menu"
                role="menu"
                aria-label="选择模型"
                ref={menu}
                onKeyDown={moveInMenu}
              >
                {choices.map((item) => {
                  const checked = item?.model === option?.model;
                  return (
                    <button
                      type="button"
                      key={item?.model || ''}
                      role="menuitemradio"
                      aria-checked={checked}
                      tabIndex={checked ? 0 : -1}
                      onClick={() => {
                        if (!checked) onChange({ model: item?.model || '' });
                        setPanel('effort');
                      }}
                    >
                      <span>{modelName(item)}</span>
                      {checked && <IconCheck aria-hidden />}
                    </button>
                  );
                })}
              </div>
            </>
          ) : (
            <div className="picker-strength" data-effort={effort}>
              <button
                type="button"
                className="picker-bolt"
                aria-label="加速"
                aria-pressed={fast}
                disabled={disabled || !option?.supportsFast}
                title={
                  option?.supportsFast
                    ? '加速（用量可能增加）'
                    : '当前模型不支持加速'
                }
                onClick={() => onFastChange(!fast)}
              >
                <IconThunderbolt
                  fill={fast ? 'currentColor' : 'none'}
                  aria-hidden
                />
              </button>
              <strong>{label}</strong>
              <button
                type="button"
                ref={modelButton}
                className="picker-model"
                aria-haspopup="menu"
                aria-label={'选择模型，' + name}
                onClick={() => setPanel('models')}
              >
                {name} <IconRight aria-hidden />
              </button>
              {levels.length > 0 && (
                <div
                  className="picker-scale"
                  style={
                    {
                      '--progress':
                        (levels.length > 1 ? index / (levels.length - 1) : 0) *
                          100 +
                        '%',
                    } as React.CSSProperties
                  }
                >
                  <div className="picker-track" aria-hidden="true">
                    <div className="picker-stops">
                      {levels.map((level) => (
                        <i key={level} />
                      ))}
                    </div>
                  </div>
                  <input
                    type="range"
                    aria-label="推理强度"
                    aria-valuetext={label}
                    min={0}
                    max={levels.length - 1}
                    step={1}
                    value={index}
                    disabled={levels.length === 1}
                    onChange={(event) =>
                      onChange({
                        model: option.model,
                        effort: levels[Number(event.target.value)],
                      })
                    }
                  />
                </div>
              )}
            </div>
          )}
        </div>
      )}
    </div>
  );
}
