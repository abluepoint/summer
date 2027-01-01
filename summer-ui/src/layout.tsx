import { useOperationHints } from '@/auth/interfaceOperations';
import { DEFAULT_ROUTE } from '@/auth/recovery.mjs';
import AppLoading from '@/components/AppLoading';
import WidthResizeHandle from '@/components/WidthResizeHandle';
import useActiveEnterprise, { CustomerType } from '@/hooks/useActiveEnterprise';
import useMenuWidth from '@/hooks/useMenuWidth';
import useMobileViewport from '@/hooks/useMobileViewport';
import React, { useState, useMemo, useRef, useEffect } from 'react';
import {
  Switch,
  Route,
  Redirect,
  matchPath,
  useHistory,
  useLocation,
} from 'react-router-dom';
import {
  Alert,
  Button,
  Layout,
  Menu,
  Breadcrumb,
} from '@arco-design/web-react';
import cs from 'classnames';
import {
  IconMenu,
  IconMenuFold,
  IconMenuUnfold,
} from '@arco-design/web-react/icon';
import { useDispatch, useSelector } from 'react-redux';
import qs from 'query-string';
import { InboxProvider } from './components/MessageBox/inbox';
import Navbar from './components/NavBar';
import { NavbarContainer } from './components/NavBar/panelAlignment';
import IconButton from './components/NavBar/IconButton';
import MobileNavigationDrawer from './components/NavBar/MobileNavigationDrawer';
import Footer from './components/Footer';
import useRoute, { IRoute } from '@/routes';
import { customerRouteAllowed, useMenuItems } from '@/menu/access';
import { menuClientCode } from '@/menu/client';
import { navigationAreas, settingsDestination } from '@/menu/navigationAreas';
import { menuTrail } from '@/menu/managementNavigation';
import { exampleMenuIcons, resolveMenuIcon } from '@/menu/icons';
import { personalCenterPath } from './pages/personal-center/navigation';
import { isArray } from './utils/is';
import useLocale from './utils/useLocale';
import getUrlParams from './utils/getUrlParams';
import lazyload from './utils/lazyload';
import { GlobalState } from './store';
import styles from './style/layout.module.less';
import {
  authenticationStatus,
  getAuthenticatedUser,
  isAuthRedirecting,
  restartLoginManually,
  startLoginForUnavailable,
} from './auth/oidc';

const MenuItem = Menu.Item;
const SubMenu = Menu.SubMenu;

const Sider = Layout.Sider;
const Content = Layout.Content;
const personalSettingsPath = '/personal-center/settings';

function CustomerReadRoute({ children }: { children: React.ReactNode }) {
  const locale = useLocale();
  const [retryingLogin, setRetryingLogin] = useState(false);
  const retryLogin = async () => {
    setRetryingLogin(true);
    try {
      await restartLoginManually();
    } catch {
      setAccess('failed');
    } finally {
      setRetryingLogin(false);
    }
  };
  const [access, setAccess] = useState<
    'checking' | 'allowed' | 'forbidden' | 'failed' | 'limited'
  >('checking');

  useEffect(() => {
    let live = true;
    getAuthenticatedUser()
      .then(async (user) => {
        if (!live) return;
        if (user) {
          setAccess(
            user.scopes.includes('customer.read') ? 'allowed' : 'forbidden'
          );
          return;
        }
        const reason = await authenticationStatus();
        const started = await startLoginForUnavailable(
          reason === 'expired' ? 'expired' : 'missing',
          { notify: false }
        );
        if (live && !started && !isAuthRedirecting()) setAccess('limited');
      })
      .catch(() => {
        if (live) setAccess('failed');
      });
    return () => {
      live = false;
    };
  }, []);

  if (access === 'forbidden')
    return <Alert type="error" content={locale['customer.error.403']} />;
  if (access === 'failed' || access === 'limited')
    return (
      <Alert
        type="error"
        content={
          locale[access === 'failed' ? 'auth.startFailed' : 'auth.restartLimit']
        }
        action={
          <Button type="primary" loading={retryingLogin} onClick={retryLogin}>
            {locale['auth.signInAgain']}
          </Button>
        }
      />
    );
  return access === 'allowed' ? (
    <>{children}</>
  ) : (
    <AppLoading fullScreen={false} />
  );
}

