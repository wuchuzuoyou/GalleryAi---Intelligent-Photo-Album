package com.galleryai.composition.util

import kotlinx.coroutines.CancellationException

/**
 * 协程取消必须继续上抛,不能被降级分支吞掉。
 *
 * 引擎与网络层大量使用「失败即降级」的写法(catch 后返回 null / 空列表 /
 * 默认分),这本身是对的;但 [CancellationException] 也是 [Throwable] 的子类,
 * 一并被吞掉后会出现两类问题:
 *
 * 1. **取消不及时**:`AnalyzeViewModel` 换图时 `analyzeJob.cancel()` 只设置协程
 *    状态,真正的中断发生在下一个挂起点。降级返回会把当前 CPU 循环「续」下去,
 *    旧图仍占着 NIMA 8 线程与分割 4 线程,表现为快速连切多张越切越慢。
 * 2. **取消被伪装成失败**:页面退出时的正常取消会走降级日志,污染真实故障排查。
 *
 * 每个 `catch (xxx: Throwable)` 的**首行**调用本函数即可保持降级语义不变,
 * 同时让取建立刻生效。不要用 try/catch 包住它——那等于没修。
 */
internal fun Throwable.rethrowIfCancellation() {
    if (this is CancellationException) throw this
}
