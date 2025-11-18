package com.example.demo

import com.example.demo.domain.Stock
import com.example.demo.repository.StockRepository
import com.example.demo.service.StockService
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import redis.embedded.RedisServer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@SpringBootTest
class DistributedLockTest {

    companion object {
        private lateinit var redisServer: RedisServer
        private const val REDIS_PORT = 6370

        @JvmStatic
        @BeforeAll
        fun startRedis() {
            redisServer = RedisServer(REDIS_PORT)
            redisServer.start()
        }

        @JvmStatic
        @AfterAll
        fun stopRedis() {
            if (::redisServer.isInitialized) {
                redisServer.stop()
            }
        }

        @JvmStatic
        @DynamicPropertySource
        fun redisProperties(registry: DynamicPropertyRegistry) {
            registry.add("spring.data.redis.host") { "localhost" }
            registry.add("spring.data.redis.port") { REDIS_PORT }
        }
    }

    @Autowired
    private lateinit var stockService: StockService

    @Autowired
    private lateinit var stockRepository: StockRepository

    private val logger = LoggerFactory.getLogger(javaClass)

    private var testStockId: Long = 0

    @BeforeEach
    fun setUp() {
        logger.info("========================================")
        logger.info("테스트 데이터 초기화 시작")
        logger.info("========================================")

        // 테스트용 재고 생성 (재고 100개)
        val stock = Stock(
            productName = "테스트 상품", quantity = 100
        )
        val savedStock = stockRepository.save(stock)
        testStockId = savedStock.id!!

        logger.info("테스트 재고 생성 완료: ID=$testStockId, 재고=100")
    }

    @AfterEach
    fun tearDown() {
        // 테스트 후 데이터 정리
        if (testStockId > 0) {
            stockRepository.deleteById(testStockId)
        }
        logger.info("========================================")
        logger.info("테스트 데이터 정리 완료")
        logger.info("========================================\n")
    }

    @Test
    @DisplayName("[성공] 분산락 사용 - 100개 동시 요청에도 재고가 정확히 차감됨")
    fun testConcurrency_WithDistributedLock_Success() {
        logger.info("\n")
        logger.info("╔════════════════════════════════════════════════════════╗")
        logger.info("║         [성공 케이스] 분산락 사용 테스트                    ║")
        logger.info("╚════════════════════════════════════════════════════════╝")

        val threadCount = 100
        val executor = Executors.newFixedThreadPool(32)
        val latch = CountDownLatch(threadCount)
        val successCount = AtomicInteger(0)
        val failCount = AtomicInteger(0)

        logger.info("테스트 조건:")
        logger.info("   - 초기 재고: 100개")
        logger.info("   - 동시 요청 수: $threadCount 개")
        logger.info("   - 분산락: 사용")
        logger.info("")

        val startTime = System.currentTimeMillis()

        repeat(threadCount) { i ->
            executor.submit {
                try {
                    stockService.decreaseWithLock(testStockId)
                    successCount.incrementAndGet()
                    if ((i + 1) % 20 == 0) {
                        logger.info("⚡ 진행 중... ${i + 1}/$threadCount 완료")
                    }
                } catch (e: Exception) {
                    failCount.incrementAndGet()
                    logger.error("실패: ${e.message}")
                } finally {
                    latch.countDown()
                }
            }
        }

        latch.await(30, TimeUnit.SECONDS)
        executor.shutdown()

        val endTime = System.currentTimeMillis()
        val duration = endTime - startTime

        val finalStock = stockService.getStock(testStockId)

        logger.info("")
        logger.info("═══════════════ 테스트 결과 ═══════════════")
        logger.info("성공 횟수: ${successCount.get()}")
        logger.info("실패 횟수: ${failCount.get()}")
        logger.info("최종 재고: ${finalStock.quantity}개")
        logger.info("소요 시간: ${duration}ms")
        logger.info("═════════════════════════════════════════")

        // 검증
        assertEquals(100, successCount.get(), "100개 요청이 모두 성공해야 함")
        assertEquals(0, failCount.get(), "실패 요청이 없어야 함")
        assertEquals(0, finalStock.quantity, "최종 재고가 0이어야 함 (100 - 100 = 0)")

        logger.info("")
        logger.info("[성공] 분산락이 정상적으로 동작하여 재고가 정확히 차감되었습니다!")
        logger.info("")
    }

