## 1. 서론
대부분의 서비스는 단일 서버에서 시작한다. 하지만 사용자가 늘면서 자연스럽게 **멀티 인스턴스 + 분산 환경**으로 확장하게 되는데, 이 시점에서 동시성 문제가 터진다.

실제로 겪어본 문제들:
- 재고 차감이 두 번 일어나서 마이너스 재고가 발생
- 좌석 예약이 중복돼서 같은 좌석에 두 명이 앉음
- 결제가 중복 승인돼서 고객 컴플레인
- 쿠폰이 중복 발급돼서 프로모션 예산 초과

이런 문제들은 모두 **동시성 제어** 문제다. 그리고 이를 해결하는 강력한 도구가 바로 **Distributed Lock(분산락)** 이다.

이번 글에서는 단순 이론 설명이 아니라, **직접 Kotlin + Spring Boot로 구현하고, 테스트 코드까지 작성해서 실제로 동작하는지 검증**해보려고 한다.
ㅤ
ㅤ
## 2. 왜 분산락이 필요한가?

단일 서버 환경에서는 `synchronized`나 `ReentrantLock` 같은 JVM 레벨의 락으로 충분하다. (물론 `synchronized`는 성능상 이유로 지양하는게 좋긴 하지만..)

하지만 서버가 2대 이상이 되는 순간 문제가 발생한다.

### 문제 시나리오

```
[시간: T1]
서버 A: 재고 조회 → 1개 남음
서버 B: 재고 조회 → 1개 남음

[시간: T2]
서버 A: 재고 차감 → 0개로 업데이트
서버 B: 재고 차감 → 0개로 업데이트 (또는 -1개)
```

두 서버가 거의 동시에 같은 재고 데이터를 읽으면, 둘 다 "1개 있네?"라고 판단해서 모두 차감을 시도한다. 결과적으로 재고가 -1이 되거나, Lost Update가 발생한다.

이게 바로 **Race Condition**이다.

이를 막으려면 **모든 서버가 공유할 수 있는 락**이 필요하다. 즉, **Distributed Lock**.
ㅤ
ㅤ
## 3. 분산락 구현 방법

분산락을 구현하는 방법은 크게 3가지가 있다.

### (1) DB 기반 락 (Pessimistic Lock)
```sql
SELECT * FROM stock WHERE id = 1 FOR UPDATE;
```

**장점:**
- 구현이 간단함
- 별도 인프라 불필요

**단점:**
- DB가 단일 장애 지점(SPOF)이 됨
- 트래픽이 높으면 DB가 병목
- 락 대기로 인한 커넥션 점유 문제

실제로 써보니 트래픽이 조금만 높아져도 DB 커넥션 풀이 고갈되는 문제가 있었다.

### (2) Redis 기반 락
**장점:**
- 빠르다 (인메모리)
- 분산 환경에서 가장 많이 사용됨
- Redisson 라이브러리가 검증됨

**단점:**
- Redis 장애 시 락 획득 불가
- 단일 Redis인 경우 SPOF

업계에서 가장 많이 쓰는 방식이다. Redisson이 사실상 industry standard.

### (3) Zookeeper 기반 락
**장점:**
- 안정성이 매우 높음
- 분산 코디네이션에 특화

**단점:**
- 운영 복잡도가 높음
- Kafka 수준의 중대형 시스템이 아니면 오버엔지니어링

이번 글에서는 **Redis + Redisson** 기반으로 구현한다.
ㅤ
ㅤ
## 4. 프로젝트 설정

### build.gradle

