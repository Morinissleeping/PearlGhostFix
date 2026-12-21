# PearlGhostFix

修复 [MC-306936](https://bugs.mojang.com/browse/MC-306936)：已经被销毁的末影珍珠，在主人重新登录后又从玩家数据里冒出来。

适用于 Purpur 1.21.11 及 26.x，只用公开 API，不碰 NMS。把 jar 放进 `plugins/` 后重启即可。

## 原因

珍珠会存两份：玩家数据的 `ender_pearls`，以及所在区块的实体数据。两份的 UUID 相同。

玩家正常下线时，服务端先存玩家数据，再把珍珠从世界移除（`UNLOADED_WITH_PLAYER`，不写入区块），所以只留一份。只要服务端在"两份都已写盘"的状态下停掉，两份就会各自恢复：区块那份被销毁后，玩家数据那份不知情，主人一登录就重新生成。

- **原版**：正常 `/stop` 就会触发。`disconnect()` 异步关闭连接，紧接着的 `handleDisconnection()` 如果发现连接还没关完就直接跳过，珍珠因此没被移除，随后被存进区块。
- **Paper/Purpur**：关服时会等连接关完（`handleAllDisconnections()`），正常 `/stop` 没有问题。崩溃、`kill -9`、断电仍会触发，因为自动保存会把两份都写盘。

## 做法

- 珍珠真正被销毁（命中、被杀、被插件移除等，不含下线和区块卸载）时，立即把 UUID 追加到 `destroyed-pearls.txt`。
- 从区块或玩家数据恢复珍珠时，如果 UUID 在名单里，或同一颗珍珠已经在任意世界中存在，就拦下这份旧副本。

## 注意

- 拦截玩家数据里的副本时，服务端自己会再打一行 `Failed to spawn player ender pearl ... skipping`，这是正常的。
- 安装插件之前就已销毁的珍珠没有记录，它们的旧副本还会最后出现一次。
- 用备份回档世界时，请把 `plugins/PearlGhostFix/destroyed-pearls.txt` 一起回档或删除，否则备份之后才销毁的珍珠不会恢复。
- 断电时，操作系统尚未落盘的最后几条记录可能丢失。

## 构建

```bash
mvn package
```

## 许可证

[WTFPL](LICENSE)：想干嘛就干嘛。按现状提供，不附带任何担保。
