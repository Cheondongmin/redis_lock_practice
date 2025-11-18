package com.example.demo.controller

import com.example.demo.service.StockService
import org.slf4j.LoggerFactory
import org.springframework.web.bind.annotation.*
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RestController
@RequestMapping("/api/test")
class ConcurrencyTestController(
    private val stockService: StockService
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    /**
     * 분산락을 사용하여 100개의 동시 요청 테스트
     * POST /api/test/fire-with-lock?stockId=1&threads=100
     */
    @PostMapping("/fire-with-lock")
    fun fireWithLock(
        @RequestParam(defaultValue = "1") stockId: Long,
        @RequestParam(defaultValue = "100") threads: Int
    ): TestResult {
        logger.info("=== 분산락 동시성 테스트 시작 (스레드 수: $threads) ===")

        val executor = Executors.newFixedThreadPool(32)
        val successCount = AtomicInteger(0)
        val failCount = AtomicInteger(0)

        val startTime = System.currentTimeMillis()

        repeat(threads) { i ->
            executor.submit {
                try {
                    stockService.decreaseWithLock(stockId)
                    successCount.incrementAndGet()
                    logger.debug("성공 #${i + 1}")
                } catch (e: Exception) {
                    failCount.incrementAndGet()
                    logger.debug("실패 #${i + 1}: ${e.message}")
                }
            }
        }

        executor.shutdown()
        executor.awaitTermination(30, TimeUnit.SECONDS)

        val endTime = System.currentTimeMillis()
        val duration = endTime - startTime

        val finalStock = stockService.getStock(stockId)

        logger.info("=== 분산락 동시성 테스트 완료 ===")
        logger.info("성공: ${successCount.get()}, 실패: ${failCount.get()}")
        logger.info("최종 재고: ${finalStock.quantity}")
        logger.info("소요 시간: ${duration}ms")

        return TestResult(
            testType = "분산락 사용",
            totalThreads = threads,
            successCount = successCount.get(),
            failCount = failCount.get(),
            finalQuantity = finalStock.quantity,
            durationMs = duration
        )
    }

    /**
     * 분산락 없이 100개의 동시 요청 테스트 (Race Condition 발생)
     * POST /api/test/fire-without-lock?stockId=1&threads=100
     */
    @PostMapping("/fire-without-lock")
    fun fireWithoutLock(
        @RequestParam(defaultValue = "1") stockId: Long,
        @RequestParam(defaultValue = "100") threads: Int
    ): TestResult {
        logger.info("=== 락 없이 동시성 테스트 시작 (스레드 수: $threads) ===")

        val executor = Executors.newFixedThreadPool(32)
        val successCount = AtomicInteger(0)
        val failCount = AtomicInteger(0)

        val startTime = System.currentTimeMillis()

        repeat(threads) { i ->
            executor.submit {
                try {
                    stockService.decreaseWithoutLock(stockId)
                    successCount.incrementAndGet()
                    logger.debug("성공 #${i + 1}")
                } catch (e: Exception) {
                    failCount.incrementAndGet()
                    logger.debug("실패 #${i + 1}: ${e.message}")
                }
            }
        }

        executor.shutdown()
        executor.awaitTermination(30, TimeUnit.SECONDS)

        val endTime = System.currentTimeMillis()
        val duration = endTime - startTime

        val finalStock = stockService.getStock(stockId)

        logger.info("=== 락 없이 동시성 테스트 완료 ===")
        logger.info("성공: ${successCount.get()}, 실패: ${failCount.get()}")
        logger.info("최종 재고: ${finalStock.quantity} (예상과 다를 수 있음 - Race Condition)")
        logger.info("소요 시간: ${duration}ms")

        return TestResult(
            testType = "락 없음 (Race Condition 발생 가능)",
            totalThreads = threads,
            successCount = successCount.get(),
            failCount = failCount.get(),
            finalQuantity = finalStock.quantity,
            durationMs = duration
        )
    }

    /**
     * 재시도 로직을 포함한 분산락 테스트
     * POST /api/test/fire-with-retry?stockId=1&threads=100
     */
    @PostMapping("/fire-with-retry")
    fun fireWithRetry(
        @RequestParam(defaultValue = "1") stockId: Long,
        @RequestParam(defaultValue = "100") threads: Int
    ): TestResult {
        logger.info("=== 재시도 분산락 동시성 테스트 시작 (스레드 수: $threads) ===")

        val executor = Executors.newFixedThreadPool(32)
        val successCount = AtomicInteger(0)
        val failCount = AtomicInteger(0)

        val startTime = System.currentTimeMillis()

        repeat(threads) { i ->
            executor.submit {
                try {
                    stockService.decreaseWithRetryLock(stockId)
                    successCount.incrementAndGet()
                    logger.debug("성공 #${i + 1}")
                } catch (e: Exception) {
                    failCount.incrementAndGet()
                    logger.debug("실패 #${i + 1}: ${e.message}")
                }
            }
        }

        executor.shutdown()
        executor.awaitTermination(60, TimeUnit.SECONDS)

        val endTime = System.currentTimeMillis()
        val duration = endTime - startTime

        val finalStock = stockService.getStock(stockId)

        logger.info("=== 재시도 분산락 동시성 테스트 완료 ===")
        logger.info("성공: ${successCount.get()}, 실패: ${failCount.get()}")
        logger.info("최종 재고: ${finalStock.quantity}")
        logger.info("소요 시간: ${duration}ms")

        return TestResult(
            testType = "분산락 사용 (재시도 포함)",
            totalThreads = threads,
            successCount = successCount.get(),
            failCount = failCount.get(),
            finalQuantity = finalStock.quantity,
            durationMs = duration
        )
    }
}

data class TestResult(
    val testType: String,
    val totalThreads: Int,
    val successCount: Int,
    val failCount: Int,
    val finalQuantity: Long,
    val durationMs: Long
)