```kotlin
plugins {
    id 'org.jetbrains.kotlin.jvm' version '1.9.25'
    id 'org.jetbrains.kotlin.plugin.spring' version '1.9.25'
    id 'org.jetbrains.kotlin.plugin.jpa' version '1.9.25'  // 중요!
    id 'org.springframework.boot' version '3.5.7'
    id 'io.spring.dependency-management' version '1.1.7'
}

dependencies {
    implementation 'org.springframework.boot:spring-boot-starter-web'
    implementation 'org.springframework.boot:spring-boot-starter-data-jpa'
    implementation 'org.redisson:redisson-spring-boot-starter:3.26.0'
    runtimeOnly 'com.h2database:h2'

    // 테스트용 임베디드 Redis
    testImplementation 'com.github.kstyrc:embedded-redis:0.6'
    testImplementation 'org.springframework.boot:spring-boot-starter-test'
}
```
 `embedded-redis` 의존성
   - 테스트할 때 실제 Redis 서버 없이도 테스트 가능
   - CI/CD 환경에서 특히 유용

### Redisson 설정 (RedissonConfig.kt)

```kotlin
@Configuration
class RedissonConfig {

    @Value("\${spring.data.redis.host:localhost}")
    private lateinit var redisHost: String

    @Value("\${spring.data.redis.port:6379}")
    private var redisPort: Int = 6379

    @Bean
    fun redissonClient(): RedissonClient {
        val config = Config()
        config.useSingleServer()
            .setAddress("redis://$redisHost:$redisPort")
            .setConnectionPoolSize(50)
            .setConnectionMinimumIdleSize(10)
        return Redisson.create(config)
    }
}
```

**왜 이렇게 설계했나?**
- 하드코딩 대신 `@Value`로 외부 설정을 주입받도록 함
- 테스트 환경에서는 다른 포트(6370)를 사용하고, 운영 환경에서는 실제 Redis 주소를 사용
- `ConnectionPoolSize`와 `ConnectionMinimumIdleSize`를 적절히 설정해서 커넥션 재사용

처음에는 `setAddress("redis://localhost:6379")`로 하드코딩했다가, 테스트에서 임베디드 Redis를 6370 포트로 띄우는데 계속 6379로 연결하려고 해서 삽질했다. 이 부분 때문에 한참 헤맸다.

### application.yml (메인)

```yaml
spring:
  application:
    name: demo

  datasource:
    url: jdbc:h2:mem:testdb
    driver-class-name: org.h2.Driver
    username: sa
    password:

  jpa:
    hibernate:
      ddl-auto: create
    show-sql: true

  data:
    redis:
      host: localhost
      port: 6379

logging:
  level:
    com.example.demo: DEBUG
```

### application.yml (테스트)

```yaml
spring:
  data:
    redis:
      host: localhost
      port: 6370  # 테스트용 포트

logging:
  level:
    com.example.demo: DEBUG
    org.redisson: DEBUG
```

테스트에서는 포트를 6370으로 설정했다. 실제 Redis와 충돌하지 않도록.
ㅤ
ㅤ
## 5. 핵심: DistributedLockTemplate 구현

분산락 로직을 매번 작성하는 건 비효율적이다. 그래서 재사용 가능한 템플릿을 만들었다.

```kotlin
@Component
class DistributedLockTemplate(
    private val redissonClient: RedissonClient
) {
    private val logger = LoggerFactory.getLogger(javaClass)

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
}
```

### 핵심 포인트 해설

**1. tryLock(waitTime, leaseTime, TimeUnit)**
- `waitTime`: 락을 얻기 위해 대기하는 최대 시간 (5초)
  - 5초 동안 락을 못 얻으면 실패 처리
- `leaseTime`: 락을 자동으로 해제하는 시간 (3초)
  - 예를 들어 서버가 갑자기 죽어도 3초 후에는 자동으로 락이 풀림
  - 데드락 방지용

**2. isHeldByCurrentThread 체크**
```kotlin
if (lock.isHeldByCurrentThread) {
    lock.unlock()
}
```
이거 없으면 다른 스레드가 보유한 락을 해제하려고 시도하면서 에러가 난다. 반드시 현재 스레드가 보유한 락인지 확인해야 함.

