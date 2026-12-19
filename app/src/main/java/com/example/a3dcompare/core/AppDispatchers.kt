package com.example.a3dcompare.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * 统一的协程调度器入口。
 *
 * 目前直接映射到 [Dispatchers]，保留为对象是为了让仓库/ViewModel 通过构造参数注入，
 * 后续需要在测试中替换为 TestDispatcher 时不必改动调用方。
 */
interface AppDispatchers {
    val io: CoroutineDispatcher
    val default: CoroutineDispatcher
}

object DefaultAppDispatchers : AppDispatchers {
    override val io: CoroutineDispatcher = Dispatchers.IO
    override val default: CoroutineDispatcher = Dispatchers.Default
}
