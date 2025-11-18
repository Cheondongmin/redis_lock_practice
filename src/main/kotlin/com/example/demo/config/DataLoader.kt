package com.example.demo.config

import com.example.demo.domain.Stock
import com.example.demo.repository.StockRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.CommandLineRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class DataLoader {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Bean
    fun initData(stockRepository: StockRepository) = CommandLineRunner {
        logger.info("=== 초기 데이터 로딩 시작 ===")

        val stock = Stock(
            productName = "테스트 상품",
            quantity = 100
        )

        stockRepository.save(stock)

        logger.info("초기 재고 생성 완료: $stock")
        logger.info("=== 초기 데이터 로딩 완료 ===")
    }
}
