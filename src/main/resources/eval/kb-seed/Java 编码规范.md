# Java 编码规范

团队 Java 后端编码规范（v3.2）。所有评审必须以本文为准，违反者需在合并前修复。

## 命名规范

### 变量命名

变量、参数、成员变量一律使用小驼峰（lowerCamelCase），禁止使用拼音缩写和无意义单字母（循环下标 i/j/k 除外）。
布尔变量必须以 is/has/can/should 开头，例如 isDeleted、hasPermission。
常量使用全大写加下划线，例如 MAX_RETRY_TIMES；禁止在业务代码里出现魔法值，必须提取为常量或配置项。

### 类与方法命名

类名使用大驼峰（UpperCamelCase），接口实现类以 Impl 结尾，DTO 以 Request/Response 结尾。
方法名使用动词开头的小驼峰，例如 queryUserById、buildReviewPrompt；禁止使用 get 前缀表示有副作用的操作。
缩写词在类名中保持全大写（如 HtmlParser），在变量名中按普通单词处理（htmlParser）。

## 异常处理

禁止空的 catch 块，捕获异常后必须至少记录日志（含关键入参），否则故障无法定位。
不要捕获 Throwable，也不要吞掉 InterruptedException；中断异常必须恢复中断标记并向上抛出。
业务异常统一使用 BusinessException 携带错误码，禁止把异常信息直接拼到 HTTP 200 的响应体里。
资源（流、连接、锁）必须使用 try-with-resources，禁止在 finally 中手工 close 且忽略异常。

## 日志与调试

生产代码禁止 System.out.println / System.err / printStackTrace，必须使用 SLF4J。
日志使用占位符 {} 而不是字符串拼接；异常日志必须把异常对象作为最后一个参数传入。
敏感数据（手机号、身份证、口令、密钥）禁止打进日志，必要时做脱敏。

## 注释与文档

公共方法必须有 Javadoc，说明参数、返回值和异常；私有方法仅在逻辑不直观时注释。
禁止提交 TODO/FIXME 到主干，确需延后必须关联需求单号。
注释写"为什么"，不要复述"做了什么"。

## 集合与并发

禁止使用 == 比较 String，必须用 equals 或 Objects.equals，常量放在前面避免空指针。
遍历集合删除元素必须使用 Iterator.remove 或 removeIf，禁止在 for-each 中直接 remove。
共享可变状态必须加锁或用并发容器；线程池禁止使用 Executors.newFixedThreadPool 这种无界队列的快捷方法。
