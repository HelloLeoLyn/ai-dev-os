package com.aidevos.orchestrator.bootstrap;

import com.aidevos.orchestrator.network.InMemoryNetworkProfileRepository;
import com.aidevos.orchestrator.network.InMemoryNetworkSettingsRepository;
import com.aidevos.orchestrator.network.NetworkProfile;
import com.aidevos.orchestrator.network.NetworkProfileService;
import com.aidevos.orchestrator.network.ProxyHostStrategy;
import com.aidevos.orchestrator.network.ProxyMode;
import com.aidevos.orchestrator.network.ProxySettings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NetworkProfileInitializerTest {

	@Test
	void historicalDirectSettingsStartWithoutProxyEndpoints() {
		assertHistoricalModeStarts(ProxyMode.DIRECT);
	}

	@Test
	void historicalSystemSettingsStartWithoutProxyEndpoints() {
		assertHistoricalModeStarts(ProxyMode.SYSTEM);
	}

	@Test
	void disabledCustomProfileAllowsEmptyEndpoints() {
		NetworkProfileService service = service();
		NetworkProfile profile = profile(ProxyMode.CUSTOM, false);
		assertDoesNotThrow(() -> service.save(profile));
	}

	@Test
	void enabledCustomProfileRejectsEmptyEndpointsWithoutNullPointerException() {
		IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
			() -> service().save(profile(ProxyMode.CUSTOM, true)));
		assertEquals("CUSTOM_PROXY_ENDPOINT_REQUIRED", failure.getMessage());
	}

	@Test
	void invalidHistoricalProxyIsDisabledAndStartupContinues() {
		InMemoryNetworkSettingsRepository legacy = new InMemoryNetworkSettingsRepository();
		ProxySettings settings = settings(ProxyMode.CUSTOM);
		settings.setHttpProxy("not a proxy uri");
		legacy.save(settings);
		NetworkProfileService service = service();
		assertDoesNotThrow(() -> new NetworkProfileInitializer(service, legacy).run(null));
		assertFalse(service.get("default").isEnabled());
	}

	private void assertHistoricalModeStarts(ProxyMode mode) {
		InMemoryNetworkSettingsRepository legacy = new InMemoryNetworkSettingsRepository();
		legacy.save(settings(mode));
		NetworkProfileService service = service();
		assertDoesNotThrow(() -> new NetworkProfileInitializer(service, legacy).run(null));
		assertEquals(mode, service.get("default").getMode());
	}

	private ProxySettings settings(ProxyMode mode) {
		ProxySettings settings = new ProxySettings();
		settings.setMode(mode);
		settings.setHostStrategy(ProxyHostStrategy.MANUAL);
		return settings;
	}

	private NetworkProfile profile(ProxyMode mode, boolean enabled) {
		NetworkProfile profile = new NetworkProfile();
		profile.setProfileId("profile-" + mode.name().toLowerCase());
		profile.setDisplayName("Profile");
		profile.setMode(mode);
		profile.setHostStrategy(ProxyHostStrategy.MANUAL);
		profile.setEnabled(enabled);
		return profile;
	}

	private NetworkProfileService service() {
		return new NetworkProfileService(new InMemoryNetworkProfileRepository());
	}
}