**3. finally 블록에서 unlock 보장**
무조건 락을 해제해야 한다. 안 그러면 다른 스레드들이 영원히 대기하게 됨.

**4. 로깅을 상세하게**
실제 운영 환경에서는 락 획득/해제 로그를 보면서 병목 지점을 파악한다. 그래서 로그를 꽤 상세하게 남겼다.
ㅤ
ㅤ
## 6. 도메인 & 서비스 구현

### Stock 엔티티

```kotlin
@Entity
@Table(name = "stock")
class Stock(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @Column(nullable = false)
    val productName: String,

    @Column(nullable = false)
    var quantity: Long
) {
    override fun toString(): String {
        return "Stock(id=$id, productName='$productName', quantity=$quantity)"
    }
}
```

간단한 재고 엔티티다.

### StockRepository

```kotlin
@Repository
interface StockRepository : JpaRepository<Stock, Long> {

    @Query("SELECT s FROM Stock s WHERE s.id = :id")
    fun findStockById(id: Long): Stock?
}
```

`findById`를 쓰지 않고 커스텀 메서드를 만든 이유는, `Optional` 대신 nullable 타입으로 받고 싶어서다. Kotlin에서는 이게 더 자연스럽다.

### StockService

```kotlin
@Service
class StockService(
    private val stockRepository: StockRepository,
    private val lockTemplate: DistributedLockTemplate
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    /**
     * 분산락을 사용한 재고 차감
     */
    fun decreaseWithLock(stockId: Long) {
        val lockKey = "stock:lock:$stockId"

        lockTemplate.lock(lockKey) {
            decreaseStock(stockId)
        }
    }

    /**
     * 분산락 없이 재고 차감 (비교용)
     */
    @Transactional
    fun decreaseWithoutLock(stockId: Long) {
        decreaseStock(stockId)
    }

    /**
     * 재시도 로직이 포함된 재고 차감
     */
    fun decreaseWithRetryLock(stockId: Long) {
        val lockKey = "stock:lock:$stockId"

        lockTemplate.retryLock(lockKey, attempts = 3) {
            decreaseStock(stockId)
        }
    }

    /**
     * 실제 재고 차감 로직
     */
    @Transactional
    fun decreaseStock(stockId: Long) {
        val stock = stockRepository.findStockById(stockId)
            ?: throw IllegalArgumentException("재고를 찾을 수 없습니다: $stockId")

        if (stock.quantity <= 0) {
            logger.warn("재고 부족: $stock")
            throw IllegalStateException("재고가 부족합니다")
        }

        stock.quantity -= 1
        stockRepository.save(stock)

        logger.info("재고 차감 완료: $stock")
    }

    fun getStock(stockId: Long): Stock {
        return stockRepository.findStockById(stockId)
            ?: throw IllegalArgumentException("재고를 찾을 수 없습니다: $stockId")
    }

    @Transactional
    fun createStock(productName: String, quantity: Long): Stock {
        val stock = Stock(productName = productName, quantity = quantity)
        return stockRepository.save(stock)
    }
}
```

**설계 포인트:**
1. `decreaseWithLock`와 `decreaseWithoutLock`을 분리
   - 테스트에서 락이 있을 때와 없을 때를 비교하기 위함

2. `decreaseStock`을 별도 메서드로 분리
   - 실제 비즈니스 로직과 락 처리 로직을 분리
   - `@Transactional`은 실제 DB 작업하는 메서드에만 적용

3. 락 키는 `"stock:lock:$stockId"` 형태로 설계
   - 상품별로 락을 걸어서 다른 상품은 동시 처리 가능
   - 만약 `"stock:lock"`으로만 하면 모든 상품이 순차 처리돼서 비효율적
ㅤ
ㅤ
## 7. 컨트롤러 구현

### StockController

