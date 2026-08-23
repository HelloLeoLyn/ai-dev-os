package com.aidevos.orchestrator.executor.codex;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.aidevos.orchestrator.modelregistry.ModelResolutionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodexModelCatalogProviderTest {

	@TempDir
	Path tempDir;

	@Test
	void writesCatalogContainingConfiguredModel() throws IOException {
		CodexModelCatalogProvider provider = new CodexModelCatalogProvider(tempDir);
		String catalogPath = provider.catalogPath("deepseek-v4-flash");

		assertTrue(catalogPath.endsWith("deepseek-v4-flash.json"));
		assertTrue(Files.exists(Path.of(catalogPath)));
		String content = Files.readString(Path.of(catalogPath));
		assertTrue(content.contains("\"models\""));
		assertTrue(content.contains("deepseek-v4-flash"));
	}

	@Test
	void returnsSameCachedPathForSameModel() {
		CodexModelCatalogProvider provider = new CodexModelCatalogProvider(tempDir);
		String first = provider.catalogPath("deepseek-v4-flash");
		String second = provider.catalogPath("deepseek-v4-flash");
		assertEquals(first, second);
	}

	@Test
	void failsClosedWhenModelIdIsBlank() {
		CodexModelCatalogProvider provider = new CodexModelCatalogProvider(tempDir);
		ModelResolutionException exception = assertThrows(ModelResolutionException.class,
			() -> provider.catalogPath("  "));
		assertEquals(ModelResolutionException.Code.CONFIGURED_MODEL_UNAVAILABLE, exception.code());
	}

	@Test
	void failsClosedWhenModelIdIsNull() {
		CodexModelCatalogProvider provider = new CodexModelCatalogProvider(tempDir);
		ModelResolutionException exception = assertThrows(ModelResolutionException.class,
			() -> provider.catalogPath(null));
		assertEquals(ModelResolutionException.Code.CONFIGURED_MODEL_UNAVAILABLE, exception.code());
	}
}
