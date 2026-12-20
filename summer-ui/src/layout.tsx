import { useOperationHints } from '@/auth/interfaceOperations';
import { DEFAULT_ROUTE } from '@/auth/recovery.mjs';
import AppLoading from '@/components/AppLoading';
import WidthResizeHandle from '@/components/WidthResizeHandle';
import type { CustomerType } from '@/hooks/useActiveEnterprise';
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
  IconClose,
} from '@arco-design/web-react/icon';
import { useSelector } from 'react-redux';
import qs from 'query-string';
import NProgress from 'nprogress';
import { InboxProvider } from './components/MessageBox/inbox';
import Navbar from './components/NavBar';
import IconButton from './components/NavBar/IconButton';
import Footer from './components/Footer';
import useRoute, { IRoute } from '@/routes';
import { customerRouteAllowed, useMenuItems } from '@/menu/access';
import { menuAncestorKeys } from '@/menu/managementNavigation';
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
type NavigationDialog = HTMLDialogElement & {
  open: boolean;
  showModal(): void;
  close(): void;
};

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
  const [routes, defaultRoute] = useRoute();
  const defaultSelectedKeys = [currentComponent || defaultRoute];
  const paths = (currentComponent || defaultRoute).split('/');
  const defaultOpenKeys = paths.slice(0, paths.length - 1);

  const [breadcrumb, setBreadCrumb] = useState<React.ReactNode[]>([]);
  const mobile = useMobileViewport();
  const [collapsed, setCollapsed] = useState(false);
  const [mobileMenuOpen, setMobileMenuOpen] = useState(false);
  const [selectedKeys, setSelectedKeys] =
    useState<string[]>(defaultSelectedKeys);
  const [openKeys, setOpenKeys] = useState<string[]>(defaultOpenKeys);

  const routeMap = useRef<Map<string, React.ReactNode[]>>(new Map());
  const menuMap = useRef<
    Map<string, { menuItem?: boolean; subMenu?: boolean }>
  >(new Map());
  const mobileMenu = useRef<NavigationDialog>(null);

  const navbarHeight = 60;
  const { width, setWidth, minWidth, maxWidth } = useMenuWidth();
  const menuWidth = collapsed ? 48 : width;

  const onAgentExecution = Boolean(
    matchPath(pathname, { path: '/agent-execution', exact: true })
  );
  const showNavbar = settings.navbar && urlParams.navbar !== false;
  const showMenu = settings.menu && routes.length > 0 && urlParams.menu !== false;
  const showMobileMenu = showMenu && mobile && !userLoading;
  const showDesktopMenu = showMenu && !mobile;
  const showFooter =
    !onAgentExecution && settings.footer && urlParams.footer !== false;

  const flattenRoutes = useMemo(() => getFlattenRoutes(routes) || [], [routes]);
  const personalCenterAvailable = flattenRoutes.some(
    (route: IRoute) => route.key === 'personal-center'
  );
  const onPersonalCenter =
    personalCenterAvailable &&
    Boolean(matchPath(pathname, { path: personalCenterPath, exact: true }));

  useEffect(() => {
    const drawer = mobileMenu.current;
    if (!drawer) {
      setMobileMenuOpen(false);
      return;
    }
    const onClose = () => setMobileMenuOpen(drawer.open);
    drawer.addEventListener('close', onClose);
    return () => drawer.removeEventListener('close', onClose);
  }, [showMobileMenu]);

  useEffect(() => {
    mobileMenu.current?.close();
  }, [pathname]);

  function onClickMenuItem(key) {
    const currentRoute = flattenRoutes.find((r) => r.key === key);
    if (!currentRoute || currentRoute.navOnly) return;
    mobileMenu.current?.close();
    const component = currentRoute.component;
    const preload = component.preload();
    NProgress.start();
    preload.then(() => {
      history.push(currentRoute.path ? currentRoute.path : `/${key}`);
      NProgress.done();
    });
  }

  function toggleCollapse() {
    setCollapsed((collapsed) => !collapsed);
  }

  const paddingLeft = showDesktopMenu ? { paddingLeft: menuWidth } : {};
  const paddingTop =
    showNavbar || showMobileMenu ? { paddingTop: navbarHeight } : {};
  const paddingStyle = { ...paddingLeft, ...paddingTop };

  function renderRoutes(locale) {
    routeMap.current.clear();
    menuMap.current.clear();
    return function travel(_routes: IRoute[], level, parentNode = []) {
      return _routes.map((route) => {
        const { breadcrumb = true, ignore } = route;
        const Icon =
          level === 1
            ? resolveMenuIcon(route.key, route.iconKey) ??
              (collapsed && !mobile ? IconMenu : undefined)
            : exampleMenuIcons.get(route.key)?.Icon;
        const titleDom = (
          <>
            {Icon ? (
              <Icon className={styles.icon} aria-hidden="true" />
            ) : (
              <span className={styles['icon-empty']} aria-hidden="true" />
            )}{' '}
            {locale[route.name] || route.name}
          </>
        );

        routeMap.current.set(
          `/${route.key}`,
          breadcrumb ? [...parentNode, route.name] : []
        );

        const visibleChildren = (route.children || []).filter((child) => {
          const { ignore, breadcrumb = true } = child;
          if (ignore || route.ignore) {
            routeMap.current.set(
              `/${child.key}`,
              breadcrumb ? [...parentNode, route.name, child.name] : []
            );
          }

          return !ignore;
        });

        if (ignore) {
          return '';
        }
        if (visibleChildren.length) {
          menuMap.current.set(route.key, { subMenu: true });
          return (
            <SubMenu key={route.key} title={titleDom}>
              {travel(visibleChildren, level + 1, [...parentNode, route.name])}
            </SubMenu>
          );
        }
        menuMap.current.set(route.key, { menuItem: true });
        return (
          <MenuItem
            key={route.key}
            aria-current={
              selectedKeys.includes(route.key) ? 'page' : undefined
            }
          >
            {titleDom}
          </MenuItem>
        );
      });
    };
  }

  useEffect(() => {
    const routeConfig = routeMap.current.get(
      onPersonalCenter ? personalCenterPath : pathname
    );
    const fallback = onPersonalCenter ? ['menu.user'] : [];
    setBreadCrumb(routeConfig?.length ? routeConfig : fallback);
    const pathKeys = pathname.split('/');
    const newSelectedKeys: string[] = [];
    const newOpenKeys = new Set<string>();
    while (pathKeys.length > 0) {
      const currentRouteKey = pathKeys.join('/');
      const menuKey = currentRouteKey.replace(/^\//, '');
      const menuType = menuMap.current.get(menuKey);
      if (menuType && menuType.menuItem) {
        newSelectedKeys.push(menuKey);
        for (const parent of menuAncestorKeys(routes, menuKey)) {
          newOpenKeys.add(parent);
        }
      }
      if (menuType && menuType.subMenu) {
        newOpenKeys.add(menuKey);
      }
      pathKeys.pop();
    }
    setSelectedKeys(newSelectedKeys);
    setOpenKeys((previous) =>
      Array.from(new Set(previous.concat(Array.from(newOpenKeys))))
    );
  }, [pathname, routes, userLoading, onPersonalCenter]);

  const navigation = showMenu && !userLoading && (
    <nav
      id="main-navigation"
      className={styles['menu-wrapper']}
      aria-label={locale['layout.navigation']}
    >
      <Menu
        collapse={!mobile && collapsed}
        onClickMenuItem={onClickMenuItem}
        selectedKeys={selectedKeys}
        openKeys={openKeys}
        onClickSubMenu={(_, keys) => setOpenKeys(keys)}
      >
        {renderRoutes(locale)(routes, 1)}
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
      onClick={() => {
        mobileMenu.current?.showModal();
        setMobileMenuOpen(true);
      }}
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
        className={cs(styles['layout-navbar'], {
          [styles['layout-navbar-hidden']]: !showNavbar,
        })}
      >
        <Navbar
          show={showNavbar}
          mobile={mobile}
          navigationTrigger={navigationTrigger}
          personalCenterAvailable={personalCenterAvailable}
        />
        {!showNavbar && navigationTrigger}
      </div>
      {userLoading ? (
        <AppLoading fullScreen={false} />
      ) : (
        <Layout>
          {showMobileMenu && (
            <dialog
              ref={mobileMenu}
              id="mobile-navigation"
              className={styles['mobile-navigation']}
              aria-labelledby="mobile-navigation-title"
              onClick={(event) => {
                if (event.target === event.currentTarget) mobileMenu.current?.close();
              }}
            >
              <div className={styles['mobile-navigation-panel']}>
                <div className={styles['mobile-navigation-heading']}>
                  <h2 id="mobile-navigation-title">{locale['layout.navigation']}</h2>
                  <IconButton
                    icon={<IconClose />}
                    type="text"
                    shape="square"
                    aria-label={locale['layout.closeNavigation']}
                    onClick={() => mobileMenu.current?.close()}
                  />
                </div>
                {navigation}
              </div>
            </dialog>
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
              {!onAgentExecution && !!breadcrumb.length && (
                <nav
                  className={styles['layout-breadcrumb']}
                  aria-label={locale['layout.breadcrumb']}
                >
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
                          route.key.startsWith('customer/') &&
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
                  {/* The default login destination may be absent from this tenant's menu.
                      An authorized workplace route already matched above. */}
                  <Route exact path={defaultRoute ? ['/', DEFAULT_ROUTE] : '/'}>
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
