package com.example.horrorlens;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 應用程式啟動測試 (Smoke Test)。
 *
 * <p>{@code @SpringBootTest} 會啟動完整的 Spring 容器；只要所有 Bean 都能成功建立與注入
 * （例如設定值格式正確、沒有循環依賴），測試就會通過。不會實際呼叫 Tavily 或 Anthropic API。
 */
@SpringBootTest
class HorrorlensApplicationTests {

	/** 測試 Spring 容器能否正常載入；方法本身不需要內容，載入失敗就會丟出例外。 */
	@Test
	void contextLoads() {
	}

}
