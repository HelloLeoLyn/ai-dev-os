package com.aidevos.orchestrator.modelregistry;

import java.util.List;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProviderModelsParserTest {

	private final ProviderModelsParser parser = new ProviderModelsParser(new ObjectMapper());

	@Test
	void parsesCodexModelsEnvelope() {
		List<ProviderModelsParser.ModelDescriptor> models = parser.parse("""
			{"models":[{"slug":"deepseek-v4-flash","display_name":"DeepSeek V4 Flash"},
			           {"slug":"gpt-5.4","display_name":"GPT-5.4"}]}
			""");
		assertEquals(2, models.size());
		assertEquals("deepseek-v4-flash", models.get(0).id());
		assertEquals("DeepSeek V4 Flash", models.get(0).displayName());
		assertEquals("gpt-5.4", models.get(1).id());
	}

	@Test
	void parsesOpenAiStyleListEnvelope() {
		List<ProviderModelsParser.ModelDescriptor> models = parser.parse("""
			{"object":"list","data":[{"id":"deepseek-v4-flash","object":"model","owned_by":"deepseek"},
			                         {"id":"deepseek-v4-pro","object":"model","owned_by":"deepseek"}]}
			""");
		assertEquals(2, models.size());
		assertEquals("deepseek-v4-flash", models.get(0).id());
		assertEquals("deepseek-v4-flash", models.get(0).displayName());
		assertEquals("deepseek-v4-pro", models.get(1).id());
	}

	@Test
	void parsesDeepSeekRealResponseShape() {
		// curl https://api.deepseek.com/models 的真实响应 shape（取证 2026-08-23）
		String deepSeekResponse = """
			{"object":"list","data":[{"id":"deepseek-v4-flash","object":"model","owned_by":"deepseek"},
			                         {"id":"deepseek-v4-pro","object":"model","owned_by":"deepseek"},
			                         {"id":"deepseek-v4-flash-vision-exp","object":"model","owned_by":"deepseek"}]}
			""";
		List<ProviderModelsParser.ModelDescriptor> models = parser.parse(deepSeekResponse);
		assertEquals(3, models.size());
		assertTrue(models.stream().anyMatch(m -> m.id().equals("deepseek-v4-flash")));
	}

	@Test
	void failsClosedOnMalformedJson() {
		ModelResolutionException exception = assertThrows(ModelResolutionException.class,
			() -> parser.parse("{not-json"));
		assertEquals(ModelResolutionException.Code.PROVIDER_MODEL_SCHEMA_UNSUPPORTED, exception.code());
	}

	@Test
	void failsClosedOnEmptyBody() {
		ModelResolutionException exception = assertThrows(ModelResolutionException.class,
			() -> parser.parse("   "));
		assertEquals(ModelResolutionException.Code.PROVIDER_MODEL_DISCOVERY_FAILED, exception.code());
	}

	@Test
	void failsClosedOnEmptyModels() {
		ModelResolutionException exception = assertThrows(ModelResolutionException.class,
			() -> parser.parse("{\"models\":[]}"));
		assertEquals(ModelResolutionException.Code.PROVIDER_MODEL_DISCOVERY_FAILED, exception.code());
	}

	@Test
	void failsClosedOnUnsupportedSchema() {
		ModelResolutionException exception = assertThrows(ModelResolutionException.class,
			() -> parser.parse("{\"foo\":[{\"id\":\"x\"}]}"));
		assertEquals(ModelResolutionException.Code.PROVIDER_MODEL_SCHEMA_UNSUPPORTED, exception.code());
	}

	@Test
	void failsClosedWhenDataArrayEmpty() {
		ModelResolutionException exception = assertThrows(ModelResolutionException.class,
			() -> parser.parse("{\"object\":\"list\",\"data\":[]}"));
		assertEquals(ModelResolutionException.Code.PROVIDER_MODEL_DISCOVERY_FAILED, exception.code());
	}
}
