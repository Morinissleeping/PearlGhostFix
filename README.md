# PearlGhostFix

修复 [MC-306936](https://bugs.mojang.com/browse/MC-306936)：已经消失的末影珍珠，在崩溃重启后又冒出来。

> Fixes MC-306936 on Purpur: ender pearls that were already destroyed come back
> after a crash, because they are saved in both player data and chunk data.

## 你是不是遇到了这个问题

- 珍珠早就用掉了，重新登录后又出现
- 人莫名其妙被旧珍珠传送走
- 通常发生在崩溃、强制结束进程或断电之后

## 安装

1. 编译出 jar（见下文，仓库里不提供成品），放进 `plugins/`
2. 重启服务器

已测试：Purpur 1.21.11、26.3、26.4.1。只使用公开 API。

## 配置

| 选项 | 默认 | 作用 |
|---|---|---|
| `retention-days` | 365 | 已销毁珍珠的记录保留多少天 |
| `log-blocked` | true | 拦下幽灵珍珠时写日志 |

## 注意

- 名单存在主世界文件夹的 `pearlghostfix/` 里，整个世界一起备份和回档时会自动跟着走。
  如果只回档一部分（单个区域文件，或只有下界），请删掉其中的 `destroyed-pearls.txt`，
  否则备份里原本还在的珍珠可能被拦下。
- 安装之前就已销毁的珍珠没有记录，可能还会最后出现一次。
- 拦截时服务端会打印 `Failed to spawn player ender pearl ... skipping`，这是正常的。

## 原理

珍珠会存两份：玩家数据的 `ender_pearls`，以及所在区块的实体数据，UUID 相同。
崩溃后两份会各自恢复，销毁其中一份，另一份并不知情。

插件在珍珠真正被销毁时记下它的 UUID，并立即在后台强制写入硬盘。之后再从旧数据里
读到同一颗，就拦下来。

原版正常 `/stop` 也可能触发这个问题。Purpur 关服时会等玩家断开完成，所以只有
非正常关闭才会触发。

## 编译

需要 JDK 21 和 Maven。成品在 `target/` 里。

```bash
mvn package
```

## 许可证

[WTFPL](LICENSE) 或 [MIT-0](LICENSE-MIT-0)，任选其一。不附带任何担保。

## 其他
你应该看到这个是Opus 5.6制作了的吧？
