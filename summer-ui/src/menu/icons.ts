import {
  IconApps,
  IconBook,
  IconCheckCircle,
  IconCode,
  IconCodepen,
  IconCommand,
  IconDashboard,
  IconDesktop,
  IconExclamationCircle,
  IconExperiment,
  IconFile,
  IconFolder,
  IconHistory,
  IconHome,
  IconList,
  IconLink,
  IconEmail,
  IconLock,
  IconMenu,
  IconNotification,
  IconRobot,
  IconSafe,
  IconSchedule,
  IconSettings,
  IconTool,
  IconUser,
  IconUserGroup,
} from '@arco-design/web-react/icon';
import AgentIcon from '@/assets/agent.svg';

type MenuIcon = { label: string; Icon: typeof IconMenu | typeof AgentIcon };

export const exampleMenuIcons = new Map<string, MenuIcon>([
  ['dashboard', { label: '仪表盘', Icon: IconDashboard }],
  ['visualization', { label: '应用', Icon: IconApps }],
  ['list', { label: '列表', Icon: IconList }],
  ['form', { label: '设置', Icon: IconSettings }],
  ['profile', { label: '文档', Icon: IconFile }],
  ['result', { label: '完成', Icon: IconCheckCircle }],
  ['exception', { label: '提醒', Icon: IconExclamationCircle }],
  ['user', { label: '用户', Icon: IconUser }],
]);

export const menuIcons = new Map<string, MenuIcon>([
  ...Array.from(exampleMenuIcons),
  ['menu-manifest', { label: '菜单', Icon: IconMenu }],
  ['welcome', { label: '首页', Icon: IconHome }],
  ['platform-management', { label: '平台', Icon: IconDesktop }],
  ['message-management', { label: '消息管理', Icon: IconNotification }],
  ['platform-workspace', { label: '工作台', Icon: IconCommand }],
  ['family-management', { label: '家庭', Icon: IconHome }],
  ['enterprise-management', { label: '组织', Icon: IconUserGroup }],
  ['application-access', { label: '应用管理', Icon: IconApps }],
  ['agent-management-directory', { label: 'AI 机器人', Icon: IconRobot }],
  ['agent-management', { label: '运行时管理', Icon: IconTool }],
  ['agent-execution', { label: '智能体', Icon: AgentIcon }],
  ['platform-management-files', { label: '文件夹', Icon: IconFolder }],
  ['permissions', { label: '权限', Icon: IconSafe }],
  ['security-keys', { label: '安全', Icon: IconLock }],
  ['dictionary', { label: '字典', Icon: IconBook }],
  ['network-connections', { label: '网络连接', Icon: IconLink }],
  ['connection-servers', { label: '服务端', Icon: IconLink }],
  ['connection-clients', { label: '客户端', Icon: IconLink }],
  ['system-management', { label: '系统管理', Icon: IconSettings }],
  ['system-settings', { label: '系统设置', Icon: IconSettings }],
  ['plugin-management', { label: '插件管理', Icon: IconCodepen }],
  ['plugins', { label: '插件列表', Icon: IconList }],
  ['plugin-data-sources', { label: '数据源', Icon: IconLink }],
  ['mail-management', { label: '邮箱管理', Icon: IconEmail }],
  ['mail-accounts', { label: '邮箱账号', Icon: IconEmail }],
  ['mail-templates', { label: '邮件模板', Icon: IconEmail }],
  ['mail-send-records', { label: '邮件发送记录', Icon: IconEmail }],
  ['log-management', { label: '日志管理', Icon: IconHistory }],
  ['login-logs', { label: '登录日志', Icon: IconHistory }],
  ['interface-resources', { label: '接口', Icon: IconCode }],
  ['arco-examples', { label: '示例', Icon: IconExperiment }],
  ['diagnostics', { label: '工具', Icon: IconTool }],
  ['tasks', { label: '任务', Icon: IconSchedule }],
  ['messages', { label: '消息', Icon: IconNotification }],
  ['audit', { label: '历史', Icon: IconHistory }],
]);

export const hiddenMenuIcon = 'none';

export function defaultMenuIcon(menuId: string) {
  const key = menuId.replace(/^platform\//, '');
  if (key === 'user-management') return IconUser;
  if (key === 'access-control') return IconSafe;
  if (key === 'system-parameters') return IconSettings;
  if (key === 'oauth-clients') return IconLock;
  return menuIcons.get(key)?.Icon ?? IconMenu;
}

export function resolveMenuIcon(menuId: string, iconKey?: string) {
  if (iconKey === hiddenMenuIcon) return undefined;
  if (iconKey === 'user-management') return IconUser;
  return menuIcons.get(iconKey)?.Icon ?? defaultMenuIcon(menuId);
}