```kotlin
@RestController
@RequestMapping("/api/stock")
class StockController(
    private val stockService: StockService
) {

    @PostMapping
    fun createStock(@RequestBody request: CreateStockRequest): ResponseEntity<Stock> {
        val stock = stockService.createStock(request.productName, request.quantity)
        return ResponseEntity.ok(stock)
    }

    @GetMapping("/{id}")
    fun getStock(@PathVariable id: Long): ResponseEntity<Stock> {
        val stock = stockService.getStock(id)
        return ResponseEntity.ok(stock)
    }

    @PostMapping("/{id}/decrease")
    fun decreaseWithLock(@PathVariable id: Long): ResponseEntity<String> {
        stockService.decreaseWithLock(id)
        return ResponseEntity.ok("재고가 차감되었습니다")
    }

    @PostMapping("/{id}/decrease-no-lock")
    fun decreaseWithoutLock(@PathVariable id: Long): ResponseEntity<String> {
        stockService.decreaseWithoutLock(id)
        return ResponseEntity.ok("재고가 차감되었습니다 (락 없음)")
    }

    @PostMapping("/{id}/decrease-retry")
    fun decreaseWithRetryLock(@PathVariable id: Long): ResponseEntity<String> {
        stockService.decreaseWithRetryLock(id)
        return ResponseEntity.ok("재고가 차감되었습니다 (재시도 포함)")
    }
}

data class CreateStockRequest(
    val productName: String,
    val quantity: Long
)
```

간단한 CRUD API다. 직접 curl로 테스트할 수 있게 만들었다.
ㅤ
ㅤ
## 8. 동시성 테스트 API

실제로 100개의 동시 요청을 보내서 테스트할 수 있는 API를 만들었다.

```kotlin
@RestController
@RequestMapping("/api/test")
class ConcurrencyTestController(
    private val stockService: StockService
) {
    private val logger = LoggerFactory.getLogger(javaClass)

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

        repeat(threads) {
            executor.submit {
                try {
                    stockService.decreaseWithLock(stockId)
                    successCount.incrementAndGet()
                } catch (e: Exception) {
                    failCount.incrementAndGet()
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

    @PostMapping("/fire-without-lock")
    fun fireWithoutLock(
        @RequestParam(defaultValue = "1") stockId: Long,
        @RequestParam(defaultValue = "100") threads: Int
    ): TestResult {
        // 구현은 위와 동일, decreaseWithoutLock 호출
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
```

**핵심 포인트:**
- `newFixedThreadPool(32)`: 32개 스레드로 100개 요청을 처리
  - 실제 서버 환경과 유사한 멀티스레드 환경 구현
- `AtomicInteger`로 성공/실패 카운트
  - 스레드 안전하게 카운팅
- `awaitTermination`으로 모든 작업 완료 대기
ㅤ
ㅤ
## 9. 테스트 코드: 임베디드 Redis 사용

가장 중요한 부분이다. **실제로 동시성 문제를 재현하고, 분산락으로 해결되는지 검증**하는 테스트다.

### 임베디드 Redis 설정

```kotlin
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
}
```

**왜 임베디드 Redis를 사용했나?**
1. 실제 Redis 서버 없이도 테스트 가능
2. CI/CD 파이프라인에서 별도 Redis 띄울 필요 없음
3. 테스트 격리: 각 테스트마다 깨끗한 Redis 환경

**@DynamicPropertySource의 역할:**
- 테스트 실행 전에 Spring의 프로퍼티를 동적으로 변경
- `application.yml`의 Redis 설정을 6370 포트로 오버라이드
- 이게 없으면 Spring이 6379 포트로 연결 시도해서 실패함

처음에 이 부분 때문에 한참 삽질했다. `RedisConnectionException`이 계속 발생해서, RedissonConfig의 하드코딩된 포트와 테스트 설정이 안 맞아서 그런 거였다.

### 테스트 케이스 1: 분산락 사용 (성공 케이스)

