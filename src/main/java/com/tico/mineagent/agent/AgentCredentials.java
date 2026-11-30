package com.tico.mineagent.agent;

public record AgentCredentials(AgentProviderType provider, String model, String apiKey) {
	public AgentCredentials {
		if (provider == null || model == null || model.isBlank() || apiKey == null || apiKey.isBlank()) {
			throw new IllegalArgumentException("Provider, model and API key are required.");
		}
		model = model.trim();
		apiKey = apiKey.trim();
		if (model.length() > 256 || model.chars().anyMatch(Character::isISOControl)) {
			throw new IllegalArgumentException("Model id must be at most 256 characters without control characters.");
		}
		if (apiKey.length() > 8192 || apiKey.chars().anyMatch(value -> value < 33 || value > 126)) {
			throw new IllegalArgumentException("API key must be at most 8192 printable ASCII characters without whitespace.");
		}
	}

	public String safeSummary() {
		return provider.id() + " / " + model;
	}

	@Override
	public String toString() {
		return "AgentCredentials[" + safeSummary() + ", apiKey=<redacted>]";
	}
}
