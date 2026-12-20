# Redis Hash 分批导出复验

这条分支用于独立复现[上游 #298](https://github.com/xw19980224/a02-boot-scaffold/pull/298)。从 `dev` 的 5ad15e3 出发，应用 9125b74 中的两处变更。CI 第一步排除本目录与独立验证工作流，核对项目树与本地复测的版本 `0cbf4d1b21cee25398560fe3bba79cd4574cf323` 一致。上游 PR 不包含本目录和工作流。

使用 JDK 17、Maven、Python 3、redis-server 和 redis-cli，在本分支的干净副本中执行以下命令。

```sh
mvn -B -ntp clean verify
python3 -u evidence/redis/run.py
```

复验程序会在回环地址的空闲端口上启动临时 Redis，核对进程号，结束时关闭该进程。它不读取应用连接配置。先用 64 MiB Java 堆执行 4 项集成测试，再按字段序号写入 24,576 个各 4,096 字节的 ASCII 值，每个值带有对应字段编号。值合计 96 MiB，未计字段名称、序列化和 Redis 开销。

每次读取都使用新的 JVM。两次分批读之间，先用 320 MiB 堆验证原方法能读全，再尝试 64 MiB 堆全读。对最后这项，核对退出码和 Java 堆耗尽提示。单纯的超时或其他进程错误会让实验失败。所有成功读取都核对字段和值的对应关系、不同字段总数及过期时间。分批读还要求 HSCAN 被调用多次，HGETALL 和 HGET 均为零。

本实验只比较堆内存需求。两种方法都用 30 秒的 Redisson 响应超时和 512 MiB 的直接内存上限。COUNT 只是提示值，扫描可能返回重复字段。重复访问次数会打印出来。未覆盖集群、并发更新或高延迟网络。

测试和材料由 OpenAI Codex 协助实现。