const PluginPageHost = lazyload(() => import('./menu/PluginPageHost'));

// Keep navigation usable if a remembered settings page fails to load or render.
class SettingsPageBoundary extends React.Component<
  React.PropsWithChildren<{ message: string }>,
  { failed: boolean }
> {
  state = { failed: false };
  static getDerivedStateFromError() {
    return { failed: true };
  }
  render() {
    return this.state.failed
      ? <Alert type="error" content={this.props.message} />
      : this.props.children;
  }
}

function getFlattenRoutes(routes) {
  const mod = import.meta.glob('./pages/**/[a-z[]*.tsx');
  const res = [];
  function travel(_routes) {
    _routes.forEach((route) => {
      if (route.plugin && !route.navOnly) {
        route.component = PluginPageHost;
        res.push(route);
      } else if (
        !route.navOnly &&
        route.key &&
        mod[`./pages/${route.key}/index.tsx`]
      ) {
        try {
          route.component = lazyload(mod[`./pages/${route.key}/index.tsx`]);
          res.push(route);
        } catch (e) {
          console.log(route.key);
          console.error(e);
        }
      }

      if (isArray(route.children) && route.children.length) {
        travel(route.children);
      }
    });
  }
  travel(routes);
  return res;
}

function PageLayout({ switchedCustomer }: { switchedCustomer?: CustomerType }) {
  // Recover only the page carried across a switch. Direct links still go through the normal 403 route.
  const [switching, setSwitching] = useState(Boolean(switchedCustomer));
  useEffect(() => setSwitching(false), []);
  const operationHints = useOperationHints();
  const urlParams = getUrlParams();
  const history = useHistory();
  const { pathname } = useLocation();
  const currentComponent = qs.parseUrl(pathname).url.slice(1);
  const locale = useLocale();
  const { settings, userLoading, userInfo } = useSelector(
    (state: GlobalState) => state
  );

  const menuItems = useMenuItems();
  const routes = useRoute();
  const { tenantId } = useActiveEnterprise();
  const dispatch = useDispatch();
  const flattenRoutes = useMemo(() => getFlattenRoutes(routes), [routes]);
  const areas = useMemo(
    () => navigationAreas(routes, new Set<string>(flattenRoutes.map((route) => route.key))),
    [routes, flattenRoutes]
  );
  const { defaultRoute } = areas;
  const currentKey = flattenRoutes.find((route) =>
    matchPath(pathname, { path: '/' + route.key, exact: route.exact })
  )?.key;
  const inBusiness = areas.businessKeys.has(currentKey);
  const inSettings = areas.settingsKeys.has(currentKey);
  const storageKey = userInfo?.subject
    ? 'summer.last-setting.' + JSON.stringify([userInfo.subject, tenantId, menuClientCode])
    : '';
  const settingsKey = inSettings
    ? currentKey
    : settingsDestination(storageKey, areas.settingsKeys, areas.firstSetting);
  // A tenant switch reuses the current URL when possible. It is not a new
  // navigation choice for the destination tenant.
  const carriedPath = useRef(switchedCustomer ? pathname : undefined);
  useEffect(() => {
    if (carriedPath.current === pathname) return;
    carriedPath.current = undefined;
    if (!storageKey || !inSettings) return;
    try {
      localStorage.setItem(storageKey, currentKey);
    } catch {
      // A blocked browser preference must not prevent navigation.
    }
  }, [storageKey, inSettings, currentKey, pathname]);

  const trail = useMemo(
    () => menuTrail(inBusiness ? routes : areas.settings, currentKey),
    [areas, routes, currentKey, inBusiness]
  );
  const breadcrumb = trail.length && trail[trail.length - 1].breadcrumb !== false
    ? [...(inSettings ? ['navbar.settings'] : []), ...trail.map((node) => node.name)]
    : [];
  const mobile = useMobileViewport();
  // On phones the business drawer already lists the authorized pages.
  const businessSidebar = !mobile && areas.business.find(
    ({ root, pages }) => root.businessSidebar && pages.some((page) => page.key === currentKey)
  );
  const [collapsed, setCollapsed] = useState(false);
  const [mobileMenuOpen, setMobileMenuOpen] = useState(false);
  const [openKeys, setOpenKeys] = useState<string[]>([]);
  useEffect(() => {
    if (!inSettings) return;
    setOpenKeys(trail.slice(0, -1).map((node) => node.key));
  }, [inSettings, trail]);

  const navbarHeight = 60;
  const navbar = useRef<HTMLDivElement>(null);
  // Leave room for the session list and conversation even with a wide saved menu.
  const { width, setWidth, minWidth, maxWidth } = useMenuWidth(businessSidebar ? 600 : 0);
  const menuWidth = collapsed ? 48 : width;

  const onAgentExecution = Boolean(
    matchPath(pathname, { path: '/agent-execution', exact: true })
  );
  const showNavbar = settings.navbar && urlParams.navbar !== false;
  const hasSideMenu = urlParams.menu !== false &&
    (inBusiness ? Boolean(businessSidebar) : areas.settings.length > 0);
  const showMenu = settings.menu && hasSideMenu;
  const showMobileMenu = showMenu && mobile && !userLoading;
  const showDesktopMenu = showMenu && !mobile;
  const showFooter =
    !onAgentExecution && settings.footer && urlParams.footer !== false;

  const personalCenterAvailable = flattenRoutes.some(
    (route: IRoute) => route.key === 'personal-center'
  );
  const onPersonalCenter =
    personalCenterAvailable &&
    Boolean(matchPath(pathname, { path: personalCenterPath, exact: true }));

  useEffect(() => setMobileMenuOpen(false), [pathname, showMobileMenu]);

  function onClickMenuItem(key) {
    const currentRoute = flattenRoutes.find((r) => r.key === key);
    if (!currentRoute || currentRoute.navOnly) return;
    setMobileMenuOpen(false);
    if (currentRoute.key !== currentKey || pathname !== '/' + key)
      history.push('/' + key);
  }

  function restorePanel(key: 'menu' | 'navbar') {
    dispatch({
      type: 'update-settings',
      payload: { settings: { ...settings, [key]: true } },
    });
  }

  function toggleCollapse() {
    setCollapsed((collapsed) => !collapsed);
  }

  function openNavigation() {
    setMobileMenuOpen(true);
  }

  function openSettings() {
    if (!inSettings) onClickMenuItem(settingsKey);
    else if (showMobileMenu) openNavigation();
    else if (showDesktopMenu) setCollapsed(false);
    else if (hasSideMenu) restorePanel('menu');
  }

  const paddingLeft = showDesktopMenu ? { paddingLeft: menuWidth } : {};
  const paddingTop = showNavbar ? { paddingTop: navbarHeight } : {};
  const paddingStyle = { ...paddingLeft, ...paddingTop };

  function renderRoutes(items: IRoute[], level = 1) {
    return items.map((route) => {
      const Icon = level === 1
        ? resolveMenuIcon(route.key, route.iconKey) ??
          (collapsed && !mobile ? IconMenu : undefined)
        : exampleMenuIcons.get(route.key)?.Icon;
      const title = (
        <span className={styles['menu-title']}>
          {Icon ? (
            <Icon className={cs(styles.icon, 'arco-icon')} aria-hidden="true" />
          ) : (
            <span className={styles['icon-empty']} aria-hidden="true" />
          )}
          {locale[route.name] || route.name}
        </span>
      );
      if (!businessSidebar && route.children?.length) {
        return (
          <SubMenu key={route.key} title={title}>
            {renderRoutes(route.children, level + 1)}
          </SubMenu>
        );
      }
      return (
        <MenuItem key={route.key} aria-current={currentKey === route.key ? 'page' : undefined}>
          {title}
        </MenuItem>
      );
    });
  }

  const navigation = showMenu && !userLoading && (
    <nav
      id="main-navigation"
      className={styles['menu-wrapper']}
      aria-label={locale['layout.navigation']}
    >
      <Menu
        collapse={!mobile && collapsed}
        autoScrollIntoView
        scrollConfig={{ block: 'center', behavior: 'auto' }}
        onClickMenuItem={onClickMenuItem}
        selectedKeys={currentKey ? [currentKey] : []}
        levelIndent={15}
        openKeys={openKeys}
        onClickSubMenu={(key, keys, ancestors) => {
          if (mobile || !collapsed)
            setOpenKeys(keys.includes(key) ? ancestors : ancestors.slice(1));
        }}
      >
        {businessSidebar ? renderRoutes(businessSidebar.pages) : areas.groups.flatMap((group) => {
          if (!group.name) return renderRoutes(group.items);
          const title = group.key === group.name && typeof locale[group.name] === 'string'
            ? locale[group.name] : group.name;
          return [
            <Menu.ItemGroup key={'@' + group.key} title={title}>
              {renderRoutes(group.items)}
            </Menu.ItemGroup>,
          ];
        })}
      </Menu>
    </nav>
  );
  const navigationTrigger = showMobileMenu ? (
    <IconButton
      icon={<IconMenu />}
      type="text"
      shape="square"
      className={styles['mobile-menu-trigger']}
      aria-label={locale['layout.openNavigation']}
      aria-controls="mobile-navigation"
      aria-expanded={mobileMenuOpen}
      aria-haspopup="dialog"
      onClick={openNavigation}
    />
  ) : undefined;

  return (
    <InboxProvider
      subject={!userLoading && flattenRoutes.some(route => route.key === 'system-messages' && !route.navOnly)
        ? userInfo?.subject : undefined}
      agentExecutionAvailable={flattenRoutes.some(route => route.key === 'agent-execution')}
    >
    <Layout
      className={cs(styles.layout, {
        [styles['mobile-layout']]: mobile,
        [styles['execution-layout']]: onAgentExecution,
        [styles['fluid-directory']]:
          !!businessSidebar ||
          currentComponent === 'page-settings' ||
          currentComponent === 'platform/menu-manifest' ||
          currentComponent === 'platform/administrators' ||
          currentComponent === 'platform/user-groups' ||
          currentComponent === 'platform/personal-user-groups' ||
          currentComponent === 'platform/family-user-groups' ||
          currentComponent === 'platform/family-information' ||
          currentComponent === 'platform/enterprise-information' ||
          currentComponent === 'mail-accounts' ||
          currentComponent === 'mail-templates' ||
          currentComponent === 'mail-send-records' ||
          currentComponent === 'login-logs' ||
          currentComponent === 'personal-devices' ||
          currentComponent === 'personal-sessions' ||
          ['enterprise/users', 'enterprise/user-groups', 'organization', 'roles'].includes(currentComponent),
      })}
    >
      <div
        ref={navbar}
        className={cs(styles['layout-navbar'], {
          [styles['layout-navbar-hidden']]: !showNavbar,
        })}
      >
        <Navbar
          show={showNavbar}
          mobile={mobile}
          menuWidth={showDesktopMenu ? menuWidth : width}
          business={areas.business}
          currentKey={currentKey}
          onSettings={settingsKey ? openSettings : undefined}
          settingsActive={inSettings}
          onNavigate={onClickMenuItem}
          onRestoreNavbar={() => {
            if (urlParams.navbar === false) {
              const params = new URLSearchParams(history.location.search);
              params.delete('navbar');
              history.replace({ ...history.location, search: params.toString() });
            }
            restorePanel('navbar');
          }}
          onRestoreMenu={hasSideMenu && !settings.menu ? () => restorePanel('menu') : undefined}
          personalCenterAvailable={personalCenterAvailable}
        />
      </div>
      {userLoading ? (
        <AppLoading fullScreen={false} />
      ) : (
        <Layout>
          {showMobileMenu && (
            <MobileNavigationDrawer
              id="mobile-navigation"
              title={locale['layout.navigation']}
              open={mobileMenuOpen}
              setOpen={setMobileMenuOpen}
            >
              {navigation}
            </MobileNavigationDrawer>
          )}
          {showDesktopMenu && (
            <Sider
              className={styles['layout-sider']}
              width={menuWidth}
              collapsed={collapsed}
              onCollapse={setCollapsed}
              trigger={null}
              collapsible
              breakpoint="xl"
              style={paddingTop}
            >
              {navigation}
              <button
                type="button"
                className={styles['collapse-btn']}
                aria-controls="main-navigation"
                aria-expanded={!collapsed}
                aria-label={locale[collapsed ? 'layout.expandMenu' : 'layout.collapseMenu']}
                onClick={toggleCollapse}
              >
                {collapsed ? <IconMenuUnfold /> : <IconMenuFold />}
              </button>
              {!collapsed && (
                <WidthResizeHandle
                  controls="main-navigation"
                  label={locale['layout.resizeMenu']}
                  className={styles['menu-resizer']}
                  width={width}
                  minWidth={minWidth}
                  maxWidth={maxWidth}
                  onChange={setWidth}
                />
              )}
            </Sider>
          )}
          <Layout className={styles['layout-content']} style={paddingStyle}>
            <div className={styles['layout-content-wrapper']}>
              {(navigationTrigger || (!inBusiness && !onAgentExecution && !!breadcrumb.length)) && (
                <nav
                  className={styles['layout-breadcrumb']}
                  aria-label={locale['layout.breadcrumb']}
                >
                  {navigationTrigger}
                  <Breadcrumb>
                    {breadcrumb.map((node, index) => {
                      const label =
                        typeof node === 'string' ? locale[node] || node : node;
                      return (
                        <Breadcrumb.Item key={index}>
                          {onPersonalCenter &&
                          index === breadcrumb.length - 1 ? (
                            <span aria-current="page">{label}</span>
                          ) : (
                            label
                          )}
                        </Breadcrumb.Item>
                      );
                    })}
                  </Breadcrumb>
                </nav>
              )}
              <Content>
                <NavbarContainer.Provider value={inBusiness && !mobile && !showDesktopMenu ? navbar : null}>
                <Switch>
                  {switching && switchedCustomer === 'FAMILY' && currentComponent !== 'family/members' &&
                    flattenRoutes.some((route: IRoute) => route.key === 'family/members') && (
                      <Redirect to="/family/members" />
                    )}
                  {personalCenterAvailable && (
                    <Route
                      exact
                      path={personalSettingsPath}
                      render={({ location }) => {
                        const params = new URLSearchParams(location.search);
                        if (params.get('tab') !== 'security')
                          params.set('edit', '1');
                        return (
                          <Redirect
                            to={{
                              pathname: personalCenterPath,
                              search: `?${params}`,
                              hash: location.hash,
                            }}
                          />
                        );
                      }}
                    />
                  )}
                  <Route
                    exact
                    path="/customer/list"
                    render={({ location }) => (
                      <Redirect
                        to={`/customer/drawer${location.search}${location.hash}`}
                      />
                    )}
                  />
                  {flattenRoutes.map((route) => {
                    const Component = route.component;
                    return (
                      <Route
                        key={route.key}
                        path={`/${route.key}`}
                        exact={route.exact}
                        render={(props) =>
                          route.key.startsWith('customer/') && operationHints.pending ? (
                            <AppLoading fullScreen={false} />
                          ) : route.key.startsWith('customer/') &&
                          !customerRouteAllowed(
                            props.location.pathname,
                            menuItems,
                            operationHints
                          ) ? (
                            <Alert
                              type="error"
                              content="对不起，您没有访问该资源的权限"
                            />
                          ) : route.key.startsWith('customer/') ? (
                            <CustomerReadRoute>
                              <Component {...props} />
                            </CustomerReadRoute>
                          ) : inSettings ? (
                            <SettingsPageBoundary message={locale['layout.settingsLoadFailed']}>
                              <Component {...props} />
                            </SettingsPageBoundary>
                          ) : (
                            <Component {...props} />
                          )
                        }
                      />
                    );
                  })}
                  {defaultRoute && (
                    <Route exact path="/plugins/:pluginId/:pageId">
                      <Redirect to={`/${defaultRoute}`} />
                    </Route>
                  )}
                  {/* Preserve an explicit workplace link when it is still authorized. */}
                  <Route exact path={defaultRoute ? [DEFAULT_ROUTE, '/dashboard/workplace'] : DEFAULT_ROUTE}>
                    <Redirect
                      to={defaultRoute ? `/${defaultRoute}` : '/exception/403'}
                    />
                  </Route>
                  {switching && defaultRoute && (
                    <Redirect
                      to={switchedCustomer === 'PERSONAL' && personalCenterAvailable
                        ? personalCenterPath : `/${defaultRoute}`}
                    />
                  )}
                  <Route
                    path="*"
                    component={lazyload(() => import('./pages/exception/403'))}
                  />
                </Switch>
                </NavbarContainer.Provider>
              </Content>
            </div>
            {showFooter && <Footer />}
          </Layout>
        </Layout>
      )}
    </Layout>
    </InboxProvider>
  );
}

export default PageLayout;
