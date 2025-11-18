package com.example.demo

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import redis.embedded.RedisServer

@SpringBootTest
class DemoApplicationTests {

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

	@Test
	fun contextLoads() {
	}

}
