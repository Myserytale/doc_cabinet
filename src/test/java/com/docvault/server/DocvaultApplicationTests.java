package com.docvault.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@EnabledIf("com.docvault.server.IntegrationInfraCondition#isAvailable")
class DocvaultApplicationTests {

	@Test
	void contextLoads() {
	}

}
