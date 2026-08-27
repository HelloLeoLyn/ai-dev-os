package com.aidevos.orchestrator.project;

/**
 * Request body for creating a project.
 */
public record CreateProjectRequest(String name, String path, String description,
		String repositoryUrl, String defaultBranch, DeliveryMode deliveryMode) {

	public CreateProjectRequest(String name, String path, String description,
			String repositoryUrl, String defaultBranch) {
		this(name, path, description, repositoryUrl, defaultBranch, DeliveryMode.LOCAL_ONLY);
	}

	public CreateProjectRequest(String name, String path, String description) {
		this(name, path, description, null, null, DeliveryMode.LOCAL_ONLY);
	}
}
