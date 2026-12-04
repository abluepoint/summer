type CsrfToken = { parameterName: string; token: string };

export async function readCsrfToken(): Promise<CsrfToken> {
  const response = await fetch('/csrf', {
    credentials: 'same-origin',
    cache: 'no-store',
  });
  if (!response.ok) throw new Error('CSRF unavailable');
  const data = await response.json();
  if (typeof data.parameterName !== 'string' || typeof data.token !== 'string')
    throw new Error('Invalid CSRF response');
  return data;
}

export async function submitLogin(values: Record<string, string>) {
  const csrf = await readCsrfToken();
  // Native navigation preserves Spring Security's saved authorization request.
  const form = document.createElement('form');
  form.method = 'POST';
  form.action = '/login';
  form.hidden = true;
  Object.entries({ ...values, [csrf.parameterName]: csrf.token }).forEach(
    ([name, value]) => {
      const input = document.createElement('input');
      input.type = 'hidden';
      input.name = name;
      input.value = value;
      form.appendChild(input);
    }
  );
  document.body.appendChild(form);
  form.submit();
}

export async function postLoginAction(path: string): Promise<Response> {
  const csrf = await readCsrfToken();
  return fetch(path, {
    method: 'POST',
    credentials: 'same-origin',
    cache: 'no-store',
    body: new URLSearchParams({ [csrf.parameterName]: csrf.token }),
  });
}