```kotlin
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

    val startTime = System.currentTimeMillis()

    repeat(threadCount) { i ->
        executor.submit {
            try {
                stockService.decreaseWithLock(testStockId)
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

    logger.info("═══════════════ 테스트 결과 ═══════════════")
    logger.info("성공 횟수: ${successCount.get()}")
    logger.info("실패 횟수: ${failCount.get()}")
    logger.info("최종 재고: ${finalStock.quantity}개")
    logger.info("소요 시간: ${duration}ms")

    // 검증
    assertEquals(100, successCount.get(), "100개 요청이 모두 성공해야 함")
    assertEquals(0, failCount.get(), "실패 요청이 없어야 함")
    assertEquals(0, finalStock.quantity, "최종 재고가 0이어야 함 (100 - 100 = 0)")

    logger.info("[성공] 분산락이 정상적으로 동작하여 재고가 정확히 차감되었습니다!")
}
```

**CountDownLatch의 역할:**
- 100개의 스레드가 모두 완료될 때까지 메인 스레드를 대기시킴
- `latch.countDown()`: 작업 완료 시 카운트 감소
- `latch.await()`: 카운트가 0이 될 때까지 대기

**예상 결과:**
- 성공: 100개
- 실패: 0개
- 최종 재고: 0개

실제로 테스트를 돌려보면 정확히 재고가 0이 된다!

### 테스트 케이스 2: 분산락 미사용 (실패 케이스)

```kotlin
@Test
@DisplayName("[실패] 분산락 없음 - Race Condition으로 재고가 부정확하게 차감됨")
fun testConcurrency_WithoutLock_RaceCondition() {
    logger.info("[실패 케이스] 분산락 없음 - Race Condition 발생")

    val threadCount = 100
    val executor = Executors.newFixedThreadPool(32)
    val latch = CountDownLatch(threadCount)
    val successCount = AtomicInteger(0)
    val failCount = AtomicInteger(0)

    val startTime = System.currentTimeMillis()

    repeat(threadCount) {
        executor.submit {
            try {
                stockService.decreaseWithoutLock(testStockId)
                successCount.incrementAndGet()
            } catch (e: Exception) {
                failCount.incrementAndGet()
            } finally {
                latch.countDown()
            }
        }
    }

    latch.await(30, TimeUnit.SECONDS)
    executor.shutdown()

    val finalStock = stockService.getStock(testStockId)

    logger.info("예상 재고: 0개 (100 - 100)")
    logger.info("실제 재고: ${finalStock.quantity}개")
    logger.info("손실된 재고: ${finalStock.quantity}개")

    // 검증: Race Condition이 발생했는지 확인
    assertNotEquals(
        0, finalStock.quantity,
        "Race Condition으로 인해 재고가 0이 아니어야 함 (일반적으로 30~70 남음)"
    )

    assertTrue(
        finalStock.quantity > 0,
        "분산락 없이는 동시성 문제로 재고가 남아있어야 함"
    )

    logger.info("[예상된 실패] Race Condition이 발생하여 재고가 부정확하게 처리되었습니다!")
}
```

**이 테스트의 목적:**
- 분산락 없이는 동시성 문제가 발생한다는 것을 **실제로 증명**
- 일반적으로 재고가 30~70개 정도 남음
  - 100개 요청을 보냈는데 재고가 남아있다는 건 Lost Update가 발생했다는 뜻

실제로 돌려보면 매번 다른 결과가 나온다. 어떤 때는 50개 남고, 어떤 때는 35개 남고... 이게 바로 Race Condition이다.

### 테스트 케이스 3: 재시도 로직 포함

