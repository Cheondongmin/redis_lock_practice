package com.example.demo.service

import com.example.demo.domain.Stock
import com.example.demo.lock.DistributedLockTemplate
import com.example.demo.repository.StockRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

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
     * 재시도 로직이 포함된 재고 차감
     */
    fun decreaseWithRetryLock(stockId: Long) {
        val lockKey = "stock:lock:$stockId"

        lockTemplate.retryLock(lockKey, attempts = 3) {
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

    /**
     * 재고 조회
     */
    fun getStock(stockId: Long): Stock {
        return stockRepository.findStockById(stockId)
            ?: throw IllegalArgumentException("재고를 찾을 수 없습니다: $stockId")
    }

    /**
     * 재고 생성
     */
    @Transactional
    fun createStock(productName: String, quantity: Long): Stock {
        val stock = Stock(
            productName = productName,
            quantity = quantity
        )
        return stockRepository.save(stock)
    }
}