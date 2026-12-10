import { call } from '@/pages/permissions/api';
import { readEnvelope, readFailure } from '../customer/contract.mjs';
import type { SessionPage } from '../sessions/api';

export type ProfileGender = 'MALE' | 'FEMALE' | 'OTHER';

export type PersonalDetails = {
  nickname: string | null;
  gender: ProfileGender | null;
  birthday: string | null;
  region: string | null;
  location: string | null;
  address: string | null;
  bio: string | null;
};

export type PersonalProfile = {
  username: string;
  createdAt: string;
  details: PersonalDetails | null;
};

export type SecurityContacts = {
  securityPhone: string | null;
  securityEmail: string | null;
  securityEmailVerified: boolean;
};

export type SecurityContactField = 'securityPhone' | 'securityEmail';

export type IdentityVerification = {
  status: 'NOT_SUBMITTED' | 'PENDING' | 'APPROVED' | 'REJECTED';
  submittedAt?: string;
  submissionAvailable: boolean;
  rejectionReason?: string;
  legalName?: string;
  maskedIdentityNumber?: string;
};

const profileUrl = '/api/v1/profile';
const twoStepPath = '/two-step-verification';

export type TwoStepFactor = 'EMAIL' | 'AUTHENTICATOR';

export type TwoStepState = {
  emailAvailable: boolean;
  emailEnabled: boolean;
  authenticatorEnabled: boolean;
};

export type VerificationDelivery = {
  expiresInSeconds: number;
  retryAfterSeconds: number;
};

export const readTwoStep = () => call<TwoStepState>(profileUrl, twoStepPath);
export const sendTwoStepEmail = (currentPassword: string) =>
  call<VerificationDelivery>(profileUrl, twoStepPath + '/email/code', 'POST', {
    currentPassword,
  });
export const startAuthenticatorSetup = (currentPassword: string) =>
  call<{ secret: string; qrCode: string }>(
    profileUrl,
    twoStepPath + '/authenticator/setup',
    'POST',
    { currentPassword }
  );
export const saveTwoStep = (
  factor: TwoStepFactor,
  enabled: boolean,
  currentPassword: string,
  verificationCode: string
) =>
  call<TwoStepState>(
    profileUrl,
    twoStepPath + '/' + factor.toLowerCase(),
    'PUT',
    { enabled, currentPassword, verificationCode }
  );

export const readProfile = () => call<PersonalProfile>(profileUrl, '');
export const saveProfile = (
  details: Omit<PersonalDetails, 'gender' | 'birthday'> &
    Partial<Pick<PersonalDetails, 'gender' | 'birthday'>>
) => call<PersonalProfile>(profileUrl, '', 'PUT', details);
export const uploadAvatar = (body: FormData) =>
  call(profileUrl, '/avatar', 'POST', body);
export const deleteAvatar = () => call(profileUrl, '/avatar', 'DELETE');
export const readIdentityVerification = () =>
  call<IdentityVerification>(profileUrl, '/identity-verification');
export const submitIdentityVerification = (body: FormData) =>
  call<IdentityVerification>(
    profileUrl,
    '/identity-verification',
    'POST',
    body
  );

export const changePassword = (currentPassword: string, newPassword: string) =>
  call<{ changed: boolean }>(profileUrl, '/password', 'POST', {
    currentPassword,
    newPassword,
  });

export const readSecurityContacts = () =>
  call<SecurityContacts>(profileUrl, '/security-contacts');

export function saveSecurityContact(
  field: SecurityContactField,
  value: string | null,
  currentPassword: string,
  verificationCode?: string
) {
  const kind = field === 'securityPhone' ? 'phone' : 'email';
  return call<SecurityContacts>(
    profileUrl,
    `/security-contacts/${kind}`,
    'PUT',
    {
      [field]: value,
      currentPassword,
      ...(field === 'securityEmail' && value ? { verificationCode } : {}),
    }
  );
}

export const sendSecurityEmailCode = (
  securityEmail: string,
  currentPassword: string
) =>
  call<VerificationDelivery>(
    profileUrl,
    '/security-contacts/email/verification-code',
    'POST',
    { securityEmail, currentPassword }
  );

async function readBrowserProfile<T>(path: string, signal: AbortSignal) {
  // Send the browser cookies to identify this device or session.
  const response = await fetch(profileUrl + path, {
    credentials: 'same-origin',
    cache: 'no-store',
    signal,
  });
  const data = await response.json().catch(() => null);
  if (!response.ok) throw readFailure(data, response.status);
  return readEnvelope(data, response.status) as T;
}

export const readPersonalSessions = (signal: AbortSignal) =>
  readBrowserProfile<SessionPage>('/sessions', signal);

export const revokePersonalSession = (reference: string) =>
  call(profileUrl, '/sessions/' + encodeURIComponent(reference), 'DELETE');

export type PersonalDevice = {
  fingerprint: string;
  browser: string | null;
  operatingSystem: string | null;
  firstSeenAt: string;
  lastSeenAt: string;
  current: boolean;
};

export const readPersonalDevices = (signal: AbortSignal) =>
  readBrowserProfile<PersonalDevice[]>('/devices', signal);

export const registerPersonalDevice = () =>
  call(profileUrl, '/devices', 'POST');

export const removePersonalDevice = (fingerprint: string) =>
  call(profileUrl, '/devices/' + encodeURIComponent(fingerprint), 'DELETE');
