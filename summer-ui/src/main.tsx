import { InterfaceOperationHints } from './auth/interfaceOperations';
import { useInterfaceOperations } from './auth/useInterfaceOperations';
import { subscribeInvalidation } from './menu/notifications';
import { MENU_REFRESH_EVENT, requestMenuRefresh } from './menu/refresh';
import './style/global.less';
import React, { useEffect, useState } from 'react';
import ReactDOM from 'react-dom';
import { createStore } from 'redux';
import { Provider } from 'react-redux';
import {
  Alert,
  Button,
  Card,
  ConfigProvider,
  Message,
  Select,
  Space,
} from '@arco-design/web-react';
import zhCN from '@arco-design/web-react/es/locale/zh-CN';
import enUS from '@arco-design/web-react/es/locale/en-US';
import {
  BrowserRouter,
  Link,
  matchPath,
  Switch,
  Route,
  useLocation,
} from 'react-router-dom';
import rootReducer from './store';
import PageLayout from './layout';
import AppLoading from './components/AppLoading';
import { GlobalContext } from './context';
import { SystemBrandingProvider } from './systemBranding';
import Login from './pages/login';
import OidcCallback from './pages/oauth2/callback';
import {
  authenticationStatus,
  consumeAuthNotice,
  getAuthenticatedUser,
  isAuthRedirecting,
  onAuthenticatedUiClear,
  restartLoginManually,
  startLoginForUnavailable,
} from './auth/oidc';
import { configureSessionActivity } from './auth/sessionActivity';
import { authText, configureBusinessApiAuth } from './auth/requests';
import { getVisibleMenuManifest, getManagedMenuManifest } from './menu/api';
import { loadMenuPermissions } from './menu/permissions';
import { MenuAccessContext } from './menu/access';
import { personalUserPages } from './menu/managementNavigation';
import { VisibleMenuItem } from './menu/api';
import useActiveEnterprise, {
  activeEnterpriseSelection,
} from '@/hooks/useActiveEnterprise';
import useLocale from './utils/useLocale';
import changeTheme from './utils/changeTheme';
import useStorage from './utils/useStorage';
import './mock';

const store = createStore(rootReducer);
onAuthenticatedUiClear(() => {
  store.dispatch({
    type: 'update-userInfo',
    payload: { userInfo: { permissions: {} }, userLoading: false },
  });
});
configureBusinessApiAuth();
const stopSessionActivity = configureSessionActivity();
if (import.meta.hot && stopSessionActivity)
  import.meta.hot.dispose(stopSessionActivity);

