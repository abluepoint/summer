# ADR 0066　用 Spring MVC 注解开发 OSGi 插件

> [ADR 0071](0071-install-spring-mvc-plugins-from-upload.md) 更新了插件安装、接口开发与版本管理约定。下文保留决策时的背景。

2026-12-30，已接受。补充 [0062](0062-install-plugin-pages-with-bundles.md) 的服务端实现，沿用 [0046](./0046-bind-resources-to-business-permissions.md) 的资源授权模型。

## 决定

- Apache Felix 继续管理 Bundle。新增 `summer-plugin-spring` 适配模块，依赖插件契约与 Summer MVC，通过 `summer-plugin-autoconfigure` 装配。原始 `PluginEndpoint` 登记方式保持兼容。两种实现对权限目录都使用 `OSGI` 来源。
- 编译时由 Spring 解析 `@RestController` 的映射，生成带有组件清单及 `summer.http.endpoint@1` 的声明。页面仍按操作 ID 调用。上传仅静态读取声明和资源，禁止为预览装载插件类。审核后的主包在准备阶段按实际类重新推导映射，与提交的声明逐项比较。
- 每次装配使用独立的 Spring 应用上下文，组件限定于主 Bundle，不设置宿主父容器。宿主只提供显式接入的服务和事务基础设施。事务依赖缺失时阻止装配。插件数据库、通用宿主 Bean 查找和跨插件服务注入不在本次开放范围内。
- 接口仍由宿主的 `PluginHandlerMapping` 分发，复用接口目录、当前授权域、OAuth 委托、安装标识、修订检查与字段校验。插件方法获得由已校验的字段构造的参数，返回普通 JSON 业务值。插件代码不直接注册到宿主的控制器扫描范围。
- 退役路径先阻断新请求并等待在途调用退出，再关闭插件容器、执行销毁回调、释放 Feature。升级和回退按新制品重建上下文。原始 SPI 与 Spring 控制器的处理器身份不同，迁移后按实际身份复核授权。

## 影响

宿主与插件仍处于同一 JVM，独立上下文用于生命周期和依赖管理。应审核 Java、JS、样式及所有依赖。现有包不需要重新打包。Spring 插件需要带适配模块的宿主，构建和使用方法见[示例工程](../guides/examples/hello-spring/README.md)。
