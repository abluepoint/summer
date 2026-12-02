import { call } from '@/pages/permissions/api';
import { readEnvelope, readFailure } from '../customer/contract.mjs';
import type { SessionPage } from '../sessions/api';

export type PersonalDetails = {
  nickname: string | null;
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
};

export type IdentityVerification = {
  status: 'NOT_SUBMITTED' | 'PENDING' | 'APPROVED' | 'REJECTED';
  submittedAt?: string;
  submissionAvailable: boolean;
  rejectionReason?: string;
  legalName?: string;
  maskedIdentityNumber?: string;
};

const profileUrl = '/api/v1/profile';

export const readProfile = () => call<PersonalProfile>(profileUrl, '');
export const saveProfile = (details: PersonalDetails) =>
  call<PersonalProfile>(profileUrl, '', 'PUT', details);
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
  field: keyof SecurityContacts,
  value: string | null,
  currentPassword: string
) {
  const kind = field === 'securityPhone' ? 'phone' : 'email';
  return call<SecurityContacts>(
    profileUrl,
    `/security-contacts/${kind}`,
    'PUT',
    {
      [field]: value,
      currentPassword,
    }
  );
}

export async function readPersonalSessions(signal: AbortSignal) {
  // The servlet cookie identifies the current browser session.
  const response = await fetch(profileUrl + '/sessions', {
    credentials: 'same-origin',
    cache: 'no-store',
    signal,
  });
  const data = await response.json().catch(() => null);
  if (!response.ok) throw readFailure(data, response.status);
  return readEnvelope(data, response.status) as SessionPage;
}

export const revokePersonalSession = (reference: string) =>
  call(profileUrl, '/sessions/' + encodeURIComponent(reference), 'DELETE');