function AuthenticatedLayout() {
  const tenant = useActiveEnterprise();
  const { pathname } = useLocation();
  const [menuItems, setMenuItems] = useState<VisibleMenuItem[]>([]);
  const [authorizationMode, setAuthorizationMode] = useState<'LEGACY' | 'MANAGED' | undefined>();
  const customerOperations = useInterfaceOperations(
    { kind: 'PLATFORM' },
    ['customer.read', 'customer.create', 'customer.update', 'customer.delete'],
    authorizationMode === 'MANAGED'
  );
  const [settledContext, setSettledContext] = useState(-1);
  const t = useLocale();
  const [retryingLogin, setRetryingLogin] = useState(false);
  const retryLogin = async () => {
    setRetryingLogin(true);
    try {
      await restartLoginManually();
    } catch {
      setStatus('failed');
      setSettledContext(activeEnterpriseSelection.getSnapshot().contextVersion);
    } finally {
      setRetryingLogin(false);
    }
  };
  const [status, setStatus] = useState<
    'loading' | 'ready' | 'failed' | 'limited' | 'menuUnavailable'
  >('loading');
  useEffect(() => {
    if (status !== 'ready' || settledContext !== tenant.contextVersion) return;
    const refresh = () => requestMenuRefresh(tenant.contextVersion);
    return subscribeInvalidation('navigation', refresh);
  }, [status, tenant.contextVersion, settledContext]);
  const [menuAttempt, retryMenu] = useState(0);
  useEffect(() => {
    if (!tenant.ready) return;
    let alive = true;
    const isCurrent = () =>
      alive &&
      activeEnterpriseSelection.getSnapshot().contextVersion ===
        tenant.contextVersion;
    const readActiveMenu = async () => {
      try {
        return await getVisibleMenuManifest(tenant.tenantId);
      } catch (failure) {
        // Membership can end in another browser. Renew once on an authoritative denial.
        if (isCurrent() && tenant.customer?.customerType === 'FAMILY' && failure.status === 403)
          await getAuthenticatedUser(true).catch(() => null);
        throw failure;
      }
    };
    let stopPermissionRefresh: (() => void) | undefined;
    let visibleSignature = '';
    setStatus('loading');
    setMenuItems([]);
    setAuthorizationMode(undefined);
    getAuthenticatedUser()
      .then(async (user) => {
        if (!isCurrent()) return;
        if (!user) {
          return authenticationStatus()
            .then((reason) =>
              isCurrent()
                ? startLoginForUnavailable(
                    reason === 'expired' ? 'expired' : 'missing',
                    { notify: false }
                  )
                : false
            )
            .then((started) => {
              if (isCurrent() && !started && !isAuthRedirecting()) {
                setStatus('limited');
                setSettledContext(tenant.contextVersion);
              }
            });
        }
        const profile = user.profile;
        if (!tenant.tenantId) {
          const navigation = await getManagedMenuManifest();
          if (!isCurrent()) return;
          setMenuItems(navigation.items);
          setAuthorizationMode(navigation.engineMode);
          let refreshingNavigation = false, refreshingNavigationPending = false;
          let navigationSignature = JSON.stringify(navigation.items);
          const refreshNavigation = async () => {
            if (refreshingNavigation) { refreshingNavigationPending = true; return; }
            if (
              !isCurrent() ||
              document.visibilityState === 'hidden'
            )
              return;
            refreshingNavigation = true;
            try {
              const next = await getManagedMenuManifest();
              const signature = JSON.stringify(next.items);
              if (isCurrent() && signature !== navigationSignature) {
                navigationSignature = signature;
                setMenuItems(next.items);
                setAuthorizationMode(next.engineMode);
              }
            } catch {
              if (isCurrent()) {
                navigationSignature = '[]';
                setMenuItems([]);
              }
            } finally {
              refreshingNavigation = false;
              if (refreshingNavigationPending) { refreshingNavigationPending = false; void refreshNavigation(); }
            }
          };
          const invalidateNavigation = (
            event: CustomEvent<{ contextVersion: number }>
          ) => {
            if (event.detail.contextVersion === tenant.contextVersion)
              refreshNavigation();
          };
          window.addEventListener(MENU_REFRESH_EVENT, invalidateNavigation);
          window.addEventListener('focus', refreshNavigation);
          document.addEventListener('visibilitychange', refreshNavigation);
          stopPermissionRefresh = () => {
            window.removeEventListener(
              MENU_REFRESH_EVENT,
              invalidateNavigation
            );
            window.removeEventListener('focus', refreshNavigation);
            document.removeEventListener('visibilitychange', refreshNavigation);
          };
          store.dispatch({
            type: 'update-userInfo',
            payload: {
              userInfo: {
                subject: profile.sub,
                name: String(
                  profile.name || profile.preferred_username || profile.sub
                ),
                permissions: {},
              },
              userLoading: false,
            },
          });
          setStatus('ready');
          setSettledContext(tenant.contextVersion);
          return;
        }
        const permissions = await loadMenuPermissions(
          () => Promise.resolve(),
          () =>
            tenant.tenantId
              ? readActiveMenu()
              : Promise.resolve({ manifestVersion: 0, items: [] }),
          (items, mode) => {
            if (isCurrent()) {
              setAuthorizationMode(mode);
              visibleSignature = JSON.stringify(items);
              setMenuItems(items);
            }
          }
        );
        if (!isCurrent()) return;
        if (permissions === undefined) {
          setStatus('menuUnavailable');
          setSettledContext(tenant.contextVersion);
          return;
        }
        store.dispatch({
          type: 'update-userInfo',
          payload: {
            userInfo: {
              subject: profile.sub,
              name: String(
                profile.name || profile.preferred_username || profile.sub
              ),
              permissions,
            },
            userLoading: false,
          },
        });
        setStatus('ready');
        setSettledContext(tenant.contextVersion);
        // Re-read effective actions when the user returns to the app. Elapsed
        // time alone must not trigger menu-manifest requests.
        let refreshing = false, refreshingPending = false;
        const refreshPermissions = async () => {
          if (refreshing) { refreshingPending = true; return; }
          if (
            !isCurrent() ||
            document.visibilityState === 'hidden'
          )
            return;
          refreshing = true;
          try {
            let changed = false;
            const nextPermissions = await loadMenuPermissions(
              () => Promise.resolve(),
              () =>
                tenant.tenantId
                  ? readActiveMenu()
                  : Promise.resolve({ manifestVersion: 0, items: [] }),
              (items, mode) => {
                if (isCurrent()) setAuthorizationMode(mode);
                const signature = JSON.stringify(items);
                if (!isCurrent() || signature === visibleSignature) return;
                visibleSignature = signature;
                changed = true;
                setMenuItems(items);
              }
            );
            if (isCurrent() && changed && nextPermissions !== undefined)
              store.dispatch({
                type: 'update-userInfo',
                payload: {
                  userInfo: {
                    ...store.getState().userInfo,
                    permissions: nextPermissions,
                  },
                  userLoading: false,
                },
              });
          } finally {
            refreshing = false;
            if (refreshingPending) { refreshingPending = false; void refreshPermissions(); }
          }
        };
        const invalidatePermissions = (
          event: CustomEvent<{ contextVersion: number }>
        ) => {
          if (event.detail.contextVersion === tenant.contextVersion)
            refreshPermissions();
        };
        window.addEventListener(MENU_REFRESH_EVENT, invalidatePermissions);
        window.addEventListener('focus', refreshPermissions);
        document.addEventListener('visibilitychange', refreshPermissions);
        stopPermissionRefresh = () => {
          window.removeEventListener(MENU_REFRESH_EVENT, invalidatePermissions);
          window.removeEventListener('focus', refreshPermissions);
          document.removeEventListener('visibilitychange', refreshPermissions);
        };
        const notice = consumeAuthNotice();
        if (notice === 'expired') Message.info(authText('auth.expired'));
        if (notice === 'missing') Message.info(authText('auth.missing'));
        if (notice === 'unauthorized')
          Message.info(authText('auth.reauthenticated'));
      })
      .catch(() => {
        if (isCurrent()) {
          setStatus('failed');
          setSettledContext(tenant.contextVersion);
        }
      });
    return () => {
      alive = false;
      stopPermissionRefresh?.();
    };
  }, [tenant.ready, tenant.tenantId, tenant.contextVersion, menuAttempt]);
  // Unmount old tenant pages in this render, before passive-effect cleanup.
  if (!tenant.ready || settledContext !== tenant.contextVersion)
    return <AppLoading />;
  if (status === 'menuUnavailable')
    return (
      <Alert
        type="warning"
        content={t['auth.menuUnavailable']}
        action={
          <Button onClick={() => retryMenu((n) => n + 1)}>
            {t['auth.retryMenu']}
          </Button>
        }
      />
    );
  if (status === 'failed' || status === 'limited')
    return (
      <Alert
        type="error"
        content={
          t[status === 'failed' ? 'auth.startFailed' : 'auth.restartLimit']
        }
        action={
          <Button type="primary" loading={retryingLogin} onClick={retryLogin}>
            {t['auth.signInAgain']}
          </Button>
        }
      />
    );
  const eligibleMenus = menuItems.filter(
    (item) => item.enabled && !item.navOnly && item.pageEligible !== false
  );
  const personalPages = eligibleMenus.filter((item) =>
    personalUserPages.has(item.menuId)
  );
  if (
    !tenant.tenantId &&
    personalPages.length === eligibleMenus.length &&
    tenant.options.length > 0 &&
    !personalPages.some((item) =>
      matchPath(pathname, {
        path: item.menuId === 'personal-center'
          ? [item.path, '/personal-center/settings']
          : item.path,
        exact: true,
      })
    )
  )
    return (
      <Card title={t['navbar.chooseTenant']}>
        <Select
          aria-label="活动租户"
          placeholder={t['navbar.chooseTenant']}
          options={tenant.options}
          value={undefined}
          onChange={tenant.change}
          disabled={tenant.busy}
          style={{ width: 240 }}
        />
        <Alert
          type="info"
          content={t['tenant.chooseCustomer']}
        />
        <Space wrap>
          {personalPages.map((item) => (
            <Link key={item.menuId} to={item.path}>
              {t[item.titleKey] || item.titleKey}
            </Link>
          ))}
        </Space>
      </Card>
    );
  return status === 'ready' ? (
    <MenuAccessContext.Provider value={menuItems}>
      <InterfaceOperationHints.Provider value={{ engineMode: authorizationMode, actions: customerOperations }}>
        <PageLayout
            key={tenant.contextVersion}
            switchedCustomer={tenant.switched ? tenant.customer?.customerType : undefined}
          />
      </InterfaceOperationHints.Provider>
    </MenuAccessContext.Provider>
  ) : (
    <AppLoading />
  );
}

