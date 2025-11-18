package com.example.demo.lock

import org.redisson.api.RedissonClient
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

@Component
class DistributedLockTemplate(
    private val redissonClient: RedissonClient
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    /**
     * 분산락을 획득하고 작업을 수행합니다.
     */
    fun <T> lock(
        lockKey: String,
        waitTime: Long = 5,
        leaseTime: Long = 3,
        block: () -> T
    ): T {
        val lock = redissonClient.getLock(lockKey)

        logger.info("락 획득 시도: key=$lockKey, waitTime=${waitTime}s, leaseTime=${leaseTime}s")

        val acquired = lock.tryLock(waitTime, leaseTime, TimeUnit.SECONDS)

        if (!acquired) {
            logger.error("락 획득 실패: $lockKey")
            throw IllegalStateException("Lock 획득 실패: $lockKey")
        }

        return try {
            logger.info("락 획득 성공: $lockKey")
            block()
        } finally {
            if (lock.isHeldByCurrentThread) {
                lock.unlock()
                logger.info("락 해제 완료: $lockKey")
            }
        }
    }

    /**
     * 재시도 로직이 포함된 분산락
     */
    fun <T> retryLock(
        key: String,
        attempts: Int = 3,
        waitTime: Long = 5,
        leaseTime: Long = 3,
        block: () -> T
    ): T {
        repeat(attempts) { attempt ->
            try {
                logger.info("락 획득 시도 (${attempt + 1}/$attempts): $key")
                return lock(key, waitTime, leaseTime, block)
            } catch (e: Exception) {
                if (attempt == attempts - 1) {
                    logger.error("최대 재시도 횟수 도달: $key", e)
                    throw e
                }
                logger.warn("락 획득 실패, 재시도 중... (${attempt + 1}/$attempts)")
                Thread.sleep(100)
            }
        }
        throw IllegalStateException("Unexpected retry failure")
    }
}