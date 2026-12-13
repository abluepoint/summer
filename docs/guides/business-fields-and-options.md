# 业务接口校验与字典选项

## 选择校验方式

- 路径、查询、表单和 JSON 标量用 `@Field` 引用具名 Style。可省略与可传 null 分别用 `required = false` 和 `nullable = true` 声明。接口一旦有字段声明，未声明的字段会被拒绝。增加字段时检查所有兼容路由、手工读取的查询参数和 DTO 别名。
- 默认自动识别来源，同名字段来自多个来源时拒绝请求。只有路径表示旧值、正文表示新值的接口才分开声明 `sources = FieldSource.PATH` 和 `sources = FieldSource.JSON`，并指定不同的导出名称。字典项改值可参考 `DictionaryController.updateItem`。
- 对象数组用 `@FieldList`。默认最少一项，允许清空时指定 `minSize = 0`。字符串数组、数值数组和动态 JSON 对象用 `JsonStyle` 校验原始节点。校验成功后 `FieldValues` 中对应的值为 Jackson 的 `JsonNode`，原请求仍交给 MVC 绑定 DTO。
- 权限、资源归属、版本冲突、幂等、跨字段关系、动态对象的业务含义由服务层判断。OAuth 回调保留协议扩展参数。请求头、文件内容、二进制流各自按原协议处理。
- `ControllerFieldCoverageTest` 扫描有路径、查询或正文绑定的管理服务控制器。它检查声明是否存在，并核对具名参数。动态 Map、DTO 的完整字段和业务约束仍须通过请求测试验证。

## 维护平台词表

MySQL 迁移 `V1_0_19__business_dictionaries.sql` 写入初始可编辑记录和发布快照。升级前检查同编码自建字典，发生冲突时迁移会报错。管理人员需同时拥有字典接口权限和相应数据范围。在「字典管理」编辑名称、顺序或停用项，在「字典组管理」调整成员和组内顺序，统一发布所属字典。草稿不影响业务页面。

| 字典编码 | 消费位置或组 |
| --- | --- |
| profile-gender | 个人中心性别 |
| business-status | activation 用于账号、角色、权限和应用，parameter 用于系统参数，enterprise 用于企业状态 |
| scope-preset | tenant-scope 和 platform-scope 分别用于租户与平台的记录范围 |
| operation-result | 登录日志、操作审计 |
| identity-status | 实名认证 |
| mail-delivery | 邮件发送记录 |
| permission-kind、permission-access | 权限类型和访问方式 |
| runtime-provider、runtime-status | 运行时类型和状态 |
| pairing-status | 网络连接配对 |
| repository-type | 文件库类型 |
| task-status、execution-status | 计划任务及其执行历史 |
| session-status、plugin-status、rotation-status | 会话、插件、密钥轮换 |

## 平台管理员的数据范围

字典和字典组共用一份字典草稿和发布快照。若管理列表返回 200 且数据为空，先检查当前平台角色的接口授权，以及是否有匹配这些接口的有效数据范围。

1. 在平台「权限管理 → 数据范围」配置「平台全部字典和字典组」（编码 `platform-dictionaries-data`），所属组与字典查询权限一致。访问方式选「授权访问」，状态为「启用」，记录范围选「当前租户全部」（`TENANT_ALL`）。这里的资源域为平台。
2. 适用权限只选以下四项，均属于平台字典。不要勾选同组行政区划权限或其他资源。
   - `catalog.platform.dict.dictionaries.view` 查询
   - `catalog.platform.dict.dictionaries.edit` 维护
   - `catalog.platform.dict.dictionaries.publish` 发布
   - `catalog.platform.dict.dictionaries.rollback` 回滚
3. 在平台角色管理中为默认平台权限管理员（`PLATFORM:permission-administrator`）增加该数据范围，保留原有权限。数据范围本身不能授予接口调用资格。
4. 重新打开字典管理和字典组管理，核对列表、字典值和组内顺序。保存草稿后重新打开核对。只有发布后，业务页面才会采用修改。

该配置按实例持久化。词表初始化迁移不会向其他实例或角色自动授予维护权。

## 业务页面读取

管理台本地账号通过 `GET /api/v1/profile/business-options` 读取固定业务字典。接口只从平台当前发布版本读取公开可读且启用的词表，返回值、名称和可选状态，不接受指定字典编码。任意字典的管理、名称解析和数据范围仍走原接口。

前端 `useBusinessDictionary` 把字典小写值映射回业务枚举。停用项和已移出组的项保留历史名称，不出现在新选项中。组内排序来自发布快照。业务枚举、授权条件和允许的动作仍受服务端约束。新增字典项不能直接新增权限、协议或处理器。页面挂载、窗口重新获得焦点和当前页面发布后刷新。英文界面保留原有译文，首次请求失败或未返回相应词表时使用内置选项。