function Index() {
  const [lang, setLang] = useStorage('arco-lang', 'zh-CN');
  const [theme, setTheme] = useStorage('arco-theme', 'light');

  function getArcoLocale() {
    switch (lang) {
      case 'zh-CN':
        return zhCN;
      case 'en-US':
        return enUS;
      default:
        return zhCN;
    }
  }

  useEffect(() => {
    changeTheme(theme);
  }, [theme]);

  const contextValue = {
    lang,
    setLang,
    theme,
    setTheme,
  };

  return (
    <BrowserRouter
      basename={document.querySelector<HTMLMetaElement>('meta[name="summer-mount"]')?.content}
    >
      <ConfigProvider
        locale={getArcoLocale()}
        componentConfig={{
          Spin: {
            size: 28,
          },
          Card: {
            bordered: false,
          },
          List: {
            bordered: false,
          },
          Table: {
            border: false,
          },
        }}
      >
        <Provider store={store}>
          <GlobalContext.Provider value={contextValue}>
            <SystemBrandingProvider>
              <Switch>
                <Route path="/login" component={Login} />
                <Route path="/oauth2/callback" component={OidcCallback} />
                <Route path="/" component={AuthenticatedLayout} />
              </Switch>
            </SystemBrandingProvider>
          </GlobalContext.Provider>
        </Provider>
      </ConfigProvider>
    </BrowserRouter>
  );
}

ReactDOM.render(<Index />, document.getElementById('root'));
