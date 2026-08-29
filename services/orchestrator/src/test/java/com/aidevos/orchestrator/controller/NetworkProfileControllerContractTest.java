package com.aidevos.orchestrator.controller;

import com.aidevos.orchestrator.network.InMemoryNetworkProfileRepository;
import com.aidevos.orchestrator.network.NetworkProfile;
import com.aidevos.orchestrator.network.NetworkProfileService;
import com.aidevos.orchestrator.network.ProxyHostStrategy;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NetworkProfileControllerContractTest {

	private final ObjectMapper mapper = new ObjectMapper();
	private final NetworkProfileController controller = new NetworkProfileController(
		new NetworkProfileService(new InMemoryNetworkProfileRepository()));

	@Test
	void uiDirectRequestUsesRealFieldsAndDefaultsIrrelevantHostStrategy() throws Exception {
		NetworkProfile saved = controller.create(request("""
			{"profileId":"direct-local","displayName":"Direct","mode":"DIRECT",
			 "noProxy":"localhost,127.0.0.1,::1","connectTimeoutSeconds":10,
			 "requestTimeoutSeconds":60,"enabled":true,"version":1}
			""")).getBody();

		assertEquals("direct-local", saved.getProfileId());
		assertEquals("Direct", saved.getDisplayName());
		assertEquals(ProxyHostStrategy.MANUAL, saved.getHostStrategy());
	}

	@Test
	void uiCustomRequestUsesControllerDtoAndCreatesProfile() throws Exception {
		NetworkProfile saved = controller.create(request("""
			{"profileId":"custom-local","displayName":"Custom","mode":"CUSTOM",
			 "hostStrategy":"MANUAL","protocol":"http","host":"127.0.0.2","port":18080,
			 "httpProxy":"http://127.0.0.2:18080","httpsProxy":null,"socks5Proxy":null,
			 "noProxy":"localhost,127.0.0.1,::1","connectTimeoutSeconds":10,
			 "requestTimeoutSeconds":60,"enabled":true,"version":1}
			""")).getBody();

		assertEquals("custom-local", saved.getProfileId());
		assertEquals(ProxyHostStrategy.MANUAL, saved.getHostStrategy());
		assertEquals("127.0.0.2", saved.getHost());
		assertEquals(18080, saved.getPort());
	}

	private NetworkProfileController.NetworkProfileRequest request(String json) throws Exception {
		return mapper.readValue(json, NetworkProfileController.NetworkProfileRequest.class);
	}
}
