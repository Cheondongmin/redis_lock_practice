package com.example.demo.controller

import com.example.demo.domain.Stock
import com.example.demo.service.StockService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/stock")
class StockController(
    private val stockService: StockService
) {

    /**
     * 재고 생성
     * POST /api/stock
     */
    @PostMapping
    fun createStock(
        @RequestBody request: CreateStockRequest
    ): ResponseEntity<Stock> {
        val stock = stockService.createStock(request.productName, request.quantity)
        return ResponseEntity.ok(stock)
    }

    /**
     * 재고 조회
     * GET /api/stock/{id}
     */
    @GetMapping("/{id}")
    fun getStock(@PathVariable id: Long): ResponseEntity<Stock> {
        val stock = stockService.getStock(id)
        return ResponseEntity.ok(stock)
    }

    /**
     * 분산락을 사용한 재고 차감
     * POST /api/stock/{id}/decrease
     */
    @PostMapping("/{id}/decrease")
    fun decreaseWithLock(@PathVariable id: Long): ResponseEntity<String> {
        stockService.decreaseWithLock(id)
        return ResponseEntity.ok("재고가 차감되었습니다")
    }

    /**
     * 재시도 로직이 포함된 재고 차감
     * POST /api/stock/{id}/decrease-retry
     */
    @PostMapping("/{id}/decrease-retry")
    fun decreaseWithRetryLock(@PathVariable id: Long): ResponseEntity<String> {
        stockService.decreaseWithRetryLock(id)
        return ResponseEntity.ok("재고가 차감되었습니다 (재시도 로직 사용)")
    }

    /**
     * 분산락 없이 재고 차감 (비교용)
     * POST /api/stock/{id}/decrease-no-lock
     */
    @PostMapping("/{id}/decrease-no-lock")
    fun decreaseWithoutLock(@PathVariable id: Long): ResponseEntity<String> {
        stockService.decreaseWithoutLock(id)
        return ResponseEntity.ok("재고가 차감되었습니다 (락 없음)")
    }
}

data class CreateStockRequest(
    val productName: String,
    val quantity: Long
)
