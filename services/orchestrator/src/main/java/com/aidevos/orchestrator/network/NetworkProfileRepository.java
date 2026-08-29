package com.aidevos.orchestrator.network;

import java.util.List;

public interface NetworkProfileRepository {
    List<NetworkProfile> getAll();
    NetworkProfile get(String id);
    void save(NetworkProfile profile);
    void delete(String id);
}