```kotlin
@Test
@DisplayName("[성공] 재시도 로직 포함 분산락 - 재고가 정확히 차감됨")
fun testConcurrency_WithRetryLock_Success() {
    logger.info("[성공 케이스] 재시도 로직 포함 분산락 테스트")

    val threadCount = 100
    val executor = Executors.newFixedThreadPool(32)
    val latch = CountDownLatch(threadCount)
    val successCount = AtomicInteger(0)
    val failCount = AtomicInteger(0)

    val startTime = System.currentTimeMillis()

    repeat(threadCount) {
        executor.submit {
            try {
                stockService.decreaseWithRetryLock(testStockId)
                successCount.incrementAndGet()
            } catch (e: Exception) {
                failCount.incrementAndGet()
            } finally {
                latch.countDown()
            }
        }
    }

    latch.await(60, TimeUnit.SECONDS)
    executor.shutdown()

    val finalStock = stockService.getStock(testStockId)

    // 검증
    assertEquals(100, successCount.get(), "100개 요청이 모두 성공해야 함")
    assertEquals(0, failCount.get(), "실패 요청이 없어야 함")
    assertEquals(0, finalStock.quantity, "최종 재고가 0이어야 함 (100 - 100 = 0)")

    logger.info("[성공] 재시도 로직이 정상적으로 동작하여 재고가 정확히 차감되었습니다!")
}
```

이 테스트는 `awaitTermination`을 60초로 늘렸다. 재시도 로직이 있어서 시간이 더 걸릴 수 있기 때문.

### 실제 테스트 로그

테스트를 실행하면 이런 로그가 찍힌다:



100개 요청이 모두 성공하고, 재고가 정확히 0이 되는 걸 확인할 수 있다.
ㅤ
ㅤ
## 10. Retry 로직 구현

실제 운영 환경에서는 락 획득에 실패할 수 있다. 그래서 재시도 로직을 추가했다.

```kotlin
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
```

**재시도 전략:**
1. 최대 3번 시도
2. 실패 시 100ms 대기 후 재시도
3. 3번 모두 실패하면 예외 발생

**왜 Thread.sleep(100)?**
- 락을 보유한 스레드가 작업을 완료할 시간을 주기 위함
- 너무 짧으면 무의미한 재시도, 너무 길면 응답 시간 증가
ㅤ
ㅤ
## 11. 짜면서 겪은 문제들 (참고 되실까 싶어)

### 문제 1: InstantiationException

```
Caused by: org.hibernate.InstantiationException
```

**원인:**
- `kotlin-jpa` 플러그인이 없어서 JPA 엔티티에 no-arg 생성자가 없었음
- Hibernate가 리플렉션으로 엔티티를 생성할 때 실패

**해결:**
```kotlin
plugins {
    id 'org.jetbrains.kotlin.plugin.jpa' version '1.9.25'
}
```

### 문제 2: RedisConnectionException

```
Caused by: org.redisson.client.RedisConnectionException
    Caused by: java.net.ConnectException
```

**원인:**
- `RedissonConfig`에서 포트를 하드코딩(6379)했는데, 테스트에서는 6370 포트 사용
- `@DynamicPropertySource`로 설정한 포트가 반영 안 됨

**해결:**
```kotlin
@Value("\${spring.data.redis.host:localhost}")
private lateinit var redisHost: String

@Value("\${spring.data.redis.port:6379}")
private var redisPort: Int = 6379
```

이렇게 바꾸니까 테스트에서 설정한 포트가 제대로 주입됐다.

### 문제 3: Lost Update

분산락 없이 테스트했을 때 재고가 마이너스가 되거나, 예상보다 많이 남는 문제. 이건 의도한 동작이긴 한데, 처음 보면 당황스러울 수 있다.

**왜 이런 일이?**
```
Thread A: 재고 조회 → 50
Thread B: 재고 조회 → 50
Thread A: 50 - 1 = 49로 업데이트
Thread B: 50 - 1 = 49로 업데이트  // A의 업데이트가 사라짐!
```

두 스레드가 동시에 50을 읽고, 각각 49로 업데이트하면서 한 번의 차감이 사라진다.
ㅤ
ㅤ
## 12. 운영 환경 고려사항

### 1. LeaseTime 설정

```kotlin
leaseTime: Long = 3  // 3초
```

