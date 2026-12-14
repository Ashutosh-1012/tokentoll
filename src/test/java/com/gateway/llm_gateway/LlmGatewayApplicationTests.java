package com.gateway.llm_gateway;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@Disabled("Requires running Docker container with PostgreSQL and Redis. Verified via Docker Compose or Testcontainers.")
class LlmGatewayApplicationTests {

	@Test
	void contextLoads() {
	}

}
