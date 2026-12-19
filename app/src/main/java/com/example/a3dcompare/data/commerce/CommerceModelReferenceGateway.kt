package com.example.a3dcompare.data.commerce

import com.example.a3dcompare.core.AppDispatchers
import com.example.a3dcompare.data.model.ModelReference
import com.example.a3dcompare.data.model.ModelReferenceGateway
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * [ModelReferenceGateway] 的 Commerce 实现。
 *
 * 它只做「翻译 + 转调」：把 [CommerceRepository] 已有的反向查询与解除关联能力
 * 暴露给模型仓库，不复制任何商品业务规则。
 *
 * 依赖方向：Model（接口） ← Commerce（实现），因此模型仓库可以在没有 Commerce 的
 * 环境中正常运行（例如单元测试用 [com.example.a3dcompare.data.model.EmptyModelReferenceGateway]），
 * 而生产环境一定拿到真实实现 —— 保护逻辑落在仓库层，而不是某个页面。
 */
class CommerceModelReferenceGateway(
    private val commerceRepository: CommerceRepository,
    private val dispatchers: AppDispatchers
) : ModelReferenceGateway {

    override fun observeUsageCounts(): Flow<Map<String, Int>> =
        commerceRepository.observeModelUsageCounts()

    override suspend fun referencesOf(modelId: String): List<ModelReference> =
        withContext(dispatchers.io) {
            commerceRepository.listModelReferences(modelId)
        }

    override suspend fun detachAll(modelId: String): String? = withContext(dispatchers.io) {
        when (val result = commerceRepository.detachModel(modelId)) {
            is CommerceResult.Success -> null
            is CommerceResult.Failure -> result.message
        }
    }
}