이 값이 너무 짧으면?
- 작업이 완료되기 전에 락이 풀려서 다른 스레드가 진입할 수 있음

너무 길면?
- 서버 장애 시 락이 오래 유지돼서 복구 지연

**권장값:**
- 일반적인 API: 3~5초
- 무거운 배치 작업: 10~30초
- 하지만 가능하면 작업을 쪼개서 짧게 유지하는 게 좋음

### 2. WaitTime 설정

```kotlin
waitTime: Long = 5  // 5초
```

락을 얻기 위해 최대 5초까지 대기한다는 뜻.

**Trade-off:**
- 짧으면: 빠르게 실패하지만, 실패율이 높아짐
- 길면: 성공률은 높지만, 응답 시간이 느려짐

일반적으로 3~5초가 적당하다. 그 이상 기다린다면 시스템에 병목이 있다는 신호.

### 3. Connection Pool 설정

```kotlin
.setConnectionPoolSize(50)
.setConnectionMinimumIdleSize(10)
```

실제 트래픽에 맞춰 조정해야 한다.
- TPS가 1000이면 더 크게
- TPS가 100이면 50도 충분

모니터링하면서 조정하는 게 best practice.

### 4. Redis 장애 대응

Redis가 죽으면 어떻게 할까?

**전략 1: Fail Fast (추천)**
```kotlin
if (!acquired) {
    throw IllegalStateException("Lock 획득 실패")
}
```
락 획득 실패 시 즉시 에러 응답. 대부분의 서비스는 이 방식을 선택한다.

**전략 2: Fallback to Local Lock**
```kotlin
if (!acquired) {
    return localLock.withLock { block() }
}
```
단일 인스턴스에서는 동작하지만, 멀티 인스턴스에서는 여전히 동시성 문제 발생.

**전략 3: Circuit Breaker + Queue**
```kotlin
if (!acquired) {
    messageQueue.send(request)  // Kafka로 보내고 나중에 재처리
    return "처리 중입니다"
}
```
복잡하지만 가장 안전한 방법.

### 5. Deadlock 방지

```kotlin
return try {
    block()
} finally {
    if (lock.isHeldByCurrentThread) {
        lock.unlock()
    }
}
```

**반드시 지켜야 할 것:**
- `finally` 블록에서 무조건 unlock
- `isHeldByCurrentThread` 체크
- 락 안에서 다른 락 호출 X (nested lock 금지)
- 락 안에서 Thread.sleep 금지
- 락 안에서 외부 API 호출 금지
ㅤ
## 14. 마무리

**핵심**
1. 분산 환경에서는 JVM 락으로는 부족하다
2. Redis + Redisson이 가장 practical한 선택
3. 테스트 코드로 실제 동시성 문제를 재현하고 검증하자
4. LeaseTime, WaitTime 설정이 중요하다
5. 락은 짧고 빠른 작업에만 사용하자

**팁**
- 락은 최대한 짧게 유지 (3초 이내)
- 락 안에서 외부 API 호출 금지
- 재시도 로직 필수
- 모니터링 & 로깅 상세하게
- 장애 대응 전략 미리 수립

이 글이 분산락을 처음 접하는 개발자들에게 도움이 되길 바란다. 실제로 코드를 돌려보면서 배우는 게 가장 빠르다
ㅤ
## 16. 참고문헌
* Redisson 공식 문서: [https://redisson.pro/docs/](https://redisson.pro/docs/)
* Redis 분산락 원리 (SET NX EX 기반): [https://redis.io/docs/latest/develop/clients/patterns/distributed-locks/](https://redis.io/docs/latest/develop/clients/patterns/distributed-locks/)
* Designing Data-Intensive Applications (Martin Kleppmann 저작): [https://martin.kleppmann.com/](https://martin.kleppmann.com/)
* Spring Data Redis 문서: [https://docs.spring.io/spring-data/redis/reference/redis.html](https://docs.spring.io/spring-data/redis/reference/redis.html)