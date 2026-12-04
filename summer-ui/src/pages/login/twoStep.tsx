import React, { useEffect, useRef, useState } from 'react';
import {
  Alert,
  Button,
  Form,
  Radio,
  Space,
  VerificationCode,
} from '@arco-design/web-react';
import useLocale from '@/utils/useLocale';
import useResendCooldown from '@/utils/useResendCooldown';
import { readEnvelope, readFailure } from '@/pages/customer/contract.mjs';
import type {
  TwoStepFactor,
  VerificationDelivery,
} from '@/pages/personal-center/api';
import locale from './locale';
import { postLoginAction, submitLogin } from './request';
import styles from './style/index.module.less';

const path = '/login/two-step';

type Challenge = {
  factors: TwoStepFactor[];
  emailSent: boolean;
  emailSendFailed: boolean;
  retryAfterSeconds: number;
};

export default function TwoStepLogin() {
  const t = useLocale(locale);
  const [factors, setFactors] = useState<TwoStepFactor[]>();
  const [method, setMethod] = useState<TwoStepFactor>();
  const [working, setWorking] = useState<'send' | 'verify' | 'cancel'>();
  const [expired, setExpired] = useState(false);
  const [error, setError] = useState('');
  const [sent, setSent] = useState(false);
  const [initialFailure, setInitialFailure] = useState(false);
  const [form] = Form.useForm<{ verificationCode: string }>();
  const codeGroup = useRef<HTMLDivElement>(null);
  const digitLabel = t['login.twoStep.digit'];
  const { remaining, start } = useResendCooldown();
  const query = new URLSearchParams(window.location.search);
  const invalid = query.get('twoStep') === 'invalid';
  const previous = query.get('method');
  const isEmail = method === 'EMAIL';

  useEffect(() => {
    let current = true;
    fetch(path, { credentials: 'same-origin', cache: 'no-store' })
      .then(
        async (response) =>
          readEnvelope(await response.json(), response.status) as
            | Challenge
            | TwoStepFactor[]
      )
      .then((result) => {
        if (!current) return;
        const choices = Array.isArray(result) ? result : result.factors;
        const selected =
          choices.find((factor) => factor === previous) || choices[0];
        if (!selected) throw new Error();
        setFactors(choices);
        setMethod(selected);
        if (!Array.isArray(result)) {
          setSent(result.emailSent);
          setInitialFailure(result.emailSendFailed);
          start(result.retryAfterSeconds);
        }
      })
      .catch(() => {
        if (current) setExpired(true);
      });
    return () => {
      current = false;
    };
  }, [previous, start]);

  useEffect(() => {
    if (!method) return;
    const inputs = codeGroup.current?.querySelectorAll('input');
    inputs?.forEach((input, index) => {
      input.inputMode = 'numeric';
      input.autocomplete = index === 0 ? 'one-time-code' : 'off';
      input.setAttribute(
        'aria-label',
        digitLabel.replace('{index}', String(index + 1))
      );
    });
    inputs?.[0]?.focus();
  }, [method, digitLabel]);

  async function sendCode() {
    if (working || remaining) return;
    setWorking('send');
    setError('');
    setInitialFailure(false);
    try {
      const response = await postLoginAction(path + '/email');
      const body = await response.json().catch(() => null);
      if (!response.ok) throw readFailure(body, response.status);
      const delivery = readEnvelope(
        body,
        response.status
      ) as VerificationDelivery;
      start(delivery.retryAfterSeconds);
      form.setFieldValue('verificationCode', '');
      setSent(true);
    } catch (failure) {
      setError(failure.message || t['login.twoStep.sendFailed']);
    } finally {
      setWorking(undefined);
    }
  }

  async function verify({ verificationCode }: { verificationCode: string }) {
    if (!method || working) return;
    setWorking('verify');
    setError('');
    try {
      await submitLogin({ twoStepMethod: method, verificationCode });
    } catch {
      setWorking(undefined);
      setError(t['login.form.csrfError']);
    }
  }

  async function backToLogin() {
    setWorking('cancel');
    try {
      await postLoginAction(path + '/cancel');
    } finally {
      window.location.assign('/login');
    }
  }

  return (
    <div className={styles['login-form-wrapper']}>
      <h1 className={styles['login-form-title']}>{t['login.twoStep.title']}</h1>
      {expired ? (
        <Alert type="error" content={t['login.twoStep.expired']} />
      ) : (
        <>
          {invalid && (
            <Alert type="error" content={t['login.twoStep.invalid']} />
          )}
          {error && (
            <div role="alert">
              <Alert type="error" content={error} />
            </div>
          )}
          {isEmail && initialFailure && (
            <div role="alert">
              <Alert type="error" content={t['login.twoStep.autoSendFailed']} />
            </div>
          )}
          {method && (
            <Form
              form={form}
              layout="vertical"
              className={styles['login-form']}
              onSubmit={verify}
            >
              {factors.length > 1 && (
                <Form.Item>
                  <Radio.Group
                    value={method}
                    disabled={!!working}
                    aria-label={t['login.twoStep.method']}
                    onChange={(factor: TwoStepFactor) => {
                      setMethod(factor);
                      setError('');
                      form.setFieldValue('verificationCode', '');
                    }}
                  >
                    <Radio value="EMAIL">{t['login.twoStep.email']}</Radio>
                    <Radio value="AUTHENTICATOR">
                      {t['login.twoStep.authenticator']}
                    </Radio>
                  </Radio.Group>
                </Form.Item>
              )}
              <div
                ref={codeGroup}
                role="group"
                aria-labelledby="login-two-step-code"
              >
                <Form.Item
                  field="verificationCode"
                  normalize={(value: string) =>
                    value?.replace(/[^0-9]/g, '').slice(0, 6) || ''
                  }
                  label={
                    <span id="login-two-step-code">
                      {
                        t[
                          isEmail
                            ? 'login.twoStep.email'
                            : 'login.twoStep.authenticatorCode'
                        ]
                      }
                    </span>
                  }
                  rules={[
                    {
                      required: true,
                      match: /^[0-9]{6}$/,
                      message: t['login.twoStep.codeFormat'],
                    },
                  ]}
                >
                  <VerificationCode
                    length={6}
                    disabled={working === 'verify' || working === 'cancel'}
                    validate={({ inputValue }) => {
                      if (/^[0-9]{6}$/.test(inputValue)) {
                        form.setFieldValue('verificationCode', inputValue);
                        return false;
                      }
                      return /^[0-9]*$/.test(inputValue);
                    }}
                  />
                </Form.Item>
              </div>
              {isEmail && (
                <Form.Item>
                  <div className={styles['verification-actions']}>
                    <span role="status">{sent && t['login.twoStep.sent']}</span>
                    <Button
                      type="text"
                      htmlType="button"
                      disabled={!!working || !!remaining}
                      loading={working === 'send'}
                      onClick={sendCode}
                    >
                      {t['login.twoStep.resend']}
                      {remaining ? ` (${remaining}s)` : ''}
                    </Button>
                  </div>
                </Form.Item>
              )}
              <Button
                type="primary"
                htmlType="submit"
                long
                disabled={!!working}
                loading={working === 'verify'}
              >
                {t['login.twoStep.submit']}
              </Button>
            </Form>
          )}
        </>
      )}
      <Space>
        <Button type="text" disabled={!!working} onClick={backToLogin}>
          {t['login.twoStep.back']}
        </Button>
      </Space>
    </div>
  );
}
