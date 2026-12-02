// Component fixture: synthetic transport, not real backend or login acceptance.
import React from 'react';
import ReactDOM from 'react-dom';
import { User } from 'oidc-client-ts';
import { oidcManager } from '../src/auth/oidc';
import { GlobalContext } from '../src/context';
import OAuthClientsPage from '../src/pages/oauth-clients';
import '@arco-design/web-react/dist/css/arco.css';

async function render() {
  if (!new URLSearchParams(window.location.search).has('withoutTenant')) {
    await oidcManager.storeUser(
      new User({
        access_token: 'fixture-access-token',
        token_type: 'Bearer',
        expires_at: Math.floor(Date.now() / 1000) + 300,
        profile: {
          sub: 'fixture-admin',
          enterprise_memberships: [
            { enterpriseId: 'fixture-enterprise', status: 'ACTIVE' },
          ],
        },
      })
    );
  }
  ReactDOM.render(
    <GlobalContext.Provider value={{ lang: 'zh-CN' }}>
      <OAuthClientsPage />
    </GlobalContext.Provider>,
    document.getElementById('root')
  );
}

void render();