    @Test
    @DisplayName("[실패] 분산락 없음 - Race Condition으로 재고가 부정확하게 차감됨")
    fun testConcurrency_WithoutLock_RaceCondition() {
        logger.info("\n")
        logger.info("[실패 케이스] 분산락 없음 - Race Condition 발생")

        val threadCount = 100
        val executor = Executors.newFixedThreadPool(32)
        val latch = CountDownLatch(threadCount)
        val successCount = AtomicInteger(0)
        val failCount = AtomicInteger(0)

        logger.info("테스트 조건:")
        logger.info(" - 초기 재고: 100개")
        logger.info(" - 동시 요청 수: $threadCount 개")
        logger.info(" - 분산락: 사용 안 함")
        logger.info("")

        val startTime = System.currentTimeMillis()

        repeat(threadCount) { i ->
            executor.submit {
                try {
                    stockService.decreaseWithoutLock(testStockId)
                    successCount.incrementAndGet()
                    if ((i + 1) % 20 == 0) {
                        logger.info("진행 중... ${i + 1}/$threadCount 완료")
                    }
                } catch (e: Exception) {
                    failCount.incrementAndGet()
                    logger.error("실패: ${e.message}")
                } finally {
                    latch.countDown()
                }
            }
        }

        latch.await(30, TimeUnit.SECONDS)
        executor.shutdown()

        val endTime = System.currentTimeMillis()
        val duration = endTime - startTime

        val finalStock = stockService.getStock(testStockId)

        logger.info("")
        logger.info("═══════════════ 테스트 결과 ═══════════════")
        logger.info("성공 횟수: ${successCount.get()}")
        logger.info("실패 횟수: ${failCount.get()}")
        logger.info("최종 재고: ${finalStock.quantity}개")
        logger.info("소요 시간: ${duration}ms")
        logger.info("═════════════════════════════════════════")

        logger.info("")
        logger.info("예상 재고: 0개 (100 - 100)")
        logger.info("실제 재고: ${finalStock.quantity}개")
        logger.info("손실된 재고: ${finalStock.quantity}개")
        logger.info("")

        // 검증: Race Condition이 발생했는지 확인
        assertNotEquals(
            0, finalStock.quantity, "Race Condition으로 인해 재고가 0이 아니어야 함 (일반적으로 30~70 남음)"
        )

        assertTrue(
            finalStock.quantity > 0, "분산락 없이는 동시성 문제로 재고가 남아있어야 함"
        )

        logger.info("[예상된 실패] Race Condition이 발생하여 재고가 부정확하게 처리되었습니다!")
        logger.info("분산락이 없으면 이런 문제가 발생합니다!")
        logger.info("")
    }

    @Test
    @DisplayName("[성공] 재시도 로직 포함 분산락 - 재고가 정확히 차감됨")
    fun testConcurrency_WithRetryLock_Success() {
        logger.info("\n")
        logger.info("[성공 케이스] 재시도 로직 포함 분산락 테스트")

        val threadCount = 100
        val executor = Executors.newFixedThreadPool(32)
        val latch = CountDownLatch(threadCount)
        val successCount = AtomicInteger(0)
        val failCount = AtomicInteger(0)

        logger.info("테스트 조건:")
        logger.info("- 초기 재고: 100개")
        logger.info("- 동시 요청 수: $threadCount 개")
        logger.info("- 분산락: 재시도 포함")
        logger.info("- 재시도 횟수: 3회")
        logger.info("")

        val startTime = System.currentTimeMillis()

        repeat(threadCount) { i ->
            executor.submit {
                try {
                    stockService.decreaseWithRetryLock(testStockId)
                    successCount.incrementAndGet()
                    if ((i + 1) % 20 == 0) {
                        logger.info("진행 중... ${i + 1}/$threadCount 완료")
                    }
                } catch (e: Exception) {
                    failCount.incrementAndGet()
                    logger.error("실패: ${e.message}")
                } finally {
                    latch.countDown()
                }
            }
        }

        latch.await(60, TimeUnit.SECONDS)
        executor.shutdown()

        val endTime = System.currentTimeMillis()
        val duration = endTime - startTime

        val finalStock = stockService.getStock(testStockId)

        logger.info("")
        logger.info("═══════════════ 테스트 결과 ═══════════════")
        logger.info("성공 횟수: ${successCount.get()}")
        logger.info("실패 횟수: ${failCount.get()}")
        logger.info("최종 재고: ${finalStock.quantity}개")
        logger.info("소요 시간: ${duration}ms")
        logger.info("═════════════════════════════════════════")

        // 검증
        assertEquals(100, successCount.get(), "100개 요청이 모두 성공해야 함")
        assertEquals(0, failCount.get(), "실패 요청이 없어야 함")
        assertEquals(0, finalStock.quantity, "최종 재고가 0이어야 함 (100 - 100 = 0)")

        logger.info("")
        logger.info("[성공] 재시도 로직이 정상적으로 동작하여 재고가 정확히 차감되었습니다!")
        logger.info("")
    }
}