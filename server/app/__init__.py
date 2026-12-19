"""3DCompare AI 3D 生成代理（薄后端）。

对外只暴露 AI_PROXY.md 约定的两个端点，内部把上游厂商（Tripo / Meshy /
腾讯混元 / 自建模型）的差异收敛成统一的 `queued|running|succeeded|failed`。
"""
