package com.jingshibang.crawler.vision

import com.jingshibang.crawler.model.VisionUsage

class VisionBudgetGuard(
    private val maxRequests: Int = 100,
    private val maxImages: Int = 200,
) {
    val usage = VisionUsage()

    fun assertCanRequest(imageCount: Int) {
        if (usage.requests + 1 > maxRequests) {
            throw IllegalStateException("已达到本轮 AI 请求上限（$maxRequests），已保存进度断点")
        }
        if (usage.images + imageCount > maxImages) {
            throw IllegalStateException("已达到本轮 AI 图片张数上限（$maxImages），已保存进度断点")
        }
    }

    fun recordRequest(imageCount: Int) {
        usage.requests += 1
        usage.images += imageCount
    }

    fun recordCacheHit() {
        usage.cacheHits += 1
    }
}
